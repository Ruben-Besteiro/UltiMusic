package com.untar.ultimusic.ui.ipod

import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.PlayerConstants.PlayerState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Si el audio tiene que seguir sonando al salir del vídeo, según los avisos que ha dado YouTube. */
class VideoPlayingTest {

    private fun after(playing: Boolean, vararg states: PlayerState) =
        states.fold(playing) { before, state -> playingAfter(state, before) }

    @Test
    fun `mientras carga sigue contando como estaba`() {
        val loading = arrayOf(PlayerState.UNSTARTED, PlayerState.BUFFERING, PlayerState.VIDEO_CUED, PlayerState.UNKNOWN)
        assertTrue(after(true, *loading))
        assertFalse(after(false, *loading))
    }

    @Test
    fun `quedarse sin datos a mitad no es una pausa`() =
        assertTrue(after(true, PlayerState.PLAYING, PlayerState.BUFFERING))

    @Test
    fun `mover la barra en pausa no lo pone a sonar`() =
        assertFalse(after(true, PlayerState.PLAYING, PlayerState.PAUSED, PlayerState.BUFFERING))

    @Test
    fun `en pausa o acabado no suena, y al darle a reproducir si`() {
        assertFalse(after(true, PlayerState.PAUSED))
        assertFalse(after(true, PlayerState.ENDED))
        assertTrue(after(false, PlayerState.PLAYING))
    }
}
