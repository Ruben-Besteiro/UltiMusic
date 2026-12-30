package com.untar.ultimusic.data.libraryrepository

import android.content.Context
import com.untar.ultimusic.model.Song
import com.untar.ultimusic.testing.TestApp
import com.untar.ultimusic.testing.assertBecomes
import com.untar.ultimusic.testing.dbTest
import com.untar.ultimusic.services.storage.AppStorage
import com.untar.ultimusic.covers.CoverArt
import com.untar.ultimusic.services.storage.SafStorage
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Carpetas, permisos, borrado de archivos, imágenes y la antigua carpeta UltiMusic. */
@RunWith(RobolectricTestRunner::class)
class LibraryFilesTest {

    @get:Rule val app = TestApp()
    private val repository get() = app.repository
    private val images get() = AppStorage.imagesDir(app.context)

    private suspend fun assertSongs(vararg titles: String) =
        repository.songs.assertBecomes(titles.toList()) { list -> list.map { it.title } }

    private fun image(name: String, text: String = name) = File(images, name).apply { writeText(text) }

    // --- Carpetas ---

    @Test
    fun `anadir una carpeta trae sus canciones y quitarla las esconde sin perder ediciones`() = dbTest {
        app.storage.put("Download/sub/b.mp3")
        repository.addLibraryRoot(app.storage.grant("Download"))
        assertSongs("b")
        val song = app.dao.findSongByPath("Download/sub/b.mp3")!!.song
        app.dao.updateSong(song.copy(title = "Editada"))

        repository.removeLibraryRoot(app.storage.treeUri("Download"))
        assertSongs()

        repository.addLibraryRoot(app.storage.grant("Download"))
        assertSongs("Editada")
    }

    @Test
    fun `escanear sin ninguna carpeta legible no da nada por perdido`() = dbTest {
        app.storage.put("Music/a.mp3")
        app.scan()
        app.storage.revoke("Music")

        app.scan()

        assertEquals(emptyList<String>(), app.dao.missingSongPaths())
        assertFalse(repository.libraryFolderReadable())
    }

    @Test
    fun `conceder una carpeta recupera las canciones de antes de SAF`() = dbTest {
        app.storage.put("Download/b.mp3", title = "Título del archivo")
        repository.addLibraryRoot(app.storage.grant("Download"))
        val song = app.dao.findSongByPath("Download/b.mp3")!!.song
        val old = "${android.os.Environment.getExternalStorageDirectory().absolutePath}/Download/b.mp3"
        repository.removeLibraryRoot(app.storage.treeUri("Download"))
        app.dao.updateSong(song.copy(filePath = old, title = "Editada"))
        assertSongs()

        repository.addLibraryRoot(app.storage.grant("Download"))

        assertSongs("Editada")
        assertEquals(song.id, app.song("Download/b.mp3").id)
    }

    @Test
    fun `se sabe si quedan canciones de antes de SAF sin recuperar`() = dbTest {
        app.storage.put("Music/a.mp3")
        app.scan()
        assertFalse(repository.hasUnlinkedLegacySongs())

        app.dao.updateSongPath("Music/a.mp3", "/storage/emulated/0/Music/a.mp3")
        assertTrue(repository.hasUnlinkedLegacySongs())
        assertSongs()
    }

    @Test
    fun `al arrancar se olvidan las carpetas sin permiso y no sus canciones`() = dbTest {
        app.storage.put("Music/a.mp3")
        app.scan()
        app.storage.revoke("Music")

        repository.prepareStorage()

        assertEquals(emptyList<String>(), app.dao.libraryRootPaths())
        assertEquals(1, app.dao.allSongEntities().size)
    }

    @Test
    fun `la lista gris esconde y vuelve a mostrar una carpeta`() = dbTest {
        app.storage.put("Music/a.mp3")
        app.storage.put("Music/Notas/b.mp3")
        app.scan()

        repository.addGreylistFolder("Music/Notas")
        assertSongs("a")
        repository.setGreylistFolderExcluded("Music/Notas", false)
        assertSongs("a", "b")
        repository.setGreylistFolderExcluded("Music/Notas", true)
        assertSongs("a")
        repository.removeGreylistFolder("Music/Notas")
        assertSongs("a", "b")
    }

