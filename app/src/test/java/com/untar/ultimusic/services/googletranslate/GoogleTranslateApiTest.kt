package com.untar.ultimusic.services.googletranslate

import com.untar.ultimusic.helpers.network.ApiRateLimitException
import com.untar.ultimusic.helpers.network.HttpStatusException
import com.untar.ultimusic.helpers.network.NoContentException
import com.untar.ultimusic.lyrics.LyricsTranslator
import com.untar.ultimusic.testing.FakeInternet
import com.untar.ultimusic.testing.dbTest
import java.net.URLDecoder
import java.util.Locale
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Todo con respuestas simuladas: aquí no se llama nunca a Google. */
@RunWith(RobolectricTestRunner::class)
class GoogleTranslateApiTest {

    @get:Rule val internet = FakeInternet()

    private val originalLocale = Locale.getDefault()
    @Before fun spanish() = Locale.setDefault(Locale("es", "ES"))
    @After fun restore() = Locale.setDefault(originalLocale)

    private val texts get() = internet.sent.map { URLDecoder.decode(it.removePrefix("q="), "UTF-8") }

    /** La respuesta de Google con el texto partido en varios trozos. */
    private fun translation(vararg pieces: String) =
        JSONArray().put(JSONArray(pieces.map { JSONArray(listOf(it, "original")) })).toString()

    private fun romanization(text: String) =
        JSONArray().put(JSONArray(listOf(JSONArray(listOf("t", "o")), JSONArray(listOf(null, null, null, text))))).toString()

    @Test
    fun `traduce al idioma del sistema conservando las lineas`() = dbTest {
        internet.answer = { translation("hola\n", "adiós ", "amigo\n") }
        assertEquals(listOf("hola", "adiós amigo"), GoogleTranslateApi.translateLines(listOf("hello", "bye friend")).getOrThrow())
        assertEquals(listOf("hello\nbye friend"), texts)
        assertTrue("sl=auto&tl=es&dt=t" in internet.requests.single())
    }

    @Test
    fun `una letra larga va en varias peticiones, sin partir lineas`() = dbTest {
        val lines = listOf("a".repeat(2_500), "b".repeat(1_400), "c".repeat(200), "d".repeat(5_000))
        internet.answer = { translation(texts.last()) }
        assertEquals(lines, GoogleTranslateApi.translateLines(lines).getOrThrow())
        assertEquals(listOf(lines[0] + "\n" + lines[1], lines[2], lines[3]), texts)
    }

    @Test
    fun `si no cuadran las lineas falla en vez de descolocar la letra`() = dbTest {
        internet.answer = { translation("hola adiós") }
        assertTrue(GoogleTranslateApi.translateLines(listOf("hello", "bye")).isFailure)
        for (broken in listOf("[[]]", "<html>", translation(""))) {
            internet.answer = { broken }
            assertTrue(broken, GoogleTranslateApi.translateLines(listOf("hello")).isFailure)
        }
    }

    @Test
    fun `los huecos entre estrofas no se mandan y vuelven a su sitio`() = dbTest {
        internet.answer = { translation("hola\nadiós") }
        assertEquals(listOf("", "hola", " ", "adiós"), LyricsTranslator.translate(listOf("", "hello", " ", "bye")).getOrThrow())
        assertEquals(listOf("hello\nbye"), texts)
    }

    @Test
    fun `sin texto no se pide nada`() = dbTest {
        assertTrue(LyricsTranslator.translate(listOf("", " ")).exceptionOrNull() is NoContentException)
        assertEquals(emptyList<String>(), LyricsTranslator.translate(emptyList()).getOrThrow())
        assertEquals(0, internet.requests.size)
    }

    @Test
    fun `si Google limita, se para una hora`() = dbTest {
        internet.answer = { internet.fail(429, "Retry-After" to "60") }
        val error = GoogleTranslateApi.translateLines(listOf("hello")).exceptionOrNull() as ApiRateLimitException
        assertEquals(60 * 60_000L, error.totalCooldownMs)
        assertTrue(GoogleTranslateApi.transliterateLines(listOf("a", "b")).exceptionOrNull() is ApiRateLimitException)
        assertEquals(1, internet.requests.size)
    }

    @Test
    fun `otro error dice su codigo`() = dbTest {
        internet.answer = { internet.fail(503) }
        assertEquals(503, (GoogleTranslateApi.translateLines(listOf("hello")).exceptionOrNull() as HttpStatusException).code)
    }

    @Test
    fun `romaniza la letra entera en una peticion`() = dbTest {
        internet.answer = { romanization("nǐ hǎo | zàijiàn") }
        assertEquals(listOf("nǐ hǎo", "zàijiàn"), GoogleTranslateApi.transliterateLines(listOf("你好", "再见"), "zh").getOrThrow())
        assertEquals(listOf("你好\n|\n再见"), texts)
        assertTrue("sl=zh-CN" in internet.requests.single())
    }

    @Test
    fun `si no se puede separar, va linea a linea y lo que no tenga lectura se queda igual`() = dbTest {
        internet.answer = {
            when (texts.last()) {
                "你好" -> romanization("nǐ hǎo")
                "OK" -> translation("OK")
                else -> romanization("todo junto")
            }
        }
        assertEquals(listOf("nǐ hǎo", "OK"), GoogleTranslateApi.transliterateLines(listOf("你好", "OK")).getOrThrow())
        assertEquals(3, internet.requests.size)
    }

    @Test
    fun `si la letra ya lleva el separador no se manda junta`() = dbTest {
        internet.answer = { romanization("x | y") }
        GoogleTranslateApi.transliterateLines(listOf("你 | 好", "再见")).getOrThrow()
        assertEquals(listOf("你 | 好", "再见"), texts)
    }
}
