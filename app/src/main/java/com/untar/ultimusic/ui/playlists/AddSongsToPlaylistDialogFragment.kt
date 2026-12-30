package com.untar.ultimusic.ui.playlists

import androidx.core.os.bundleOf
import androidx.fragment.app.activityViewModels
import com.untar.ultimusic.R
import com.untar.ultimusic.ui.common.AddSongsDialogFragment
import kotlinx.coroutines.flow.Flow

/** Añadir canciones de golpe a una lista (ver [AddSongsDialogFragment]). */
class AddSongsToPlaylistDialogFragment : AddSongsDialogFragment() {

    private val playlistsViewModel: PlaylistsViewModel by activityViewModels()

    private val playlistName: String by lazy { requireArguments().getString(ARG_PLAYLIST_NAME).orEmpty() }

    override val title get() = getString(R.string.add_songs_to_playlist_title, playlistName)

    override fun songs(query: Flow<String>) = playlistsViewModel.songsNotIn(playlistName, query)

    override fun add(songIds: List<Long>) {
        playlistsViewModel.addSongs(playlistName, songIds)
    }

    companion object {
        private const val ARG_PLAYLIST_NAME = "playlistName"
        const val TAG = "addSongsToPlaylist"

        fun newInstance(playlistName: String): AddSongsToPlaylistDialogFragment =
            AddSongsToPlaylistDialogFragment().apply {
                arguments = bundleOf(ARG_PLAYLIST_NAME to playlistName)
            }
    }
}
