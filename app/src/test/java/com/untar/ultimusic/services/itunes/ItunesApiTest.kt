package com.untar.ultimusic.services.itunes

import com.untar.ultimusic.model.MetadataSuggestion
import com.untar.ultimusic.model.ReleaseType
import com.untar.ultimusic.testing.FakeInternet
import com.untar.ultimusic.testing.dbTest
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ItunesApiTest {

    @get:Rule val internet = FakeInternet()

    private fun song(
        collection: Int, title: String = "Hello", artist: String = "Adele", album: String = "25", kind: String = "song",
        tracks: Int = 11, extra: String = ""
    ) = """{"wrapperType":"track","kind":"$kind","collectionId":$collection,"trackName":"$title","artistName":"$artist",
        "collectionName":"$album","trackCount":$tracks,"trackNumber":1,"discNumber":1,"releaseDate":"2015-11-20T08:00:00Z",
        "primaryGenreName":"Pop","artworkUrl100":"https://ejemplo.test/a.jpg/100x100bb.jpg"$extra}"""

    private fun results(vararg items: String) = """{"resultCount":${items.size},"results":[${items.joinToString(",")}]}"""

    /** Lo que contesta la búsqueda de texto; ningún artista existe salvo los de [artists] (nombre -> catálogo). */
    private fun answer(vararg found: String, artists: Map<String, List<String>> = emptyMap()) {
        val ids = artists.keys.toList()
        internet.answer = { url ->
            when {
                "/lookup" in url -> results(
                    """{"wrapperType":"artist","artistId":1,"artistName":"x"}""",
                    *artists.getValue(ids[url.substringAfter("id=").substringBefore('&').toInt() - 1]).toTypedArray()
                )
                "musicArtist" in url -> results(*ids.mapIndexed { i, name -> """{"artistId":${i + 1},"artistName":"$name"}""" }.toTypedArray())
                else -> results(*found)
            }
        }
    }

    @Test
    fun `lee todos los datos de una cancion`() = dbTest {
        answer(song(1))
        assertEquals(
            MetadataSuggestion(
                title = "Hello", artist = "Adele", albumTitle = "25", year = 2015, coverUrl = "https://ejemplo.test/a.jpg/250x250bb.jpg",
                genre = "Pop", trackNumber = 1, discNumber = 1, releaseType = ReleaseType.ALBUM
            ),
            ItunesApi.searchSongs("Hello", "Adele").suggestions.single()
        )
    }

    @Test
    fun `lo que falta se queda vacio`() = dbTest {
        answer(
            """{"kind":"song","collectionId":1,"trackName":"Hello","artistName":"Adele","collectionName":"25","trackCount":11}""",
            """{"kind":"song","collectionId":2,"trackName":"Hello","artistName":"Adele","collectionName":"25","trackCount":11,
                "releaseDate":null,"primaryGenreName":null,"artworkUrl100":null}"""
        )
        for (found in ItunesApi.searchSongs("Hello", "Adele").suggestions) {
            assertNull(found.year)
            assertNull(found.genre)
            assertNull(found.coverUrl)
            assertNull(found.trackNumber)
        }
    }

    @Test
    fun `una fila por publicacion, sin videoclips`() = dbTest {
        answer(song(1), song(1, title = "Hello (Live)"), song(2, album = "Hello - Single"), song(3, kind = "music-video"))
        assertEquals(listOf("25", "Hello - Single"), ItunesApi.searchSongs("Hello", "Adele").suggestions.map { it.albumTitle })
    }

    @Test
    fun `singles y EP llevan siempre su coletilla`() = dbTest {
        answer(
            song(1, album = "A - Single"), song(2, album = "B - EP"), song(3, album = "C", tracks = 1),
            song(4, album = "D"), song(5, album = "E - single")
        )
        assertEquals(
            listOf(
                "A - Single" to ReleaseType.SINGLE, "B - EP" to ReleaseType.EP, "C - Single" to ReleaseType.SINGLE,
                "D" to ReleaseType.ALBUM, "E - Single" to ReleaseType.SINGLE
            ),
            ItunesApi.searchSongs("Hello", "Adele").suggestions.map { it.albumTitle to it.releaseType }
        )
    }

    @Test
    fun `primero lo que coincide de verdad`() = dbTest {
        answer(
            song(1, title = "Otra", artist = "Famoso"), song(2, title = "Hello", artist = "Famoso"),
            song(3, title = "Otra", artist = "Adele"), song(4, title = "Hello (Radio Edit)", artist = "ADELE")
        )
        assertEquals(
            listOf("ADELE" to "Hello (Radio Edit)", "Adele" to "Otra", "Famoso" to "Hello", "Famoso" to "Otra"),
            ItunesApi.searchSongs("Hello", "Adele").suggestions.map { it.artist to it.title }
        )
    }

    @Test
    fun `lo del catalogo del artista va por delante`() = dbTest {
        answer(
            song(1, title = "Hello", album = "Karaoke"),
            artists = mapOf("Adele" to listOf(song(2, album = "La buena"), song(3, title = "Skyfall", album = "Otra")))
        )
        assertEquals(listOf("La buena", "Karaoke"), ItunesApi.searchSongs("Hello", "Adele").suggestions.map { it.albumTitle })
    }

    @Test
    fun `si el primer artista no tiene la cancion se prueba con el siguiente`() = dbTest {
        answer(artists = mapOf("Jay-Z" to listOf(song(1, title = "Nada que ver")), "Kanye West" to listOf(song(2, title = "Paris"))))
        assertEquals(listOf("Paris"), ItunesApi.searchSongs("Paris", "Jay-Z, Kanye West").suggestions.map { it.title })
    }

    @Test
    fun `un artista solo parecido no vale para el catalogo`() = dbTest {
        answer(artists = mapOf("Tributo a Adele" to listOf(song(1))))
        assertEquals(emptyList<Any>(), ItunesApi.searchSongs("Hello", "Adele").suggestions)
    }

    @Test
    fun `si con el artista no sale nada se busca solo el titulo`() = dbTest {
        internet.answer = { url -> if ("term=Hello&" in url && "entity=song" in url) results(song(1, artist = "アデル")) else results() }
        assertEquals("アデル", ItunesApi.searchSongs("Hello", "Adele").suggestions.single().artist)
    }

    @Test
    fun `las paginas siguientes no repiten el catalogo`() = dbTest {
        answer(*(1..25).map { song(it) }.toTypedArray(), artists = mapOf("Adele" to listOf(song(99))))
        val page = ItunesApi.searchSongs("Hello", "Adele", offset = 25)
        assertEquals(25, page.suggestions.size)
        assertEquals(50, page.nextOffset)
        assertTrue(page.hasMore)
        assertTrue("offset=25" in internet.requests.single())

        answer(song(1))
        assertFalse(ItunesApi.searchSongs("Hello", "Adele").hasMore)
    }

    @Test
    fun `albumes`() = dbTest {
        answer(
            """{"wrapperType":"collection","collectionId":1,"collectionName":"St. Anger","artistName":"Metallica","trackCount":11,
                "releaseDate":"2003-06-05T07:00:00Z","primaryGenreName":"Metal"}""",
            """{"wrapperType":"collection","collectionName":"Sin id","artistName":"Metallica"}"""
        )
        val album = ItunesApi.searchAlbums("St. Anger", "Metallica").suggestions.single()
        assertEquals("St. Anger", album.title)
        assertNull(album.albumTitle)
        assertEquals(2003, album.year)
    }

    @Test
    fun `la caratula grande`() = assertEquals(
        "https://ejemplo.test/a.jpg/3000x3000bb.jpg", ItunesApi.fullResCoverUrl("https://ejemplo.test/a.jpg/250x250bb.jpg")
    )

    @Test
    fun `un fallo no se confunde con no encontrar nada, salvo si es el catalogo`() {
        assertThrows(IOException::class.java) { dbTest { ItunesApi.searchSongs("Hello", "Adele") } }
        internet.answer = { url -> if ("musicArtist" in url) null else results(song(1)) }
        dbTest { assertEquals(1, ItunesApi.searchSongs("Hello", "Adele").suggestions.size) }
    }
}
