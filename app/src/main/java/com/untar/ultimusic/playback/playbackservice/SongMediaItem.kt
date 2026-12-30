package com.untar.ultimusic.playback.playbackservice

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import com.untar.ultimusic.R
import com.untar.ultimusic.helpers.songs.artistDisplay
import com.untar.ultimusic.model.Song
import com.untar.ultimusic.services.storage.SafStorage

/**
 * Empaqueta la canción en un [MediaItem] con su [MediaMetadata] (título, artista, álbum y el
 * URI de su carátula, inventado: `ultimusic://cover/<id>`, que
 * [CoverBitmapLoader] deshace para resolver la de verdad): sin esto, la notificación no tendría qué
 * enseñar más que un hueco en blanco. Antes bastaba con `MediaItem.fromUri(...)` porque nadie
 * miraba esta metadata; ahora la mira la notificación (y, con ella, la pantalla de bloqueo).
 */
internal fun Context.mediaItemOf(song: Song, path: String): MediaItem {
    val artistName = song.artistDisplay(this)
    val albumName = song.album?.title
    val metadata = MediaMetadata.Builder()
        .setTitle(song.title)
        .setArtist(artistName)
        .setAlbumTitle(albumName)
        .setArtworkUri(Uri.parse("ultimusic://cover/${song.id}"))
        .build()
    return MediaItem.Builder()
        .setMediaId(song.id.toString())
        .setUri(SafStorage.uriForDomainPath(path) ?: Uri.EMPTY)
        .setMediaMetadata(metadata)
        .build()
}

/**
 * Traduce un [PlaybackException] al mensaje en español del Toast que ve el usuario cuando una
 * canción se salta por error (ver `PlaybackService`).
 * Solo se reconocen los códigos que de verdad pueden dar este reproductor con archivos locales;
 * para cualquier otro se avisa igualmente de que se ha saltado la canción, pero sin inventarse
 * una causa que no se sabe.
 */
internal fun Context.playbackErrorMessage(song: Song, error: PlaybackException): String {
    val reason = when (error.errorCode) {
        PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ->
            getString(R.string.playback_error_file_not_found)
        PlaybackException.ERROR_CODE_IO_NO_PERMISSION ->
            getString(R.string.playback_error_no_permission)
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FAILED,
        PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED ->
            getString(R.string.playback_error_decoding)
        PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE ->
            getString(R.string.playback_error_io)
        else -> null
    }
    return if (reason != null) {
        getString(R.string.playback_error_skip_known, song.title, reason)
    } else {
        getString(R.string.playback_error_skip_unknown, song.title)
    }
}
