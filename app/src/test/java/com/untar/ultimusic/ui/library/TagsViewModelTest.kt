package com.untar.ultimusic.ui.library

import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.untar.ultimusic.data.SortPreferences
import com.untar.ultimusic.testing.TestApp
import com.untar.ultimusic.testing.assertBecomes
import com.untar.ultimusic.testing.dbTest
import com.untar.ultimusic.testing.finishWork
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Las etiquetas que ofrece "+ Añadir" al editar las etiquetas de una canción. */
@RunWith(RobolectricTestRunner::class)
class TagsViewModelTest {

    @get:Rule val app = TestApp()
    private lateinit var viewModel: TagsViewModel

    @Before
    fun open() {
        SortPreferences.init(app.context)
        viewModel = TagsViewModel(ApplicationProvider.getApplicationContext())
    }

    @After
    fun close() {
        viewModel.viewModelScope.cancel() // sus flujos compartidos no acaban solos
        viewModel.finishWork()
    }

    @Test
    fun `las etiquetas que se pueden anadir salen por orden alfabetico, sin importar mayusculas`() = dbTest {
        listOf("Zeta", "boda", "Alfa", "Coche").forEach { app.repository.createTag(it, 1) }

        viewModel.assignableTags.assertBecomes(listOf("Alfa", "boda", "Coche", "Zeta")) { list ->
            list.filter { it.systemKey == null }.map { it.name }
        }
    }
}
