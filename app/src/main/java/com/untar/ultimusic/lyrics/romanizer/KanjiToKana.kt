package com.untar.ultimusic.lyrics.romanizer

import com.untar.ultimusic.services.googletranslate.GoogleTranslateApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Letra en japonés -> la misma con los kanji leídos en hiragana (el paso [LyricsRomanizer.Target.KANA]). */
object KanjiToKana {

    /**
     * Cambia los kanji de [lines] por su lectura en hiragana. Ni Android ni ICU leen kanji, así que
     * la lectura sale de la romanización de Google (que SÍ conserva los macrones: 東京 = "Tōkyō"),
     * pasada a hiragana con [RomajiToHiragana]. Para no tocar el katakana (ni el latín, números,
     * signos...), cada línea se parte en tramos de solo kanji + hiragana y a Google van solo los
     * tramos con algún kanji (sin repetir: el estribillo se pide una vez). Dentro de cada tramo, el
     * hiragana original se conserva y hace de ancla para saber qué trozo de la lectura corresponde
     * a cada grupo de kanji ([alignReading]). Sin Google, fallo: no hay forma offline de leer kanji.
     */
    suspend fun convert(lines: List<String>): Result<List<String>> {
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
                        else RomajiToHiragana.convert(readings.getValue(text))?.let { alignReading(text, it) } ?: text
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
}
