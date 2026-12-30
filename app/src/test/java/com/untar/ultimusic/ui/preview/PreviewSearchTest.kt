package com.untar.ultimusic.ui.preview

import androidx.test.core.app.ApplicationProvider
import com.untar.ultimusic.helpers.views.LoadingState
import com.untar.ultimusic.testing.FakeInternet
import com.untar.ultimusic.testing.finishWork
import com.untar.ultimusic.testing.waitUntil
import java.util.concurrent.CountDownLatch
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Buscar otra cosa mientras lo anterior todavía está cargando. */
@RunWith(RobolectricTestRunner::class)
class PreviewSearchTest {

    @get:Rule val internet = FakeInternet()

    private val viewModel = PreviewSearchViewModel(ApplicationProvider.getApplicationContext())
    private val slow = CountDownLatch(1)

    private fun page(title: String, songs: Int = 1): String {
        val data = (1..songs).joinToString { """{"id":$it,"title":"$title","preview":"https://ejemplo.test/$it"}""" }
        return """{"data":[$data],"next":"https://ejemplo.test/siguiente"}"""
    }

    private fun titles(): Set<String>? =
        (viewModel.state.value as? LoadingState.Success)?.content?.items?.mapTo(HashSet()) { it.title }

    /** Busca "Muse" con la petición de [slowRequest] a medias, y deja que esa termine después. */
    private fun searchMuseDuring(slowRequest: String) {
        waitUntil { internet.requests.any { slowRequest in it } }
        viewModel.search("Muse")
        waitUntil { titles() == setOf("Muse") }
        slow.countDown()
        viewModel.finishWork()
    }

    @Test
    fun `la busqueda anterior no tapa los resultados de la nueva`() {
        internet.answer = { url -> if ("Queen" in url) { slow.await(); page("Queen") } else page("Muse") }
        viewModel.search("Queen")
        searchMuseDuring("Queen")
        assertEquals(setOf("Muse"), titles())
    }

    @Test
    fun `tampoco si la anterior acaba fallando`() {
        internet.answer = { url -> if ("Queen" in url) { slow.await(); null } else page("Muse") }
        viewModel.search("Queen")
        searchMuseDuring("Queen")
        assertEquals(setOf("Muse"), titles())
    }

    @Test
    fun `cargar mas de la busqueda anterior no trae de vuelta su lista`() {
        internet.answer = { url ->
            when {
                "Muse" in url -> page("Muse")
                "index=0" in url -> page("Queen", songs = 25)
                else -> { slow.await(); page("Queen") }
            }
        }
        viewModel.search("Queen")
        waitUntil { titles() == setOf("Queen") }
        viewModel.loadMore()
        searchMuseDuring("index=25")
        assertEquals(setOf("Muse"), titles())
    }

    @Test
    fun `un fallo de verdad se sigue viendo`() {
        internet.answer = { null }
        viewModel.search("Queen")
        viewModel.finishWork()
        assertEquals(LoadingState.Error, viewModel.state.value)
    }
}
