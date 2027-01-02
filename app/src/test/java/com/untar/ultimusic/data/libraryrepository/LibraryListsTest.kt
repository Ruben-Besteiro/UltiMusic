package com.untar.ultimusic.data.libraryrepository

import com.untar.ultimusic.data.ArtistGroupingPreferences
import com.untar.ultimusic.data.MinDurationPreferences
import com.untar.ultimusic.data.db.librarydao.AlbumEdit
import com.untar.ultimusic.model.PersonSummary
import com.untar.ultimusic.testing.TestApp
import com.untar.ultimusic.testing.assertBecomes
import com.untar.ultimusic.testing.dbTest
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Lo que enseñan las pestañas y las fichas de canciones, álbumes, artistas y géneros. */
@RunWith(RobolectricTestRunner::class)
class LibraryListsTest {

    @get:Rule val app = TestApp()
    private val repository get() = app.repository

    private suspend fun assertSongs(vararg titles: String) =
        repository.songs.assertBecomes(titles.toList()) { list -> list.map { it.title } }

    private suspend fun artistId(name: String) = app.dao.findArtistByName(name)!!.id
    private suspend fun albumId(title: String) = app.dao.findAlbumByTitle(title)!!.id

    // --- Qué canciones se ven ---

    @Test
    fun `quitar el permiso de una carpeta esconde sus canciones y devolverlo las recupera`() = dbTest {
        repository.addLibraryRoot(app.storage.grant("Download"))
        app.storage.put("Music/a.mp3")
        app.storage.put("Download/b.mp3")
        app.scan()
        assertSongs("a", "b")

        app.storage.revoke("Download")
        repository.recheckRootPermissions()
        assertSongs("a")
        assertEquals(listOf("a"), repository.playableOnly(listOf(app.song("Music/a.mp3"), app.song("Download/b.mp3"))).map { it.title })

        app.storage.grant("Download")
        repository.recheckRootPermissions()
        assertSongs("a", "b")
    }

    @Test
    fun `la duracion minima esconde las cortas pero no las de duracion desconocida`() = dbTest {
        app.storage.put("Music/corta.mp3", durationMs = 29_999)
        app.storage.put("Music/justa.mp3", durationMs = 30_000)
        app.storage.put("Music/sin duracion.mp3", durationMs = 0)
        app.scan()

        MinDurationPreferences.set(30)
        assertSongs("justa", "sin duracion")

        MinDurationPreferences.set(0)
        assertSongs("corta", "justa", "sin duracion")
    }

    @Test
    fun `una edicion se ve al momento en todas partes`() = dbTest {
        app.storage.put("Music/a.mp3", artist = "Qeen", album = "Jazz")
        app.scan()
        assertSongs("a")

        repository.renameArtist(artistId("Qeen"), "Queen")

        repository.songs.assertBecomes(listOf("Queen")) { list -> list.flatMap { it.artists }.map { it.name } }
        repository.artists.assertBecomes(listOf("Queen")) { list -> list.map { it.name } }
        repository.albums.assertBecomes(listOf<String?>("Queen")) { list -> list.map { it.artistName } }
    }

    @Test
    fun `las canciones por id salen en el orden pedido y sin las que ya no existen`() = dbTest {
        app.storage.put("Music/a.mp3")
        app.storage.put("Music/b.mp3")
        app.scan()
        val a = app.song("Music/a.mp3").id
        val b = app.song("Music/b.mp3").id

        assertEquals(listOf("b", "a"), repository.songsByIds(listOf(b, 999, a)).map { it.title })
    }

    // --- Cifras de álbumes y artistas ---

