package com.untar.ultimusic.lyrics.romanizer

import android.icu.text.Transliterator

/**
 * Conversión SIN red, con el `Transliterator` de ICU que trae Android: el recurso de
 * [LyricsRomanizer] cuando Google falla. No sirve para el japonés (lee los kanji en chino).
 */
object DeviceRomanizer {

    private val anyToLatin: Transliterator by lazy {
        Transliterator.getInstance("Any-Latin; Latin-ASCII")
    }

    fun toLatin(text: String): String = anyToLatin.transliterate(cyrillicToEnglishLatin(text))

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

    private val latinAscii: Transliterator by lazy { Transliterator.getInstance("Latin-ASCII") }

    fun stripDiacritics(text: String): String = latinAscii.transliterate(text)

    private val hanToPinyin: Transliterator by lazy { Transliterator.getInstance("Han-Latin") }

    fun toPinyin(text: String): String = hanToPinyin.transliterate(text)
}
