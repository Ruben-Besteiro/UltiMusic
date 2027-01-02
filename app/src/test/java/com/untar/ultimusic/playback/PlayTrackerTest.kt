package com.untar.ultimusic.playback

import android.os.Looper
import com.untar.ultimusic.data.RecountRepository
import com.untar.ultimusic.data.db.UltiMusicDatabase
import com.untar.ultimusic.model.Song
import com.untar.ultimusic.testing.TestApp
import com.untar.ultimusic.testing.dbTest
import com.untar.ultimusic.testing.waitUntil
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** Qué cuenta como escucha para el Recount: que suene de verdad el 70 % de la canción. */
@RunWith(RobolectricTestRunner::class)
class PlayTrackerTest {

    @get:Rule val app = TestApp()

    private lateinit var tracker: PlayTracker
    private lateinit var song: Song
    private lateinit var other: Song

    @Before
    fun setUp() = dbTest {
        app.storage.put("Music/a.mp3", durationMs = 100_000)
        app.storage.put("Music/b.mp3", durationMs = 10_000)
        app.scan()
        song = app.song("Music/a.mp3")
        other = app.song("Music/b.mp3")
        tracker = PlayTracker(app.context, RecountRepository(app.dao, app.repository))
    }

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun sounds(ms: Long) {
        tracker.setPlaying(true)
        pass(ms)
        tracker.setPlaying(false)
    }

    /** Lo anotado, como (canción, milisegundos), en orden. */
    private fun recorded(): List<Pair<Long, Long>> {
        val rows = mutableListOf<Pair<Long, Long>>()
        UltiMusicDatabase.get(app.context).openHelper.readableDatabase
            .query("SELECT songId, playedMs FROM play_events ORDER BY id")
            .use { while (it.moveToNext()) rows += it.getLong(0) to it.getLong(1) }
        return rows
    }

    private fun assertRecorded(vararg expected: Pair<Song, Long>) {
        waitUntil { recorded().size >= expected.size }
        assertEquals(expected.map { it.first.id to it.second }, recorded())
    }

    /** Para saber que algo NO se ha anotado: detrás suena otra entera y es la única que queda. */
    private fun assertNothingRecorded() {
        tracker.start(other)
        sounds(10_000)
        tracker.flush()
        waitUntil { recorded().any { it.first == other.id } }
        Thread.sleep(50)
        assertEquals(listOf(other.id), recorded().map { it.first })
    }

    @Test
    fun `se anota en el momento de llegar al 70 por ciento, sin esperar a que acabe`() {
        tracker.start(song)
        tracker.setPlaying(true)
        pass(70_000)
        assertRecorded(song to 70_000)
    }

    @Test
    fun `por debajo no cuenta`() {
        tracker.start(song)
        sounds(69_900)
        assertNothingRecorded()
    }

    @Test
    fun `lo que se sigue oyendo despues se suma a la misma escucha`() {
        tracker.start(song)
        sounds(70_000)
        assertRecorded(song to 70_000)
        sounds(30_000)
        tracker.flush()
        waitUntil { recorded() == listOf(song.id to 100_000L) }
    }

    @Test
    fun `las pausas no cuentan`() {
        tracker.start(song)
        sounds(40_000)
        pass(60_000)
        sounds(29_000)
        pass(60_000)
        assertEquals(emptyList<Any>(), recorded())
        sounds(1_000)
        assertRecorded(song to 70_000)
    }

    @Test
    fun `saltar hacia delante la descalifica, aunque luego suene entera`() {
        tracker.start(song)
        sounds(1_000)
        tracker.onSeek(1_000, 50_000)
        sounds(100_000)
        assertNothingRecorded()
    }

    @Test
    fun `rebobinar no, y lo repetido suma`() {
        tracker.start(song)
        sounds(40_000)
        tracker.onSeek(40_000, 0)
        sounds(30_000)
        assertRecorded(song to 70_000)
    }

    @Test
    fun `retomarla donde se dejo no es saltar`() {
        tracker.start(song)
        tracker.onSeek(0, 20_000)
        sounds(70_000)
        assertRecorded(song to 70_000)
    }

    @Test
    fun `saltar cuando ya se ha anotado no la quita`() {
        tracker.start(song)
        sounds(70_000)
        assertRecorded(song to 70_000)
        tracker.onSeek(70_000, 95_000)
        tracker.flush()
        Thread.sleep(50)
        assertRecorded(song to 70_000)
    }

    @Test
    fun `oirla dos veces son dos escuchas`() {
        repeat(2) {
            tracker.start(song)
            sounds(100_000)
        }
        tracker.flush()
        waitUntil { recorded().size == 2 && recorded().all { it.second >= 70_000 } }
    }

    @Test
    fun `sin duracion conocida, o si no esta en la fonoteca, no cuenta`() {
        tracker.start(song.copy(duration = 0))
        sounds(100_000)
        tracker.start(song.copy(id = 0))
        sounds(100_000)
        assertNothingRecorded()
    }
}
