package com.untar.ultimusic.helpers.songs

import android.content.Context
import android.view.View
import android.widget.PopupMenu
import androidx.annotation.IdRes
import androidx.annotation.MenuRes
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.LifecycleOwner
import com.untar.ultimusic.R
import com.untar.ultimusic.model.Song
import com.untar.ultimusic.ui.PlayerViewModel
import com.untar.ultimusic.services.android.ShareSong

/**
 * El menú de 3 puntos de las canciones, el de una sola ([show]) y el de varias seleccionadas
 * ([showForSelection]), para todas las pantallas que lo tienen: pestaña Canciones, fichas, buscador e
 * iPod. Cada acción está escrita una sola vez, en [run], así que hace lo mismo en todas.
 *
 * Una opción nueva se añade a los tres menús (`menu_song_item`, `menu_song_selection` y
 * `menu_queue_selection`; `SongMenuTest` comprueba que coinciden) y a [run].
 *
 * [fragmentManager] es donde se abren los diálogos. Abrir las fichas de álbum y artista lo decide cada
 * pantalla ([goToAlbum], [goToArtist]) porque cambia desde dónde se abren.
 */
class SongMenu(
    private val context: Context,
    private val owner: LifecycleOwner,
    private val fragmentManager: FragmentManager,
    private val player: PlayerViewModel,
    private val goToAlbum: (albumId: Long) -> Unit,
    private val goToArtist: (artistId: Long) -> Unit
) {
    /** El de una canción. [hiddenItem] es una opción que no pinta nada en esa pantalla ("Ir al álbum"
     *  dentro de la ficha del propio álbum). */
    fun show(anchor: View, song: Song, @IdRes hiddenItem: Int? = null) {
        PopupMenu(anchor.context, anchor).apply {
            menuInflater.inflate(R.menu.menu_song_item, menu)
            // Solo tiene sentido "ir a" lo que la canción de verdad tenga.
            menu.findItem(R.id.action_go_to_album)?.isVisible = song.album != null
            menu.findItem(R.id.action_go_to_artist)?.isVisible = song.artists.isNotEmpty()
            hiddenItem?.let { menu.findItem(it)?.isVisible = false }
            setOnMenuItemClickListener { item -> run(item.itemId, listOf(song)) }
            show()
        }
    }

    /** El de las canciones de [songs] marcadas en [selection]. La selección se limpia al elegir una
     *  acción, no al terminarla: ya ha hecho su papel de decir sobre qué canciones actuar. */
    fun showForSelection(
        anchor: View,
        songs: List<Song>,
        selection: SongSelection,
        @MenuRes menuRes: Int = R.menu.menu_song_selection
    ) {
        val ids = selection.selectedIds.value
        val selected = songs.filter { it.id in ids }
        if (selected.isEmpty()) return
        PopupMenu(context, anchor).apply {
            menuInflater.inflate(menuRes, menu)
            setOnMenuItemClickListener { item ->
                selection.clear()
                run(item.itemId, selected)
            }
            show()
        }
    }

    private fun run(@IdRes action: Int, songs: List<Song>): Boolean {
        when (action) {
            R.id.action_add_to_queue -> player.addToQueue(songs)
            R.id.action_remove_from_queue -> player.removeFromQueue(songs.mapTo(HashSet()) { it.id })
            R.id.action_add_to_playlist -> SongActions.showAddToPlaylist(owner, fragmentManager, songs)
            R.id.action_go_to_album -> songs.first().album?.let { goToAlbum(it.id) }
            R.id.action_go_to_artist -> songs.first().artists.firstOrNull()?.let { goToArtist(it.id) }
            R.id.action_edit_metadata -> SongActions.editMetadata(fragmentManager, songs)
            R.id.action_edit_tags -> SongActions.editTags(fragmentManager, songs)
            R.id.action_share_song -> ShareSong.share(context, songs)
            R.id.action_delete_song -> SongActions.confirmDelete(context, songs, player.accentTarget.value)
            else -> return false
        }
        return true
    }
}
