package com.untar.ultimusic.data.playlist

import com.untar.ultimusic.data.PlaylistResumeStore
import com.untar.ultimusic.testing.TestLibrary
import com.untar.ultimusic.testing.dbTest
import com.untar.ultimusic.services.storage.AppStorage
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class PlaylistTest {

    @get:Rule
    val library = TestLibrary()

    private val a = "Music/a.mp3"
    private val b = "Music/b.mp3"
    private val c = "Music/c.mp3"

    private val playlists by lazy { PlaylistRepository(library.context) }

    @Before
    fun threeSongs() = dbTest {
        for (path in listOf(a, b, c)) library.put(path)
        library.scan()
    }

    private suspend fun ids(vararg paths: String) = paths.map { library.id(it) }

    // --- Crear, renombrar, borrar ---

    @Test
    fun `no se pueden crear dos listas con el mismo nombre ni con nombres no validos`() = dbTest {
        assertTrue(playlists.createPlaylist(" Rock "))
        assertFalse(playlists.createPlaylist("rock"))
        assertFalse(playlists.createPlaylist("   "))
        assertFalse(playlists.createPlaylist("a/b"))
        assertEquals(listOf("Rock"), playlists.playlists.first().map { it.name })
    }

    @Test
    fun `renombrar conserva las canciones y no pisa otra lista`() = dbTest {
        library.addToPlaylist("Rock", b, a)
        library.addToPlaylist("Pop", c)
        assertFalse(playlists.renamePlaylist("Rock", "pop"))
        assertTrue(playlists.renamePlaylist("Rock", "ROCK"))
        assertTrue(playlists.renamePlaylist("ROCK", "Metal"))
        assertEquals(listOf(b, a), library.playlist("Metal"))
        assertNull(library.playlist("Rock"))
        assertEquals(listOf(c), library.playlist("Pop"))
    }

    @Test
    fun `una lista nueva no hereda la posicion de otra borrada con el mismo nombre`() = dbTest {
        PlaylistResumeStore.init(library.context)
        library.addToPlaylist("Rock", a)
        PlaylistResumeStore.setLastSong("Rock", library.id(a))
        playlists.deletePlaylist("Rock")
        assertNull(library.playlist("Rock"))
        assertNull(PlaylistResumeStore.getLastSongId("Rock"))
        assertEquals("Borrar la lista no borra canciones", 3, library.songs().size)
    }

    // --- Añadir y quitar ---

    @Test
    fun `anadir respeta el orden y no repite`() = dbTest {
        playlists.addSongs("Rock", ids(b, a))
        playlists.addSongs("rock", ids(a, c, c))
        assertEquals(listOf(b, a, c), library.playlist("Rock"))
        assertEquals(1, playlists.playlists.first().size)
    }

    @Test
    fun `quitar deja el resto en orden, y quitar la ultima borra la lista`() = dbTest {
        library.addToPlaylist("Rock", a, b, c)
        playlists.removeSongs("Rock", ids(b))
        assertEquals(listOf(a, c), library.playlist("Rock"))
        playlists.removeSongs("Rock", ids(a, c))
        assertNull(library.playlist("Rock"))
    }

    @Test
    fun `quitar algo que no estaba no borra una lista vacia recien creada`() = dbTest {
        playlists.createPlaylist("Nueva")
        playlists.removeSongs("Nueva", ids(a))
        assertEquals(emptyList<String>(), library.playlist("Nueva"))
    }

    @Test
    fun `borrar una cancion la saca de todas las listas`() = dbTest {
        library.addToPlaylist("Rock", a, b)
        library.addToPlaylist("Solo a", a)
        assertEquals(listOf("Solo a"), library.dao.deleteSong(library.id(a)))
        assertEquals(listOf(b), library.playlist("Rock"))
        assertNull(library.playlist("Solo a"))

        // La borró el usuario: aunque el archivo vuelva, no se cuela otra vez en la lista.
        library.scan()
        assertEquals(listOf(b), library.playlist("Rock"))
    }

    @Test
    fun `las casillas de anadir a lista solo se marcan si estan todas`() = dbTest {
        library.addToPlaylist("Rock", a, b)
        assertEquals(listOf("Rock" to true), playlists.membership(ids(a, b)))
        assertEquals(listOf("Rock" to false), playlists.membership(ids(a, c)))
        assertEquals(listOf("Rock" to false), playlists.membership(emptyList()))
    }

    // --- Reordenar ---

    @Test
    fun `reordenar guarda el orden y no pierde lo que no se ve`() = dbTest {
        library.addToPlaylist("Rock", a, b, c)
        library.remove(b)
        library.scan()
        playlists.reorder("Rock", ids(c, a))
        assertEquals(listOf(c, b, a), library.playlist("Rock"))
        library.restartApp()
        assertEquals(listOf(c, b, a), library.playlist("Rock"))
    }

    // --- Importar los .txt de antes de la v37 ---

    private fun txt(name: String, vararg lines: String) =
        File(AppStorage.dir(library.context, AppStorage.PLAYLISTS), "$name.txt").apply { writeText(lines.joinToString("\n")) }

    @Test
    fun `importa las listas antiguas con su orden y guarda el txt aparte`() = dbTest {
        val rock = txt("Rock", "c.mp3", "a.mp3", "", "b.mp3")
        val empty = txt("Vacía")
        playlists.importLegacyFiles()
        assertEquals(listOf(c, a, b), library.playlist("Rock"))
        assertEquals(emptyList<String>(), library.playlist("Vacía"))
        assertFalse(rock.exists() || empty.exists())
        assertEquals(
            setOf("Rock.txt", "Vacía.txt"),
            AppStorage.dir(library.context, AppStorage.IMPORTED_PLAYLISTS).list()!!.toSet()
        )
    }

    @Test
    fun `lo que se quita de una lista importada no vuelve al reabrir la app`() = dbTest {
        txt("Rock", "a.mp3", "b.mp3")
        playlists.importLegacyFiles()
        playlists.removeSongs("Rock", ids(a))
        library.restartApp()
        PlaylistRepository(library.context).importLegacyFiles()
        assertEquals(listOf(b), library.playlist("Rock"))
    }

    @Test
    fun `una cancion de un txt que aun no existe ocupa su sitio cuando aparece`() = dbTest {
        txt("Rock", "a.mp3", "futura.mp3", "b.mp3")
        playlists.importLegacyFiles()
        assertEquals(listOf(a, b), library.playlist("Rock"))
        library.put("Download/futura.mp3")
        library.scan()
        assertEquals(listOf(a, "Download/futura.mp3", b), library.playlist("Rock"))
    }
}
