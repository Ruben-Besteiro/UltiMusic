package com.untar.ultimusic.recount

import com.untar.ultimusic.data.RecountRepository
import com.untar.ultimusic.model.HistogramBar
import com.untar.ultimusic.model.RecountData
import com.untar.ultimusic.testing.TestApp
import com.untar.ultimusic.testing.assertBecomes
import com.untar.ultimusic.testing.dbTest
import java.util.Calendar
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Lo que enseña el Recount a partir de lo escuchado y de cómo está la fonoteca ahora. */
@RunWith(RobolectricTestRunner::class)
class RecountTest {

    @get:Rule val app = TestApp()
    private val recount by lazy { RecountRepository(app.dao, app.repository) }

    /** Deja en la fonoteca canciones "título" -> año (null = sin año). */
    private suspend fun library(vararg songs: Pair<String, Int?>) {
        for ((title, _) in songs) app.storage.put("Music/$title.mp3", artist = "Artista de $title")
        app.scan()
        for ((title, year) in songs) app.dao.updateSong(row(title).copy(year = year))
        app.repository.songs.assertBecomes(songs.toMap()) { list -> list.associate { it.title to it.year } }
    }

    private suspend fun row(title: String) = app.dao.findSongByPath("Music/$title.mp3")!!.song

    private suspend fun genres(title: String, vararg genres: String) =
        app.dao.updateSong(row(title).copy(genres = genres.toList()))

    private suspend fun artists(title: String, vararg names: String) =
        app.dao.saveSongEdits(row(title), names.toList(), emptyList(), emptyList())

    private suspend fun country(artist: String, code: String) =
        app.dao.setArtistCountry(app.dao.findArtistByName(artist)!!.id, artist, code)

    private suspend fun play(title: String, times: Int = 1, ms: Long = 60_000, at: Long = day(2026, Calendar.MAY, 5)) =
        repeat(times) { recount.record(row(title).id, at, ms) }

    private fun day(year: Int, month: Int, day: Int, hour: Int = 12): Long =
        Calendar.getInstance().apply { clear(); set(year, month, day, hour, 0) }.timeInMillis

    private suspend fun <R> assertRecount(expected: R, year: Int = 2026, view: (RecountData) -> R) =
        recount.recount(year).assertBecomes(expected, view)

    // --- Tops ---

    @Test
    fun `ordena por reproducciones, luego por tiempo y luego por nombre`() = dbTest {
        library("d" to null, "c" to null, "b" to null, "a" to null)
        play("d", 3, ms = 1_000)
        play("c", 2, ms = 9_000)
        play("a", 2, ms = 5_000)
        play("b", 2, ms = 5_000)

        assertRecount(listOf("d", "c", "a", "b")) { data -> data.topSongs.map { it.label } }
        val data = recount.recount(2026).first()
        assertEquals(9, data.totalPlays)
        assertEquals(3_000L + 18_000 + 10_000 + 10_000, data.totalMs)
        assertEquals(3f / 9, data.topSongs.first().share)
    }

    @Test
    fun `cada top tiene como mucho diez`() = dbTest {
        val titles = ('a'..'l').map { it.toString() }
        library(*titles.map { it to null }.toTypedArray())
        titles.forEach { play(it) }

        assertRecount(titles.take(10)) { data -> data.topSongs.map { it.label } }
        assertEquals(12, recount.recount(2026).first().totalPlays)
    }

    @Test
    fun `una colaboracion cuenta entera para cada artista`() = dbTest {
        library("a" to null, "b" to null)
        artists("a", "Ado", "Queen")
        artists("b", "Queen")
        play("a", 2)
        play("b", 1)

        assertRecount(listOf("Queen" to 3, "Ado" to 2)) { data -> data.topArtists.map { it.label to it.plays } }
        assertEquals("El porcentaje es sobre las escuchas del año", 1f, recount.recount(2026).first().topArtists[0].share)
    }

    @Test
    fun `dos artistas del mismo pais son una sola escucha de ese pais`() = dbTest {
        library("a" to null, "b" to null)
        artists("a", "Ado", "Yoasobi", "Queen")
        artists("b", "Sin bandera")
        country("Ado", "JP")
        country("Yoasobi", "JP")
        country("Queen", "GB")
        play("a", 2)
        play("b", 5)

        assertRecount(listOf(Triple("GB", 2, 1), Triple("JP", 2, 2))) { data ->
            data.topCountries.map { Triple(it.label, it.plays, it.artistCount) }
        }
        assertRecount(mapOf("Ado" to "JP", "Yoasobi" to "JP", "Queen" to "GB", "Sin bandera" to null)) { data ->
            data.topArtists.associate { it.label to it.artistCountry }
        }
    }

