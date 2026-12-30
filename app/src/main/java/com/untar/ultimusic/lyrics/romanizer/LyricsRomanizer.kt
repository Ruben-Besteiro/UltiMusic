package com.untar.ultimusic.lyrics.romanizer

import com.untar.ultimusic.services.googletranslate.GoogleTranslateApi
import com.untar.ultimusic.services.mlkit.LanguageDetector
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Convierte la letra de una canción para el botón de arriba a la izquierda del recuadro de la letra
 * en [com.untar.ultimusic.ui.player.IPodDialogFragment]. Cada toque avanza un paso ([stepsFor]) y
 * tras el último se vuelve a la letra original:
 *
 *  - canción en japonés: kana ("あ", [Target.KANA]) y, con la app en alfabeto latino, romaji ("A");
 *  - canción en chino: pinyin con tonos ("拼", [Target.PINYIN]) y, con la app en alfabeto latino,
 *    guía fonética "a la inglesa" ("A", [Target.PHONETIC]);
 *  - cualquier otra con escritura no latina: romanización SIN diacríticos ("A"), solo con la app en
 *    un idioma de alfabeto latino.
 *
 * La romanización la da Google ([GoogleTranslateApi.transliterateLines]), que lee bien el contexto
 * (kanji con lectura japonesa, は = "wa", coreano con la Romanización Revisada); si falla, se usa el
 * `Transliterator` de ICU en el dispositivo (sin red), con limitaciones: lee los kanji con su
 * lectura CHINA (pinyin), escribe ㄹ como "l" y は como "ha"; el kana sí sale bien (Hepburn). Con
 * ICU solo se convierten los tramos cuya escritura NO es la de destino (lo que ya está en ella se
 * deja tal cual); con Google, la línea entera.
 */
object LyricsRomanizer {

    /**
     * Escritura de destino de cada paso del botón:
     *  - [LATIN]: romanización sin diacríticos (Hepburn, Romanización Revisada...);
     *  - [PINYIN]: canción en chino -> pinyin CON tonos (solo cambia los hanzi);
     *  - [KANA]: canción en japonés -> lectura de los kanji en hiragana (el kana original, también
     *    el katakana, no se toca);
     *  - [PHONETIC]: canción en chino -> guía fonética "a la inglesa" a partir del pinyin, con
     *    tonos ([PinyinGuide]).
     * El nombre en minúsculas es el sufijo del archivo de [LyricsCache].
     */
    enum class Target { LATIN, PINYIN, KANA, PHONETIC }

    /**
     * Pasos del botón para una canción, en orden: cada toque pinta el siguiente y, tras el último,
     * el siguiente toque vuelve a la letra original.
     *  - japonés: kana y, si la app usa el alfabeto latino, romaji;
     *  - chino: pinyin y, si la app usa el alfabeto latino, guía fonética ("A");
     *  - cualquier otro: romanización, solo con la app en alfabeto latino (como siempre).
     * Se quitan los pasos que no cambiarían nada (p. ej. kana en una letra sin kanji).
     * [songLanguage] es el de [songScriptLanguage].
     */
    fun stepsFor(songLanguage: String?, lyrics: String, locale: Locale = Locale.getDefault()): List<Target> {
        val latinApp = targetFor(locale) == Target.LATIN
        val steps = when (songLanguage) {
            "ja" -> listOfNotNull(Target.KANA, Target.LATIN.takeIf { latinApp })
            "zh" -> listOfNotNull(Target.PINYIN, Target.PHONETIC.takeIf { latinApp })
            else -> listOfNotNull(Target.LATIN.takeIf { latinApp })
        }
        return steps.filter { needsConversion(lyrics, it) }
    }

    /**
     * "ja", "zh" o null (cualquier otro idioma) para decidir los pasos del botón ([stepsFor]).
     * Primero por escritura, que es inequívoca y no necesita ML Kit: con kana es japonés. Si solo
     * hay hanzi/kanji, decide el campo "Idioma" de la canción o, si no, ML Kit; ante la duda, chino
     * (una letra japonesa sin un solo kana es rarísima).
     */
    suspend fun songScriptLanguage(languageField: String?, lyrics: String): String? {
        var hasHan = false
        var i = 0
        while (i < lyrics.length) {
            val cp = lyrics.codePointAt(i)
            when (Character.UnicodeScript.of(cp)) {
                Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA -> return "ja"
                Character.UnicodeScript.HAN -> hasHan = true
                else -> {}
            }
            i += Character.charCount(cp)
        }
        if (!hasHan) return null
        return if (resolveSourceLanguage(languageField, lyrics) == "ja") "ja" else "zh"
    }

