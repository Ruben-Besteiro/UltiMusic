package com.untar.ultimusic.data.db

import com.untar.ultimusic.data.db.librarydao.AlbumEdit
import com.untar.ultimusic.testing.TestLibrary
import com.untar.ultimusic.testing.dbTest
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Lo que cambia el usuario desde los editores y los menús: canciones, álbumes, artistas y géneros. */
@RunWith(RobolectricTestRunner::class)
class LibraryEditsTest {

    @get:Rule val library = TestLibrary()
    private val dao get() = library.dao

    private suspend fun artists() = dao.observeArtistSummaries(null).first().map { it.name }
    private suspend fun albums() = dao.observeAlbumSummaries(null).first().map { it.title }
    private suspend fun artistId(name: String) = dao.observeArtistSummaries(null).first().single { it.name == name }.id
    private suspend fun albumId(title: String) = dao.observeAlbumSummaries(null).first().single { it.title == title }.id
    private suspend fun songsOf(artist: String) =
        dao.observeSongsOfArtist(artistId(artist)).first().map { it.song.filePath }
    private suspend fun tracksOf(album: String) =
        dao.observeSongsOfAlbum(albumId(album)).first().map { it.song.filePath }

    /** Edita solo lo que se pasa por nombre; los artistas por defecto son los del escaneo. */
    private suspend fun save(
        path: String,
        artists: List<String> = listOf("Artista"),
        albums: List<AlbumEdit> = emptyList(),
        producers: List<String> = emptyList()
    ) = dao.saveSongEdits(library.song(path), artists, albums, producers)

    // --- Editar una canción ---

    @Test
    fun `cambiar el artista de una cancion no renombra al artista de las demas`() = dbTest {
        library.put("a.mp3", artist = "Queen")
        library.put("b.mp3", artist = "Queen")
        library.scan()

        save("a.mp3", artists = listOf("David Bowie"))

        assertEquals(listOf("a.mp3"), songsOf("David Bowie"))
        assertEquals(listOf("b.mp3"), songsOf("Queen"))
    }

    @Test
    fun `los artistas se guardan en el orden escrito`() = dbTest {
        library.put("a.mp3")
        library.scan()

        save("a.mp3", artists = listOf("Zoe", "Ana"))

        assertEquals(listOf("Zoe", "Ana"), dao.songArtistNames().map { it.name })
    }

    @Test
    fun `quien se queda sin canciones desaparece`() = dbTest {
        library.put("a.mp3", artist = "Queen", album = "Jazz")
        library.scan()
        save("a.mp3", listOf("Queen"), listOf(AlbumEdit("Jazz", 1, null)), listOf("Mack"))
        assertEquals(listOf("Mack"), dao.observeProducerNames().first())

        save("a.mp3", artists = emptyList())

        assertEquals(emptyList<String>(), artists())
        assertEquals(emptyList<String>(), dao.observeAlbumTitles().first())
        assertEquals(emptyList<String>(), dao.observeProducerNames().first())
        assertEquals(setOf("a.mp3"), library.visiblePaths())
    }

    @Test
    fun `una cancion puede estar en dos albumes con una pista distinta en cada uno`() = dbTest {
        library.put("a.mp3")
        library.put("b.mp3")
        library.scan()

        save("a.mp3", albums = listOf(AlbumEdit("Disco", 5, null), AlbumEdit("Grandes éxitos", 1, null)))
        save("b.mp3", albums = listOf(AlbumEdit("Disco", 2, null), AlbumEdit("Grandes éxitos", 9, null)))

        assertEquals(listOf("b.mp3", "a.mp3"), tracksOf("Disco"))
        assertEquals(listOf("a.mp3", "b.mp3"), tracksOf("Grandes éxitos"))
    }

