package com.untar.ultimusic.lyrics

import com.untar.ultimusic.data.HermeticModePreferences
import com.untar.ultimusic.model.Song
import com.untar.ultimusic.testing.TestApp
import com.untar.ultimusic.testing.dbTest
import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Las letras ya traducidas no se vuelven a pedir. */
@RunWith(RobolectricTestRunner::class)
class LyricsCacheTest {

    @get:Rule val app = TestApp()
    private lateinit var song: Song
    private var computed = 0

    @Before
    fun setUp() = dbTest {
        app.storage.put("Music/a.mp3", title = "Vivarium", artist = "Ado")
        app.scan()
        song = app.song("Music/a.mp3")
    }

    private val folder get() = File(app.context.filesDir, "translations")

    private suspend fun translate(
        lines: List<String> = listOf("hello", "bye"),
        times: List<Long>? = listOf(1_000, 62_345),
        suffix: String = "es",
        song: Song = this.song,
        result: Result<List<String>> = Result.success(listOf("hola", "adiós"))
    ) = LyricsCache.getOrCompute(
        app.context, song, LyricsCache.Kind.TRANSLATION, suffix, lines, times, onMiss = { computed++ }, compute = { result }
    )

    @Test
    fun `la segunda vez sale de la cache, con las mismas lineas`() = dbTest {
        translate()
        assertEquals(listOf("hola", "adiós"), translate(result = Result.failure(IOException())).getOrThrow())
        assertEquals(1, computed)
    }

    @Test
    fun `se guarda como un lrc que entiende cualquier reproductor`() = dbTest {
        translate()
        val saved = File(folder, "Ado - Vivarium es.lrc").readText()
        assertEquals(listOf(LyricLine(1_000, "hola"), LyricLine(62_340, "adiós")), LrcParser.parse(saved))
    }

    @Test
    fun `una letra sin sincronizar conserva sus saltos de linea`() = dbTest {
        val text = listOf("hola\n\nadiós")
        translate(listOf("hello\n\nbye"), times = null, result = Result.success(text))
        assertEquals(text, translate(listOf("hello\n\nbye"), times = null).getOrThrow())
        assertEquals(1, computed)
    }

    @Test
    fun `con el modo hermetico se lee lo guardado, pero lo nuevo no se guarda`() = dbTest {
        translate()
        HermeticModePreferences.set(true)
        assertEquals(listOf("hola", "adiós"), translate(result = Result.failure(IOException())).getOrThrow())
        repeat(2) { translate(suffix = "fr") }
        assertEquals("La primera, y las dos veces del francés", 3, computed)
    }

    @Test
    fun `si se edita la letra se vuelve a pedir`() = dbTest {
        translate()
        translate(lines = listOf("hello", "goodbye"))
        assertEquals(2, computed)
    }

    @Test
    fun `cada idioma va por su cuenta`() = dbTest {
        translate()
        translate(suffix = "fr", result = Result.success(listOf("salut", "adieu")))
        assertEquals(listOf("hola", "adiós"), translate().getOrThrow())
        assertEquals(2, computed)
    }

    @Test
    fun `un fallo no se guarda`() = dbTest {
        assertTrue(translate(result = Result.failure(IOException())).isFailure)
        assertEquals(listOf("hola", "adiós"), translate().getOrThrow())
        assertEquals(2, computed)
    }

    @Test
    fun `al renombrar la cancion su cache va con ella, sin tocar la de otra parecida`() = dbTest {
        translate()
        val live = song.copy(title = "Vivarium live")
        translate(song = live, result = Result.success(listOf("en", "directo")))

        LyricsCache.rename(app.context, "Ado - Vivarium", "Ado - Otra")

        assertEquals(setOf("Ado - Otra es.lrc", "Ado - Vivarium live es.lrc"), folder.list()!!.toSet())
        translate(song = song.copy(title = "Otra"))
        assertEquals(2, computed)
    }

    @Test
    fun `al borrarla se borra la suya y solo la suya`() = dbTest {
        translate()
        translate(suffix = "fr")
        translate(song = song.copy(title = "Vivarium live"))
        LyricsCache.delete(app.context, "Ado - Vivarium")
        assertEquals(listOf("Ado - Vivarium live es.lrc"), folder.list()!!.toList())
    }
}