    private val LATIN_LANGUAGES = setOf(
        "es", "en", "fr", "de", "it", "pt", "tr", "vi", "in", "id", "fil", "tl", "nl", "pl", "sr", "sw",
        "sv", "ms", "uz",
    )

    /**
     * Destino según el idioma de la app, o null si en ese idioma el botón no tiene sentido. El
     * serbocroata y el uzbeco en otro alfabeto que el latino (ver [com.untar.ultimusic.appearance.AppLocale.scriptChoice]) cuentan
     * como escritura no latina: convertir la letra a latín iría en contra de lo que espera ese usuario.
     */
    fun targetFor(locale: Locale = Locale.getDefault()): Target? = when {
        locale.script.isNotEmpty() && locale.script != "Latn" -> null
        locale.language in LATIN_LANGUAGES -> Target.LATIN
        else -> null
    }

    /** Idiomas cuya escritura propia NO es la latina (los que pueden ser origen de una conversión). */
    private val NON_LATIN_LANGUAGES = setOf(
        "ja", "zh", "ko", "ru", "uk", "bg", "sr", "mk", "be", "kk", "mn", "ar", "fa", "ur", "he", "iw",
        "hi", "mr", "ne", "bn", "pa", "gu", "ta", "te", "kn", "ml", "th", "el", "hy", "ka", "lo", "km",
        "my", "si", "yi"
    )

    /**
     * Idioma de ORIGEN de la letra para fijárselo a Google en vez de `sl=auto`: con `auto`, una
     * línea de solo kanji se puede detectar como chino en una canción japonesa y salir en pinyin.
     * Prioridad: el campo "Idioma" de la canción ([languageField], editable en el editor de
     * metadatos, con su nombre en español) y, si está vacío o no se reconoce, ML Kit sobre la letra
     * entera ([LanguageDetector.detectTagSuspend]). Si el resultado es un idioma de alfabeto latino
     * (p. ej. "inglés" por un estribillo en inglés) no se usa: la letra tiene escritura ajena, así
     * que no puede ser el origen; devuelve `null` y Google autodetecta.
     */
    suspend fun resolveSourceLanguage(languageField: String?, lyrics: String): String? {
        val tag = languageField?.let { LanguageDetector.tagFromName(it) }
            ?: LanguageDetector.detectTagSuspend(lyrics)
        val language = tag?.let { Locale.forLanguageTag(it).language }?.takeIf { it.isNotEmpty() }
        return language?.takeIf { it in NON_LATIN_LANGUAGES }
    }

    /** Glifo del botón: la "A" de cada escritura. */
    fun glyph(target: Target): String = when (target) {
        Target.LATIN, Target.PHONETIC -> "A"
        Target.PINYIN -> "拼"
        Target.KANA -> "あ"
    }