    // --- Se calcula con la fonoteca de ahora ---

    @Test
    fun `cambiar el genero o el titulo de una cancion cambia el Recount ya hecho`() = dbTest {
        library("a" to null)
        genres("a", "Rock")
        play("a", 2)
        assertRecount(listOf("Rock")) { data -> data.topGenres.map { it.label } }

        app.dao.updateSong(row("a").copy(title = "Otro título", genres = listOf("Pop", "Jazz")))

        assertRecount(listOf("Jazz", "Pop")) { data -> data.topGenres.map { it.label } }
        assertRecount(listOf("Otro título")) { data -> data.topSongs.map { it.label } }
    }

    @Test
    fun `una cancion oculta no cuenta, y al volver recupera sus escuchas`() = dbTest {
        app.storage.put("Music/a.mp3")
        app.storage.put("Music/Notas/b.mp3")
        app.scan()
        recount.record(app.song("Music/a.mp3").id, day(2026, Calendar.MAY, 5), 1_000)
        recount.record(app.song("Music/Notas/b.mp3").id, day(2026, Calendar.MAY, 5), 1_000)
        assertRecount(2) { it.totalPlays }

        app.repository.addGreylistFolder("Music/Notas")
        assertRecount(listOf("a")) { data -> data.topSongs.map { it.label } }
        app.repository.removeGreylistFolder("Music/Notas")
        assertRecount(2) { it.totalPlays }
    }

    @Test
    fun `sin escuchas esta vacio`() = dbTest {
        library("a" to 2020)
        assertRecount(true) { it.isEmpty }
        val data = recount.recount(2026).first()
        assertTrue(data.genreSlices.isEmpty() && data.topSongs.isEmpty())
        assertNull(data.musicalAge)
    }

    // --- El año va de diciembre a noviembre ---

    @Test
    fun `lo que suena en diciembre es del Recount del ano siguiente`() = dbTest {
        library("a" to null)
        // Cada una dura distinto, para saber cuáles han caído en cada año.
        play("a", ms = 1, at = day(2025, Calendar.NOVEMBER, 30, hour = 23))
        play("a", ms = 2, at = day(2025, Calendar.DECEMBER, 1, hour = 0))
        play("a", ms = 4, at = day(2026, Calendar.JANUARY, 1, hour = 0))
        play("a", ms = 8, at = day(2026, Calendar.NOVEMBER, 30, hour = 23))
        play("a", ms = 16, at = day(2026, Calendar.DECEMBER, 1, hour = 0))

        assertRecount(1L, year = 2025) { it.totalMs }
        assertRecount(2L + 4 + 8, year = 2026) { it.totalMs }
        assertRecount(16L, year = 2027) { it.totalMs }
    }

    @Test
    fun `la limpieza borra los anos anteriores y conserva el diciembre pasado`() = dbTest {
        library("a" to null)
        val year = Calendar.getInstance().get(Calendar.YEAR)
        play("a", at = day(year - 1, Calendar.NOVEMBER, 30))
        play("a", at = day(year - 1, Calendar.DECEMBER, 1))
        play("a", at = day(year, Calendar.MARCH, 1))
        play("a", at = day(year, Calendar.DECEMBER, 1))

        assertEquals(1, recount.pruneOldPlayEvents())

        assertRecount(0, year = year - 1) { it.totalPlays }
        assertRecount(2, year = year) { it.totalPlays }
        assertRecount(1, year = year + 1) { it.totalPlays }
    }

    @Test
    fun `se puede poner al dia el tiempo de una escucha`() = dbTest {
        library("a" to null)
        val id = recount.record(row("a").id, day(2026, Calendar.MAY, 5), 1_000)
        recount.updatePlayed(id, 5_000)
        assertRecount(1 to 5_000L) { it.totalPlays to it.totalMs }
    }

    // --- Tarta de géneros ---

    @Test
    fun `los generos de menos del 2 por ciento van juntos en Otros, al final`() = dbTest {
        library("rock" to null, "jazz" to null, "folk" to null, "pop" to null, "sin" to null)
        for (genre in listOf("rock", "jazz", "folk", "pop")) genres(genre, genre)
        play("rock", 96)
        play("jazz", 2)
        play("folk", 1)
        play("pop", 1)
        play("sin", 10)

        assertRecount(listOf(Triple("rock", 96, false), Triple("jazz", 2, false), Triple("", 2, true))) { data ->
            data.genreSlices.map { Triple(it.label, it.plays, it.isOther) }
        }
        val data = recount.recount(2026).first()
        assertEquals(1f, data.genreSlices.map { it.fraction }.sum(), 0.001f)
        assertEquals("La leyenda los lista todos", 4, data.topGenres.size)
    }

