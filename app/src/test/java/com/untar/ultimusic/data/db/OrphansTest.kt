package com.untar.ultimusic.data.db

import com.untar.ultimusic.data.db.librarydao.AlbumEdit
import com.untar.ultimusic.testing.TestLibrary
import com.untar.ultimusic.testing.dbTest
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Un artista que además firma su álbum no puede sobrevivir a la última canción de ese álbum. */
@RunWith(RobolectricTestRunner::class)
class OrphansTest {

    @get:Rule val library = TestLibrary()
    private val dao get() = library.dao

    /** `a.mp3`, de Queen, en un álbum guardado desde el editor de álbumes (que enlaza a su artista). */
    private suspend fun givenAlbumOfQueen() {
        library.put("a.mp3", artist = "Queen", album = "Jazz")
        library.scan()
        val id = dao.observeAlbumSummaries(null).first().single().id
        dao.saveAlbumEdits(dao.observeAlbumEntity(id).first()!!, listOf("Queen"))
    }

    private suspend fun assertNothingLeft() {
        assertEquals(emptyList<String>(), dao.observeAlbumTitles().first())
        assertNull(dao.findArtistByName("Queen"))
    }

    @Test
    fun `al borrar la cancion`() = dbTest {
        givenAlbumOfQueen()
        dao.deleteSong(library.id("a.mp3"))
        assertNothingLeft()
    }

    @Test
    fun `al cambiarla de artista y de album`() = dbTest {
        givenAlbumOfQueen()
        dao.saveSongEdits(library.song("a.mp3"), listOf("Bowie"), listOf(AlbumEdit("Low", 1, null)), emptyList())
        assertNull(dao.findArtistByName("Queen"))
        assertEquals(listOf("Low"), dao.observeAlbumTitles().first())
    }

    @Test
    fun `al caducar tras 30 dias desaparecida`() = dbTest {
        givenAlbumOfQueen()
        library.put("b.mp3", artist = "Bowie")
        library.scan()
        library.remove("a.mp3")
        library.scan()
        library.ageMissingSongs(days = 31)
        library.scan()
        assertNothingLeft()
    }

    @Test
    fun `si al album le queda otra cancion, su artista se conserva`() = dbTest {
        givenAlbumOfQueen()
        library.put("b.mp3", artist = "Bowie", album = "Jazz")
        library.scan()
        dao.saveSongEdits(library.song("b.mp3"), listOf("Bowie"), listOf(AlbumEdit("Jazz", 2, null)), emptyList())
        dao.deleteSong(library.id("a.mp3"))
        assertEquals(listOf("Jazz"), dao.observeAlbumTitles().first())
        assertNotNull(dao.findArtistByName("Queen"))
    }
}
