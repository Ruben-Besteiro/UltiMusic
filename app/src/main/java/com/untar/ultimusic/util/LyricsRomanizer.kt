package com.untar.ultimusic.util

import android.icu.text.Transliterator
import com.untar.ultimusic.data.remote.GoogleTranslateApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.Normalizer
import java.util.Locale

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
     *    tonos ([pinyinToGuide]).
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
     * serbocroata y el uzbeco en otro alfabeto que el latino (ver [AppLocale.scriptChoice]) cuentan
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
        if (target == Target.KANA) return toKana(lines)
        if (target == Target.PHONETIC) {
            return convert(lines, Target.PINYIN).map { pinyin ->
                withContext(Dispatchers.Default) {
                    pinyin.mapIndexed { i, p -> runCatching { pinyinToGuide(lines[i], p) }.getOrDefault(p) }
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
                            val latin = stripDiacritics(google[j])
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

    private val latinAscii: Transliterator by lazy { Transliterator.getInstance("Latin-ASCII") }

    private fun stripDiacritics(text: String): String = latinAscii.transliterate(text)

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
        Target.LATIN -> toAsciiLatin(text)
        // Recurso sin red: ICU da pinyin con tonos carácter a carácter (sin contexto, así que los
        // polifónicos pueden salir con la lectura equivocada).
        Target.PINYIN -> hanToPinyin.transliterate(text)
        Target.KANA, Target.PHONETIC -> text // No pasan por aquí: ver toKana y convert.
    }

    private val hanToPinyin: Transliterator by lazy { Transliterator.getInstance("Han-Latin") }

    // ---- Cualquier escritura -> latín sin diacríticos ---------------------------------------

    private val anyToLatin: Transliterator by lazy {
        Transliterator.getInstance("Any-Latin; Latin-ASCII")
    }

    private fun toAsciiLatin(text: String): String =
        anyToLatin.transliterate(cyrillicToEnglishLatin(text))

    /** ICU romaniza el cirílico con la norma ISO 9 (š, č, ž, ŝ...), que tras quitar diacríticos deja
     * "scuka" por "щука". Esta tabla usa la ortografía inglesa de siempre (shch, zh, kh, ts...). */
    private val CYRILLIC = mapOf(
        'а' to "a", 'б' to "b", 'в' to "v", 'г' to "g", 'д' to "d", 'е' to "e", 'ё' to "yo",
        'ж' to "zh", 'з' to "z", 'и' to "i", 'й' to "y", 'к' to "k", 'л' to "l", 'м' to "m",
        'н' to "n", 'о' to "o", 'п' to "p", 'р' to "r", 'с' to "s", 'т' to "t", 'у' to "u",
        'ф' to "f", 'х' to "kh", 'ц' to "ts", 'ч' to "ch", 'ш' to "sh", 'щ' to "shch",
        'ъ' to "", 'ы' to "y", 'ь' to "", 'э' to "e", 'ю' to "yu", 'я' to "ya",
        'і' to "i", 'ї' to "yi", 'є' to "ye", 'ґ' to "g"
    )

    private fun cyrillicToEnglishLatin(text: String): String {
        val sb = StringBuilder(text.length + 8)
        for (ch in text) {
            val mapped = CYRILLIC[ch.lowercaseChar()]
            if (mapped == null) {
                sb.append(ch)
            } else if (ch.isUpperCase() && mapped.isNotEmpty()) {
                sb.append(mapped[0].uppercaseChar()).append(mapped, 1, mapped.length)
            } else {
                sb.append(mapped)
            }
        }
        return sb.toString()
    }

    // ---- Pinyin -> guía fonética "a la inglesa" ------------------------------------------------

    /** Todas las sílabas del pinyin (sin tono), para partir palabras como "zhongguo" en sílabas. */
    private val PINYIN_SYLLABLES: Set<String> = """
        a ai an ang ao
        ba bai ban bang bao bei ben beng bi bian biao bie bin bing bo bu
        pa pai pan pang pao pei pen peng pi pian piao pie pin ping po pou pu
        ma mai man mang mao me mei men meng mi mian miao mie min ming miu mo mou mu
        fa fan fang fei fen feng fo fou fu
        da dai dan dang dao de dei den deng di dia dian diao die ding diu dong dou du duan dui dun duo
        ta tai tan tang tao te teng ti tian tiao tie ting tong tou tu tuan tui tun tuo
        na nai nan nang nao ne nei nen neng ni nian niang niao nie nin ning niu nong nou nu nuan nun nuo nü nüe
        la lai lan lang lao le lei leng li lia lian liang liao lie lin ling liu lo long lou lu luan lun luo lü lüe
        ga gai gan gang gao ge gei gen geng gong gou gu gua guai guan guang gui gun guo
        ka kai kan kang kao ke kei ken keng kong kou ku kua kuai kuan kuang kui kun kuo
        ha hai han hang hao he hei hen heng hong hou hu hua huai huan huang hui hun huo
        ji jia jian jiang jiao jie jin jing jiong jiu ju juan jue jun
        qi qia qian qiang qiao qie qin qing qiong qiu qu quan que qun
        xi xia xian xiang xiao xie xin xing xiong xiu xu xuan xue xun
        zha zhai zhan zhang zhao zhe zhei zhen zheng zhi zhong zhou zhu zhua zhuai zhuan zhuang zhui zhun zhuo
        cha chai chan chang chao che chen cheng chi chong chou chu chua chuai chuan chuang chui chun chuo
        sha shai shan shang shao she shei shen sheng shi shou shu shua shuai shuan shuang shui shun shuo
        ra ran rang rao re ren reng ri rong rou ru rua ruan rui run ruo
        za zai zan zang zao ze zei zen zeng zi zong zou zu zuan zui zun zuo
        ca cai can cang cao ce cen ceng ci cong cou cu cuan cui cun cuo
        sa sai san sang sao se sen seng si song sou su suan sui sun suo
        ya yan yang yao ye yi yin ying yo yong you yu yuan yue yun
        wa wai wan wang wei wen weng wo wu
        e ei en eng er o ou
    """.split(Regex("""\s+""")).filter { it.isNotEmpty() }.toSet()

    private const val MAX_SYLLABLE = 6 // zhuang, chuang, shuang

    /** Iniciales del pinyin, los dígrafos primero. */
    private val INITIALS = listOf(
        "zh", "ch", "sh", "b", "p", "m", "f", "d", "t", "n", "l", "g", "k", "h", "j", "q", "x", "r", "z", "c", "s", "y", "w"
    )
    private val INITIAL_GUIDE = mapOf(
        "b" to "p", "g" to "k", "d" to "t", "x" to "sh", "z" to "ts", "c" to "ts", "q" to "ch", "j" to "ch", "zh" to "ch"
    )
    /** Iniciales tras las que la "i" es la vocal "vacía" (zi, shi, ri...), que no suena a i. */
    private val EMPTY_I_INITIALS = setOf("z", "c", "s", "zh", "ch", "sh", "r")

    /** Marcas de tono combinantes, por tono (1-4). */
    private const val TONE_MARKS = "̄́̌̀"

    private val PINYIN_WORD = Regex("""[\p{L}\p{M}']+""")
    private val LATIN_WORD = Regex("""[\p{IsLatin}\p{M}']+""")

    /**
     * Pasa la línea en pinyin [pinyin] (de Google o de ICU) a una guía de pronunciación para quien
     * lee "a la inglesa", conservando los tonos:
     *  - iniciales: b→p, g→k, d→t, x→sh, z/c→ts, j/q/zh→ch (se pierde la aspiración, asumido);
     *  - la "u" que es ü tras j/q/x/y se escribe ü (jù→chǜ, para no confundirse con chù);
     *  - la "i" vacía tras z/c/s/zh/ch/sh/r se escribe ɨ (shì→shɨ̀, sì→sɨ̀);
     *  - la "e" sola de la sílaba se escribe ə (de→tə, hē→hə̄); en ie/üe/ei/en/eng/er no se toca;
     *  - finales abreviadas expandidas: iu→iou, ui→uei, un→uen, ian→ien (y yan→yen).
     * Las palabras latinas que ya estaban en la letra original ([original]) se dejan tal cual, y
     * cualquier palabra que no se pueda partir en sílabas de pinyin, también.
     */
    private fun pinyinToGuide(original: String, pinyin: String): String {
        val keep = LATIN_WORD.findAll(original).map { it.value.lowercase() }.toSet()
        return PINYIN_WORD.replace(pinyin) { m ->
            if (m.value.lowercase() in keep) m.value else wordToGuide(m.value) ?: m.value
        }
    }

    private fun wordToGuide(word: String): String? {
        // Letras base en minúscula (ü como 'ü') y el tono de cada una (0 = sin marca).
        val base = StringBuilder()
        val tones = mutableListOf<Int>()
        for (ch in Normalizer.normalize(word, Normalizer.Form.NFD)) {
            val tone = TONE_MARKS.indexOf(ch) + 1
            when {
                ch == '̈' -> {
                    if (base.isEmpty() || base.last() != 'u') return null
                    base.setCharAt(base.length - 1, 'ü')
                }
                tone > 0 -> {
                    if (tones.isEmpty()) return null
                    tones[tones.size - 1] = tone
                }
                ch == '\'' || ch.isLetter() -> {
                    base.append(ch.lowercaseChar())
                    tones.add(0)
                }
                else -> return null
            }
        }
        val s = base.toString()
        val out = StringBuilder()
        var from = 0
        // El apóstrofo (xī'ān) es un corte de sílaba seguro: se conserva y se parte cada trozo.
        while (from <= s.length) {
            val to = s.indexOf('\'', from).let { if (it < 0) s.length else it }
            val ends = segmentPinyin(s, from, to) ?: return null
            var a = from
            for (b in ends) {
                val tone = (a until b).map { tones[it] }.firstOrNull { it > 0 } ?: 0
                out.append(applyTone(syllableToGuide(s.substring(a, b)), tone))
                a = b
            }
            if (to < s.length) out.append('\'')
            from = to + 1
        }
        if (out.isEmpty()) return null
        if (word.first().isUpperCase()) out.setCharAt(0, out[0].uppercaseChar())
        return out.toString()
    }

    /** Fines de cada sílaba de s[from, to) (la más larga primero, retrocediendo si el resto no
     *  encaja), o null si no es pinyin. */
    private fun segmentPinyin(s: String, from: Int, to: Int): List<Int>? {
        if (from == to) return emptyList()
        for (len in minOf(MAX_SYLLABLE, to - from) downTo 1) {
            if (s.substring(from, from + len) in PINYIN_SYLLABLES) {
                segmentPinyin(s, from + len, to)?.let { return listOf(from + len) + it }
            }
        }
        return null
    }

    private fun syllableToGuide(syllable: String): String {
        val initial = INITIALS.firstOrNull { syllable.startsWith(it) && syllable.length > it.length }.orEmpty()
        var final = syllable.substring(initial.length)
        if (initial in setOf("j", "q", "x", "y") && final.startsWith("u")) final = "ü" + final.substring(1)
        final = when {
            initial in EMPTY_I_INITIALS && final == "i" -> "ɨ"
            final == "e" && initial != "y" -> "ə"
            final == "iu" -> "iou"
            final == "ui" -> "uei"
            final == "un" -> "uen"
            final == "ian" -> "ien"
            initial == "y" && final == "an" -> "en"
            else -> final
        }
        return (INITIAL_GUIDE[initial] ?: initial) + final
    }

    /** Pone el tono en la vocal que toca según la norma del pinyin: a, si no e/ə, si no o, si no
     *  la última vocal (así iou lo lleva en la o, uei en la e...). */
    private fun applyTone(syllable: String, tone: Int): String {
        if (tone == 0) return syllable
        val idx = listOf("a", "eə", "o").firstNotNullOfOrNull { set ->
            syllable.indexOfFirst { it in set }.takeIf { it >= 0 }
        } ?: syllable.indexOfLast { it in "iuüɨ" }
        if (idx < 0) return syllable
        val marked = syllable.substring(0, idx + 1) + TONE_MARKS[tone - 1] + syllable.substring(idx + 1)
        return Normalizer.normalize(marked, Normalizer.Form.NFC)
    }

    // ---- Japonés -> kana ----------------------------------------------------------------------

    /**
     * Cambia los kanji de [lines] por su lectura en hiragana. Ni Android ni ICU leen kanji, así que
     * la lectura sale de la romanización de Google (que SÍ conserva los macrones: 東京 = "Tōkyō"),
     * pasada a hiragana con [romajiToHiragana]. Para no tocar el katakana (ni el latín, números,
     * signos...), cada línea se parte en tramos de solo kanji + hiragana y a Google van solo los
     * tramos con algún kanji (sin repetir: el estribillo se pide una vez). Dentro de cada tramo, el
     * hiragana original se conserva y hace de ancla para saber qué trozo de la lectura corresponde
     * a cada grupo de kanji ([alignReading]). Sin Google, fallo: no hay forma offline de leer kanji.
     */
    private suspend fun toKana(lines: List<String>): Result<List<String>> {
        val pieces = lines.map { splitKanjiPieces(it) }
        val requests = pieces.flatten().filter { it.second }.map { it.first }.distinct()
        if (requests.isEmpty()) return Result.success(lines)
        val romaji = GoogleTranslateApi.transliterateLines(requests, "ja")
            .getOrElse { return Result.failure(it) }
        val readings = requests.zip(romaji).toMap()
        return Result.success(withContext(Dispatchers.Default) {
            pieces.mapIndexed { i, linePieces ->
                runCatching {
                    linePieces.joinToString("") { (text, hasKanji) ->
                        if (!hasKanji) text
                        else romajiToHiragana(readings.getValue(text))?.let { alignReading(text, it) } ?: text
                    }
                }.getOrElse { lines[i] }
            }
        })
    }

    private fun isKanji(cp: Int) = Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN
    private fun isHiragana(cp: Int) = Character.UnicodeScript.of(cp) == Character.UnicodeScript.HIRAGANA

    /** Parte [line] en tramos (texto, ¿tiene kanji?): los de kanji + hiragana y los de todo lo demás. */
    private fun splitKanjiPieces(line: String): List<Pair<String, Boolean>> {
        val out = mutableListOf<Pair<String, Boolean>>()
        val sb = StringBuilder()
        var inJapanese = false
        var hasKanji = false
        var i = 0
        while (i < line.length) {
            val cp = line.codePointAt(i)
            i += Character.charCount(cp)
            val japanese = isKanji(cp) || isHiragana(cp)
            if (sb.isNotEmpty() && japanese != inJapanese) {
                out.add(sb.toString() to hasKanji)
                sb.setLength(0)
                hasKanji = false
            }
            inJapanese = japanese
            if (isKanji(cp)) hasKanji = true
            sb.appendCodePoint(cp)
        }
        if (sb.isNotEmpty()) out.add(sb.toString() to hasKanji)
        return out
    }

    /**
     * Junta el tramo [original] (kanji + hiragana) con su lectura completa [reading] en hiragana:
     * el hiragana original se deja tal cual y cada grupo de kanji se sustituye por el trozo de la
     * lectura que queda hasta el siguiente hiragana original. Si la lectura no encaja (Google ha
     * leído el kana de otra forma), se devuelve la lectura entera, que sigue siendo kana.
     */
    private fun alignReading(original: String, reading: String): String {
        // Grupos alternos de kanji y de hiragana.
        val runs = mutableListOf<Pair<String, Boolean>>()
        var i = 0
        while (i < original.length) {
            val cp = original.codePointAt(i)
            val kanji = isKanji(cp)
            if (runs.isNotEmpty() && runs.last().second == kanji) {
                runs[runs.size - 1] = (runs.last().first + String(Character.toChars(cp))) to kanji
            } else runs.add(String(Character.toChars(cp)) to kanji)
            i += Character.charCount(cp)
        }
        val sb = StringBuilder()
        var pos = 0
        for ((k, run) in runs.withIndex()) {
            val (text, kanji) = run
            if (!kanji) {
                if (!kanaMatchesAt(reading, pos, text)) return reading
                sb.append(text)
                pos += text.length
                continue
            }
            val next = runs.getOrNull(k + 1)?.first
            val end = if (next == null) reading.length
            else (pos + 1..reading.length - next.length).firstOrNull { kanaMatchesAt(reading, it, next) }
                ?: return reading
            if (end <= pos) return reading
            sb.append(reading, pos, end)
            pos = end
        }
        return if (pos == reading.length) sb.toString() else reading
    }

    /** Kana que la romanización no distingue: づ/ず, ぢ/じ, を/お, は/わ, へ/え, y la vocal larga
     *  "ō", que puede ser おう u おお (se pasa siempre a おう). */
    private val KANA_EQUIVALENT = mapOf('づ' to 'ず', 'ぢ' to 'じ', 'を' to 'お', 'は' to 'わ', 'へ' to 'え', 'お' to 'う')

    private fun kanaMatchesAt(reading: String, pos: Int, kana: String): Boolean {
        if (pos < 0 || pos + kana.length > reading.length) return false
        return kana.indices.all { j ->
            val a = kana[j]
            val b = reading[pos + j]
            a == b || KANA_EQUIVALENT[a] == b || KANA_EQUIVALENT[b] == a ||
                (KANA_EQUIVALENT[a] != null && KANA_EQUIVALENT[a] == KANA_EQUIVALENT[b])
        }
    }

    // ---- Romaji (Hepburn de Google) -> hiragana -----------------------------------------------

    private val ROMAJI = mapOf(
        "a" to "あ", "i" to "い", "u" to "う", "e" to "え", "o" to "お",
        "ka" to "か", "ki" to "き", "ku" to "く", "ke" to "け", "ko" to "こ",
        "ga" to "が", "gi" to "ぎ", "gu" to "ぐ", "ge" to "げ", "go" to "ご",
        "sa" to "さ", "shi" to "し", "si" to "し", "su" to "す", "se" to "せ", "so" to "そ",
        "za" to "ざ", "ji" to "じ", "zi" to "じ", "zu" to "ず", "ze" to "ぜ", "zo" to "ぞ",
        "ta" to "た", "chi" to "ち", "ti" to "ち", "tsu" to "つ", "tu" to "つ", "te" to "て", "to" to "と",
        "da" to "だ", "di" to "ぢ", "du" to "づ", "dzu" to "づ", "de" to "で", "do" to "ど",
        "na" to "な", "ni" to "に", "nu" to "ぬ", "ne" to "ね", "no" to "の",
        "ha" to "は", "hi" to "ひ", "fu" to "ふ", "hu" to "ふ", "he" to "へ", "ho" to "ほ",
        "ba" to "ば", "bi" to "び", "bu" to "ぶ", "be" to "べ", "bo" to "ぼ",
        "pa" to "ぱ", "pi" to "ぴ", "pu" to "ぷ", "pe" to "ぺ", "po" to "ぽ",
        "ma" to "ま", "mi" to "み", "mu" to "む", "me" to "め", "mo" to "も",
        "ya" to "や", "yu" to "ゆ", "yo" to "よ",
        "ra" to "ら", "ri" to "り", "ru" to "る", "re" to "れ", "ro" to "ろ",
        "wa" to "わ", "wo" to "を", "vu" to "ゔ",
        "kya" to "きゃ", "kyu" to "きゅ", "kyo" to "きょ", "gya" to "ぎゃ", "gyu" to "ぎゅ", "gyo" to "ぎょ",
        "sha" to "しゃ", "shu" to "しゅ", "sho" to "しょ", "she" to "しぇ",
        "sya" to "しゃ", "syu" to "しゅ", "syo" to "しょ",
        "ja" to "じゃ", "ju" to "じゅ", "jo" to "じょ", "je" to "じぇ",
        "jya" to "じゃ", "jyu" to "じゅ", "jyo" to "じょ", "zya" to "じゃ", "zyu" to "じゅ", "zyo" to "じょ",
        "cha" to "ちゃ", "chu" to "ちゅ", "cho" to "ちょ", "che" to "ちぇ",
        "tya" to "ちゃ", "tyu" to "ちゅ", "tyo" to "ちょ",
        "nya" to "にゃ", "nyu" to "にゅ", "nyo" to "にょ", "hya" to "ひゃ", "hyu" to "ひゅ", "hyo" to "ひょ",
        "bya" to "びゃ", "byu" to "びゅ", "byo" to "びょ", "pya" to "ぴゃ", "pyu" to "ぴゅ", "pyo" to "ぴょ",
        "mya" to "みゃ", "myu" to "みゅ", "myo" to "みょ", "rya" to "りゃ", "ryu" to "りゅ", "ryo" to "りょ",
        "fa" to "ふぁ", "fi" to "ふぃ", "fe" to "ふぇ", "fo" to "ふぉ"
    )

    /** Vocales largas de Hepburn: ō es casi siempre おう en kanji (東京 とうきょう); en 大きい es
     *  おお y saldrá おう, sin forma de distinguirlo desde el romaji. */
    private val MACRONS = mapOf(
        'ā' to "aa", 'ī' to "ii", 'ū' to "uu", 'ē' to "ee", 'ō' to "ou",
        'â' to "aa", 'î' to "ii", 'û' to "uu", 'ê' to "ee", 'ô' to "ou"
    )

    private const val VOWELS = "aiueo"

    /** [romaji] en hiragana, o null si queda algo que no es romaji (y entonces no se toca el kanji). */
    private fun romajiToHiragana(romaji: String): String? {
        val text = buildString {
            for (ch in romaji.lowercase()) append(MACRONS[ch] ?: ch.toString())
        }
        val sb = StringBuilder()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            val next = text.getOrNull(i + 1)
            when {
                !c.isLetter() -> i++ // espacios entre palabras, apóstrofos, guiones de Google
                c == 'n' && (next == null || next == '\'' || (next !in VOWELS && next != 'y')) -> {
                    sb.append('ん'); i++
                }
                c == 'm' && next != null && next in "bpm" -> { sb.append('ん'); i++ }
                // Consonante doble (kitte) y "tch" (matcha): っ.
                c !in VOWELS && (next == c || (c == 't' && next == 'c')) -> { sb.append('っ'); i++ }
                else -> {
                    val match = (3 downTo 1).firstNotNullOfOrNull { len ->
                        if (i + len <= text.length) ROMAJI[text.substring(i, i + len)]?.let { it to len } else null
                    } ?: return null
                    sb.append(match.first)
                    i += match.second
                }
            }
        }
        return sb.toString().takeIf { it.isNotEmpty() }
    }
}