    @Test
    fun `un genero con distintas mayusculas suma junto`() = dbTest {
        library("a" to null, "b" to null)
        genres("a", "Rock")
        genres("b", "rock", "ROCK")
        play("a", 2)
        play("b", 1)

        assertRecount(listOf("ROCK" to 3)) { data -> data.topGenres.map { it.label.uppercase() to it.plays } }
    }

    // --- Edad musical ---

    private val threeOf2010 = arrayOf<Pair<String, Int?>>("a" to 2010, "b" to 2010, "c" to 2010)
    private val unplayed = arrayOf<Pair<String, Int?>>("x" to 1990, "y" to 1990, "z" to 1990)

    @Test
    fun `quien solo escucha una epoca tiene la edad de quien la vivio con 16`() = dbTest {
        library(*threeOf2010, *unplayed)
        play("a", 10); play("b", 5); play("c", 5)

        assertRecount(2026 - 2010 + 16) { it.musicalAge?.age }
        val age = recount.recount(2026).first().musicalAge!!
        assertEquals(20.0 / 6, age.averageRatio, 0.001)
        assertEquals(listOf(1990, 2010), age.decades.map { it.decade })
        assertEquals(listOf(0.0, 1.0), age.decades.map { it.weight })
        assertEquals(age.exactAge, age.decades.sumOf { it.yearsContributed }, 0.001)
    }

    @Test
    fun `quien solo escucha musica de este ano tiene 16`() = dbTest {
        library("a" to 2026, "b" to 2026, "c" to 2026, *unplayed)
        play("a", 10); play("b", 5); play("c", 5)
        assertRecount(16) { it.musicalAge?.age }
    }

    @Test
    fun `con menos de 20 escuchas no hay edad`() = dbTest {
        library(*threeOf2010, *unplayed)
        play("a", 10); play("b", 5); play("c", 4)
        assertRecount(19) { it.totalPlays }
        assertNull(recount.recount(2026).first().musicalAge)
        play("c")
        assertRecount(32) { it.musicalAge?.age }
    }

    @Test
    fun `dos canciones en bucle no son una epoca`() = dbTest {
        library(*threeOf2010, *unplayed)
        play("a", 20); play("b", 20)
        assertRecount(40) { it.totalPlays }
        assertNull(recount.recount(2026).first().musicalAge)
    }

    @Test
    fun `las canciones sin ano o anteriores a 1950 no estiran la edad`() = dbTest {
        library(*threeOf2010, *unplayed, "vivaldi" to 1725, "sin" to null, "futuro" to 2080)
        play("a", 10); play("b", 5); play("c", 5)
        play("vivaldi", 30); play("sin", 2); play("futuro", 1)
        assertRecount(32 to 33) { data -> data.musicalAge?.let { it.age to it.playsWithoutYear } }
    }

    // --- Histograma ---

    private suspend fun assertBars(unknown: Int, vararg bars: HistogramBar) =
        recount.histogram.assertBecomes(bars.toList() to unknown) { it.bars to it.unknownYearCount }

    @Test
    fun `dos anos seguidos sin canciones se dibujan vacios`() = dbTest {
        library("a" to 2000, "b" to 2003, "c" to 2003)
        assertBars(0, HistogramBar(2000, 1), HistogramBar(2001, 0), HistogramBar(2002, 0), HistogramBar(2003, 2))
        assertEquals(2, recount.histogram.first().maxCount)
    }

    @Test
    fun `tres o mas se resumen en los extremos`() = dbTest {
        library("a" to 2000, "b" to 2004, "c" to 2020)
        assertBars(
            0,
            HistogramBar(2000, 1), HistogramBar(2001, 0, isGapEdge = true), HistogramBar(2003, 0, isGapEdge = true),
            HistogramBar(2004, 1), HistogramBar(2005, 0, isGapEdge = true), HistogramBar(2019, 0, isGapEdge = true),
            HistogramBar(2020, 1)
        )
    }

    @Test
    fun `las canciones sin ano se cuentan aparte`() = dbTest {
        library("a" to null, "b" to 0, "c" to 1999)
        assertBars(2, HistogramBar(1999, 1))
        app.dao.updateSong(row("c").copy(year = null))
        assertBars(3)
        assertTrue(recount.histogram.first().isEmpty)
    }
}