    // --- Borrar canciones ---

    private suspend fun songWithImage(): Song {
        app.storage.put("Music/a.mp3")
        app.scan()
        image("propia.img")
        image("video.jpg")
        app.dao.updateSong(app.dao.findSongByPath("Music/a.mp3")!!.song.copy(imageName = "propia.img", videoThumbnailName = "video.jpg"))
        return app.song("Music/a.mp3")
    }

    @Test
    fun `borrar una cancion borra su archivo y sus imagenes`() = dbTest {
        val song = songWithImage()

        repository.deleteSongs(listOf(song))

        assertSongs()
        assertFalse(app.storage.exists("Music/a.mp3"))
        assertEquals(emptyList<String>(), images.list()!!.toList())
        assertEquals(0, app.dao.allSongEntities().size)
    }

    @Test
    fun `si el archivo no se puede borrar se avisa y no se pierde nada`() = runBlocking {
        val song = songWithImage()
        app.storage.forbidDeleting("Music/a.mp3")
        val failed = CompletableDeferred<Song>()
        val listener = launch(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) { failed.complete(repository.deleteFailed.first()) }

        repository.deleteSongs(listOf(song))

        assertEquals(song.id, withTimeout(10_000) { failed.await() }.id)
        listener.join()
        assertEquals("propia.img", app.song("Music/a.mp3").imageName)
        assertEquals(setOf("propia.img", "video.jpg"), images.list()!!.toSet())
    }

    @Test
    fun `una cancion cuyo archivo ya no esta tambien se puede borrar`() = dbTest {
        val song = songWithImage()
        app.storage.remove("Music/a.mp3")

        repository.deleteSongs(listOf(song))

        assertSongs()
        assertEquals(0, app.dao.allSongEntities().size)
    }

    @Test
    fun `no se borra una cancion cuya carpeta no se puede leer`() = runBlocking {
        val song = songWithImage()
        app.storage.remove("Music/a.mp3")
        app.storage.revoke("Music")
        val failed = CompletableDeferred<Song>()
        val listener = launch(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) { failed.complete(repository.deleteFailed.first()) }

        repository.deleteSongs(listOf(song))

        withTimeout(10_000) { failed.await() }
        listener.join()
        assertEquals(1, app.dao.allSongEntities().size)
    }

    // --- Imágenes ---

    @Test
    fun `renombrar una imagen no pisa la de otra cancion`() = dbTest {
        image("vieja.img", "mía")
        image("Queen - Jazz.img", "de otra")

        assertEquals("Queen - Jazz (2).img", repository.renameImage("vieja.img", "Queen - Jazz", "", "img"))

        assertEquals("de otra", File(images, "Queen - Jazz.img").readText())
        assertEquals("mía", File(images, "Queen - Jazz (2).img").readText())
        assertEquals("no existe.img", repository.renameImage("no existe.img", "X", "", "img"))
    }

    @Test
    fun `importar una imagen la guarda entera y si falla no deja restos`() = dbTest {
        val source = File(app.context.cacheDir, "foto").apply { writeText("foto") }

        val name = repository.importCoverImage(android.net.Uri.fromFile(source), "Queen - Jazz")
        assertEquals("Queen - Jazz.img", name)
        assertEquals("foto", File(images, name).readText())

        val missing = android.net.Uri.fromFile(File(app.context.cacheDir, "no existe"))
        assertTrue(runCatching { repository.importCoverImage(missing, "Otra") }.isFailure)
        assertEquals(listOf(name), images.list()!!.toList())
    }

