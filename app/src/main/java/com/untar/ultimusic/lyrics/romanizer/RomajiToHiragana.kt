package com.untar.ultimusic.lyrics.romanizer



/** Romaji (el Hepburn que devuelve Google) -> hiragana. */
object RomajiToHiragana {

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
    fun convert(romaji: String): String? {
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
