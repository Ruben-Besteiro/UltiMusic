package com.untar.ultimusic.lyrics.romanizer

import com.untar.ultimusic.lyrics.romanizer.LyricsRomanizer.Target
import com.untar.ultimusic.testing.FakeInternet
import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LyricsRomanizerTest {

    @get:Rule val internet = FakeInternet()

    private val spanish = Locale.forLanguageTag("es")
    private val japanese = Locale.forLanguageTag("ja")

    /** Google contesta [romanized]; con null, falla. */
    private fun convert(line: String, target: Target, romanized: String?, source: String? = null) = runBlocking {
        internet.answer = { romanized?.let { googleAnswer(it) } }
        LyricsRomanizer.convert(listOf(line), target, source)
    }

    private fun googleAnswer(romanized: String): String {
        val segment = JSONArray(listOf(null, null, null, romanized))
        return JSONArray(listOf(JSONArray(listOf(segment)))).toString()
    }

    private fun assertConverts(line: String, target: Target, romanized: String?, expected: String, source: String? = null) =
        assertEquals(listOf(expected), convert(line, target, romanized, source).getOrThrow())

    // --- Pasos del botón ---

    @Test
    fun `los pasos dependen del idioma de la letra y del de la app`() {
        assertEquals(listOf(Target.KANA, Target.LATIN), LyricsRomanizer.stepsFor("ja", "東京で", spanish))
        assertEquals(listOf(Target.KANA), LyricsRomanizer.stepsFor("ja", "東京で", japanese))
        assertEquals(listOf(Target.PINYIN, Target.PHONETIC), LyricsRomanizer.stepsFor("zh", "你好", spanish))
        assertEquals(listOf(Target.LATIN), LyricsRomanizer.stepsFor(null, "Привет", spanish))
    }

    @Test
    fun `no hay pasos que no cambien nada`() {
        assertEquals(listOf(Target.LATIN), LyricsRomanizer.stepsFor("ja", "さくら", spanish))
        assertEquals(emptyList<Target>(), LyricsRomanizer.stepsFor(null, "Hello, ¿qué tal? 123", spanish))
        assertEquals(emptyList<Target>(), LyricsRomanizer.stepsFor(null, "", spanish))
    }

    @Test
    fun `con la app en cirilico no se ofrece el alfabeto latino`() {
        assertEquals(emptyList<Target>(), LyricsRomanizer.stepsFor(null, "Привет", Locale.forLanguageTag("uz-Cyrl")))
    }

    @Test
    fun `el kana delata al japones y sin letras asiaticas no hay idioma especial`() = runBlocking {
        assertEquals("ja", LyricsRomanizer.songScriptLanguage(null, "東京で"))
        assertEquals(null, LyricsRomanizer.songScriptLanguage(null, "Привет"))
    }

    // --- Alfabeto latino ---

    @Test
    fun `el japones sale sin tildes y con las particulas como se pronuncian`() {
        assertConverts("私は東京へ", Target.LATIN, "Watashi ha Tōkyō he", "Watashi wa Tokyo e", source = "ja")
        // 葉 se lee "ha", pero no es la partícula.
        assertConverts("葉", Target.LATIN, "Ha", "Ha", source = "ja")
    }

    @Test
    fun `sin Google el cirilico se convierte en el movil`() =
        assertConverts("Щука и Юля, ok", Target.LATIN, romanized = null, expected = "Shchuka i Yulya, ok")

    @Test
    fun `sin Google el japones avisa del fallo en vez de salir en chino`() {
        assertTrue(convert("東京", Target.LATIN, romanized = null, source = "ja").isFailure)
        assertTrue(convert("東京", Target.KANA, romanized = null).isFailure)
    }

    @Test
    fun `lo que ya esta en su alfabeto no se pregunta a Google`() {
        assertConverts("Hello", Target.LATIN, "otra cosa", "Hello")
        assertConverts("さくら カメラ", Target.KANA, "otra cosa", "さくら カメラ")
        assertEquals(emptyList<String>(), internet.requests)
    }

    // --- Chino ---

    @Test
    fun `el pinyin conserva los tonos`() {
        assertConverts("你好", Target.PINYIN, "Nǐ hǎo", "Nǐ hǎo")
        assertConverts("你好", Target.PINYIN, romanized = null, expected = "nǐ hǎo")
    }

    @Test
    fun `la guia fonetica cambia las consonantes y las vocales`() {
        assertConverts("中国", Target.PHONETIC, "Zhōngguó", "Chōngkuó")
        assertConverts("是的", Target.PHONETIC, "shì de", "shɨ\u0300 tə")
        assertConverts("西安", Target.PHONETIC, "xī'ān", "shī'ān")
        assertConverts("句六盐", Target.PHONETIC, "jù liù yán", "chǜ liòu yén")
    }

    @Test
    fun `la guia fonetica respeta las palabras que ya estaban en latino`() =
        assertConverts("Baby 爸", Target.PHONETIC, "Baby bà", "Baby pà")

    // --- Kana ---

    @Test
    fun `los kanji se cambian por su lectura`() {
        assertConverts("東京", Target.KANA, "Tōkyō", "とうきょう")
        assertConverts("切手", Target.KANA, "kitte", "きって")
        assertConverts("新聞", Target.KANA, "shinbun", "しんぶん")
    }

    @Test
    fun `el kana original no se toca`() {
        assertConverts("カメラで食べる", Target.KANA, "de taberu", "カメラでたべる")
        // Google lee は como "wa", pero se escribe は.
        assertConverts("私は", Target.KANA, "watashi wa", "わたしは")
    }

    @Test
    fun `si la lectura no encaja se usa entera y si no es japones se deja el kanji`() {
        assertConverts("食べる", Target.KANA, "nomu", "のむ")
        assertConverts("食", Target.KANA, "xq", "食")
    }
}
