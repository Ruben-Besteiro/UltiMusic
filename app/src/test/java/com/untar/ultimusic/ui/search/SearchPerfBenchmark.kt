package com.untar.ultimusic.ui.search

import androidx.recyclerview.widget.GridLayoutManager
import com.untar.ultimusic.model.AlbumSummary
import com.untar.ultimusic.model.PersonSummary
import com.untar.ultimusic.model.Song
import com.untar.ultimusic.covers.CoverRef
import com.untar.ultimusic.helpers.text.TextSearch
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

/**
 * Microbenchmark (JVM) del buscador y de la decoración de la rejilla: antes contra después, y
 * comprobación de que el filtrado incremental da EXACTAMENTE lo mismo que recorrerlo todo.
 * Los tiempos absolutos son del PC, no del móvil; lo que importa es la proporción.
 */
class SearchPerfBenchmark {

    private val words = ("amor noche fuego cielo luz sombra camino ciudad corazón mar viento lluvia sueño " +
        "tiempo ángel río estrella invierno verano Björk canción último primera azul rojo").split(" ")

    private fun library(n: Int, rnd: Random = Random(7)): Triple<List<Song>, List<AlbumSummary>, List<PersonSummary>> {
        fun phrase(k: Int) = (1..k).joinToString(" ") { words[rnd.nextInt(words.size)] }
        val songs = (0 until n).map { i ->
            val lyrics = if (rnd.nextFloat() < 0.6f) (0 until 40).joinToString("\n") { l ->
                "[%02d:%02d.%02d] %s".format(l / 20, (l * 3) % 60, l, phrase(7).replaceFirstChar { it.uppercase() } + ",")
            } else null
            Song(
                id = i.toLong(), filePath = "Music/x$i.mp3", title = "${phrase(rnd.nextInt(1, 5))} $i",
                artists = emptyList(), albums = emptyList(), producers = emptyList(), duration = 200_000, year = 2000,
                genres = listOf("Pop"), lyrics = lyrics, language = null, imageName = null, comment = null,
                videoUrl = null, videoThumbnailName = null, videoOffsetMs = 0, lyricsOffsetMs = 0, ogTitle = null,
                ogArtist = null, ogYear = null, youtubeViewCount = null
            )
        }
        val albums = (0 until n / 4).map {
            AlbumSummary(it.toLong(), "${phrase(3)} $it", null, 2000, emptyList(), 4, 0, CoverRef(null))
        }
        val artists = (0 until n / 10).map {
            PersonSummary(it.toLong(), "${phrase(2)} $it", 10, 2, 0, CoverRef(null), null)
        }
        return Triple(songs, albums, artists)
    }

    /** Mediana de [reps] ejecuciones, en microsegundos, tras calentar el JIT. */
    private inline fun timeUs(reps: Int = 15, block: () -> Unit): Long {
        repeat(5) { block() }
        val t = LongArray(reps) { val s = System.nanoTime(); block(); (System.nanoTime() - s) / 1000 }
        t.sort()
        return t[reps / 2]
    }

    /** El filtrado de ANTES: recorrer el índice entero en cada tecla. */
    private fun naiveTitles(needle: String, idx: TitleIndex) = if (needle.isEmpty()) Triple(emptyList(), emptyList(), emptyList())
    else Triple(
        idx.songs.filter { it.key.contains(needle) }.map { it.item },
        idx.albums.filter { it.key.contains(needle) }.map { it.item },
        idx.artists.filter { it.key.contains(needle) }.map { it.item }
    )

    private fun naiveLyrics(needle: String, idx: LyricsIndex): List<Song> {
        val phrase = LyricsIndex.phraseOf(needle)
        if (phrase.isEmpty()) return emptyList()
        val w = phrase.split(' ').distinct()
        val by = compareBy<LyricsEntry> { it.titleKey }
        val ex = idx.entries.filter { it.lyricsKey.contains(phrase) }
        val lo = idx.entries.filter { !it.lyricsKey.contains(phrase) && w.size > 1 && w.all { x -> it.lyricsKey.contains(x) } }
        return (ex.sortedWith(by) + lo.sortedWith(by)).map { it.song }
    }

