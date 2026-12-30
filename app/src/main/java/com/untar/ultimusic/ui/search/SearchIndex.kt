package com.untar.ultimusic.ui.search

import com.untar.ultimusic.helpers.text.TextSearch
import com.untar.ultimusic.model.AlbumSummary
import com.untar.ultimusic.model.PersonSummary
import com.untar.ultimusic.model.Song

/** Un elemento de la biblioteca junto a su nombre visible YA normalizado (ver [TextSearch]). */
internal class Indexed<T>(val item: T, val key: String)

/**
 * Títulos y nombres listos para buscar: cada uno se normaliza UNA vez por cambio de la fonoteca, no
 * una vez por tecla pulsada. Va aparte de [LyricsIndex] porque limpiar la letra de toda la fonoteca
 * es con diferencia lo más caro, y solo hace falta en el modo letra.
 */
internal class TitleIndex(
    val songs: List<Indexed<Song>>,
    val albums: List<Indexed<AlbumSummary>>,
    val artists: List<Indexed<PersonSummary>>
) {
    companion object {
        fun build(songs: List<Song>, albums: List<AlbumSummary>, artists: List<PersonSummary>) = TitleIndex(
            songs.map { Indexed(it, TextSearch.normalize(it.title)) },
            albums.map { Indexed(it, TextSearch.normalize(it.title)) },
            artists.map { Indexed(it, TextSearch.normalize(it.name)) }
        )
    }
}

/** Canciones con letra, con la letra ya limpia (ver [lyricsKey]) y el título normalizado para desempatar. */
internal class LyricsEntry(val song: Song, val lyricsKey: String, val titleKey: String)

internal class LyricsIndex(val entries: List<LyricsEntry>) {
    companion object {
        fun build(songs: List<Song>) = LyricsIndex(
            songs.mapNotNull { s ->
                val text = s.lyrics?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                LyricsEntry(s, lyricsKey(text), TextSearch.normalize(s.title))
            }
        )

        private val NON_WORD = Regex("[^\\p{L}\\p{N}]+")
        private val LRC_STAMP = Regex("\\[\\d{1,3}:\\d{2}(?:[.:]\\d{1,3})?]|\\[[A-Za-z]+:[^\\]]*]")

        /**
         * Letra lista para comparar: sin marcas de tiempo LRC (`[01:23.45]`), sin tildes ni
         * mayúsculas y con todo lo que no sea letra o número convertido en un único espacio, de modo
         * que la puntuación y los saltos de línea no impidan encontrar una frase.
         */
        fun lyricsKey(text: String): String =
            NON_WORD.replace(LRC_STAMP.replace(text, " ").let(TextSearch::normalize), " ").trim()

        /** La misma limpieza aplicada a lo que escribe el usuario (ya normalizado). */
        fun phraseOf(needle: String): String = NON_WORD.replace(needle, " ").trim()
    }
}

/**
 * Filtrado de títulos con memoria de la búsqueda anterior: si la nueva aguja CONTIENE a la anterior
 * (lo normal al teclear: "be" → "bea" → "beat"), todo lo que case con la nueva casaba ya con la
 * anterior, así que basta con mirar entre los resultados anteriores en vez de en toda la fonoteca.
 * Si cambia el índice (la fonoteca ha cambiado) o la aguja no amplía la anterior, se empieza de cero.
 */
internal class TitleMatcher {
    private var lastIndex: TitleIndex? = null
    private var lastNeedle = ""
    private var songs: List<Indexed<Song>> = emptyList()
    private var albums: List<Indexed<AlbumSummary>> = emptyList()
    private var artists: List<Indexed<PersonSummary>> = emptyList()

    class Matches(val songs: List<Song>, val albums: List<AlbumSummary>, val artists: List<PersonSummary>)

    fun match(needle: String, index: TitleIndex): Matches {
        if (needle.isEmpty()) {
            lastIndex = null
            return Matches(emptyList(), emptyList(), emptyList())
        }
        val narrowing = index === lastIndex && lastNeedle.isNotEmpty() && needle.contains(lastNeedle)
        songs = (if (narrowing) songs else index.songs).filter { it.key.contains(needle) }
        albums = (if (narrowing) albums else index.albums).filter { it.key.contains(needle) }
        artists = (if (narrowing) artists else index.artists).filter { it.key.contains(needle) }
        lastIndex = index
        lastNeedle = needle
        return Matches(songs.map { it.item }, albums.map { it.item }, artists.map { it.item })
    }
}

/**
 * Modo letra (binario: aquí NO se mira el título, y no hay álbumes ni artistas). Primero las
 * canciones cuya letra contiene la frase entera; después las que tienen todas las palabras pero
 * sueltas. Dentro de cada grupo, por orden alfabético del título.
 *
 * Mismo truco incremental que [TitleMatcher]: si la frase nueva contiene a la anterior, una letra
 * que la case (entera o por palabras) también casaba con la anterior (cada palabra nueva contiene a
 * una de las viejas o es nueva del todo, y en ambos casos el candidato tenía que estar ya), así que
 * se filtra entre los candidatos anteriores.
 */
internal class LyricsMatcher {
    private var lastIndex: LyricsIndex? = null
    private var lastPhrase = ""
    private var candidates: List<LyricsEntry> = emptyList()

    fun match(needle: String, index: LyricsIndex): List<Song> {
        val phrase = LyricsIndex.phraseOf(needle)
        if (phrase.isEmpty()) {
            lastIndex = null
            return emptyList()
        }
        val words = phrase.split(' ').distinct()
        val narrowing = index === lastIndex && lastPhrase.isNotEmpty() && everyOldWordSurvives(lastPhrase, words)
        val pool = if (narrowing) candidates else index.entries
        val exact = ArrayList<LyricsEntry>()
        val loose = ArrayList<LyricsEntry>()
        for (entry in pool) {
            val key = entry.lyricsKey
            if (key.contains(phrase)) exact += entry
            else if (words.size > 1 && words.all { key.contains(it) }) loose += entry
        }
        candidates = exact + loose
        lastIndex = index
        lastPhrase = phrase
        val byTitle = compareBy<LyricsEntry> { it.titleKey }
        return (exact.sortedWith(byTitle) + loose.sortedWith(byTitle)).map { it.song }
    }

    /**
     * ¿Se puede buscar solo entre los candidatos anteriores? Sí si cada palabra vieja está contenida
     * en alguna palabra nueva. Demostración: un candidato nuevo contiene la frase nueva o todas sus
     * palabras; en ambos casos contiene todas las palabras nuevas, luego todas las viejas. Si la
     * frase vieja tenía varias palabras, eso ya la hace candidata por palabras sueltas; si tenía una,
     * esa palabra ES la frase vieja. Así que todo candidato nuevo era candidato viejo.
     * Falla (y se busca de cero) si se borra texto o si una palabra se parte ("holamundo" → "hola mundo").
     */
    private fun everyOldWordSurvives(old: String, newWords: List<String>): Boolean =
        old.split(' ').all { o -> newWords.any { it.contains(o) } }
}
