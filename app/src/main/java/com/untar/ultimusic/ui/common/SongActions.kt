package com.untar.ultimusic.ui.common

import android.content.Context
import android.text.TextUtils
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.untar.ultimusic.R
import com.untar.ultimusic.data.library.LibraryRepository
import com.untar.ultimusic.data.playlist.PlaylistRepository
import com.untar.ultimusic.model.Song
import com.untar.ultimusic.ui.playlists.AddToPlaylistDialogFragment
import com.untar.ultimusic.util.AccentTint
import kotlinx.coroutines.launch

/** Acciones de los menús de canción iguales en todas las pantallas (Canciones, fichas, buscador, iPod). */
object SongActions {

    /**
     * Pide confirmación y borra [songs] de verdad: archivo, fila de la BD y sitio en las listas. El
     * borrado sigue aunque se cierre la pantalla. [message] sustituye al texto por defecto (p. ej. al
     * borrar un álbum entero) y [onConfirmed] se llama al aceptar, sin esperar a que termine.
     */
    fun confirmDelete(
        context: Context,
        songs: List<Song>,
        accent: Int,
        message: CharSequence? = null,
        onConfirmed: () -> Unit = {}
    ) {
        if (songs.isEmpty()) return
        val text = message ?: songs.singleOrNull()?.let {
            TextUtils.expandTemplate(context.getText(R.string.delete_song_confirm), it.title)
        } ?: context.resources.getQuantityString(R.plurals.delete_songs_confirm, songs.size, songs.size)
        val dialog = AlertDialog.Builder(context)
            .setTitle(R.string.delete_song)
            .setMessage(text)
            .setNegativeButton(R.string.dialog_cancel, null)
            .setPositiveButton(R.string.delete_song) { _, _ ->
                LibraryRepository.get(context).deleteSongs(songs)
                onConfirmed()
            }
            .show()
        AccentTint.buttons(dialog, accent)
    }

    /**
     * Abre "Añadir a lista" para [songs]. Antes lee en una corrutina qué listas hay y cuáles las
     * contienen ya todas, para que el diálogo se construya de una vez.
     */
    fun showAddToPlaylist(owner: LifecycleOwner, fragmentManager: FragmentManager, songs: List<Song>) {
        if (songs.isEmpty() || fragmentManager.findFragmentByTag(AddToPlaylistDialogFragment.TAG) != null) return
        owner.lifecycleScope.launch {
            val ids = songs.map { it.id }
            val membership = PlaylistRepository.get().membership(ids)
            // La app ha podido pasar a segundo plano, o abrirse el mismo diálogo, durante la lectura.
            if (fragmentManager.isStateSaved || fragmentManager.isDestroyed ||
                fragmentManager.findFragmentByTag(AddToPlaylistDialogFragment.TAG) != null
            ) return@launch
            AddToPlaylistDialogFragment.newInstance(
                ids, membership.map { it.first }, membership.map { it.second }.toBooleanArray()
            ).show(fragmentManager, AddToPlaylistDialogFragment.TAG)
        }
    }
}
