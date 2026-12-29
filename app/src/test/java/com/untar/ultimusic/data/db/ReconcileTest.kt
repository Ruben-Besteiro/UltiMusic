package com.untar.ultimusic.data.db

import com.untar.ultimusic.testing.TestLibrary
import com.untar.ultimusic.testing.dbTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Qué pasa con las ediciones y las listas cuando el usuario toca sus archivos fuera de la app. */
@RunWith(RobolectricTestRunner::class)
class ReconcileTest {

    @get:Rule
    val library = TestLibrary()

    /** Una canción editada y metida en una lista, junto a otras dos que no se tocan. */
    private suspend fun givenEditedSong(path: String = "Music/a.mp3"): Long {
        library.put("Music/otra 1.mp3")
        library.put(path)
        library.put("Music/otra 2.mp3")
        library.scan()
        library.edit(path, "Título mío")
        library.addToPlaylist("Rock", "Music/otra 1.mp3", path, "Music/otra 2.mp3")
        return library.id(path)
    }

    private suspend fun assertKept(case: String, id: Long, path: String) {
        assertEquals(case, 3, library.songs().size)
        val song = library.song(path)
        assertEquals("$case: id", id, song.id)
        assertEquals("$case: título", "Título mío", song.title)
        assertEquals("$case: letra", "letra de Título mío", song.lyrics)
        assertEquals("$case: artista", listOf("Artista editado"), library.dao.findSongByPath(path)!!.artists.map { it.name })
        assertEquals("$case: lista", listOf("Music/otra 1.mp3", path, "Music/otra 2.mp3"), library.playlist("Rock"))
        assertTrue("$case: se ve", path in library.visiblePaths())
    }

    // --- Mover y renombrar ---

    private fun checkMove(case: String, to: String, retagged: Boolean = false) = dbTest {
        val id = givenEditedSong()
        library.move("Music/a.mp3", to) { if (retagged) it.copy(size = it.size + 321, title = "Otro título") else it }
        library.scan()
        assertKept(case, id, to)
        // Y se queda así: el siguiente escaneo no deshace nada.
        library.scan()
        assertKept("$case, segundo escaneo", id, to)
    }

    @Test fun `mover a otra carpeta conserva todo`() = checkMove("mover", "Music/Rock/a.mp3")
    @Test fun `renombrar conserva todo`() = checkMove("renombrar", "Music/b.mp3")
    @Test fun `cambiar solo mayusculas conserva todo`() = checkMove("mayúsculas", "Music/A.mp3")
    @Test fun `mover y renombrar a la vez conserva todo`() = checkMove("ambos", "Download/b.mp3")
    @Test fun `mover y reetiquetar con otra app conserva todo`() = checkMove("reetiquetar", "Download/a.mp3", retagged = true)
    @Test fun `renombrar y reetiquetar con otra app conserva todo`() = checkMove("todo", "Download/b.mp3", retagged = true)

    @Test
    fun `reetiquetar sin mover no pisa lo que edito el usuario`() = dbTest {
        val id = givenEditedSong()
        library.move("Music/a.mp3", "Music/a.mp3") { it.copy(title = "Otro título", size = it.size + 1) }
        library.scan()
        assertKept("reetiquetar", id, "Music/a.mp3")
        assertEquals(library.disk.getValue("Music/a.mp3").size, library.song("Music/a.mp3").size)
    }

    @Test
    fun `mover y reetiquetar una carpeta con nombres repetidos no intercambia canciones`() = dbTest {
        for (disc in listOf("A", "B", "C")) library.put("Music/$disc/01.mp3")
        library.scan()
        val before = listOf("A", "B", "C").associateWith { library.id("Music/$it/01.mp3") }
        // C conserva su tamaño, pero A y B solo se reconocen por la duración.
        for (disc in listOf("C", "B", "A")) {
            library.move("Music/$disc/01.mp3", "Download/$disc/01.mp3") { if (disc == "C") it else it.copy(size = it.size + 99) }
        }
        library.scan()
        assertEquals(before, listOf("A", "B", "C").associateWith { library.id("Download/$it/01.mp3") })
    }

    @Test
    fun `mover una carpeta con nombres repetidos no intercambia canciones`() = dbTest {
        // Lo normal en discos copiados de CD: cada álbum tiene su "01.mp3".
        library.put("Music/Disco A/01.mp3", title = "A")
        library.put("Music/Disco B/01.mp3", title = "B")
        library.scan()
        val a = library.id("Music/Disco A/01.mp3")
        val b = library.id("Music/Disco B/01.mp3")

        // El orden en que el escaneo encuentra los archivos no lo decide la app.
        library.move("Music/Disco B/01.mp3", "Download/Disco B/01.mp3")
        library.move("Music/Disco A/01.mp3", "Download/Disco A/01.mp3")
        library.scan()

        assertEquals(a, library.id("Download/Disco A/01.mp3"))
        assertEquals(b, library.id("Download/Disco B/01.mp3"))
    }

