package com.untar.ultimusic.data.db

import com.untar.ultimusic.data.db.entities.AlbumArtistCrossRef
import com.untar.ultimusic.data.db.entities.AlbumEntity
import com.untar.ultimusic.data.db.entities.ArtistEntity
import com.untar.ultimusic.data.db.entities.ProducerEntity
import com.untar.ultimusic.data.db.entities.SongAlbumCrossRef
import com.untar.ultimusic.data.db.entities.SongArtistCrossRef
import com.untar.ultimusic.data.db.entities.SongProducerCrossRef
import com.untar.ultimusic.data.db.librarydao.AlbumEdit
import com.untar.ultimusic.testing.TestLibrary
import com.untar.ultimusic.testing.dbTest
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Artistas, álbumes, productores y géneros que solo se diferencian en las mayúsculas son el mismo. */
@RunWith(RobolectricTestRunner::class)
class NameCaseTest {

    @get:Rule val library = TestLibrary()
    private val dao get() = library.dao

    private suspend fun artists() = dao.observeArtistNames().first()
    private suspend fun albums() = dao.observeAlbumTitles().first()
    private suspend fun producers() = dao.observeProducerNames().first()
    private suspend fun artistId(name: String) = dao.findArtistByName(name)!!.id
    private suspend fun songsOf(artist: String) =
        dao.observeSongsOfArtist(artistId(artist)).first().map { it.song.filePath }

    private suspend fun save(
        path: String, artists: List<String>, albums: List<String> = emptyList(), producers: List<String> = emptyList()
    ) = dao.saveSongEdits(library.song(path), artists, albums.map { AlbumEdit(it, null, null) }, producers)

    // --- Escanear ---

    @Test
    fun `al escanear se juntan, tambien con tildes y en escaneos distintos`() = dbTest {
        library.put("a.mp3", artist = "Él Mató", album = "Órbita")
        library.put("b.mp3", artist = "ÉL MATÓ", album = "ÓRBITA")
        library.scan()
        library.put("c.mp3", artist = "él mató", album = "órbita")
        library.scan()

        assertEquals(listOf("Él Mató"), artists())
        assertEquals(listOf("Órbita"), albums())
        assertEquals(listOf("a.mp3", "b.mp3", "c.mp3"), songsOf("Él Mató"))
    }

    @Test
    fun `una tilde de mas o de menos sigue siendo otro nombre`() = dbTest {
        library.put("a.mp3", artist = "Éter")
        library.put("b.mp3", artist = "Eter")
        library.scan()

        assertEquals(2, artists().size)
    }

    @Test
    fun `el mismo artista dos veces en una etiqueta se enlaza una vez`() = dbTest {
        library.put("a.mp3", artist = "Ado, ADO")
        library.scan()

        assertEquals(listOf("Ado"), dao.songArtistNames().map { it.name })
    }

    @Test
    fun `los albumes de distinto artista siguen separados`() = dbTest {
        library.put("a.mp3", artist = "Uno", album = "Hits")
        library.put("b.mp3", artist = "Dos", album = "HITS")
        library.scan()

        assertEquals(2, albums().size)
    }

    @Test
    fun `un artista renombrado recibe las canciones nuevas con su etiqueta en otras mayusculas`() = dbTest {
        library.put("a.mp3", artist = "Qeen")
        library.scan()
        dao.renameArtist(artistId("Qeen"), "Queen")

        library.put("b.mp3", artist = "QEEN")
        library.scan()

        assertEquals(listOf("Queen"), artists())
        assertEquals(listOf("a.mp3", "b.mp3"), songsOf("Queen"))
    }

    // --- Duplicados de antes ---

    @Test
    fun `los artistas repetidos de antes se funden sin perder nada`() = dbTest {
        library.put("a.mp3", artist = "ado", album = "Uno")
        library.put("b.mp3", artist = "Otro")
        library.put("c.mp3", artist = "Otro")
        library.scan()
        val dup = dao.insertArtist(ArtistEntity(name = "Ado", tagName = "Ado", imageName = null))
        for (path in listOf("a.mp3", "b.mp3", "c.mp3")) dao.insertSongArtist(SongArtistCrossRef(library.id(path), dup, 1))
        dao.updateArtist(dao.findArtistByName("ado")!!.copy(imageName = "ado.jpg", country = "JP"))

        library.scan()

        assertEquals("Gana como se escribe en más canciones", listOf("Ado", "Otro"), artists())
        assertEquals(listOf("a.mp3", "b.mp3", "c.mp3"), songsOf("Ado"))
        val kept = dao.findArtistByName("Ado")!!
        assertEquals("ado.jpg" to "JP", kept.imageName to kept.country)
        val album = dao.findAlbumByTitle("Uno")!!
        assertEquals(listOf("Ado"), dao.observeAlbumArtistNames(album.id).first())
    }

    @Test
    fun `al fundir manda el nombre que puso el usuario`() = dbTest {
        library.put("a.mp3", artist = "A-do")
        library.put("b.mp3", artist = "Otro")
        library.put("c.mp3", artist = "Otro")
        library.scan()
        dao.renameArtist(artistId("A-do"), "aDo")
        val dup = dao.insertArtist(ArtistEntity(name = "ADO", tagName = "ADO", imageName = null))
        for (path in listOf("b.mp3", "c.mp3")) dao.insertSongArtist(SongArtistCrossRef(library.id(path), dup, 1))

        library.scan()

        assertEquals(listOf("aDo", "Otro"), artists())
        assertEquals(listOf("a.mp3", "b.mp3", "c.mp3"), songsOf("aDo"))
    }