    /** Lo que teclea alguien: letra a letra, con un borrado y una palabra que se parte en dos. */
    private val typing: List<String> = buildList {
        val text = "corazon de estrella"
        for (i in 1..text.length) add(text.substring(0, i))
        for (i in text.length - 1 downTo 8) add(text.substring(0, i)) // borra hasta "corazon "
        add("corazonde"); add("corazon de"); add("amor"); add("am"); add("a"); add("")
    }.map { TextSearch.normalize(it.trim()) }

    @Test
    fun incrementalGivesSameResults() {
        val (songs, albums, artists) = library(3000)
        val t = TitleIndex.build(songs, albums, artists)
        val l = LyricsIndex.build(songs)
        val tm = TitleMatcher()
        val lm = LyricsMatcher()
        for (q in typing) {
            val got = tm.match(q, t)
            val want = naiveTitles(q, t)
            assertEquals(q, want.first, got.songs)
            assertEquals(q, want.second, got.albums)
            assertEquals(q, want.third, got.artists)
            assertEquals(q, naiveLyrics(q, l), lm.match(q, l))
        }
    }

    @Test
    fun benchmark() {
        for (n in listOf(2_000, 10_000)) {
            val (songs, albums, artists) = library(n)
            println("=== Fonoteca de $n canciones ===")

            // 1) Cada cambio de la fonoteca con el buscador CERRADO.
            val before = timeUs(7) { TitleIndex.build(songs, albums, artists); LyricsIndex.build(songs) }
            println("Índice por cambio de fonoteca, buscador cerrado: antes ${before / 1000.0} ms, ahora 0 ms (no se calcula)")
            val titleOnly = timeUs(7) { TitleIndex.build(songs, albums, artists) }
            println("  Al abrir el buscador (solo títulos): antes ${before / 1000.0} ms, ahora ${titleOnly / 1000.0} ms -> x${"%.1f".format(before.toDouble() / titleOnly)}")

            // 2) Teclear la secuencia entera.
            val t = TitleIndex.build(songs, albums, artists)
            val l = LyricsIndex.build(songs)
            val naiveT = timeUs { typing.forEach { naiveTitles(it, t) } }
            val incT = timeUs { val m = TitleMatcher(); typing.forEach { m.match(it, t) } }
            println("Teclear ${typing.size} pulsaciones (títulos): antes ${naiveT / 1000.0} ms, ahora ${incT / 1000.0} ms -> x${"%.1f".format(naiveT.toDouble() / incT)}")
            val naiveL = timeUs { typing.forEach { naiveLyrics(it, l) } }
            val incL = timeUs { val m = LyricsMatcher(); typing.forEach { m.match(it, l) } }
            println("Teclear ${typing.size} pulsaciones (letras): antes ${naiveL / 1000.0} ms, ahora ${incL / 1000.0} ms -> x${"%.1f".format(naiveL.toDouble() / incL)}")
        }

        // 3) getItemOffsets de la rejilla: 2 consultas de fila por celda maquetada.
        for (albums in listOf(500, 2_500)) {
            val lookup = GridLayoutManager.DefaultSpanSizeLookup()
            val visible = 12
            val oldUs = timeUs {
                for (p in (albums / 2) until (albums / 2 + visible)) {
                    lookup.getSpanGroupIndex(p, 2); lookup.getSpanGroupIndex(albums - 1, 2)
                }
            }
            val newNs = run {
                repeat(5) { }
                val s = System.nanoTime()
                var acc = 0
                repeat(100_000) { for (p in (albums / 2) until (albums / 2 + visible)) acc += p / 2 + (albums - 1) / 2 }
                if (acc == 42) println()
                (System.nanoTime() - s) / 100_000.0
            }
            println("Rejilla de $albums álbumes, $visible celdas: antes $oldUs µs, ahora ${"%.3f".format(newNs / 1000)} µs -> x${"%.0f".format(oldUs * 1000 / newNs)}")
        }
    }
}