    // --- No confundir canciones distintas ---

    @Test
    fun `dos canciones con la misma duracion no se confunden`() = dbTest {
        library.put("Music/a.mp3", duration = 200_000)
        library.put("Music/b.mp3", duration = 200_000)
        library.scan()
        library.edit("Music/a.mp3", "Título mío")
        library.remove("Music/a.mp3")
        library.remove("Music/b.mp3")
        library.put("Music/c.mp3", duration = 200_000)
        library.scan()

        assertEquals(3, library.songs().size)
        assertEquals("c", library.song("Music/c.mp3").title)
        assertEquals(setOf("Music/c.mp3"), library.visiblePaths())
    }

    @Test
    fun `dos canciones con el mismo tamano no se confunden`() = dbTest {
        library.put("Music/a.mp3", size = 777)
        library.put("Music/b.mp3", size = 777)
        library.scan()
        library.remove("Music/a.mp3")
        library.remove("Music/b.mp3")
        library.put("Music/c.mp3", size = 777)
        library.scan()
        assertEquals("c", library.song("Music/c.mp3").title)
        assertEquals(3, library.songs().size)
    }

    @Test
    fun `cambiar una cancion por otra distinta no hereda sus ediciones`() = dbTest {
        givenEditedSong()
        library.remove("Music/a.mp3")
        library.put("Music/nueva.mp3")
        library.scan()
        assertEquals("nueva", library.song("Music/nueva.mp3").title)
        assertEquals(listOf("Music/otra 1.mp3", "Music/a.mp3", "Music/otra 2.mp3"), library.playlist("Rock"))
        assertTrue("Music/a.mp3" !in library.visiblePaths())
    }

    // --- Canciones que desaparecen ---

    @Test
    fun `una cancion que desaparece se oculta y vuelve con todo si reaparece`() = dbTest {
        val id = givenEditedSong()
        val file = library.remove("Music/a.mp3")
        library.scan()
        assertEquals(setOf("Music/otra 1.mp3", "Music/otra 2.mp3"), library.visiblePaths())

        library.ageMissingSongs(days = 29)
        library.scan()
        library.disk["Music/a.mp3"] = file
        library.scan()
        assertKept("reaparece", id, "Music/a.mp3")
        assertEquals(0L, library.song("Music/a.mp3").missingSince)
    }

    @Test
    fun `una cancion perdida que reaparece en otra carpeta y con otro nombre vuelve con todo`() = dbTest {
        val id = givenEditedSong()
        val file = library.remove("Music/a.mp3")
        library.scan()
        library.disk["Tarjeta/z.mp3"] = file.copy(filePath = "Tarjeta/z.mp3")
        library.scan()
        assertKept("reaparece en otro sitio", id, "Tarjeta/z.mp3")
    }

    @Test
    fun `seguir perdida no reinicia el plazo`() = dbTest {
        givenEditedSong()
        library.remove("Music/a.mp3")
        library.scan()
        library.ageMissingSongs(days = 10)
        val since = library.song("Music/a.mp3").missingSince
        library.scan()
        assertEquals(since, library.song("Music/a.mp3").missingSince)
    }

    @Test
    fun `a los 30 dias se borra, pero la lista le guarda el sitio`() = dbTest {
        givenEditedSong()
        val file = library.remove("Music/a.mp3")
        library.scan()
        library.ageMissingSongs(days = 31)
        library.scan()
        assertEquals(2, library.songs().size)
        assertEquals(listOf("Music/otra 1.mp3", "Music/otra 2.mp3"), library.playlist("Rock"))
        assertNull("Artista sin canciones", library.dao.findArtistByName("Artista editado"))

        library.disk["Download/a.mp3"] = file.copy(filePath = "Download/a.mp3")
        library.scan()
        assertEquals(listOf("Music/otra 1.mp3", "Download/a.mp3", "Music/otra 2.mp3"), library.playlist("Rock"))
    }

    @Test
    fun `una cancion renombrada y luego caducada recupera su sitio con el nombre nuevo`() = dbTest {
        givenEditedSong()
        library.move("Music/a.mp3", "Music/nuevo nombre.mp3")
        library.scan()
        val file = library.remove("Music/nuevo nombre.mp3")
        library.scan()
        library.ageMissingSongs(days = 31)
        library.scan()
        library.disk[file.filePath] = file
        library.scan()
        assertEquals(listOf("Music/otra 1.mp3", "Music/nuevo nombre.mp3", "Music/otra 2.mp3"), library.playlist("Rock"))
    }

    // --- Carpetas que no se pueden leer ---

    @Test
    fun `una carpeta ilegible no oculta ni borra sus canciones`() = dbTest {
        val id = givenEditedSong()
        library.scan("Music")
        assertKept("ilegible", id, "Music/a.mp3")
    }

    @Test
    fun `lo ya perdido no caduca mientras su carpeta no se pueda leer`() = dbTest {
        givenEditedSong()
        library.remove("Music/a.mp3")
        library.scan()
        library.ageMissingSongs(days = 365)
        library.scan("Music")
        assertEquals(3, library.songs().size)
    }

