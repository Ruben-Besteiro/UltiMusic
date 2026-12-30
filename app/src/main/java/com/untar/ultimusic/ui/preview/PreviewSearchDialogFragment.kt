package com.untar.ultimusic.ui.preview

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageButton
import android.widget.Toast
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.untar.ultimusic.R
import com.untar.ultimusic.services.deezer.DeezerApi
import com.untar.ultimusic.helpers.dialogs.FullScreenDialog
import com.untar.ultimusic.helpers.lists.loadMoreOnScroll
import com.untar.ultimusic.helpers.views.Keyboard
import com.untar.ultimusic.helpers.views.LoadingView
import com.untar.ultimusic.ui.PlayerViewModel
import kotlinx.coroutines.launch

/**
 * Buscador de fragmentos: lo abre el botón "?" de la barra superior (ver
 * `MainActivity.setupToolbar`). Busca canciones en Deezer (ver [PreviewSearchViewModel] y
 * [com.untar.ultimusic.services.deezer.DeezerApi]) y, al tocar un resultado, reproduce su fragmento de
 * 30 s por streaming, sin necesidad de tener la canción en el dispositivo. No guarda ni entrega
 * nada: es solo para escuchar.
 *
 * Mismo esqueleto que [com.untar.ultimusic.ui.editor.LyricsSuggestionsDialogFragment]: diálogo a
 * pantalla completa, barra de búsqueda manual (botón de lupa o Enter) y lista con
 * carga/vacío/error, más el scroll infinito de
 * [com.untar.ultimusic.ui.editor.MetadataSuggestionsDialogFragment].
 */
class PreviewSearchDialogFragment : DialogFragment() {

    private val viewModel: PreviewSearchViewModel by viewModels()
    private val playerViewModel: PlayerViewModel by activityViewModels()

    private lateinit var searchInput: EditText
    private lateinit var searchButton: ImageButton

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        FullScreenDialog.setStyle(this)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.dialog_preview_search, container, false)

    override fun onStart() {
        super.onStart()
        FullScreenDialog.expand(dialog)
    }

    /** Un fragmento no debe seguir sonando con la app en segundo plano. */
    override fun onStop() {
        super.onStop()
        viewModel.pause()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val root = view.findViewById<View>(R.id.previewSearchRoot)
        val toolbar = view.findViewById<MaterialToolbar>(R.id.previewSearchToolbar)
        FullScreenDialog.avoidSystemBars(root, toolbar)
        toolbar.setNavigationOnClickListener { dismiss() }

        val list = view.findViewById<RecyclerView>(R.id.previewSearchList)
        val loading = LoadingView(view, content = list, onRetry = viewModel::retry)
        searchInput = view.findViewById(R.id.previewSearchInput)
        searchButton = view.findViewById(R.id.previewSearchButton)

        val adapter = PreviewTrackAdapter(
            onTapped = { viewModel.onTrackTapped(it) },
            onStoresTapped = { showStores(it) }
        )
        list.layoutManager = LinearLayoutManager(requireContext())
        list.adapter = adapter

        searchButton.setOnClickListener { runSearch() }
        searchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                runSearch()
                true
            } else {
                false
            }
        }

        // Scroll infinito: mismo criterio que MetadataSuggestionsDialogFragment (loadMore() ya se
        // protege solo contra llamadas repetidas).
        list.loadMoreOnScroll(viewModel::loadMore)

        // El diálogo se abre para buscar: teclado a la vista solo la primera vez (no al girar).
        if (savedInstanceState == null) {
            searchInput.post { Keyboard.show(searchInput) }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.state.collect { state ->
                        loading.show(state, empty = R.string.suggestions_empty, idle = R.string.preview_search_idle) {
                            adapter.submit(it.items, it.loadingMore)
                        }
                    }
                }
                launch { viewModel.playback.collect { adapter.setPlayback(it) } }
                launch {
                    viewModel.playbackErrors.collect {
                        Toast.makeText(requireContext(), R.string.preview_playback_error, Toast.LENGTH_SHORT).show()
                    }
                }
                // Regla del proyecto: todo lo amarillo usa el color dinámico.
                launch {
                    playerViewModel.accentColor.collect { accent ->
                        loading.setAccentColor(accent)
                        // Solo al terminar el fundido: setAccent hace notifyDataSetChanged.
                        if (accent == playerViewModel.accentTarget.value) adapter.setAccent(accent)
                    }
                }
            }
        }
    }

    /** Diálogo de tiendas donde conseguir el archivo de [track]. Se cuelga de la actividad y no de
     * este fragmento (mismo criterio que el resto de diálogos encadenados de la app). */
    private fun showStores(track: DeezerApi.PreviewTrack) {
        val manager = requireActivity().supportFragmentManager
        if (manager.findFragmentByTag(StoreLinksDialogFragment.TAG) != null) return
        StoreLinksDialogFragment.newInstance(track.title, track.artist, track.id)
            .show(manager, StoreLinksDialogFragment.TAG)
    }

    private fun runSearch() {
        val query = searchInput.text?.toString().orEmpty()
        if (query.isBlank()) return
        Keyboard.hide(searchInput)
        viewModel.search(query)
    }

    companion object {
        const val TAG = "PreviewSearchDialog"

        /** Filas antes del final desde las que ya se pide la página siguiente. */

        fun newInstance() = PreviewSearchDialogFragment()
    }
}