    @Test
    fun `los albumes y productores repetidos de antes se funden`() = dbTest {
        library.put("a.mp3", artist = "Ado", album = "Kyougen")
        library.put("b.mp3", artist = "Ado")
        library.scan()
        save("a.mp3", listOf("Ado"), listOf("Kyougen"), listOf("Giga"))
        val album = dao.insertAlbum(AlbumEntity(
            title = "KYOUGEN", tagTitle = "KYOUGEN", tagAlbumArtist = "Ado", year = 2022, genres = listOf("Pop"), imageName = null
        ))
        dao.insertAlbumArtist(AlbumArtistCrossRef(album, artistId("Ado"), 0))
        dao.insertSongAlbum(SongAlbumCrossRef(library.id("b.mp3"), album, 2, null, 0))
        val producer = dao.insertProducer(ProducerEntity(name = "GIGA", tagName = "GIGA", imageName = null))
        dao.insertSongProducer(SongProducerCrossRef(library.id("b.mp3"), producer, 0))

        library.scan()

        assertEquals(listOf("Kyougen"), albums())
        val kept = dao.findAlbumByTitle("Kyougen")!!
        assertEquals(2022 to listOf("Pop"), kept.year to kept.genres)
        assertEquals(2, dao.observeSongsOfAlbum(kept.id).first().size)
        assertEquals(listOf("Giga"), producers())
        assertEquals(listOf("Giga"), dao.findSongByPath("b.mp3")!!.producers.map { it.name })
    }

    // --- Editar ---

    @Test
    fun `escribir un nombre que ya existe enlaza con el, sin cambiar como se escribe`() = dbTest {
        library.put("a.mp3", artist = "Queen", album = "Jazz")
        library.put("b.mp3", artist = "Otro")
        library.scan()
        save("a.mp3", listOf("Queen"), listOf("Jazz"), listOf("Mack"))

        save("b.mp3", listOf("queen"), listOf("JAZZ"), listOf("mack"))

        assertEquals(listOf("Queen"), artists())
        assertEquals(listOf("Jazz"), albums())
        assertEquals(listOf("Mack"), producers())
        assertEquals(listOf("a.mp3", "b.mp3"), songsOf("Queen"))
    }

    @Test
    fun `corregir las mayusculas de lo que ya tenia la cancion lo cambia para todas`() = dbTest {
        library.put("a.mp3", artist = "queen", album = "jazz")
        library.put("b.mp3", artist = "queen", album = "jazz")
        library.scan()
        save("a.mp3", listOf("queen"), listOf("jazz"), listOf("mack"))

        save("a.mp3", listOf("Queen"), listOf("Jazz"), listOf("Mack"))

        assertEquals(listOf("Queen"), artists())
        assertEquals(listOf("Jazz"), albums())
        assertEquals(listOf("Mack"), producers())
        assertEquals(listOf("a.mp3", "b.mp3"), songsOf("Queen"))
    }

    @Test
    fun `corregir las mayusculas de un album no lo mezcla con el de otro artista`() = dbTest {
        library.put("a.mp3", artist = "Uno", album = "Hits")
        library.put("b.mp3", artist = "Dos", album = "hits")
        library.scan()
        val own = dao.findAlbumByTitle("hits")!!.id

        save("b.mp3", listOf("Dos"), listOf("Hits"))

        assertEquals(listOf("b.mp3"), dao.observeSongsOfAlbum(own).first().map { it.song.filePath })
        assertEquals(listOf("Hits", "Hits"), albums())
    }

    @Test
    fun `repetir un artista con otras mayusculas lo guarda una vez`() = dbTest {
        library.put("a.mp3", artist = "Otro")
        library.scan()

        save("a.mp3", listOf("Ado", "ADO"))

        assertEquals(listOf("Ado"), dao.songArtistNames().map { it.name })
    }

    @Test
    fun `corregir las mayusculas del artista de un album`() = dbTest {
        library.put("a.mp3", artist = "queen", album = "Jazz")
        library.scan()

        dao.saveAlbumEdits(dao.findAlbumByTitle("Jazz")!!, listOf("Queen"))

        assertEquals(listOf("Queen"), artists())
    }

    // --- Renombrar ---

    @Test
    fun `renombrar un artista cambia sus mayusculas, o lo funde con el que ya las tiene distintas`() = dbTest {
        library.put("a.mp3", artist = "queen")
        library.put("b.mp3", artist = "Qeen")
        library.scan()
        val id = artistId("queen")

        assertEquals(id, dao.renameArtist(id, "Queen"))
        assertEquals(id, dao.renameArtist(artistId("Qeen"), "QUEEN"))

        assertEquals(listOf("Queen"), artists())
        assertEquals(listOf("a.mp3", "b.mp3"), songsOf("Queen"))
    }

    @Test
    fun `renombrar un genero cambia todas sus mayusculas`() = dbTest {
        library.put("a.mp3")
        library.put("b.mp3")
        library.scan()
        dao.updateSong(library.song("a.mp3").copy(genres = listOf("rock", "ROCK", "Pop")))
        dao.updateSong(library.song("b.mp3").copy(genres = listOf("Rock", "Jazz")))

        dao.renameGenre("Rock", "Metal")
        assertEquals(listOf("Metal", "Pop"), library.song("a.mp3").genres)
        assertEquals(listOf("Metal", "Jazz"), library.song("b.mp3").genres)

        dao.renameGenre("Metal", "pop")
        assertEquals(listOf("pop"), library.song("a.mp3").genres)
    }
}