    @Test
    fun `el disco manda sobre la pista y lo que no tiene pista va al final`() = dbTest {
        listOf("sin", "cd2", "cd1").forEach { library.put("$it.mp3") }
        library.scan()

        save("sin.mp3", albums = listOf(AlbumEdit("Doble", null, null)))
        save("cd2.mp3", albums = listOf(AlbumEdit("Doble", 1, 2)))
        save("cd1.mp3", albums = listOf(AlbumEdit("Doble", 9, 1)))

        assertEquals(listOf("cd1.mp3", "sin.mp3", "cd2.mp3"), tracksOf("Doble"))
    }

    // --- Editar un álbum ---

    @Test
    fun `editar un album cambia sus datos y no sus canciones`() = dbTest {
        library.put("a.mp3", artist = "Queen", album = "Jazz")
        library.scan()
        val album = dao.observeAlbumEntity(albumId("Jazz")).first()!!

        dao.saveAlbumEdits(album.copy(title = "Jazz (remaster)", year = 2011), listOf("Queen", "Freddie"))

        assertEquals(listOf("a.mp3"), tracksOf("Jazz (remaster)"))
        assertEquals(listOf("Queen", "Freddie"), dao.observeAlbumArtistNames(album.id).first())
        assertEquals(2011, dao.observeAlbumSummaries(album.id).first().single().year)
        assertEquals(listOf("a.mp3"), songsOf("Queen"))
    }

    @Test
    fun `poner a un album el nombre de otro del mismo artista los junta sin perder nada`() = dbTest {
        library.put("a.mp3", artist = "Queen", album = "Jazz")
        library.put("b.mp3", artist = "Queen", album = "Jaz")
        library.scan()
        val wrong = dao.observeAlbumEntity(albumId("Jaz")).first()!!

        dao.saveAlbumEdits(wrong.copy(title = "Jazz", year = 1978, imageName = "jazz.jpg"), listOf("Queen"))

        assertEquals(listOf("Jazz"), albums())
        assertEquals(setOf("a.mp3", "b.mp3"), tracksOf("Jazz").toSet())
        val kept = dao.observeAlbumEntity(albumId("Jazz")).first()!!
        assertEquals(1978, kept.year)
        assertEquals("jazz.jpg", kept.imageName)
    }

    // --- Renombrar un artista ---

    @Test
    fun `renombrar un artista cambia todas sus canciones y conserva su ficha`() = dbTest {
        library.put("a.mp3", artist = "Qeen")
        library.put("b.mp3", artist = "Qeen")
        library.scan()
        val id = artistId("Qeen")

        assertEquals(id, dao.renameArtist(id, "  Queen "))

        assertEquals(listOf("Queen"), artists())
        assertEquals(listOf("a.mp3", "b.mp3"), songsOf("Queen"))
    }

    @Test
    fun `un artista renombrado sigue recibiendo las canciones nuevas con su etiqueta vieja`() = dbTest {
        library.put("a.mp3", artist = "Qeen")
        library.scan()
        dao.renameArtist(artistId("Qeen"), "Queen")

        library.put("b.mp3", artist = "Qeen")
        library.scan()

        assertEquals(listOf("a.mp3", "b.mp3"), songsOf("Queen"))
    }

    @Test
    fun `renombrar con el nombre de otro artista los funde, tambien si comparten cancion`() = dbTest {
        library.put("a.mp3", artist = "Queen", album = "Uno")
        library.put("b.mp3", artist = "Qeen", album = "Dos")
        library.put("c.mp3", artist = "Queen, Qeen")
        library.scan()
        val queen = artistId("Queen")

        assertEquals(queen, dao.renameArtist(artistId("Qeen"), "Queen"))

        assertEquals(listOf("Queen"), artists())
        assertEquals(listOf("a.mp3", "b.mp3", "c.mp3"), songsOf("Queen"))
        assertEquals(listOf("Queen"), dao.observeAlbumArtistNames(albumId("Dos")).first())
    }

    @Test
    fun `renombrar un artista a nada no hace nada`() = dbTest {
        library.put("a.mp3", artist = "Queen")
        library.scan()

        dao.renameArtist(artistId("Queen"), "   ")
        assertEquals(12345L, dao.renameArtist(12345L, "Nadie"))

        assertEquals(listOf("Queen"), artists())
    }

