package com.untar.ultimusic.ui.editor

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

@RunWith(RobolectricTestRunner::class)
class LyricsSearchTest {

    @get:Rule val internet = FakeInternet()

    private val viewModel = LyricsSuggestionsViewModel()

    private fun lyrics(text: String) =
        """[{"id":1,"trackName":"Canción","artistName":"Alguien","duration":60,"plainLyrics":"$text"}]"""

    private fun found(): List<String?>? =
        (viewModel.state.value as? LoadingState.Success)?.content?.map { it.plainLyrics }

    /** Corrige la búsqueda a mano mientras la automática sigue cargando, y esa responde la última. */
    private fun correctSearchDuringSlowOne(slowAnswer: String?) {
        val slow = CountDownLatch(1)
        internet.answer = { url -> if ("Automatica" in url) { slow.await(); slowAnswer } else lyrics("la corregida") }
        viewModel.search("Automatica", "Alguien", 60_000)
        waitUntil { internet.requests.any { "Automatica" in it } }
        viewModel.searchManual("Corregida")
        waitUntil { found() == listOf("la corregida") }
        slow.countDown()
        viewModel.finishWork()
    }

    @Test
    fun `una busqueda lenta no tapa la que se hizo despues`() {
        correctSearchDuringSlowOne(slowAnswer = lyrics("la automática"))
        assertEquals(listOf("la corregida"), found())
    }

    @Test
    fun `tampoco si la lenta acaba fallando`() {
        correctSearchDuringSlowOne(slowAnswer = null)
        assertEquals(listOf("la corregida"), found())
    }

    @Test
    fun `un fallo de verdad se sigue viendo`() {
        internet.answer = { null }
        viewModel.search("Automatica", "Alguien", 60_000)
        viewModel.finishWork()
        assertEquals(LoadingState.Error, viewModel.state.value)
    }
}
