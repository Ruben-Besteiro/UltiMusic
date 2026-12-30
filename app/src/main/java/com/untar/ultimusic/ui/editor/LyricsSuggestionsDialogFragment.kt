package com.untar.ultimusic.ui.editor

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageButton
import androidx.core.os.bundleOf
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.setFragmentResult
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.untar.ultimusic.ui.editor.metadataeditor.MetadataEditorDialogFragment
import com.untar.ultimusic.R
import com.untar.ultimusic.helpers.dialogs.FullScreenDialog
import com.untar.ultimusic.helpers.views.Keyboard
import com.untar.ultimusic.helpers.views.LoadingView
import com.untar.ultimusic.model.LyricsSuggestion
import com.untar.ultimusic.ui.PlayerViewModel
import kotlinx.coroutines.launch

/**
 * Diálogo del buscador de letras de lrclib.net: busca por título+artista (a través de
 * [LyricsSuggestionsViewModel]) y deja al usuario elegir un candidato, que se devuelve a
 * [MetadataEditorDialogFragment] para que rellene el campo "Letra". Nunca guarda nada por su
 * cuenta: solo entrega datos.
 *
 * Esa búsqueda inicial es automática, con lo que ya haya en los campos de título/artista del
 * editor, pero puede no encontrar nada (mayúsculas, "feat.", erratas...). Por eso arriba del todo
 * hay una barra de búsqueda manual, prellenada con ese mismo texto, con la que el usuario puede
 * corregirlo y relanzar la búsqueda (botón de lupa o Enter, ver [runManualSearch]).
 *
 * Mismo patrón que [MetadataSuggestionsDialogFragment] (que a su vez sigue el de
 * [com.untar.ultimusic.ui.player.VideoPickerDialogFragment]): un [DialogFragment] a pantalla
 * completa que devuelve su resultado con la API de resultados entre fragmentos
 * (`setFragmentResult`/`setFragmentResultListener`).
 *
 * A diferencia del de metadatos, aquí el resultado es un único texto (la letra elegida, ya
 * sincronizada o plana) en vez de un formulario entero de campos que volcar.
 */
class LyricsSuggestionsDialogFragment : DialogFragment() {

    private val viewModel: LyricsSuggestionsViewModel by viewModels()
    private val playerViewModel: PlayerViewModel by activityViewModels()

    /** Evita devolver dos veces el resultado si el usuario llega a tocar dos filas antes de que se
     * cierre el diálogo. */
    private var resultSent = false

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
    ): View = inflater.inflate(R.layout.dialog_lyrics_suggestions, container, false)

    override fun onStart() {
        super.onStart()
        FullScreenDialog.expand(dialog)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val root = view.findViewById<View>(R.id.lyricsSuggestionsRoot)
        val toolbar = view.findViewById<MaterialToolbar>(R.id.lyricsSuggestionsToolbar)
        FullScreenDialog.avoidSystemBars(root, toolbar)
        toolbar.setNavigationOnClickListener { dismiss() }

        val list = view.findViewById<RecyclerView>(R.id.lyricsSuggestionsList)
        val loading = LoadingView(view, content = list, onRetry = viewModel::retry)
        searchInput = view.findViewById(R.id.lyricsSuggestionsSearchInput)
        searchButton = view.findViewById(R.id.lyricsSuggestionsSearchButton)

        val adapter = LyricsSuggestionsAdapter { onSuggestionPicked(it) }
        list.layoutManager = LinearLayoutManager(requireContext())
        list.adapter = adapter

        val title = requireArguments().getString(ARG_TITLE).orEmpty()
        val artist = requireArguments().getString(ARG_ARTIST).orEmpty()

        // Prellenada con lo que ya se buscó automáticamente, para que corregirlo sea editar en vez
        // de volver a escribirlo entero.
        searchInput.setText(listOf(title, artist).filter { it.isNotBlank() }.joinToString(" "))
        searchButton.setOnClickListener { runManualSearch() }
        searchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                runManualSearch()
                true
            } else {
                false
            }
        }

        viewModel.search(title, artist, requireArguments().getLong(ARG_DURATION_MS))

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.state.collect { state ->
                        loading.show(
                            state, empty = R.string.lyrics_suggestions_empty, error = R.string.lyrics_suggestions_error,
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

    /** Lanza una búsqueda con el texto de la barra manual (botón de lupa o Enter en el teclado). */
    private fun runManualSearch() {
        val query = searchInput.text?.toString().orEmpty()
        if (query.isBlank()) return
        Keyboard.hide(searchInput)
        viewModel.searchManual(query)
    }

    /** La letra sincronizada gana siempre que exista; si no, se devuelve la plana (ver
     * [LyricsSuggestion.syncedLyrics]). */
    private fun onSuggestionPicked(suggestion: LyricsSuggestion) {
        if (resultSent) return
        resultSent = true
        setFragmentResult(
            RESULT_KEY,
            bundleOf(RESULT_LYRICS to (suggestion.syncedLyrics ?: suggestion.plainLyrics))
        )
        dismiss()
    }

    companion object {
        /** Clave con la que el editor escucha el resultado. */
        const val RESULT_KEY = "lyrics_suggestions_result"
        const val RESULT_LYRICS = "lyrics"

        private const val ARG_TITLE = "title"
        private const val ARG_ARTIST = "artist"
        private const val ARG_DURATION_MS = "duration_ms"

        /** [durationMs] es la duración del archivo que se está editando, para marcar y subir en la
         * lista los candidatos que sean de la misma grabación (ver
         * [com.untar.ultimusic.services.lrclib.LrcLibApi.search]); 0 si se desconoce. */
        fun newInstance(title: String, artist: String, durationMs: Long) =
            LyricsSuggestionsDialogFragment().apply {
                arguments = bundleOf(
                    ARG_TITLE to title,
                    ARG_ARTIST to artist,
                    ARG_DURATION_MS to durationMs
                )
            }
    }
}
