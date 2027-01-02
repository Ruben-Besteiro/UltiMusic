package com.untar.ultimusic.ui.library

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.os.bundleOf
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.untar.ultimusic.R
import com.untar.ultimusic.helpers.network.blockedByHermeticMode
import com.untar.ultimusic.helpers.dialogs.FullScreenDialog
import com.untar.ultimusic.helpers.views.LoadingView
import com.untar.ultimusic.ui.PlayerViewModel
import kotlinx.coroutines.launch

/**
 * Discografía oficial de un artista: todos sus álbumes y EPs (ver
 * [com.untar.ultimusic.services.musicbrainz.MusicBrainzApi]), con sus canciones en blanco si ya están en el
 * dispositivo o en gris si no (ver [DiscographyViewModel.crossReference]). Se abre desde el botón
 * de disco+lupa de la ficha de artista (ver [DetailDialogFragment], `menu_library_detail.xml`).
 *
 * De solo lectura, sin ningún resultado que devolver: a diferencia de
 * [com.untar.ultimusic.ui.editor.LyricsSuggestionsDialogFragment], aquí no hay nada que elegir, solo que consultar. Mismo patrón de pantalla
 * completa que el resto de diálogos de la aplicación.
 */
class DiscographyDialogFragment : DialogFragment() {

    private val viewModel: DiscographyViewModel by viewModels()
    private val playerViewModel: PlayerViewModel by activityViewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        FullScreenDialog.setStyle(this)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.dialog_discography, container, false)

    override fun onStart() {
        super.onStart()
        FullScreenDialog.expand(dialog)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val root = view.findViewById<View>(R.id.discographyRoot)
        val toolbar = view.findViewById<MaterialToolbar>(R.id.discographyToolbar)
        FullScreenDialog.avoidSystemBars(root, toolbar)
        toolbar.setNavigationOnClickListener { dismiss() }

        val artistName = requireArguments().getString(ARG_ARTIST_NAME).orEmpty()
        val albumTitle = requireArguments().getString(ARG_ALBUM_TITLE)
        // Desde la ficha de un álbum (ver showForAlbum) el título de la ventana es el del propio
        // álbum, no "Discografía de <artista>": aquí no se está mirando todo su catálogo, solo ESTE
        // disco.
        toolbar.title = albumTitle ?: getString(R.string.discography_title, artistName)

        val list = view.findViewById<RecyclerView>(R.id.discographyList)
        val loading = LoadingView(view, content = list, onRetry = viewModel::retry)

        val adapter = DiscographyAdapter()
        list.layoutManager = LinearLayoutManager(requireContext())
        list.adapter = adapter

        viewModel.load(requireArguments().getLong(ARG_ARTIST_ID), artistName, albumTitle)

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.state.collect { state ->
                        loading.show(
                            state,
                            empty = if (albumTitle != null) R.string.discography_empty_album else R.string.discography_empty,
                            error = R.string.discography_error,
                            onContent = adapter::submit
                        )
                    }
                }
                // Regla del proyecto: todo lo amarillo usa el color dinámico.
                launch {
                    playerViewModel.accentColor.collect { accent ->
                        loading.setAccentColor(accent)
                    }
                }
            }
        }
    }

    companion object {
        private const val TAG = "discography"
        private const val ARG_ARTIST_ID = "artist_id"
        private const val ARG_ARTIST_NAME = "artist_name"
        private const val ARG_ALBUM_TITLE = "album_title"

        fun show(from: Fragment, artistId: Long, artistName: String) =
            showInternal(from, artistId, artistName, albumTitle = null)

        /** Igual que [show], pero acotado a un único álbum de ese artista (ver el botón de
         *  discografía de la ficha de álbum en [DetailDialogFragment]). */
        fun showForAlbum(from: Fragment, artistId: Long, artistName: String, albumTitle: String) =
            showInternal(from, artistId, artistName, albumTitle)

        private fun showInternal(from: Fragment, artistId: Long, artistName: String, albumTitle: String?) {
            if (from.childFragmentManager.findFragmentByTag(TAG) != null) return
            if (from.requireContext().blockedByHermeticMode()) return
            DiscographyDialogFragment().apply {
                arguments = bundleOf(
                    ARG_ARTIST_ID to artistId,
                    ARG_ARTIST_NAME to artistName,
                    ARG_ALBUM_TITLE to albumTitle
                )
            }.show(from.childFragmentManager, TAG)
        }
    }
}
