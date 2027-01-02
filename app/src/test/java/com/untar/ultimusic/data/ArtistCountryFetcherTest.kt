package com.untar.ultimusic.data

import com.untar.ultimusic.helpers.songs.unknownArtist
import com.untar.ultimusic.testing.FakeInternet
import com.untar.ultimusic.testing.TestApp
import com.untar.ultimusic.testing.dbTest
import com.untar.ultimusic.testing.skipMusicBrainzPause
import com.untar.ultimusic.testing.waitUntil
import java.net.URLDecoder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** El país de cada artista se busca solo, una vez por artista. */
@RunWith(RobolectricTestRunner::class)
class ArtistCountryFetcherTest {

    @get:Rule val internet = FakeInternet()
    @get:Rule val app = TestApp()
    private var scope = CoroutineScope(Dispatchers.IO)

    @Before
    fun setUp() {
        skipMusicBrainzPause()
        internet.answer = { url ->
            skipMusicBrainzPause()
            val name = asked(url)
            val country = mapOf("Ado" to "JP", "Queen" to "GB")[name]
            """{"artists":[{"id":"1","name":"$name","country":${country?.let { "\"$it\"" }}}]}"""
        }
    }

    @After fun stop() = scope.cancel()

    private fun asked(url: String) = URLDecoder.decode(url, "UTF-8").substringAfter("artist:\"").substringBefore('"')

    private suspend fun artists(vararg names: String) {
        names.forEach { app.storage.put("Music/$it.mp3", artist = it) }
        app.scan()
    }

    private fun country(name: String) = runBlocking { app.dao.findArtistByName(name) }?.country
    private fun lookedUp(name: String) = runBlocking { app.dao.findArtistByName(name) }?.countryLookupName != null

    private fun startApp() = ArtistCountryFetcher.start(app.context, scope)

    @Test
    fun `cada artista recibe su pais y no se vuelve a preguntar`() = dbTest {
        artists("Ado", "Queen", "Nadie")
        startApp()
        waitUntil { lookedUp("Ado") && lookedUp("Queen") && lookedUp("Nadie") }
        assertEquals(listOf("JP", "GB", null), listOf("Ado", "Queen", "Nadie").map(::country))
        val before = internet.requests.size

        scope.cancel()
        scope = CoroutineScope(Dispatchers.IO)
        startApp()
        artists("Ado", "Queen", "Nadie", "Nuevo")
        waitUntil { lookedUp("Nuevo") }
        assertEquals(listOf("Nuevo"), internet.requests.drop(before).map(::asked))
    }

    @Test
    fun `por artista desconocido no se pregunta`() = dbTest {
        val unknown = unknownArtist(app.context)
        artists("Ado", unknown)
        startApp()
        waitUntil { lookedUp("Ado") && lookedUp(unknown) }
        assertEquals(listOf("Ado"), internet.requests.map(::asked))
    }

    @Test
    fun `al renombrarlo se busca otra vez, salvo si solo cambian signos o mayusculas`() = dbTest {
        artists("Ado", "Sin país")
        startApp()
        waitUntil { country("Ado") == "JP" && lookedUp("Sin país") }

        app.repository.renameArtist(app.dao.findArtistByName("Ado")!!.id, "A.D.O.")
        app.repository.renameArtist(app.dao.findArtistByName("Sin país")!!.id, "Queen")

        waitUntil { country("Queen") == "GB" }
        assertEquals("JP", country("A.D.O."))
        assertEquals(setOf("Ado", "Sin país", "Queen"), internet.requests.map(::asked).toSet())
    }

    @Test
    fun `con el modo hermetico no se pregunta ni se da por buscado, y al desactivarlo se retoma`() = dbTest {
        HermeticModePreferences.set(true)
        artists("Ado")
        startApp()
        delay(500)
        assertEquals(emptyList<String>(), internet.requests)
        assertFalse(lookedUp("Ado"))

        HermeticModePreferences.set(false)
        waitUntil { country("Ado") == "JP" }
    }

    @Test
    fun `si se activa a mitad, los que faltan quedan sin buscar`() = dbTest {
        internet.answer = { url ->
            skipMusicBrainzPause()
            HermeticModePreferences.set(true)
            """{"artists":[{"id":"1","name":"${asked(url)}","country":"JP"}]}"""
        }
        artists("Ado", "Queen")
        startApp()
        waitUntil { internet.requests.isNotEmpty() }
        delay(500)
        assertEquals(1, internet.requests.size)
        assertTrue("El que no se llegó a pedir sigue pendiente", !lookedUp("Ado") || !lookedUp("Queen"))
    }
}
