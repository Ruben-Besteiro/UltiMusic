package com.untar.ultimusic.ui.ipod

import android.content.res.ColorStateList
import android.view.View
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.untar.ultimusic.R
import com.untar.ultimusic.data.HermeticModePreferences
import com.untar.ultimusic.data.LyricsAutoFetcher
import com.untar.ultimusic.data.libraryrepository.LibraryRepository
import com.untar.ultimusic.helpers.songs.SongActions
import com.untar.ultimusic.helpers.songs.knownArtist
import com.untar.ultimusic.lyrics.LrcParser
import com.untar.ultimusic.lyrics.LyricLine
import com.untar.ultimusic.lyrics.LyricsCache
import com.untar.ultimusic.lyrics.LyricsTranslator
import com.untar.ultimusic.lyrics.romanizer.LyricsRomanizer
import com.untar.ultimusic.model.Song
import com.untar.ultimusic.services.mlkit.LanguageDetector
import com.untar.ultimusic.ui.PlayerViewModel
import com.untar.ultimusic.ui.editor.LyricsSuggestionsDialogFragment
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * El recuadro de la letra del iPod: la pinta, sigue la línea que toca cantar, y sus tres botones
 * (romanizar, traducir y el lápiz que abre el buscador de letras).
 *
 * La traducción y las romanizaciones salen siempre de la letra ORIGINAL y con las mismas filas, así que
 * una letra sincronizada sigue resaltando la que toca y pulsar un botón pisa lo que hubiera puesto el otro.
 */
