package com.untar.ultimusic.playback.playbackservice

import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player

/**
 * Envuelve el reproductor para que la sesión (y por tanto la notificación y la pantalla de bloqueo)
 * use el "siguiente"/"anterior" de UltiMusic en vez del de ExoPlayer: como aquí solo se carga
 * UNA canción cada vez (ver la cabecera de `PlaybackService`), el ExoPlayer de dentro nunca tiene una
 * lista real que recorrer. [ForwardingPlayer] es la clase de Media3 pensada para reenviar
 * todo salvo lo que se pise aquí.
 */
class QueueAwarePlayer(
    player: Player,
    private val queue: PlayQueue,
    private val skipToNext: () -> Unit,
    private val skipToPrevious: () -> Unit
) : ForwardingPlayer(player) {

    override fun hasNextMediaItem(): Boolean = queue.hasNext

    override fun hasPreviousMediaItem(): Boolean = queue.hasPrevious

    override fun seekToNext() = skipToNext()
    override fun seekToNextMediaItem() = skipToNext()
    override fun seekToPrevious() = skipToPrevious()
    override fun seekToPreviousMediaItem() = skipToPrevious()

    // ForwardingPlayer.isCommandAvailable() NO se calcula a partir de getAvailableCommands():
    // reenvía sin más al ExoPlayer de dentro (ver su javadoc, que pide sobreescribir los dos
    // juntos). Sin este override, algo tan directo como "¿hay siguiente?" seguiría mirando la
    // lista de reproducción real del ExoPlayer (que nunca tiene más de un elemento) y diría que
    // no, aunque getAvailableCommands() ya dijera que sí.
    override fun isCommandAvailable(command: Int): Boolean = when (command) {
        Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> hasNextMediaItem()
        Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> hasPreviousMediaItem()
        else -> super.isCommandAvailable(command)
    }

    override fun getAvailableCommands(): Player.Commands =
        Player.Commands.Builder()
            .addAll(super.getAvailableCommands())
            .remove(Player.COMMAND_SEEK_TO_NEXT)
            .remove(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
            .remove(Player.COMMAND_SEEK_TO_PREVIOUS)
            .remove(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
            .addIf(Player.COMMAND_SEEK_TO_NEXT, hasNextMediaItem())
            .addIf(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, hasNextMediaItem())
            .addIf(Player.COMMAND_SEEK_TO_PREVIOUS, hasPreviousMediaItem())
            .addIf(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM, hasPreviousMediaItem())
            .build()
}