    @Test
    fun `las imagenes huerfanas vuelven a su cancion solo si no hay dudas`() = dbTest {
        app.storage.put("Music/1.mp3", title = "Única", artist = "Queen")
        app.storage.put("Music/2.mp3", title = "Repetida", artist = "Queen")
        app.storage.put("Music/3.mp3", title = "Repetida", artist = "Queen")
        app.storage.put("Music/4.mp3", title = "Con imagen", artist = "Queen", album = "Jazz")
        app.scan()
        app.dao.updateSong(app.dao.findSongByPath("Music/4.mp3")!!.song.copy(imageName = "suya.img"))
        listOf("Única", "Repetida", "Con imagen", "Jazz").forEach { image("Queen - $it.img") }

        assertEquals("Antes de migrar no se toca", 0, repository.relinkOrphanImages())
        SafStorage.markStorageMigrated(app.context)
        assertEquals(2, repository.relinkOrphanImages())

        assertEquals("Queen - Única.img", app.song("Music/1.mp3").imageName)
        assertNull(app.song("Music/2.mp3").imageName)
        assertEquals("suya.img", app.song("Music/4.mp3").imageName)
        assertEquals("Queen - Jazz.img", app.dao.findAlbumByTitle("Jazz")!!.imageName)
        assertEquals("Solo una vez", 0, repository.relinkOrphanImages())
    }

    @Test
    fun `al arrancar se quitan las imagenes cuyo archivo ya no esta`() = dbTest {
        val song = songWithImage()
        app.storage.put("Music/b.mp3")
        app.scan()
        app.dao.updateSong(app.dao.findSongByPath("Music/b.mp3")!!.song.copy(imageName = CoverArt.NO_COVER))
        File(images, "propia.img").delete()
        File(images, "video.jpg").delete()

        repository.prepareStorage()

        assertNull(app.song("Music/a.mp3").imageName)
        // La canción no tiene vídeo, así que su miniatura no se puede volver a descargar.
        assertNull(repository.songsByIds(listOf(song.id)).single().videoThumbnailName)
        assertEquals("Quitada a propósito por el usuario", CoverArt.NO_COVER, app.song("Music/b.mp3").imageName)
    }

    // --- La antigua carpeta UltiMusic ---

    private fun useLegacyFolder() {
        app.context.getSharedPreferences(SafStorage.PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString("ultimusic_tree_uri", app.storage.treeUri("UltiMusic").toString()).commit()
    }

    @Test
    fun `actualizar desde la version antigua trae imagenes, listas y canciones`() = dbTest {
        app.storage.grant("UltiMusic")
        useLegacyFolder()
        app.storage.put("UltiMusic/a.mp3")
        app.storage.put("UltiMusic/Images/x.img", content = "vieja".toByteArray())
        app.storage.put("UltiMusic/images2/y.img", content = "no es de la app".toByteArray())
        app.storage.put("UltiMusic/images/ya.img", content = "vieja".toByteArray())
        app.storage.put("UltiMusic/playlists/Lista.txt", content = "a.mp3\n".toByteArray())
        app.scan()
        image("ya.img", "nueva")

        repository.prepareStorage()

        assertTrue(SafStorage.isStorageMigrated(app.context))
        assertNull(SafStorage.legacyUltiMusicTreeUri(app.context))
        assertEquals("vieja", File(images, "x.img").readText())
        assertEquals("Lo que ya estaba no se pisa", "nueva", File(images, "ya.img").readText())
        assertFalse(File(images, "y.img").exists())
        assertSongs("a")
        assertEquals(listOf("Lista"), app.dao.allPlaylists().map { it.name })
        assertTrue("La carpeta antigua no se toca", app.storage.exists("UltiMusic/Images/x.img"))
    }

    @Test
    fun `sin permiso de la carpeta antigua se sigue sin ella`() = dbTest {
        useLegacyFolder()
        app.storage.put("UltiMusic/images/x.img")

        repository.prepareStorage()

        assertTrue(SafStorage.isStorageMigrated(app.context))
        assertNull(SafStorage.legacyUltiMusicTreeUri(app.context))
        assertEquals(emptyList<String>(), images.list()!!.toList())
    }
}