class IPodLyrics(
    private val fragment: Fragment,
    view: View,
    private val player: PlayerViewModel
) {

    private val scope = fragment.viewLifecycleOwner.lifecycleScope
    private val box = view.findViewById<RecyclerView>(R.id.lyricsBox)
    private val btnTranslate = view.findViewById<View>(R.id.btnTranslateLyrics)
    private val btnRomanize = view.findViewById<TextView>(R.id.btnRomanizeLyrics)
    private val btnEdit = view.findViewById<View>(R.id.btnEditLyrics)
    private val searchProgress = view.findViewById<ProgressBar>(R.id.lyricsSearchProgress)
    private val adapter = IPodLyricsAdapter()
    private val layoutManager = LinearLayoutManager(view.context)

    private val translation = LyricsConversion(
        scope, btnTranslate, LyricsCache.Kind.TRANSLATION,
        R.string.ipod_translate_lyrics_working, R.string.ipod_translate_lyrics_failed
    )
    private val romanization = LyricsConversion(
        scope, btnRomanize, LyricsCache.Kind.ROMANIZATION,
        R.string.ipod_romanize_lyrics_working, R.string.ipod_romanize_lyrics_failed
    )

    /** La canción cuya letra se ve. */
    private var song: Song? = null

    /** Sube cada vez que cambia la letra: lo que se calculó para otra ya no vale. */
    private var version = 0

    /** Las filas con sus marcas de tiempo; vacío si la letra no está sincronizada. */
    private var lines: List<LyricLine> = emptyList()

    /** Última posición recibida en [follow]. */
    private var positionMs = 0L

    /** Si se ve la traducción en vez de la letra original. */
    private var translated = false

    /** Lo que ofrece el botón de romanizar ([LyricsRomanizer.stepsFor]) y por dónde va: 0 = letra
     *  original, n = `steps[n - 1]`. */
    private var steps: List<LyricsRomanizer.Target> = emptyList()
    private var step = 0

    init {
        box.layoutManager = layoutManager
        box.adapter = adapter
        setAccent(player.accentTarget.value)
        btnTranslate.setOnClickListener { translate() }
        btnRomanize.setOnClickListener { romanize() }
        btnEdit.setOnClickListener { openSearch() }
        // Lo elegido en el buscador se guarda directo en Room, sin formulario de por medio: al
        // reemitir, currentSong llega ya con la letra nueva y [show] la pinta sola.
        fragment.childFragmentManager.setFragmentResultListener(
            LyricsSuggestionsDialogFragment.RESULT_KEY, fragment.viewLifecycleOwner
        ) { _, bundle ->
            val lyrics = bundle.getString(LyricsSuggestionsDialogFragment.RESULT_LYRICS)
            val current = player.currentSong.value
            if (lyrics != null && current != null) scope.launch {
                LibraryRepository.get(fragment.requireContext()).setLyrics(current, lyrics)
                player.refreshSong(current.copy(lyrics = lyrics))
            }
        }
    }

    fun observe(scope: CoroutineScope) {
        scope.launch { player.currentSong.collect { show(it) } }
        // Mientras dura el modo vídeo esto no avanza (el audio local está en pausa): quien llama
        // entonces a [follow] es el vídeo.
        scope.launch { player.progress.collect { follow(it.positionMs) } }
        scope.launch { player.accentColor.collect { setAccent(it) } }
        // Spinner mientras se busca la letra de la canción que suena, y lápiz siempre que suene algo.
        scope.launch {
            combine(player.currentSong, LyricsAutoFetcher.searching) { song, searching ->
                song to (song != null && song.lyrics.isNullOrBlank() && song.id in searching)
            }.collect { (song, isSearching) ->
                searchProgress.isVisible = isSearching
                btnEdit.isVisible = song != null && !isSearching
            }
        }
    }

    /**
     * Resalta y centra la línea que toca a [positionMs], la posición del audio SIN el desplazamiento de
     * la letra (`Song.lyricsOffsetMs`), que se suma aquí.
     */
    fun follow(positionMs: Long) {
        this.positionMs = positionMs
        if (lines.isEmpty()) return
        val index = LrcParser.currentIndex(lines, positionMs + (song?.lyricsOffsetMs ?: 0L))
        if (adapter.setCurrentLine(index) && index >= 0) {
            // Caben 5 filas: la actual va en la posición 2 (una fila encima, tres debajo). El
            // offset es la altura de una fila (la de un hijo ya medido; si aún no hay, 1/5 de la caja).
            val rowHeight = box.getChildAt(0)?.height?.takeIf { it > 0 } ?: (box.height / 5)
            layoutManager.scrollToPositionWithOffset(index, rowHeight)
        }
    }

    /**
     * Pasa a la letra de [newSong]. Con otra canción, o con la letra cambiada, se vuelve siempre a la
     * original y se descarta lo que se estuviera convirtiendo; si solo ha cambiado otro dato (el
     * desplazamiento, la carátula...), se deja lo que se esté viendo.
     */
    private fun show(newSong: Song?) {
        val old = song
        song = newSong
        if (old?.id == newSong?.id && old?.lyrics == newSong?.lyrics && old?.language == newSong?.language) {
            if (old?.lyricsOffsetMs != newSong?.lyricsOffsetMs) follow(positionMs)
            return
        }
        // La posición guardada es la de la canción anterior; la de esta llega enseguida.
        if (old?.id != newSong?.id) positionMs = 0L
        version++
        translation.discard()
        romanization.discard()
        lines = newSong?.lyrics?.takeIf { it.isNotBlank() }?.let { LrcParser.parse(it) } ?: emptyList()
        showOriginal()
        updateTranslateButton()
        updateRomanizeButton()
    }

    /** Las filas de la letra original: una por línea si está sincronizada; si no, una con todo el texto,
     *  o ninguna si no hay letra (la busca sola [LyricsAutoFetcher]). */
    private fun originalRows(): List<String> =
        if (lines.isNotEmpty()) lines.map { it.text }
        else listOfNotNull(song?.lyrics?.takeIf { it.isNotBlank() })

    /** Con el modo hermético la letra no se busca sola: se dice cómo ponerla. */
    private fun missingLyricsHint(): String? =
        if (song != null && HermeticModePreferences.isOn) fragment.getString(R.string.ipod_lyrics_hermetic_hint)
        else null

    /** Pinta [rows] y vuelve a resaltar la línea que toca: en pausa nadie más llamaría a [follow]. */
    private fun submit(rows: List<String>) {
        adapter.submit(rows, synced = lines.isNotEmpty())
        follow(positionMs)
    }

    private fun showOriginal() {
        submit(originalRows().ifEmpty { listOfNotNull(missingLyricsHint()) })
        translated = false
        setStep(0)
    }

    /** El glifo es lo que hará el próximo toque; tras el último paso, el del primero (ese toque vuelve a
     *  la letra original, que es el estado inicial). */
    private fun setStep(value: Int) {
        step = value
        val next = steps.getOrNull(step) ?: steps.firstOrNull()
        if (next != null) btnRomanize.text = LyricsRomanizer.glyph(next)
    }

    private fun translate() {
        val song = song ?: return
        if (translation.isWorking) return
        if (translated) {
            showOriginal()
            return
        }
        val rows = originalRows().ifEmpty { return }
        translation.start(
            song, rows, timesMs(), Locale.getDefault().language,
            convert = { LyricsTranslator.translate(rows) }
        ) { result ->
            romanization.discard()
            submit(result)
            translated = true
            setStep(0)
        }
    }

    /** Cada toque pinta el siguiente paso (kana o pinyin, romaji...) y, tras el último, la letra original. */
    private fun romanize() {
        val song = song ?: return
        if (steps.isEmpty() || romanization.isWorking) return
        val target = steps.getOrNull(step)
        if (target == null) {
            showOriginal()
            return
        }
        val rows = originalRows().ifEmpty { return }
        val next = step + 1
        romanization.start(
            song, rows, timesMs(), LyricsCache.suffixFor(target),
            convert = {
                // Kana y pinyin fijan su idioma de origen dentro de convert.
                val source = if (target == LyricsRomanizer.Target.LATIN) {
                    LyricsRomanizer.resolveSourceLanguage(song.language, song.lyrics.orEmpty())
                } else null
                LyricsRomanizer.convert(rows, target, source)
            }
        ) { result ->
            submit(result)
            translated = false
            setStep(next)
        }
    }

    private fun timesMs(): List<Long>? = lines.takeIf { it.isNotEmpty() }?.map { it.timeMs }

    /**
     * El botón de traducir solo se ve si la letra no está en el idioma del sistema. NO se mira
     * [Song.language], que puede estar vacío en una letra recién puesta: se detecta en vivo sobre el
     * propio texto. Salvo con el modo hermético, que no puede detectarlo: entonces es lo único que hay.
     */
    private fun updateTranslateButton() {
        val lyrics = song?.lyrics?.takeIf { it.isNotBlank() }
        if (lyrics == null) {
            btnTranslate.isVisible = false
            return
        }
        if (!LanguageDetector.isAvailable) {
            showTranslateButton(song?.language?.let(LanguageDetector::tagFromName))
            return
        }
        val current = version
        LanguageDetector.detectTag(lyrics) { if (current == version) showTranslateButton(it) }
    }

    private fun showTranslateButton(lyricsTag: String?) {
        val language = lyricsTag?.let { Locale.forLanguageTag(it).language }
        btnTranslate.isVisible = !language.isNullOrEmpty() && language != Locale.getDefault().language
    }

    /**
     * El botón de romanizar solo se ve si hay algún paso. Es asíncrono (una letra de solo hanzi puede
     * necesitar ML Kit para saber si es japonés o chino), así que mientras tanto se oculta.
     */
    private fun updateRomanizeButton() {
        steps = emptyList()
        btnRomanize.isVisible = false
        val song = song ?: return
        val lyrics = song.lyrics?.takeIf { it.isNotBlank() } ?: return
        val current = version
        scope.launch {
            val found = LyricsRomanizer.stepsFor(LyricsRomanizer.songScriptLanguage(song.language, lyrics), lyrics)
            if (current != version) return@launch
            steps = found
            setStep(0)
            btnRomanize.isVisible = found.isNotEmpty()
        }
    }

    /** El mismo buscador de lrclib.net que la lupa del editor de metadatos, para corregir lo que haya
     *  puesto la búsqueda automática o ponerla a mano si no encontró nada. Con el modo hermético no se
     *  puede buscar, así que se escribe directamente en el editor. */
    private fun openSearch() {
        val song = player.currentSong.value ?: return
        if (HermeticModePreferences.isOn) {
            SongActions.editMetadata(fragment.childFragmentManager, listOf(song), focusLyrics = true)
            return
        }
        LyricsSuggestionsDialogFragment
            .newInstance(song.title, song.knownArtist(fragment.requireContext()).orEmpty(), song.duration)
            .show(fragment.childFragmentManager, "lyrics_suggestions")
    }

    private fun setAccent(accent: Int) {
        adapter.setAccent(accent)
        searchProgress.indeterminateTintList = ColorStateList.valueOf(accent)
    }
}
