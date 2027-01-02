package com.untar.ultimusic.ui.playlists

import android.content.res.ColorStateList
import android.os.Bundle
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.untar.ultimusic.R
import com.untar.ultimusic.data.playlist.PlaylistRepository
import com.untar.ultimusic.helpers.dialogs.ConfirmDialog
import com.untar.ultimusic.helpers.dialogs.NameDialog
import com.untar.ultimusic.helpers.lists.attachScrollbarDrag
import com.untar.ultimusic.helpers.lists.sectionLetter
import com.untar.ultimusic.helpers.views.AccentTint
import com.untar.ultimusic.model.PlaylistSummary
import com.untar.ultimusic.ui.CollectionKind
import com.untar.ultimusic.ui.PlayerViewModel
import com.untar.ultimusic.ui.collection.CollectionDetailDialogFragment
import com.untar.ultimusic.ui.common.followImageColor
import com.untar.ultimusic.ui.common.highlightNowPlaying
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Pestaña de listas de reproducción. Muestra las listas, deja
 * crearlas con el botón "+", renombrarlas/borrarlas desde el menú de 3 puntos de cada fila, y al
 * pinchar una abre su ficha intermedia mostrando su contenido para elegir qué sonará (ver
 * [CollectionDetailDialogFragment.showPlaylist]).
 */
class PlaylistsFragment : Fragment(R.layout.fragment_playlists) {

    private val viewModel: PlaylistsViewModel by activityViewModels()
    private val playerViewModel: PlayerViewModel by activityViewModels()

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val recycler = view.findViewById<RecyclerView>(R.id.recyclerPlaylists)
        val emptyView = view.findViewById<TextView>(R.id.emptyView)
        emptyView.followImageColor(viewLifecycleOwner)
        val createButton = view.findViewById<FloatingActionButton>(R.id.btnCreatePlaylist)

        val adapter = PlaylistsAdapter(
            onPlaylistClick = { playlist -> CollectionDetailDialogFragment.showPlaylist(this, playlist.name) },
            onRename = { playlist -> showRenameDialog(playlist) },
            onDelete = { playlist -> showDeleteDialog(playlist) },
            onResetHistory = { playlist ->
                viewLifecycleOwner.lifecycleScope.launch {
                    val songs = viewModel.songsOf(playlist.name).first()
                    playerViewModel.resetListaHistory(playlist.name, songs)
                }
            }
        )
        recycler.layoutManager = LinearLayoutManager(requireContext())
        recycler.adapter = adapter
        val scrollbar = recycler.attachScrollbarDrag { position ->
            sectionLetter(viewModel.playlists.value.getOrNull(position)?.name)
        }

        scrollbar.highlightNowPlaying(viewLifecycleOwner, playerViewModel) { pos, song, kind, name ->
            // Una lista solo se marca si se reproduce directamente desde ella.
            kind == CollectionKind.LISTA && name != null && adapter.playlistAt(pos)?.name == name
        }

        createButton.setOnClickListener { showCreateDialog() }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                // Se combina con la canción actual porque el "N reproducidas" de cada fila (ver
                // PlaylistsAdapter/PlaylistHistoryStore) no es un StateFlow -lo escribe
                // PlaybackService.loadCurrent sin avisar a nadie-, así que hay que forzar un
                // re-bind cada vez que cambia lo que suena para que ese número no se quede
                // atrasado mientras esta pestaña está abierta.
                launch {
                    combine(viewModel.playlists, playerViewModel.currentSong) { list, _ -> list }
                        .collect { list ->
                            adapter.submit(list)
                            emptyView.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
                        }
                }
                // El amarillo dinámico del botón "+" y de la barra de scroll sigue el color de lo
                // que suena.
                launch {
                    playerViewModel.accentColor.collect { accent ->
                        createButton.backgroundTintList = ColorStateList.valueOf(accent)
                        AccentTint.contentOnAccent(createButton, accent)
                        scrollbar.setAccentColor(accent)
                    }
                }
            }
        }
    }

    /** Diálogo con un campo de texto para crear una lista vacía. */
    private fun showCreateDialog() {
        showNameDialog(
            title = R.string.playlist_create,
            initial = "",
            positive = R.string.playlist_add_button
        ) { name -> viewModel.create(name) }
    }

    /** Diálogo para renombrar, precargado con el nombre actual. */
    private fun showRenameDialog(playlist: PlaylistSummary) {
        showNameDialog(
            title = R.string.playlist_rename,
            initial = playlist.name,
            positive = R.string.dialog_ok
        ) { name -> if (name != playlist.name) viewModel.rename(playlist.name, name) }
    }

    /** Confirmación antes de borrar; deja claro que no se tocan los archivos de audio. */
    private fun showDeleteDialog(playlist: PlaylistSummary) {
        ConfirmDialog.show(
            requireContext(), R.string.playlist_delete,
            ConfirmDialog.textAbout(requireContext(), R.string.playlist_delete_confirm, playlist.name),
            playerViewModel.accentTarget.value, positive = R.string.playlist_delete
        ) { viewModel.delete(playlist.name) }
    }

    /** [NameDialog], comprobando además que el nombre vale para una lista. */
    private fun showNameDialog(@StringRes title: Int, initial: String, @StringRes positive: Int, onAccept: (String) -> Unit) {
        NameDialog.show(
            requireContext(), title, R.string.playlist_name_hint, playerViewModel.accentTarget.value, initial, positive
        ) { name ->
            if (PlaylistRepository.get().isValidName(name)) onAccept(name)
            else Toast.makeText(requireContext(), R.string.playlist_name_invalid, Toast.LENGTH_SHORT).show()
        }
    }
}
