package com.untar.ultimusic.ui.editor.metadataeditor

import android.view.MotionEvent
import android.view.View
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.textfield.TextInputLayout
import com.untar.ultimusic.R
import com.untar.ultimusic.data.HermeticModePreferences
import com.untar.ultimusic.data.LyricsAutoFetcher
import com.untar.ultimusic.helpers.views.Keyboard
import com.untar.ultimusic.model.Song
import com.untar.ultimusic.services.mlkit.LanguageDetector
import com.untar.ultimusic.ui.editor.LyricsSuggestionsDialogFragment
import kotlinx.coroutines.launch

/**
 * La letra del editor: rellenarla desde el buscador o sola, y deducir de ella el idioma.
 *
 * [isFillingForm] dice si es la app quien está escribiendo los campos y [openPicker] abre el buscador.
 */
class LyricsEditor(
    private val fragment: Fragment,
    view: View,
    private val form: SongForm,
    private val multiValues: MultiValueFields,
    private val isFillingForm: () -> Boolean,
    private val openPicker: () -> Unit
) {

    init {
        // La lupa abre el buscador de lrclib.net (ver [LyricsSuggestionsDialogFragment]); al elegir una
        // letra se rellena con ella.
        view.findViewById<View>(R.id.btnSearchLyrics).setOnClickListener { openPicker() }
        // Con el modo hermético la lupa no busca, así que no se propone.
        if (HermeticModePreferences.isOn) {
            view.findViewById<TextInputLayout>(R.id.lyricsLayout).helperText =
                view.context.getString(R.string.field_lyrics_hint_hermetic)
        }

        // La letra hace scroll por dentro (maxLines): sin esto el ScrollView del editor se queda el
        // gesto y la caja nunca se desplaza. Solo se lo pedimos al padre si la caja puede moverse.
        form.lyrics.setOnTouchListener { v, event ->
            if (v.canScrollVertically(1) || v.canScrollVertically(-1)) {
                v.parent.requestDisallowInterceptTouchEvent(true)
                if (event.action == MotionEvent.ACTION_UP || event.action == MotionEvent.ACTION_CANCEL) {
                    v.parent.requestDisallowInterceptTouchEvent(false)
                }
            }
            false
        }
        fragment.childFragmentManager.setFragmentResultListener(
            LyricsSuggestionsDialogFragment.RESULT_KEY,
            fragment.viewLifecycleOwner
        ) { _, bundle ->
            val lyrics = bundle.getString(LyricsSuggestionsDialogFragment.RESULT_LYRICS)
            if (lyrics != null) multiValues.write(form.lyrics, lyrics)
        }

        // El campo "Idioma" se autorrellena deduciéndolo de la letra cada vez que esta cambia,
        // tanto al elegirla en el buscador como al vaciarla con la papelera, pero el usuario puede
        // sobrescribirlo a mano después. Durante el volcado inicial (isFillingForm) NO se recalcula:
        // se respeta el idioma que ya traía guardado la canción.
        form.lyrics.doAfterTextChanged { text ->
            if (!isFillingForm()) updateLanguage(text?.toString())
        }
    }

    /**
     * Si la canción no tiene letra, la busca sola en lrclib.net ([LyricsAutoFetcher], la misma
     * búsqueda que al reproducirla) y la mete en el campo. NO se guarda hasta pulsar "Guardar", como
     * cualquier otro campo del formulario; si el usuario ya ha escrito algo en el campo mientras
     * tanto, no se le pisa. Al rellenarlo se dispara solo el TextWatcher que deduce el idioma.
     */
    fun autoFill(song: Song) {
        if (!LyricsAutoFetcher.needsSearch(song)) return
        val search = LyricsAutoFetcher.search(fragment.requireContext(), song)
        fragment.viewLifecycleOwner.lifecycleScope.launch {
            val outcome = search.await() as? LyricsAutoFetcher.Outcome.Found ?: return@launch
            if (!LyricsAutoFetcher.hasLyrics(form.lyrics.text?.toString())) {
                multiValues.write(form.lyrics, outcome.lyrics)
            }
        }
    }

    /** Pone el cursor en la letra y saca el teclado; el editor la centra solo al enfocarla. */
    fun focus() {
        // Al siguiente fotograma: con el formulario recién rellenado aún no se sabe dónde queda cada campo.
        form.lyrics.post { Keyboard.show(form.lyrics) }
    }

    /**
     * Deduce el idioma a partir de [lyrics] con [LanguageDetector] y lo vuelca en el campo Idioma.
     * Letra vacía limpia el campo sin más (no hay de dónde deducir nada); si ML Kit no consigue
     * decidirse, también lo deja vacío en vez de dejar el idioma de una letra anterior. Con el modo
     * hermético no se puede deducir, así que se conserva el que haya.
     *
     * La detección es asíncrona: para cuando responde, la letra pudo haber cambiado otra vez (o el
     * editor pudo haberse cerrado), así que el resultado solo se aplica si la caja sigue
     * teniendo exactamente el mismo texto que se mandó a analizar.
     */
    private fun updateLanguage(lyrics: String?) {
        val text = lyrics.orEmpty().trim()
        if (text.isEmpty()) {
            multiValues.write(form.language, "")
            return
        }
        if (!LanguageDetector.isAvailable) return
        LanguageDetector.detect(text) { language ->
            if (fragment.isAdded && form.lyrics.text.toString().trim() == text) {
                multiValues.write(form.language, language.orEmpty())
            }
        }
    }
}