    /** ¿Hay en [text] alguna letra que [convert] cambiaría? Si no, el botón no tiene nada que hacer. */
    fun needsConversion(text: String, target: Target): Boolean {
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            if (Character.isLetter(cp) && isForeign(cp, target)) return true
            i += Character.charCount(cp)
        }
        return false
    }

    /**
     * Convierte [lines] (una entrada por fila, mismo tamaño y orden de salida). Nunca lanza.
     * Primero intenta la romanización de Google ([GoogleTranslateApi.transliterateLines]) para las
     * líneas con escritura ajena, porque lee bien los kanji, は = "wa" y el coreano; si falla (sin
     * red, 429, formato inesperado), cae a ICU, que es offline pero menos fino (ver doc de la
     * clase). Con Google, la línea entera sale de su romanización (no por tramos). Devuelve fallo
     * (con la excepción de Google, para decir el motivo) si el origen es japonés y Google ha
     * fallado (ICU no sirve para kanji).
     */
    suspend fun convert(lines: List<String>, target: Target, sourceLanguage: String? = null): Result<List<String>> {
        if (target == Target.KANA) return KanjiToKana.convert(lines)
        if (target == Target.PHONETIC) {
            return convert(lines, Target.PINYIN).map { pinyin ->
                withContext(Dispatchers.Default) {
                    pinyin.mapIndexed { i, p -> runCatching { PinyinGuide.fromPinyin(lines[i], p) }.getOrDefault(p) }
                }
            }
        }
        val source = if (target == Target.PINYIN) "zh" else sourceLanguage
        val foreignIdx = lines.indices.filter { needsConversion(lines[it], target) }
        if (foreignIdx.isEmpty()) return Result.success(lines)
        val googleResult = GoogleTranslateApi.transliterateLines(foreignIdx.map { lines[it] }, source)
        // ICU lee los kanji como chino (pinyin): para japonés es inservible, así que sin Google es
        // mejor avisar del fallo (con su motivo) que enseñar "chu yinmikuwo".
        if (googleResult.isFailure && source == "ja") return Result.failure(googleResult.exceptionOrNull()!!)
        val google = googleResult.getOrNull()
        return Result.success(withContext(Dispatchers.Default) {
            val result = lines.toMutableList()
            foreignIdx.forEachIndexed { j, i ->
                result[i] = runCatching {
                    when {
                        google == null -> convertLine(lines[i], target)
                        // El pinyin conserva los tonos: son parte de la escritura.
                        target == Target.PINYIN -> google[j]
                        else -> {
                            val latin = DeviceRomanizer.stripDiacritics(google[j])
                            if (source == "ja") fixJapaneseParticles(lines[i], latin) else latin
                        }
                    }
                }.getOrElse { lines[i] }
            }
            result
        })
    }

    /**
     * Google romanice は/へ/を como "ha"/"he"/"wo" (transliteración de kana, no de pronunciación).
     * Como partículas se leen "wa"/"e"/"o" (Hepburn). Se corrige solo una palabra SUELTA (no la
     * primera de la línea) y solo si el original lleva ese kana, para no tocar 葉/歯 ("ha") ni
     * palabras que contengan la sílaba.
     */
    private fun fixJapaneseParticles(original: String, latin: String): String {
        val fixes = listOf("ha" to ("は" to "wa"), "he" to ("へ" to "e"), "wo" to ("を" to "o"))
            .filter { (_, v) -> original.contains(v.first) }
        if (fixes.isEmpty()) return latin
        val tokens = latin.split(' ')
        return tokens.mapIndexed { idx, tok ->
            val fix = fixes.firstOrNull { it.first == tok.lowercase() }
            if (fix != null && (idx > 0 || fix.first == "wo")) {
                fix.second.second.let { if (tok[0].isUpperCase()) it.replaceFirstChar(Char::uppercaseChar) else it }
            } else tok
        }.joinToString(" ")
    }

    // ---- Qué es "ajeno" a cada destino ------------------------------------------------------

    private fun isForeign(cp: Int, target: Target): Boolean {
        val script = Character.UnicodeScript.of(cp)
        // Pinyin y kana solo sustituyen los hanzi/kanji; el resto (kana, latín...) se queda.
        if (target != Target.LATIN) return script == Character.UnicodeScript.HAN
        return when (script) {
            Character.UnicodeScript.COMMON, Character.UnicodeScript.INHERITED,
            Character.UnicodeScript.UNKNOWN, Character.UnicodeScript.LATIN -> false
            else -> true
        }
    }

    // ---- Conversión por tramos --------------------------------------------------------------

    private fun convertLine(line: String, target: Target): String {
        val out = StringBuilder()
        val run = StringBuilder()
        var runForeign = false
        var i = 0
        fun flush() {
            if (run.isEmpty()) return
            out.append(if (runForeign) convertRun(run.toString(), target) else run.toString())
            run.setLength(0)
        }
        while (i < line.length) {
            val cp = line.codePointAt(i)
            i += Character.charCount(cp)
            // Lo que no es letra (espacios, signos, números) se pega al tramo en curso para no
            // partir "sa-ran ghae" en trozos; solo una letra con distinta condición lo cierra.
            if (Character.isLetter(cp)) {
                val foreign = isForeign(cp, target)
                if (run.isNotEmpty() && foreign != runForeign) flush()
                runForeign = foreign
            }
            run.appendCodePoint(cp)
        }
        flush()
        return out.toString()
    }

    private fun convertRun(text: String, target: Target): String = when (target) {
        Target.LATIN -> DeviceRomanizer.toLatin(text)
        // Recurso sin red: ICU da pinyin con tonos carácter a carácter (sin contexto, así que los
        // polifónicos pueden salir con la lectura equivocada).
        Target.PINYIN -> DeviceRomanizer.toPinyin(text)
        Target.KANA, Target.PHONETIC -> text // No pasan por aquí: ver KanjiToKana y convert.
    }
}