    @Test
    fun `las cifras solo cuentan lo que se puede reproducir`() = dbTest {
        repository.addLibraryRoot(app.storage.grant("Download"))
        app.storage.put("Music/a.mp3", artist = "Queen", album = "Jazz", durationMs = 1000)
        app.storage.put("Download/b.mp3", artist = "Queen", album = "Jazz", durationMs = 500)
        app.storage.put("Download/c.mp3", artist = "Abba", album = "Arrival")
        app.scan()
        app.storage.revoke("Download")
        repository.songs.first()
        repository.recheckRootPermissions()

        repository.albums.assertBecomes(listOf(Triple("Jazz", 1, 1000L))) { list ->
            list.map { Triple(it.title, it.songCount, it.totalDuration) }
        }
        repository.artists.assertBecomes(listOf(Triple("Queen", 1, 1000L))) { list ->
            list.map { Triple(it.name, it.songCount, it.totalDuration) }
        }
        repository.album(albumId("Jazz")).assertBecomes(1) { it?.songCount }
        repository.artist(artistId("Abba")).assertBecomes(null) { it }
        repository.albumTracks(albumId("Jazz")).assertBecomes(listOf("a")) { list -> list.map { it.title } }
        repository.artistSongs(artistId("Queen")).assertBecomes(listOf("a")) { list -> list.map { it.title } }
    }

    @Test
    fun `los albumes de un artista son los que llevan su nombre, por ano y sin ano al final`() = dbTest {
        app.storage.put("Music/1.mp3", artist = "Queen", album = "Sin año")
        app.storage.put("Music/2.mp3", artist = "Queen", album = "Nuevo")
        app.storage.put("Music/3.mp3", artist = "Queen", album = "Viejo")
        app.storage.put("Music/4.mp3", artist = "Bowie, Queen", album = "De Bowie")
        app.scan()
        suspend fun year(title: String, year: Int) =
            app.dao.updateAlbum(app.dao.findAlbumByTitle(title)!!.copy(year = year))
        year("Nuevo", 1990)
        year("Viejo", 1975)
        val deBowie = app.dao.findAlbumByTitle("De Bowie")!!
        repository.saveAlbumEdits(deBowie, listOf("Bowie"))

        val queen = artistId("Queen")
        repository.artistAlbums(queen).assertBecomes(listOf("Viejo", "Nuevo", "Sin año")) { list -> list.map { it.title } }
        repository.artist(queen).assertBecomes(3) { it?.albumCount }
        repository.artists.assertBecomes(mapOf("Bowie" to 1, "Queen" to 3)) { list -> list.associate { it.name to it.albumCount } }
    }

    // --- "Otros" ---

    @Test
    fun `los artistas con pocas canciones se juntan en Otros sin contar dos veces`() = dbTest {
        app.storage.put("Music/1.mp3", artist = "Queen", durationMs = 1)
        app.storage.put("Music/2.mp3", artist = "Queen", durationMs = 10)
        app.storage.put("Music/3.mp3", artist = "Ana, Bea", durationMs = 100)
        app.storage.put("Music/4.mp3", artist = "Queen, Cris", durationMs = 1000)
        app.storage.put("Music/5.mp3", artist = null, durationMs = 10_000)
        app.scan()

        ArtistGroupingPreferences.set(1)

        val others = PersonSummary.OTHERS_ARTIST_ID
        repository.artists.assertBecomes(listOf(Triple(artistId("Queen"), 3, 1011L), Triple(others, 1, 100L))) { list ->
            list.map { Triple(it.id, it.songCount, it.totalDuration) }
        }
        repository.artistSongs(others).assertBecomes(listOf("3")) { list -> list.map { it.title } }
        repository.artist(others).assertBecomes(1) { it?.songCount }
        repository.smallArtistIds.assertBecomes(setOf(artistId("Ana"), artistId("Bea"), artistId("Cris"))) { it }
        repository.artistAlbums(others).assertBecomes(0) { it.size }

        ArtistGroupingPreferences.set(0)
        repository.artists.assertBecomes(listOf("Ana", "Bea", "Cris", "Queen")) { list -> list.map { it.name } }
        repository.artist(others).assertBecomes(null) { it }
    }

    // --- Géneros ---