    // --- Renombrar un género ---

    @Test
    fun `renombrar un genero lo cambia en canciones y albumes sin repetirlo`() = dbTest {
        library.put("a.mp3", album = "Disco")
        library.put("b.mp3")
        library.put("c.mp3")
        library.scan()
        dao.updateSong(library.song("a.mp3").copy(genres = listOf("Rok", "Jazz")))
        dao.updateSong(library.song("b.mp3").copy(genres = listOf("Rock", "Rok")))
        dao.updateSong(library.song("c.mp3").copy(genres = listOf("Rok and roll")))
        dao.updateAlbum(dao.observeAlbumEntity(albumId("Disco")).first()!!.copy(genres = listOf("Rok")))

        dao.renameGenre("Rok", " Rock ")

        assertEquals(listOf("Rock", "Jazz"), library.song("a.mp3").genres)
        assertEquals(listOf("Rock"), library.song("b.mp3").genres)
        assertEquals(listOf("Rok and roll"), library.song("c.mp3").genres)
        assertEquals(listOf("Rock"), dao.observeAlbumEntity(albumId("Disco")).first()!!.genres)
    }

    // --- Borrar ---

    @Test
    fun `borrar la ultima cancion de un artista lo quita, y a los demas no`() = dbTest {
        library.put("a.mp3", artist = "Queen", album = "Jazz")
        library.put("b.mp3", artist = "Abba", album = "Arrival")
        library.scan()

        dao.deleteSong(library.id("a.mp3"))

        assertEquals(listOf("Abba"), artists())
        assertEquals(listOf("Arrival"), albums())
    }

    // --- Datos sueltos que se guardan sin abrir el editor ---

    @Test
    fun `quitar imagenes que ya no existen no toca las demas`() = dbTest {
        library.put("a.mp3", album = "Disco")
        library.put("b.mp3")
        library.scan()
        dao.updateSong(library.song("a.mp3").copy(imageName = "x.jpg"))
        dao.updateSong(library.song("b.mp3").copy(imageName = "y.jpg"))
        dao.updateAlbum(dao.observeAlbumEntity(albumId("Disco")).first()!!.copy(imageName = "x.jpg"))

        dao.clearImageNames(listOf("x.jpg") + (1..1200).map { "otra$it.jpg" })

        assertNull(library.song("a.mp3").imageName)
        assertEquals("y.jpg", library.song("b.mp3").imageName)
        assertEquals(listOf("y.jpg"), dao.allOwnImageNames())
    }

    @Test
    fun `el pais de un artista renombrado mientras se buscaba no se guarda`() = dbTest {
        library.put("a.mp3", artist = "Queen")
        library.scan()
        val id = artistId("Queen")
        dao.renameArtist(id, "Abba")

        dao.setArtistCountry(id, lookupName = "Queen", country = "GB")
        assertNull(dao.findArtistById(id)!!.country)

        dao.setArtistCountry(id, lookupName = "Abba", country = "SE")
        assertEquals("SE", dao.findArtistById(id)!!.country)
    }

    @Test
    fun `las etiquetas predefinidas no se pueden cambiar ni borrar y las del usuario si`() = dbTest {
        val system = dao.observeTags().first().first { it.systemKey != null }
        val mine = dao.insertTag(system.copy(id = 0, name = "Mía", systemKey = null))

        dao.updateTag(system.id, "Hackeada", 0)
        dao.deleteTag(system.id)
        dao.updateTag(mine, "Tuya", 0)

        assertEquals(system, dao.observeTags().first().single { it.id == system.id })
        assertEquals("Tuya", dao.observeTags().first().single { it.id == mine }.name)
        assertNotEquals(system.id, mine)

        dao.deleteTag(mine)
        assertNull(dao.findTagByName("Tuya"))
    }
}
