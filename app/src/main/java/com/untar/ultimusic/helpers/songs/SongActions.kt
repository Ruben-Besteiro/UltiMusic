package com.untar.ultimusic.helpers.songs

import android.content.Context
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.untar.ultimusic.R
import com.untar.ultimusic.data.libraryrepository.LibraryRepository
import com.untar.ultimusic.data.playlist.PlaylistRepository
import com.untar.ultimusic.helpers.dialogs.ConfirmDialog
import com.untar.ultimusic.model.Song
import com.untar.ultimusic.ui.editor.metadataeditor.MetadataEditorDialogFragment
import com.untar.ultimusic.ui.library.SongTagsDialogFragment
import com.untar.ultimusic.ui.playlists.AddToPlaylistDialogFragment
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
            ConfirmDialog.textAbout(context, R.string.delete_song_confirm, it.title)
        } ?: context.resources.getQuantityString(R.plurals.delete_songs_confirm, songs.size, songs.size)
        ConfirmDialog.show(context, R.string.delete_song, text, accent, positive = R.string.delete_song) {
            LibraryRepository.get(context).deleteSongs(songs)
            onConfirmed()
        }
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

    /** Editor de metadatos; con más de una canción, en modo múltiple. Con [focusLyrics] se abre con el
     *  cursor en la letra. */
    fun editMetadata(fragmentManager: FragmentManager, songs: List<Song>, focusLyrics: Boolean = false) {
        if (fragmentManager.findFragmentByTag(METADATA_EDITOR_TAG) != null) return
        MetadataEditorDialogFragment.newInstance(songs.map { it.id }, focusLyrics)
            .show(fragmentManager, METADATA_EDITOR_TAG)
    }

    /** Editor de etiquetas; con más de una canción, en modo múltiple. */
    fun editTags(fragmentManager: FragmentManager, songs: List<Song>) {
        if (fragmentManager.findFragmentByTag(SongTagsDialogFragment.TAG) != null) return
        SongTagsDialogFragment.newInstance(songs.map { it.id }).show(fragmentManager, SongTagsDialogFragment.TAG)
    }

    private const val METADATA_EDITOR_TAG = "metadataEditor"
}
