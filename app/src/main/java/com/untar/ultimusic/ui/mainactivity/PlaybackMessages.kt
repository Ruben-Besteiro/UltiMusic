package com.untar.ultimusic.ui.mainactivity

import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.untar.ultimusic.R
import com.untar.ultimusic.data.libraryrepository.LibraryRepository
import com.untar.ultimusic.ui.PlayerViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/** Los mensajes breves (Toast) que avisan de algo que ha pasado con una canción o con la cola. */
class PlaybackMessages(private val activity: AppCompatActivity, private val playerViewModel: PlayerViewModel) {

    fun bind() {
        // Si al ir a reproducir resulta que el archivo ya no está, lo decimos (antes el
        // reproductor se quedaba mudo en 0:00 sin explicar por qué). No hace falta sacarla de
        // las listas: PlaybackService reconcilia la fonoteca, y una canción perdida no se ve
        // en ningún sitio hasta que su archivo reaparece.
        show(playerViewModel.missingFile, Toast.LENGTH_LONG) { activity.getString(R.string.song_file_missing, it.title) }
        // Da igual desde qué ficha se borrase: todas están encima de esta Activity.
        show(LibraryRepository.get(activity).deleteFailed, Toast.LENGTH_LONG) {
            activity.getString(R.string.delete_song_failed, it.title)
        }
        show(playerViewModel.currentSongAddedToQueue) { activity.getString(R.string.cannot_add_current_song_to_queue) }
        show(playerViewModel.cannotAddToEmptyQueue) { activity.getString(R.string.cannot_add_to_empty_queue) }
        // El mensaje ya viene formateado desde PlaybackService (necesita el título de la
        // canción y, si se sabe, el motivo del fallo).
        show(playerViewModel.playbackError, Toast.LENGTH_LONG) { it }
        show(playerViewModel.songsAddedToQueue) {
            activity.resources.getQuantityString(R.plurals.toast_added_to_queue, it, it)
        }
    }

    private fun <T> show(events: Flow<T>, duration: Int = Toast.LENGTH_SHORT, text: (T) -> String) {
        activity.lifecycleScope.launch {
            activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
                events.collect { Toast.makeText(activity, text(it), duration).show() }
            }
        }
    }
}
