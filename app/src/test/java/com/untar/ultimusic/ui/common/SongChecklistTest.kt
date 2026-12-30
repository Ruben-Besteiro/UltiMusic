package com.untar.ultimusic.ui.common

import com.untar.ultimusic.model.Song
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class SongChecklistTest {

    private val library = MutableStateFlow(listOf(song(1, "Alba"), song(2, "Bruma"), song(3, "Cielo")))

    private val checklist = SongChecklist { query ->
        combine(library, query) { songs, text -> songs.filter { it.title.contains(text) } }
    }

    private fun song(id: Long, title: String) = Song(
        id = id, filePath = "/Music/$title.mp3", title = title, artists = emptyList(), albums = emptyList(),
        producers = emptyList(), duration = 0, year = null, genres = emptyList(), lyrics = null, language = null,
        imageName = null, comment = null, videoUrl = null, videoThumbnailName = null, videoOffsetMs = 0,
        lyricsOffsetMs = 0, ogTitle = null, ogArtist = null, ogYear = null, youtubeViewCount = null
    )

    @Test
    fun `el buscador filtra lo que se ve`() = runBlocking {
        checklist.search("Bru")
        assertEquals(listOf(2L), checklist.shown.first().map { it.id })
    }

    @Test
    fun `se añade lo marcado en busquedas distintas y en el orden de la lista`() = runBlocking {
        checklist.search("Cielo")
        checklist.toggle(3)
        checklist.search("Alba")
        checklist.toggle(1)
        assertEquals(listOf(1L, 3L), checklist.selection())
    }

    @Test
    fun `volver a tocar una cancion la desmarca`() = runBlocking {
        checklist.toggle(1)
        checklist.toggle(2)
        checklist.toggle(1)
        assertEquals(listOf(2L), checklist.selection())
    }

    @Test
    fun `sin nada marcado no hay nada que añadir`() = runBlocking {
        assertEquals(emptyList<Long>(), checklist.selection())
    }

    @Test
    fun `una cancion que ha desaparecido mientras tanto no se añade`() = runBlocking {
        checklist.toggle(1)
        checklist.toggle(2)
        library.value = library.value.drop(1)
        assertEquals(listOf(2L), checklist.selection())
    }
}
