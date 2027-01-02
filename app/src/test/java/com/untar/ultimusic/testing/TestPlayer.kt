package com.untar.ultimusic.testing

import android.app.Application
import android.content.Context
import android.os.Looper
import com.untar.ultimusic.data.CollectionShuffleStore
import com.untar.ultimusic.data.PlaylistHistoryStore
import com.untar.ultimusic.data.PlaylistResumeStore
import com.untar.ultimusic.data.RepeatMode
import com.untar.ultimusic.data.RepeatModeStore
import com.untar.ultimusic.playback.PlaybackService
import com.untar.ultimusic.ui.CollectionKind
import com.untar.ultimusic.ui.PlayerViewModel
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController

/**
 * El [PlaybackService] de verdad, manejado por [view] como lo hacen las pantallas. El reloj está parado:
 * las canciones solo avanzan con [finishSong] o buscando una posición.
 */
class TestPlayer(private val context: Context) {

    lateinit var view: PlayerViewModel
        private set
    private var service: ServiceController<PlaybackService>? = null

    init {
        PlaylistResumeStore.init(context)
        PlaylistHistoryStore.init(context)
        RepeatModeStore.init(context)
        CollectionShuffleStore.init(context)
        RepeatModeStore.set(RepeatMode.OFF)
        CollectionKind.entries.forEach { CollectionShuffleStore.set(it, false) }
    }

    /** Abre la app. Con [settled] en false, sin dar tiempo a que vuelva la cola guardada. */
    fun start(settled: Boolean = true) {
        service = Robolectric.buildService(PlaybackService::class.java).create()
        view = PlayerViewModel(context.applicationContext as Application)
        if (settled) settle()
    }

    fun stop() {
        service?.destroy()
        service = null
    }

    fun does(action: PlayerViewModel.() -> Unit) {
        view.action()
        settle()
    }

    /** Espera a que acabe lo que haya en marcha en segundo plano, incluido cargar la canción. */
    fun settle() = repeat(10) {
        shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(5)
    }

    /** El reproductor necesita que pase algo de tiempo para cargar la canción. */
    fun waitForSound() = waitUntil {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
        view.isPlaying.value
    }

    /**
     * Deja la canción en pausa y al principio. El audio simulado a veces llega de golpe al final: el botón de
     * pausa pulsado mientras se vuelve a cargar la pondría a sonar, y parada al final se da por acabada.
     */
    fun pause() {
        waitForSound()
        val player = service!!.get().sessions.single().player
        waitUntil {
            player.pause()
            player.seekTo(0)
            settle()
            !player.playWhenReady && !view.isPlaying.value && player.currentPosition == 0L
        }
    }

    /** Busca una posición en la canción que suena (hasta que no ha cargado no se puede). */
    fun seek(fraction: Float) {
        waitForSound()
        does { seekToFraction(fraction) }
    }

    /** Deja que la canción que suena llegue a su final. */
    fun finishSong() {
        waitForSound()
        val finished = view.currentSong.value
        view.seekToFraction(0.9999f)
        var changed = false
        repeat(100) {
            if (changed) return@repeat
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            Thread.sleep(2)
            changed = view.currentSong.value != finished || view.currentPositionMs() < 1_000
        }
        settle()
    }

    fun titles(): String = view.queue.value.joinToString("") { it.title }

    /** La cola con la que suena entre corchetes. */
    fun queue(): String = view.queue.value.mapIndexed { index, song ->
        if (index == view.currentIndex.value) "[${song.title}]" else song.title
    }.joinToString("")

    companion object {
        /** Un WAV cuya cabecera dice que dura 100 segundos (8000 muestras por segundo, 8 bits). */
        val LONG_SONG: ByteArray = ByteBuffer.allocate(44 + 800_000).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()).putInt(36 + 800_000).put("WAVEfmt ".toByteArray()).putInt(16)
            putShort(1).putShort(1).putInt(8_000).putInt(8_000).putShort(1).putShort(8)
            put("data".toByteArray()).putInt(800_000)
        }.array()
    }
}

