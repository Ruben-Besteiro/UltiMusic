package com.untar.ultimusic.data

import com.google.mlkit.common.sdkinternal.MlKitContext
import com.untar.ultimusic.data.LyricsAutoFetcher.Outcome
import com.untar.ultimusic.model.Song
import com.untar.ultimusic.testing.FakeInternet
import com.untar.ultimusic.testing.TestApp
import com.untar.ultimusic.testing.dbTest
import com.untar.ultimusic.testing.waitUntil
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** La letra que la app pone sola: solo si es la de esa canción, y sin pisar la del usuario. */
@RunWith(RobolectricTestRunner::class)
class LyricsAutoFetcherTest {

    @get:Rule val internet = FakeInternet()
    @get:Rule val app = TestApp()

    @Before
    fun setUp() = dbTest {
        MlKitContext.initializeIfNeeded(app.context)
        app.storage.put(PATH, title = "Hello", artist = "Adele", album = "25", durationMs = 200_000)
        app.scan()
    }

    private suspend fun song() = app.song(PATH)

    private fun item(
        text: String, title: String = "Hello", artist: String = "Adele", synced: Boolean = false, seconds: Int = 200,
        instrumental: Boolean = false
    ) = """{"trackName":"$title","artistName":"$artist","duration":$seconds,"instrumental":$instrumental,
        "${if (synced) "syncedLyrics" else "plainLyrics"}":"$text"}"""

    private fun answer(vararg items: String) { internet.answer = { "[${items.joinToString(",")}]" } }

    private suspend fun search(song: Song? = null) = LyricsAutoFetcher.search(app.context, song ?: song()).await()

    @Test
    fun `la mejor es la que mas se parece, dura lo mismo y esta sincronizada`() = dbTest {
        answer(
            item("directo", title = "Hello (Live)", synced = true), item("larga", synced = true, seconds = 260), item("plana"),
            item("[00:01]buena", synced = true, seconds = 201), item("[00:01]otra", title = "Skyfall", synced = true)
        )
        assertEquals(Outcome.Found("[00:01]buena"), search())
        assertNull("Sin guardar, no se apunta nada", song().lyricsSearchedAt)
    }

    @Test
    fun `mas vale plana que de otra duracion`() = dbTest {
        answer(item("[00:01]larga", synced = true, seconds = 260), item("plana"))
        assertEquals(Outcome.Found("plana"), search())
    }

    @Test
    fun `si solo hay otras canciones se apunta para no insistir en una semana`() = dbTest {
        answer(item("x", title = "Skyfall"))
        assertEquals(Outcome.NotFound, search())
        assertEquals("Con y sin álbum", 2, internet.requests.size)

        val song = song()
        val searched = song.lyricsSearchedAt!!
        assertFalse(LyricsAutoFetcher.needsSearch(song, searched + TimeUnit.DAYS.toMillis(7) - 1))
        assertTrue(LyricsAutoFetcher.needsSearch(song, searched + TimeUnit.DAYS.toMillis(7)))
    }

    @Test
    fun `un fallo de red no cuenta como no encontrada`() = dbTest {
        assertEquals(Outcome.Failed, search())
        assertNull(song().lyricsSearchedAt)
        assertTrue(LyricsAutoFetcher.needsSearch(song()))
    }

    @Test
    fun `una instrumental no se vuelve a buscar`() = dbTest {
        assertEquals(Outcome.Instrumental, search(song().copy(title = "Hello (Instrumental)")))
        assertEquals("Se sabe por el título", 0, internet.requests.size)
        assertEquals(LyricsAutoFetcher.SEARCH_DISABLED, song().lyricsSearchedAt)
        assertFalse(LyricsAutoFetcher.needsSearch(song(), Long.MAX_VALUE))
    }

    @Test
    fun `lrclib puede decir que es instrumental, si es seguro que es ella`() = dbTest {
        answer(item("", instrumental = true))
        assertEquals(Outcome.Instrumental, search())
        answer(item("", artist = "Lionel Richie", instrumental = true))
        assertEquals(Outcome.NotFound, search())
        answer(item("", title = "Hello (Instrumental)", instrumental = true), item("letra"))
        assertEquals("Su versión sin voz no cuenta", Outcome.Found("letra"), search())
    }

    @Test
    fun `un remix usa la letra de la original, sin tiempos`() = dbTest {
        internet.answer = { url ->
            if ("track_name=Original" in url) "[${item("[00:01.00]uno\\n[00:02.00]dos", title = "Original", artist = "Otra", synced = true)}]"
            else "[]"
        }
        assertEquals(Outcome.Found("uno\ndos"), search(song().copy(ogTitle = "Original", ogArtist = "Otra")))
    }

    @Test
    fun `con letra no hace falta buscar, y el texto null no es una letra`() = dbTest {
        val song = song()
        assertTrue(LyricsAutoFetcher.needsSearch(song))
        assertFalse(LyricsAutoFetcher.needsSearch(song.copy(lyrics = "la la")))
        assertTrue(LyricsAutoFetcher.needsSearch(song.copy(lyrics = " NULL ", lyricsSearchedAt = System.currentTimeMillis())))
        assertFalse(LyricsAutoFetcher.needsSearch(song.copy(title = " ")))
    }

    @Test
    fun `con el modo hermetico no se busca ni se da por buscada`() {
        HermeticModePreferences.set(true)
        answer(item("la letra"))
        assertNull(fetchAndSave())
        assertEquals(emptyList<String>(), internet.requests)

        HermeticModePreferences.set(false)
        assertTrue(runBlocking { LyricsAutoFetcher.needsSearch(song()) })
        assertEquals("la letra", fetchAndSave()?.lyrics)
    }

    /** Lo que hace el reproductor. No bloquea el hilo principal: es donde se deduce el idioma. */
    private fun fetchAndSave(): Song? {
        val saved = CoroutineScope(Dispatchers.IO).async { LyricsAutoFetcher.fetchAndSave(app.context, song()) }
        waitUntil { saved.isCompleted }
        return runBlocking { saved.await() }
    }

    private fun savedLyrics() = runBlocking { song().lyrics }

    @Test
    fun `al reproducirla se guarda`() {
        answer(item("la letra"))
        assertEquals("la letra", fetchAndSave()?.lyrics)
        assertEquals("la letra", savedLyrics())
    }

    @Test
    fun `si mientras tanto el usuario pone la suya, se respeta`() {
        internet.answer = {
            runBlocking { app.dao.setLyrics(song().id, "la mía") }
            "[${item("la de internet")}]"
        }
        assertNull(fetchAndSave())
        assertEquals("la mía", savedLyrics())
    }

    private companion object { const val PATH = "Music/a.mp3" }
}
