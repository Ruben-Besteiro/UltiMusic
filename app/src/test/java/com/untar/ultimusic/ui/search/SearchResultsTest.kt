package com.untar.ultimusic.ui.search

import androidx.test.core.app.ApplicationProvider
import com.untar.ultimusic.testing.TestApp
import com.untar.ultimusic.testing.waitUntil
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Lo que ve el buscador: hace falta saber a qué búsqueda corresponde una lista vacía. */
@RunWith(RobolectricTestRunner::class)
class SearchResultsTest {

    @get:Rule val app = TestApp()

    private val screen = CoroutineScope(Dispatchers.Main)
    private val seen = CopyOnWriteArrayList<SearchViewModel.Found>()
    private lateinit var viewModel: SearchViewModel

    @Before
    fun openSearch() {
        viewModel = SearchViewModel(ApplicationProvider.getApplicationContext(), app.repository)
        screen.launch { viewModel.found.collect { seen += it } }
        viewModel.setActive(true)
        waitUntil { seen.isNotEmpty() }
    }

    @After fun close() = screen.cancel()

    @Test
    fun `buscar de primeras algo que no existe avisa a la pantalla`() {
        viewModel.setQuery("qqqxx")
        waitUntil { seen.last().query == "qqqxx" }
        assertEquals(emptyList<SearchResult>(), seen.last().rows)
    }

    @Test
    fun `sin escribir nada, o solo espacios, no hay busqueda`() {
        viewModel.setQuery("   ")
        viewModel.setQuery("qqqxx")
        waitUntil { seen.last().query == "qqqxx" }
        assertEquals("", seen.first().query)
        viewModel.setQuery("")
        waitUntil { seen.last().query == "" }
    }

    @Test
    fun `cerrar el buscador olvida la busqueda`() {
        viewModel.setQuery("qqqxx")
        waitUntil { seen.last().query == "qqqxx" }
        viewModel.setActive(false)
        waitUntil { seen.last().query == "" }
    }
}
