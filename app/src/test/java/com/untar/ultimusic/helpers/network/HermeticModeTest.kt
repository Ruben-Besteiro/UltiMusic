package com.untar.ultimusic.helpers.network

import com.untar.ultimusic.data.HermeticModePreferences
import com.untar.ultimusic.data.SettingsPreferences
import com.untar.ultimusic.services.deezer.DeezerApi
import com.untar.ultimusic.services.genius.GeniusApi
import com.untar.ultimusic.services.genius.GeniusTokenStore
import com.untar.ultimusic.services.googletranslate.GoogleTranslateApi
import com.untar.ultimusic.services.itunes.ItunesApi
import com.untar.ultimusic.services.lrclib.LrcLibApi
import com.untar.ultimusic.services.musicbrainz.MusicBrainzApi
import com.untar.ultimusic.services.youtube.YouTubeApiKeyStore
import com.untar.ultimusic.services.youtube.YouTubeStatsApi
import com.untar.ultimusic.testing.FakeInternet
import com.untar.ultimusic.testing.TestApp
import com.untar.ultimusic.testing.dbTest
import com.untar.ultimusic.testing.skipMusicBrainzPause
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowToast

/** Con el modo hermético activado no sale nada a internet, lo pida quien lo pida. */
@RunWith(RobolectricTestRunner::class)
class HermeticModeTest {

    @get:Rule val internet = FakeInternet()
    @get:Rule val app = TestApp()

    @Before
    fun setUp() {
        GeniusTokenStore.init(app.context)
        GeniusTokenStore.save("x".repeat(64))
        YouTubeApiKeyStore.init(app.context)
        YouTubeApiKeyStore.save("AIza" + "x".repeat(35))
        skipMusicBrainzPause()
        internet.answer = { skipMusicBrainzPause(); "{}" }
    }

    /** Una llamada de cada servicio, y las sueltas (comprobar una clave, bajar una imagen). */
    private val calls: Map<String, suspend () -> Unit> = mapOf(
        "Deezer" to { DeezerApi.search("hello") },
        "Genius" to { GeniusApi.detailsFor("Hello", "Adele") },
        "Clave de Genius" to { GeniusApi.validateToken("x") },
        "Google Translate" to { GoogleTranslateApi.translateLines(listOf("hello")).getOrThrow() },
        "iTunes" to { ItunesApi.searchSongs("Hello", "Adele") },
        "LRCLIB" to { LrcLibApi.search("hello", 200_000) },
        "MusicBrainz" to { MusicBrainzApi.artistCountry("Adele", emptyList()) },
        "YouTube" to { YouTubeStatsApi.videoStats(listOf("aaaaaaaaaaa")) },
        "Clave de YouTube" to { YouTubeStatsApi.validateKey("x") },
        "Imagen" to { NetworkImage.download(app.context, "https://example.com/a.jpg") }
    )

    /** Los servicios que han llegado a pedir algo. */
    private suspend fun thoseThatAsk(): Set<String> = calls.filter { (_, call) ->
        val before = internet.requests.size
        runCatching { call() }
        internet.requests.size > before
    }.keys

    @Test
    fun `ningun servicio pide nada, y al desactivarlo todos vuelven a pedir`() = dbTest {
        HermeticModePreferences.set(true)
        assertEquals(emptySet<String>(), thoseThatAsk())
        HermeticModePreferences.set(false)
        assertEquals(calls.keys, thoseThatAsk())
    }

    @Test
    fun `viene desactivado y se recuerda`() {
        assertFalse(HermeticModePreferences.isOn)
        HermeticModePreferences.set(true)
        SettingsPreferences.init(app.context)
        assertTrue(HermeticModePreferences.isOn)
    }

    @Test
    fun `un boton que necesita internet solo se bloquea, y avisa, con el modo activado`() {
        assertFalse(app.context.blockedByHermeticMode())
        assertEquals(0, ShadowToast.shownToastCount())
        HermeticModePreferences.set(true)
        assertTrue(app.context.blockedByHermeticMode())
        assertEquals(1, ShadowToast.shownToastCount())
    }

    /** Quien abra una conexión por su cuenta se saltaría el modo: tiene que ser con [HttpClient.open]. */
    @Test
    fun `solo HttpClient abre conexiones`() {
        val sources = File("src/main/java/com/untar/ultimusic").walk().filter { it.extension == "kt" }.toList()
        val opening = sources.filter { file -> CONNECTS.containsMatchIn(file.readText()) }.map { it.name }
        assertEquals(listOf("HttpClient.kt"), opening)
    }

    private companion object {
        val CONNECTS = Regex("""openConnection\(|openStream\(|OkHttpClient|\bSocket\(""")
    }
}