    @Test
    fun `una carpeta ilegible no protege a otra que empieza igual`() = dbTest {
        library.put("Music/a.mp3")
        library.put("Music 2/b.mp3")
        library.scan()
        library.remove("Music 2/b.mp3")
        library.scan("Music")
        assertEquals(setOf("Music/a.mp3"), library.visiblePaths())
    }

    @Test
    fun `las canciones de antes de SAF nunca caducan y se reenlazan`() = dbTest {
        val legacy = "/storage/emulated/0/Music/a.mp3"
        library.put(legacy)
        library.scan()
        library.edit(legacy, "Título mío")
        val id = library.id(legacy)
        val file = library.remove(legacy)
        library.scan()
        assertEquals(0L, library.song(legacy).missingSince)

        library.disk["primary:Music/a.mp3"] = file.copy(filePath = "primary:Music/a.mp3")
        library.scan()
        assertEquals(id, library.id("primary:Music/a.mp3"))
        assertEquals("Título mío", library.song("primary:Music/a.mp3").title)
        assertEquals(1, library.songs().size)
    }

    // --- Lista gris ---

    @Test
    fun `lo que entra en una carpeta de la lista gris entra oculto`() = dbTest {
        library.dao.addGreylistFolder("Music/WhatsApp")
        library.dao.setGreylistFolderExcluded("Music/WhatsApp", true)
        library.put("Music/a.mp3")
        library.put("Music/whatsapp/nota.mp3")
        library.scan()
        assertEquals(setOf("Music/a.mp3"), library.visiblePaths())
        assertEquals(2, library.songs().size)
    }

    @Test
    fun `sacar una cancion de una carpeta gris la vuelve a mostrar`() = dbTest {
        library.dao.addGreylistFolder("Music/Oculta")
        library.dao.setGreylistFolderExcluded("Music/Oculta", true)
        for (name in listOf("a", "b", "c")) library.put("Music/Oculta/$name.mp3")
        library.scan()
        library.move("Music/Oculta/a.mp3", "Music/a.mp3")
        library.scan()
        assertEquals(setOf("Music/a.mp3"), library.visiblePaths())
    }

    @Test
    fun `mover entera una carpeta gris la mantiene oculta`() = dbTest {
        library.dao.addGreylistFolder("Music/Oculta")
        library.dao.setGreylistFolderExcluded("Music/Oculta", true)
        for (name in listOf("a", "b", "c")) library.put("Music/Oculta/$name.mp3")
        library.scan()
        for (name in listOf("a", "b", "c")) library.move("Music/Oculta/$name.mp3", "Download/Oculta/$name.mp3")
        library.scan()
        assertEquals(emptySet<String>(), library.visiblePaths())
        assertEquals(listOf("Download/Oculta"), library.dao.excludedGreylistFolderPaths())
    }

    // --- Artistas y álbumes ---

    @Test
    fun `un album con colaboraciones es un solo album`() = dbTest {
        library.put("Music/1.mp3", artist = "Ado", album = "Kyougen")
        library.put("Music/2.mp3", artist = "Ado, Otra", album = "Kyougen")
        library.scan()
        library.put("Music/3.mp3", artist = "Ado", album = "Kyougen")
        library.scan()
        assertEquals(1, library.dao.allAlbumEntities().size)
        assertEquals(listOf("Ado", "Otra"), library.dao.findSongByPath("Music/2.mp3")!!.artists.map { it.name }.sorted())
    }

    @Test
    fun `dos albumes con el mismo titulo y distinto artista no se mezclan`() = dbTest {
        library.put("Music/1.mp3", artist = "Uno", album = "Greatest Hits")
        library.put("Music/2.mp3", artist = "Dos", album = "Greatest Hits")
        library.scan()
        assertEquals(2, library.dao.allAlbumEntities().size)
    }

    @Test
    fun `sin etiquetas no se inventa ni artista ni album`() = dbTest {
        library.put("Music/a.mp3", artist = null)
        library.scan()
        val song = library.dao.findSongByPath("Music/a.mp3")!!
        assertEquals(0, song.artists.size + song.albums.size + song.producers.size)
    }

    @Test
    fun `escanear sin cambios no cambia nada`() = dbTest {
        givenEditedSong()
        val before = library.songs()
        library.scan()
        assertEquals(before, library.songs())
        assertNotEquals(0, before.size)
    }

    @Test
    fun `mas canciones perdidas que variables admite una consulta`() = dbTest {
        for (i in 1..1200) library.put("Music/$i.mp3")
        library.put("Music/queda.mp3")
        library.scan()
        for (i in 1..1200) library.remove("Music/$i.mp3")
        library.scan()
        assertEquals(setOf("Music/queda.mp3"), library.visiblePaths())
        library.ageMissingSongs(days = 31)
        library.scan()
        assertEquals(1, library.songs().size)
    }
}
