package com.untar.ultimusic.ui.mainactivity

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.untar.ultimusic.R
import com.untar.ultimusic.data.libraryrepository.LibraryRepository
import com.untar.ultimusic.data.scan.MusicScanner
import com.untar.ultimusic.data.scan.ScannedSong
import com.untar.ultimusic.model.Album
import com.untar.ultimusic.model.Artist
import com.untar.ultimusic.model.Producer
import com.untar.ultimusic.model.Song
import com.untar.ultimusic.model.SongAlbumEntry
import com.untar.ultimusic.services.storage.SafStorage
import kotlinx.coroutines.launch

/**
 * "Abrir con UltiMusic" desde un gestor de archivos: reproduce con [play] el archivo que llega.
 *
 * Cada archivo se atiende UNA vez. Android vuelve a entregar el mismo intent cada vez que recrea la
 * pantalla (al girar el móvil, por ejemplo) o al volver desde recientes, y sin recordarlo la canción
 * empezaba de cero o tapaba la que estuviera sonando.
 */
class OpenedFileHandler(private val activity: ComponentActivity, private val play: (Song) -> Unit) {

    /** Si el archivo del intent actual ya se ha atendido. Se guarda con el estado de la pantalla. */
    private var handled = false

    /** Hay que llamarla después de `super.onCreate`, que es cuando se recupera el estado guardado. */
    fun onCreate(intent: Intent?) {
        val state = activity.savedStateRegistry
        val fromRecents = intent != null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        handled = state.consumeRestoredStateForKey(STATE_KEY)?.getBoolean(STATE_HANDLED) ?: fromRecents
        state.registerSavedStateProvider(STATE_KEY) { Bundle().apply { putBoolean(STATE_HANDLED, handled) } }
        if (!handled) handle(intent)
    }

    fun onNewIntent(intent: Intent) {
        handled = false
        handle(intent)
    }

    /**
     * Reproduce el archivo que llega en un intent VIEW. Si ya está catalogado en la fonoteca (mismo
     * docPath que alguna fila, ver [SafStorage.docPathOf]), se reproduce esa canción tal cual (con su
     * portada, artistas, letra…); si no —el caso normal, porque puede venir de cualquier carpeta o
     * app, no solo de una concedida—, se leen sus etiquetas al vuelo directamente sobre el `Uri` (ver
     * [MusicScanner.readTagsFromUri]) y se reproduce suelta, sin escribir nada en la base de datos ni
     * copiar el archivo a ningún sitio: `content://` se reproduce y se lee directamente, sin pasar
     * por MediaStore (ver CLAUDE.md).
     */
    private fun handle(intent: Intent?) {
        val uri = intent?.data?.takeIf { intent.action == Intent.ACTION_VIEW } ?: return
        activity.lifecycleScope.launch {
            val docPath = if (uri.scheme == "content") SafStorage.docPathOf(uri) else null
            val song = docPath?.let { LibraryRepository.get(activity).songByPath(it) }
                ?: MusicScanner.readTagsFromUri(activity, uri)?.toAdHocSong()
            // Aquí y no antes: si se gira el móvil mientras se leían las etiquetas, aún está pendiente.
            handled = true
            if (song == null) {
                Toast.makeText(activity, R.string.cannot_open_file, Toast.LENGTH_LONG).show()
                return@launch
            }
            play(song)
        }
    }

    /**
     * Convierte las etiquetas leídas al vuelo en una canción "suelta" (id 0, sin persistir): solo
     * para que [PlayerViewModel] y la notificación tengan algo que enseñar mientras suena.
     */
    private fun ScannedSong.toAdHocSong(): Song = Song(
        filePath = filePath,
        title = title,
        artists = artist?.let { listOf(Artist(name = it, imageName = null)) } ?: emptyList(),
        albums = album?.let {
            listOf(
                SongAlbumEntry(
                    album = Album(title = it, artists = emptyList(), year = year, genres = genres, imageName = null),
                    trackNumber = trackNumber,
                    discNumber = discNumber
                )
            )
        } ?: emptyList(),
        producers = producer?.let { listOf(Producer(name = it, imageName = null)) } ?: emptyList(),
        duration = duration,
        year = year,
        genres = genres,
        lyrics = null,
        language = null,
        imageName = null,
        comment = null,
        videoUrl = null,
        videoThumbnailName = null,
        videoOffsetMs = 0L,
        lyricsOffsetMs = 0L,
        ogTitle = null,
        ogArtist = null,
        ogYear = null,
        youtubeViewCount = null
    )

    private companion object {
        const val STATE_KEY = "opened_file"
        const val STATE_HANDLED = "handled"
    }
}
