package com.untar.ultimusic.helpers.text

import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import java.text.BreakIterator

/** Parte un título corto en dos líneas cuando no cabe en una, por donde queden más parejas. */
object TwoLineTitle {

    /**
     * Devuelve [title] en una sola línea si cabe en [maxWidthPx]; si no, en dos. Si el nombre
     * tiene espacios se corta por el espacio más equilibrado ("Daftar / Putar"); si es una sola
     * palabra, por sílabas con el separador silábico del sistema para el idioma de la app
     * ("Eti- / quetas", ver [hyphenateBySyllables]). Si el sistema no tiene datos de separación
     * para ese idioma, por el punto que deja las dos mitades más parejas, también con guión. Solo
     * se corta entre grafemas completos (BreakIterator) para no separar un acento o una marca
     * combinante de su letra, y en escrituras sin guiones (chino, japonés, tailandés...) se parte
     * sin él.
     */
    fun split(title: String, paint: TextPaint, maxWidthPx: Float): List<String> {
        if (paint.measureText(title) <= maxWidthPx) return listOf(title)

        fun cost(a: String, b: String) = maxOf(paint.measureText(a), paint.measureText(b))

        val spaces = title.indices.filter { title[it] == ' ' }
        if (spaces.isNotEmpty()) {
            val best = spaces.minBy { cost(title.substring(0, it), title.substring(it + 1)) }
            return listOf(title.substring(0, best).trimEnd(), title.substring(best + 1).trimStart())
        }

        if (usesHyphenation(title)) hyphenateBySyllables(title, paint)?.let { return it }

        val boundaries = BreakIterator.getCharacterInstance().run {
            setText(title)
            generateSequence(first()) { next().takeIf { b -> b != BreakIterator.DONE } }
                .filter { it in 1 until title.length }
                .toList()
        }
        if (boundaries.isEmpty()) return listOf(title)
        val hyphen = if (usesHyphenation(title)) "-" else ""
        val best = boundaries.minBy { cost(title.substring(0, it) + hyphen, title.substring(it)) }
        return listOf(title.substring(0, best) + hyphen, title.substring(best))
    }

    /**
     * Parte una sola palabra en dos líneas por una sílaba, usando el mismo separador silábico
     * que TextView (patrones por idioma del sistema, según el `textLocale` del [paint], que es el
     * de la app). Se prueba un StaticLayout cada vez más ancho, desde la mitad de la palabra, y se
     * queda el primero que la deja en dos líneas con guión: así sale el corte silábico más
     * equilibrado. Si el sistema corta sin guión (no tiene patrones para el idioma y parte "a la
     * desesperada" por cualquier letra) se descarta y devuelve null.
     *
     * Las líneas se devuelven ya como texto ("Eti-", "quetas") para ponerlas con "\n" en la
     * etiqueta, en vez de dejar que la etiqueta haga su propia separación: así el corte es
     * exactamente el medido.
     */
    private fun hyphenateBySyllables(word: String, paint: TextPaint): List<String>? {
        val fullWidth = paint.measureText(word)
        val stepPx = paint.density.coerceAtLeast(1f)
        var width = fullWidth / 2f
        while (width < fullWidth) {
            val layout = StaticLayout.Builder
                .obtain(word, 0, word.length, paint, Math.ceil(width.toDouble()).toInt())
                .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_FULL)
                .setBreakStrategy(Layout.BREAK_STRATEGY_HIGH_QUALITY)
                .setIncludePad(false)
                .build()
            if (layout.lineCount == 2) {
                val breakAt = layout.getLineEnd(0)
                val first = word.substring(0, breakAt)
                // El guión no está en el texto: el layout lo dibuja aparte, así que se nota en
                // que la línea mide más que su texto.
                val hyphenated = layout.getLineWidth(0) > paint.measureText(first) + 0.5f
                if (hyphenated && breakAt in 1 until word.length) {
                    return listOf("$first-", word.substring(breakAt))
                }
            }
            width += stepPx
        }
        return null
    }

    /** false para escrituras que no parten palabras con guión (CJK, tailandés, etc.). */
    private fun usesHyphenation(text: String): Boolean {
        val noHyphen = setOf(
            Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA,
            Character.UnicodeScript.KATAKANA, Character.UnicodeScript.HANGUL,
            Character.UnicodeScript.THAI, Character.UnicodeScript.LAO,
            Character.UnicodeScript.KHMER, Character.UnicodeScript.MYANMAR
        )
        val first = text.firstOrNull { Character.isLetter(it) } ?: return true
        return Character.UnicodeScript.of(first.code) !in noHyphen
    }
}
