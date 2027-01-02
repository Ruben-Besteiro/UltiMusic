package com.untar.ultimusic.services.genius

import com.untar.ultimusic.helpers.network.ApiRateLimitException
import com.untar.ultimusic.helpers.network.ApiUnauthorizedException
import com.untar.ultimusic.testing.FakeInternet
import com.untar.ultimusic.testing.dbTest
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class GeniusApiTest {

    @get:Rule val internet = FakeInternet()

    @Before
    fun token() {
        GeniusTokenStore.init(ApplicationProvider.getApplicationContext())
        GeniusTokenStore.save("a".repeat(64))
    }

    private fun hit(id: Int, title: String, artist: String, art: String? = "https://ejemplo.test/$id.jpg") =
        """{"result":{"id":$id,"title":"$title","artist_names":"$artist","song_art_image_url":${art?.let { "\"$it\"" }}}}"""

    /** Lo que sale al buscar, y la ficha de cada canción por su id. */
    private fun answer(vararg hits: String, songs: Map<Int, String> = emptyMap()) {
        internet.answer = { url ->
            if ("/search?" in url) """{"response":{"hits":[${hits.joinToString(",")}]}}"""
            else songs[url.substringAfter("/songs/").substringBefore('?').toInt()]?.let { """{"response":{"song":$it}}""" }
        }
    }

    @Test
    fun `artistas sueltos y sin repetir, productores y caratula propia`() = dbTest {
        answer(
            hit(1, "Otra", "The Weeknd"), hit(2, "La Fama", "ROSALÍA (Ft. The Weeknd)"),
            songs = mapOf(
                2 to """{"primary_artist":{"name":"ROSALÍA"},"featured_artists":[{"name":"The Weeknd"},{"name":"Rosalía"}],
                    "producer_artists":[{"name":"Noah Goldstein"},{"name":""}],"song_art_image_url":"https://ejemplo.test/x.jpg"}"""
            )
        )
        assertEquals(
            GeniusApi.SongDetails(listOf("ROSALÍA", "The Weeknd"), listOf("Noah Goldstein"), "https://ejemplo.test/x.jpg"),
            GeniusApi.detailsFor("La Fama", "Rosalía")
        )
    }

    @Test
    fun `sin datos en la ficha no se inventa nada`() = dbTest {
        answer(hit(1, "Hello", "Adele"), songs = mapOf(1 to """{"primary_artist":null,"song_art_image_url":null}"""))
        assertEquals(GeniusApi.SongDetails(emptyList(), emptyList(), null), GeniusApi.detailsFor("Hello", "Adele"))
    }

    @Test
    fun `si no es seguro que sea la misma cancion no se rellena nada`() = dbTest {
        answer(hit(1, "Hello", "Lionel Richie"), hit(2, "Skyfall", "Adele"))
        assertNull(GeniusApi.detailsFor("Hello", "Adele"))
        assertNull(GeniusApi.songArtFor("Hello", "Adele"))
        assertEquals("Sin artista basta el título", "https://ejemplo.test/1.jpg", GeniusApi.songArtFor("Hello", ""))
        val asked = internet.requests.size
        assertNull(GeniusApi.detailsFor(" ", "Adele"))
        assertEquals("Sin título no se pregunta", asked, internet.requests.size)
    }

    @Test
    fun `la caratula sale de la propia busqueda`() = dbTest {
        answer(hit(1, "Hello", "Adele"))
        assertEquals("https://ejemplo.test/1.jpg", GeniusApi.songArtFor("Hello", "Adele"))
        assertEquals(1, internet.requests.size)
        answer(hit(1, "Hello", "Adele", art = null))
        assertNull(GeniusApi.songArtFor("Hello", "Adele"))
    }

    @Test
    fun `un fallo cualquiera no molesta`() = dbTest {
        internet.answer = { null }
        assertNull(GeniusApi.detailsFor("Hello", "Adele"))
        internet.answer = { "<html>" }
        assertNull(GeniusApi.detailsFor("Hello", "Adele"))
        assertTrue(GeniusTokenStore.hasUserToken)
    }

    @Test
    fun `del limite de peticiones se avisa al elegir, no al desplazar la lista`() {
        internet.answer = { internet.fail(429) }
        dbTest { assertNull(GeniusApi.songArtFor("Hello", "Adele")) }
        assertThrows(ApiRateLimitException::class.java) { dbTest { GeniusApi.detailsFor("Hello", "Adele") } }
    }

    @Test
    fun `una clave que ya no vale se olvida y se avisa`() {
        internet.answer = { internet.fail(401, "WWW-Authenticate" to """Bearer error="invalid_token"""") }
        assertThrows(ApiUnauthorizedException::class.java) { dbTest { GeniusApi.detailsFor("Hello", "Adele") } }
        assertFalse(GeniusTokenStore.hasUserToken)

        token()
        dbTest { assertNull(GeniusApi.songArtFor("Hello", "Adele")) }
        assertFalse(GeniusTokenStore.hasUserToken)
    }

    @Test
    fun `si el 401 no es por la clave, se conserva`() = dbTest {
        internet.answer = { internet.fail(401, "WWW-Authenticate" to """Bearer error="invalid_request"""") }
        assertNull(GeniusApi.detailsFor("Hello", "Adele"))
        assertTrue(GeniusTokenStore.hasUserToken)
    }
}
