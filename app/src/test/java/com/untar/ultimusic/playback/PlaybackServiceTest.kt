package com.untar.ultimusic.playback

import android.content.Context
import android.os.Looper
import com.untar.ultimusic.data.LyricsAutoFetcher
import com.untar.ultimusic.data.RepeatMode
import com.untar.ultimusic.data.RepeatModeStore
import com.untar.ultimusic.data.SleepTimerPreferences
import com.untar.ultimusic.model.Song
import com.untar.ultimusic.testing.FakeInternet
import com.untar.ultimusic.testing.TestApp
import com.untar.ultimusic.testing.TestPlayer
import com.untar.ultimusic.testing.dbTest
import com.untar.ultimusic.testing.waitUntil
import com.untar.ultimusic.ui.CollectionKind
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** Cargar canciones que dan problemas, el temporizador de apagado y lo guardado en móviles de verdad. */
@RunWith(RobolectricTestRunner::class)
class PlaybackServiceTest {

    @get:Rule val app = TestApp()
    @get:Rule val internet = FakeInternet()

    private val screen = CoroutineScope(Dispatchers.Main.immediate)
    private val player by lazy { TestPlayer(app.context) }

    @After
    fun tearDown() {
        SleepTimerPreferences.set(0)
        screen.cancel()
        player.stop()
    }

    private fun library(vararg content: Pair<String, ByteArray>): List<Song> {
        lateinit var songs: List<Song>
        dbTest {
            content.forEach { (title, bytes) -> app.storage.put("Music/$title.mp3", title = title, content = bytes) }
            app.scan()
            songs = content.map { (title) ->
                app.repository.setLyricsSearchedAt(app.song("Music/$title.mp3").id, LyricsAutoFetcher.SEARCH_DISABLED)
                app.song("Music/$title.mp3")
            }
        }
        return songs
    }

    /** A trozos: con un salto largo el reproductor cree que se ha quedado atascado. */
    private fun passSeconds(seconds: Int) {
        repeat(seconds * 10) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            Thread.sleep(1)
        }
        player.settle()
    }

    @Test
    fun `una cancion que no se puede leer se salta avisando`() {
        val songs = library("rota" to ByteArray(5_000), "buena" to TestPlayer.LONG_SONG)
        player.start()
        val errors = mutableListOf<String>()
        screen.launch { player.view.playbackError.collect { errors += it } }
        player.does { playCollection(songs, 0) }
        waitUntil {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
            player.view.currentSong.value?.title == "buena"
        }
        player.waitForSound()
        assertEquals(1, errors.size)
        assertTrue(errors.single(), "rota" in errors.single())
    }

    @Test
    fun `una cancion movida de carpeta suena igual y una borrada avisa`() {
        val songs = library("a" to TestPlayer.LONG_SONG, "b" to TestPlayer.LONG_SONG)
        player.start()
        val missing = mutableListOf<String>()
        screen.launch { player.view.missingFile.collect { missing += it.title } }
        app.storage.move("Music/a.mp3", "Music/Otra/a.mp3")
        app.storage.remove("Music/b.mp3")
        player.does { playCollection(songs, 0) }
        player.waitForSound()
        assertEquals("Music/Otra/a.mp3", player.view.currentSong.value?.filePath)
        assertEquals("Music/Otra/a.mp3", player.view.queue.value.first().filePath)
        player.does { skipToNext() }
        waitUntil { missing.isNotEmpty() }
        assertEquals(listOf("b"), missing)
    }

    @Test
    fun `el temporizador pausa al cumplirse, contando desde que suena`() {
        val songs = library("a" to TestPlayer.LONG_SONG)
        player.start()
        // El audio simulado a veces llega de golpe al final: que no pare por acabarse la canción.
        RepeatModeStore.set(RepeatMode.ONE)
        SleepTimerPreferences.set(1)
        passSeconds(90) // sin sonar no cuenta
        player.does { playCollection(songs, 0) }
        player.waitForSound()
        passSeconds(40)
        // Un instante sin sonar puede ser que esté cargando; pausado, no volvería a sonar solo.
        player.waitForSound()
        passSeconds(30)
        repeat(20) {
            passSeconds(1)
            assertFalse(player.view.isPlaying.value)
        }
    }

    /** Los nombres de estas preferencias son los que ya hay en los móviles: cambiarlos perdería lo guardado. */
    @Test
    fun `se lee la cola y los ajustes de audio que ya estaban guardados`() {
        val (a, b, c) = library("a" to TestPlayer.LONG_SONG, "b" to TestPlayer.LONG_SONG, "c" to TestPlayer.LONG_SONG)
        player.start()
        val bands = player.view.eqBands.map { it.maxLevelMb }
        player.stop()
        app.context.getSharedPreferences("playback_state", Context.MODE_PRIVATE).edit()
            .putString("queue_ids", "${b.id},${a.id}").putLong("current_song_id", a.id).putLong("position_ms", 4_000)
            .putString("playlist_name", "x").putString("collection_kind", "ARTIST").putBoolean("random_continuation", false)
            .putString("growing_pool", "${b.id},${a.id},${c.id}").putString("growing_used", "${b.id},${a.id}")
            .putInt("growing_cursor", 1).commit()
        app.context.getSharedPreferences("audio_settings", Context.MODE_PRIVATE).edit()
            .putInt("volume_boost", 120).putBoolean("limit_disabled", true).putBoolean("eq_enabled", true)
            .putInt("bass_boost", 11).putInt("virtualizer", 12).putInt("reverb_preset", 2)
            .putInt("dynamics_strength", 13).putInt("eq_pre_gain", 60).putString("current_preset", "Mío")
            .putInt("user_preset_count", 1).putString("user_preset_name_0", "Mío").putString("user_preset_levels_0", bands.joinToString(","))
            .putInt("user_preset_bass_0", 14).putInt("user_preset_virt_0", 15)
            .apply { bands.forEachIndexed { i, level -> putInt("eq_band_$i", level) } }.commit()
        player.start()
        val view = player.view
        waitUntil { view.queue.value.isNotEmpty() }
        assertEquals("b[a]", player.queue())
        assertEquals("x" to CollectionKind.ARTIST, view.currentPlaylistName.value to view.currentCollectionKind.value)
        assertTrue(view.canGrow.value)
        assertEquals(4_000L, view.currentPositionMs())
        assertEquals(120 to true, view.volumeBoost.value to view.limitDisabled.value)
        assertEquals(
            listOf(true, 11, 12, 2, 13, 60, "Mío"),
            view.run {
                listOf(
                    eqEnabled, bassBoostStrength, virtualizerStrength, reverbPreset, dynamicsStrength, eqPreGain,
                    currentPresetName
                )
            }.map { it.value }
        )
        assertEquals(bands, view.eqBandLevels.value)
        player.does { applyPreset("Mío") }
        assertEquals(bands, view.eqBandLevels.value)
        assertEquals(14 to 15, view.bassBoostStrength.value to view.virtualizerStrength.value)
    }
}