    @Test
    fun `los generos se cuentan por canciones y sus albumes son los que lo llevan`() = dbTest {
        app.storage.put("Music/a.mp3", album = "Uno", durationMs = 1)
        app.storage.put("Music/b.mp3", album = "Dos", durationMs = 10)
        app.scan()
        suspend fun genres(path: String, vararg genres: String) =
            app.dao.updateSong(app.dao.findSongByPath(path)!!.song.copy(genres = genres.toList()))
        genres("Music/a.mp3", "Rock", "pop", " ")
        genres("Music/b.mp3", "Rock")
        app.dao.updateAlbum(app.dao.findAlbumByTitle("Dos")!!.copy(genres = listOf("Rock")))

        repository.genres.assertBecomes(listOf(Triple("pop", 1, 1L), Triple("Rock", 2, 11L))) { list ->
            list.map { Triple(it.name, it.songCount, it.totalDuration) }
        }
        repository.songsOfGenre("Rock").assertBecomes(listOf("a", "b")) { list -> list.map { it.title } }
        repository.genreAlbums("Rock").assertBecomes(listOf("Dos")) { list -> list.map { it.title } }
    }

    @Test
    fun `un genero con distintas mayusculas es uno, con la forma mas usada`() = dbTest {
        for (name in listOf("a", "b", "c")) app.storage.put("Music/$name.mp3", album = name, durationMs = 1)
        app.scan()
        suspend fun genres(name: String, vararg genres: String) =
            app.dao.updateSong(app.dao.findSongByPath("Music/$name.mp3")!!.song.copy(genres = genres.toList()))
        genres("a", "rock", "ROCK")
        genres("b", "Rock")
        genres("c", "Rock")
        app.dao.updateAlbum(app.dao.findAlbumByTitle("b")!!.copy(genres = listOf("ROCK")))

        repository.genres.assertBecomes(listOf(Triple("Rock", 3, 3L))) { list ->
            list.map { Triple(it.name, it.songCount, it.totalDuration) }
        }
        repository.songsOfGenre("Rock").assertBecomes(listOf("a", "b", "c")) { list -> list.map { it.title } }
        repository.genreAlbums("Rock").assertBecomes(listOf("b")) { list -> list.map { it.title } }
    }

    // --- Países ---

    @Test
    fun `los paises cuentan cada cancion y cada album una sola vez`() = dbTest {
        app.storage.put("Music/a.mp3", artist = "Ado, Yoasobi", album = "Uno", durationMs = 1)
        app.storage.put("Music/b.mp3", artist = "Ado", album = "Uno", durationMs = 10)
        app.storage.put("Music/c.mp3", artist = "Queen", album = "Jazz", durationMs = 100)
        app.storage.put("Music/d.mp3", artist = "Sin país", durationMs = 1000)
        app.scan()
        for ((name, country) in listOf("Ado" to "JP", "Yoasobi" to "jp", "Queen" to "GB")) {
            app.dao.setArtistCountry(artistId(name), name, country)
        }

        repository.countries.assertBecomes(setOf(listOf<Any>("JP", 2, 1, 2, 11L), listOf<Any>("GB", 1, 1, 1, 100L))) { list ->
            list.map { listOf(it.code, it.songCount, it.albumCount, it.artistCount, it.totalDuration) }.toSet()
        }
        repository.countrySongs("JP").assertBecomes(listOf("a", "b")) { list -> list.map { it.title } }
        repository.countryArtists("JP").assertBecomes(listOf("Ado", "Yoasobi")) { list -> list.map { it.name } }
        repository.countryAlbums("JP").assertBecomes(listOf("Uno")) { list -> list.map { it.title } }
        repository.country("ES").assertBecomes(null) { it }
    }

    @Test
    fun `guardar una cancion con dos albumes la muestra en los dos`() = dbTest {
        app.storage.put("Music/a.mp3")
        app.scan()
        val song = app.dao.findSongByPath("Music/a.mp3")!!.song

        repository.saveSongEdits(song, listOf("Queen"), listOf(AlbumEdit("Uno", 1, null), AlbumEdit("Dos", 7, null)), emptyList(), null)

        repository.albums.assertBecomes(mapOf("Uno" to 1, "Dos" to 1)) { list -> list.associate { it.title to it.songCount } }
        repository.songs.assertBecomes(listOf("Uno" to 1, "Dos" to 7)) { list ->
            list.flatMap { song -> song.albums.map { it.album.title to it.trackNumber } }
        }
    }
}
