package com.untar.ultimusic.ui.editor.metadataeditor

import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.ImageButton
import android.widget.TextView
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.core.widget.NestedScrollView
import androidx.core.widget.addTextChangedListener
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import coil.load
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.textfield.TextInputLayout
import com.untar.ultimusic.R
import com.untar.ultimusic.covers.CoverArt
import com.untar.ultimusic.covers.CoverLoader
import com.untar.ultimusic.covers.CoverRef
import com.untar.ultimusic.helpers.network.blockedByHermeticMode
import com.untar.ultimusic.helpers.text.YouTubeUrl
import com.untar.ultimusic.helpers.views.AccentTint
import com.untar.ultimusic.helpers.views.centerOnFocus
import com.untar.ultimusic.model.Song
import com.untar.ultimusic.model.SuggestionKind
import com.untar.ultimusic.services.android.openLink
import com.untar.ultimusic.services.genius.GeniusTokenStore
import com.untar.ultimusic.ui.editor.EditorDialogFragment
import com.untar.ultimusic.ui.editor.GeniusApiErrorDialogFragment
import com.untar.ultimusic.ui.editor.GeniusTokenDialogFragment
import com.untar.ultimusic.ui.editor.LyricsSuggestionsDialogFragment
import com.untar.ultimusic.ui.editor.MetadataEditorViewModel
import com.untar.ultimusic.ui.editor.MetadataSuggestionsDialogFragment
import com.untar.ultimusic.ui.editor.replaceValues
import com.untar.ultimusic.ui.editor.setSuggestions
import com.untar.ultimusic.ui.editor.splitValues
import com.untar.ultimusic.ui.ipod.VideoPickerDialogFragment
import kotlinx.coroutines.launch

/**
 * Editor de metadatos de una canción, a pantalla completa.
 *
 * Es un [DialogFragment] (no una Activity) por el mismo motivo que la ventana del iPod: así se abre
 * y se cierra sin salir de la pantalla principal y comparte el ciclo de vida del fragmento que lo
 * lanza. Lo que comparte con el editor de álbumes está en [EditorDialogFragment].
 *
 * Todos los campos están siempre visibles, agrupados bajo cabeceras ("Detalles", "Grabación
 * original") salvo el/los grupo(s) de álbum (título + disco + pista), que van sueltos justo debajo
 * de Productor(es): una canción puede estar en más de uno a la vez (N:M, ver
 * [com.untar.ultimusic.data.db.entities.SongAlbumCrossRef]), y "+ Añadir otro álbum" (ver
 * [AlbumGroups]) duplica ese grupo de campos para el siguiente. Lo que se escribe aquí se guarda
 * en Room, de modo que persiste aunque se cierre la aplicación y el escaneo del disco no lo pisa.
 *
 * Se abre siempre igual, ocupando toda la pantalla, sea cual sea el sitio desde el que se lanza
 * (Canciones, una ficha de álbum/artista, el buscador o el iPod).
 *
 * Aquí quedan los botones y los buscadores. Los campos en sí (rellenarlos y leerlos) son de [SongForm] y
 * lo propio de editar varias a la vez, de [MultiValueFields].
 */
class MetadataEditorDialogFragment : EditorDialogFragment(R.layout.dialog_metadata_editor) {

    private val viewModel: MetadataEditorViewModel by viewModels()
    override val isSaving get() = viewModel.isSaving

    /**
     * Ids de las canciones que se están editando, en el orden en que llegaron (ver [newInstance]).
     * Casi siempre una sola; más de una es una edición múltiple (selección en la pestaña
     * Canciones, ver [com.untar.ultimusic.helpers.songs.SongMenu.showForSelection]).
     */
    private val songIds: LongArray by lazy { requireArguments().getLongArray(ARG_SONG_IDS) ?: LongArray(0) }
    private val isMultiEdit: Boolean get() = songIds.size > 1

    private val multiValues = MultiValueFields(::fillFields)
    private lateinit var albumGroups: AlbumGroups
    private lateinit var form: SongForm
    private lateinit var lyrics: LyricsEditor

    private lateinit var linkAddAlbum: TextView
    private lateinit var btnRemoveCover: ImageButton

    /** El usuario ha pulsado la papelera: al guardar se quita la carátula (ver CoverArt.NO_COVER).
     *  Elegir una portada después lo cancela, y viceversa. */
    private var removeCover = false

    override fun onImagePicked(uri: Uri) {
        super.onImagePicked(uri)
        removeCover = false
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        viewModel.setSongIds(songIds.toList())
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        linkAddAlbum = view.findViewById(R.id.linkAddAlbum)
        btnRemoveCover = view.findViewById(R.id.btnRemoveCover)
        albumGroups = AlbumGroups(view.findViewById(R.id.albumGroupsContainer), ::onAlbumGroupAdded, ::onAlbumGroupRemoved)
        form = SongForm(view, albumGroups, multiValues)
        multiValues.watch(editTexts.filterNot { it in form.offsetFields })

        view.findViewById<NestedScrollView>(R.id.editorScroll).centerOnFocus(viewLifecycleOwner)
        setupForSongCount(view)
        setupRemoveCover()
        setupVideoUrl(view)
        setupGeniusDialogs()
        lyrics = LyricsEditor(this, view, form, multiValues, { isFillingForm }, ::openLyricsPicker)
        multiValues.setupClearButton(view.findViewById(R.id.btnClearLyrics), form.lyrics)
        multiValues.setupClearButton(view.findViewById(R.id.btnClearVideoUrl), form.videoUrl)
        observeState()
    }

    /** Lo que cambia entre editar una canción y editar varias. */
    private fun setupForSongCount(view: View) {
        if (!isMultiEdit) {
            linkAddAlbum.setOnClickListener {
                albumGroups.add()
                markDirty()
            }
            return
        }
        // El título dice cuántas canciones hay detrás; en el caso normal (una sola) se deja el fijo de
        // siempre, tal cual lo trae el XML.
        view.findViewById<MaterialToolbar>(R.id.editorToolbar).title =
            getString(R.string.metadata_editor_title_multi, songIds.size)
        // El autorrelleno busca en iTunes/Genius por el título y artista de UNA canción: no tiene
        // sentido en edición múltiple (¿de cuál de las seleccionadas?), así que se esconde entero.
        fabAutofill.visibility = View.GONE
        // "+ Añadir otro álbum" tampoco: cada canción seleccionada conserva sus álbumes adicionales tal
        // cual (ver Song.mergeUnedited), sin que el formulario los toque.
        linkAddAlbum.visibility = View.GONE
    }

    /** Los campos de un grupo de álbum nuevo se tiñen YA, sin esperar al próximo cambio de canción. */
    private fun onAlbumGroupAdded(layouts: List<TextInputLayout>, fields: List<EditText>) {
        addFields(layouts, fields)
        layouts.forEach { styleTextField(it, accentColor) }
        fields.forEach { styleEditTextHandles(it, accentColor) }
    }

    private fun onAlbumGroupRemoved(layouts: List<TextInputLayout>, fields: List<EditText>) {
        textFields.removeAll(layouts)
        editTexts.removeAll(fields)
        markDirty()
    }

    private fun setupRemoveCover() {
        btnRemoveCover.setOnClickListener {
            pickedImage = null
            removeCover = true
            cover.load(
                CoverArt.cover(requireContext(), CoverRef(CoverArt.NO_COVER)),
                CoverLoader.get(requireContext())
            )
            markDirty()
        }
    }

    private fun setupVideoUrl(view: View) {
        // El campo se puede escribir a mano; la lupa abre el mismo buscador de YouTube que usa el iPod
        // (ver [VideoPickerDialogFragment]) y al elegir un vídeo se rellena con su enlace.
        view.findViewById<View>(R.id.btnSearchVideoUrl).setOnClickListener { openVideoPicker() }
        childFragmentManager.setFragmentResultListener(
            VideoPickerDialogFragment.RESULT_KEY,
            viewLifecycleOwner
        ) { _, bundle ->
            val videoId = bundle.getString(VideoPickerDialogFragment.RESULT_VIDEO_ID)
            if (videoId != null) multiValues.write(form.videoUrl, YouTubeUrl.watchUrl(videoId))
        }

        // Enlace "Abrir" bajo el campo de vídeo: solo aparece con una URL de YouTube reconocible
        // dentro (ver YouTubeUrl.videoId), no con cualquier texto no vacío. En la práctica el campo
        // solo se rellena desde el buscador de VideoPickerDialogFragment, así que siempre lo será,
        // pero comprobarlo de verdad evita un enlace roto si ese contrato cambiase.
        val linkVideoUrl = view.findViewById<View>(R.id.linkVideoUrl)
        val updateVideoUrlLink = {
            linkVideoUrl.isVisible = YouTubeUrl.videoId(form.videoUrl.text?.toString()) != null
        }
        updateVideoUrlLink()
        form.videoUrl.addTextChangedListener { updateVideoUrlLink() }
        linkVideoUrl.setOnClickListener {
            requireContext().openLink(form.videoUrl.text?.toString().orEmpty())
        }
    }

    private fun setupGeniusDialogs() {
        // Fin del diálogo de configuración de Genius, por cualquiera de sus dos salidas: se abre el
        // autorrelleno que el usuario pidió al tocar la varita, para que no tenga que volver a
        // tocarla. Si lo configuró, con Genius; si lo rechazó, solo con iTunes (ver
        // GeniusTokenDialogFragment).
        childFragmentManager.setFragmentResultListener(
            GeniusTokenDialogFragment.RESULT_KEY,
            viewLifecycleOwner
        ) { _, bundle ->
            val configured = bundle.getBoolean(GeniusTokenDialogFragment.RESULT_CONFIGURED)
            val declined = bundle.getBoolean(GeniusTokenDialogFragment.RESULT_DECLINED)
            if (configured || declined) openMetadataSuggestions()
        }

        // "Error con la API de Genius" aceptado: se encadena el diálogo largo con las instrucciones
        // para sacar un API Client nuevo.
        childFragmentManager.setFragmentResultListener(
            GeniusApiErrorDialogFragment.RESULT_KEY,
            viewLifecycleOwner
        ) { _, bundle ->
            if (bundle.getBoolean(GeniusApiErrorDialogFragment.RESULT_ACKNOWLEDGED)) {
                GeniusTokenDialogFragment.newInstance()
                    .show(childFragmentManager, GeniusTokenDialogFragment.TAG)
            }
        }
    }

    private fun observeState() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.songs.collect { songs ->
                        if (songs.isEmpty()) return@collect
                        if (isMultiEdit) fillFormMulti(songs) else fillForm(songs.first())
                    }
                }
                launch {
                    viewModel.artistNames.collect { names -> setSuggestions(inputArtists, names) }
                }
                launch {
                    viewModel.albumTitles.collect { titles ->
                        setSuggestions(form.album, titles)
                        albumGroups.titles = titles
                    }
                }
                launch {
                    viewModel.producerNames.collect { names -> setSuggestions(form.producers, names) }
                }
                launch {
                    viewModel.saved.collect { result ->
                        if (result != null) {
                            onSaved()
                            // Si esta es la canción que suena, el reproductor la sustituye entera
                            // (letra, título, carátula...) al instante en vez de esperar a la
                            // siguiente reproducción.
                            playerViewModel.refreshSong(result.song)
                            viewModel.consumeSaved()
                        }
                    }
                }
                launch {
                    viewModel.savedMulti.collect { saved ->
                        if (saved != null) {
                            onSaved()
                            multiValues.clearTouched()
                            // Si la canción que suena está entre las editadas, el reproductor la
                            // sustituye entera al instante, igual que en el guardado de una sola.
                            val current = playerViewModel.currentSong.value
                            saved.firstOrNull { it.id == current?.id }?.let { playerViewModel.refreshSong(it) }
                            viewModel.consumeSavedMulti()
                        }
                    }
                }
            }
        }
    }

    override fun onAccentColor(view: View, accent: Int) {
        super.onAccentColor(view, accent)
        form.tint(accent)
        AccentTint.background(view, R.id.btnRemoveCover, accent)
        AccentTint.contentOnAccent(btnRemoveCover, accent)
        // linkVideoUrl (texto e icono) no lleva el acento: ver su comentario en el
        // XML, tinte fijo puesto ya en el propio layout.
        linkAddAlbum.setTextColor(accent)
    }

    /** Solo importa en edición múltiple (ver [SongForm.edited]), pero no cuesta nada llevar la cuenta
     *  siempre: es la única forma de distinguir "el usuario ha escrito exactamente lo mismo que ya
     *  había" de "no ha tocado este campo". */
    override fun onFieldEdited(field: EditText) {
        super.onFieldEdited(field)
        multiValues.touch(field)
    }

    override fun onSaved() {
        super.onSaved()
        removeCover = false
    }

    /** Vuelca la canción en los campos. Solo la primera vez (ver [fillOnce]). */
    private fun fillForm(song: Song) {
        val filled = fillOnce {
            // Sin error(...): si Coil no encuentra carátula, deja el ImageView sin imagen y se ve el
            // mismo fondo cover_placeholder que en las listas de canciones/álbumes (item_song.xml,
            // item_album_card.xml...), en vez de estirar ese drawable como si fuera la foto en sí.
            if (pickedImage == null) {
                cover.load(CoverArt.cover(requireContext(), song), CoverLoader.get(requireContext()))
            }
            form.fill(song)
        }
        if (!filled) return
        lyrics.autoFill(song)
        if (requireArguments().getBoolean(ARG_FOCUS_LYRICS)) lyrics.focus()
    }

    /** Igual que [fillForm] pero para varias canciones a la vez (ver [isMultiEdit]). */
    private fun fillFormMulti(songs: List<Song>) {
        fillOnce {
            // La carátula solo se muestra si TODAS coinciden en la misma (ver CoverArt.cover): si no,
            // se deja el ImageView sin imagen y se ve el fondo cover_placeholder, igual que cuando
            // fillForm no encuentra ninguna carátula para una sola canción.
            if (pickedImage == null) {
                val covers = songs.map { CoverArt.cover(requireContext(), it) }
                if (covers.all { it == covers.first() }) {
                    cover.load(covers.first(), CoverLoader.get(requireContext()))
                }
            }
            form.fill(songs)
        }
    }

    /**
     * Abre el buscador de YouTube con "Título Artista" ya escrito, igual que hace el iPod (ver
     * [com.untar.ultimusic.ui.ipod.IPodVideo.searchQuery]). Se lee de los campos del
     * formulario, no de la canción cargada, para que la búsqueda tenga en cuenta lo que se esté
     * escribiendo aunque todavía no se haya guardado.
     */
    private fun openVideoPicker() {
        if (requireContext().blockedByHermeticMode()) return
        val title = inputTitle.text.toString().trim()
        val artist = inputArtists.splitValues().firstOrNull()
        val query = listOfNotNull(title.takeIf { it.isNotEmpty() }, artist).joinToString(" ")
        VideoPickerDialogFragment.newInstance(query).show(childFragmentManager, TAG_VIDEO_PICKER)
    }

    /** La primera vez pasa por [GeniusTokenDialogFragment]: el autorrelleno de canción usa Genius
     * para los productores, el remix y el videoclip, y ese token lo pone cada usuario (ver
     * [com.untar.ultimusic.services.genius.GeniusTokenStore] sobre por qué). La comprobación va después
     * de la de los campos vacíos a propósito: no tiene sentido mandar a nadie a registrar un cliente
     * de API para una búsqueda que ni siquiera se podría lanzar. */
    override fun openMetadataSuggestions() {
        val (title, artist) = searchTerms(missing = R.string.autofill_missing_query_song) ?: return
        // Solo se ofrece si no hay token utilizable Y el usuario no lo ha rechazado ya: quien dijo
        // que no (o no puede completarlo, p. ej. estando baneado de Genius) usa el autorrelleno con
        // iTunes y no se le vuelve a insistir. Ver GeniusTokenStore.shouldOfferSetup.
        if (GeniusTokenStore.shouldOfferSetup) {
            GeniusTokenDialogFragment.newInstance()
                .show(childFragmentManager, GeniusTokenDialogFragment.TAG)
            return
        }
        MetadataSuggestionsDialogFragment.newInstance(SuggestionKind.SONG, title, artist)
            .show(childFragmentManager, TAG_SUGGESTIONS)
    }

    /** Busca letras en lrclib.net con lo que haya AHORA en título/artista, igual que
     * [openMetadataSuggestions]. */
    private fun openLyricsPicker() {
        if (requireContext().blockedByHermeticMode()) return
        val (title, artist) = searchTerms(missing = R.string.autofill_missing_query_song) ?: return
        // La duración se saca de la canción cargada (no del formulario: no es un campo editable) y
        // sirve para marcar los candidatos que sean de la misma grabación.
        LyricsSuggestionsDialogFragment.newInstance(title, artist, viewModel.song.value?.duration ?: 0L)
            .show(childFragmentManager, TAG_LYRICS_SUGGESTIONS)
    }

    override fun onSuggestionPicked(bundle: Bundle) {
        super.onSuggestionPicked(bundle)
        // Si por el camino Genius rechazó el token, el candidato elegido YA se ha aplicado (con
        // lo que dio iTunes) y solo después se avisa: la elección del usuario no se pierde por
        // un problema que no es suyo. GeniusApi ya ha borrado el token para entonces.
        if (bundle.getBoolean(MetadataSuggestionsDialogFragment.RESULT_GENIUS_TOKEN_INVALID)) {
            GeniusApiErrorDialogFragment.newInstance()
                .show(childFragmentManager, GeniusApiErrorDialogFragment.TAG)
        }
    }

    /**
     * El grueso viene de iTunes; los productores los aporta Genius cuando está configurado (ver
     * [com.untar.ultimusic.services.genius.GeniusApi]), y llegan vacíos si no. La canción original (og*) y
     * el videoclip no forman parte de la sugerencia: Genius se equivocaba con demasiada frecuencia
     * rellenándolos, así que se quedan como campos de edición manual únicamente.
     */
    override fun fillFromSuggestion(bundle: Bundle) {
        super.fillFromSuggestion(bundle)

        val album = bundle.getString(MetadataSuggestionsDialogFragment.RESULT_ALBUM).orEmpty()
        if (album.isNotEmpty()) form.album.setText(album, false)

        replaceValues(form.producers, bundle.getString(MetadataSuggestionsDialogFragment.RESULT_PRODUCERS).orEmpty())
        fillNumber(form.trackNumber, bundle, MetadataSuggestionsDialogFragment.RESULT_TRACK_NUMBER)
        fillNumber(form.discNumber, bundle, MetadataSuggestionsDialogFragment.RESULT_DISC_NUMBER)
    }

    override fun save() {
        val written = form.collect()
        val edited = form.edited()
        // En edición múltiple, un título vacío solo es un problema si el usuario lo ha tocado de verdad
        // (y por tanto va a sobrescribir el de TODAS las seleccionadas).
        if (written.title.isEmpty() && (!isMultiEdit || edited.title)) {
            toast(R.string.editor_title_required)
            return
        }
        if (isMultiEdit) viewModel.saveMulti(written, edited, pickedImage, removeCover)
        else viewModel.save(written, pickedImage, removeCover)
    }

    companion object {
        private const val ARG_SONG_IDS = "songIds"
        private const val ARG_FOCUS_LYRICS = "focusLyrics"
        private const val TAG_VIDEO_PICKER = "video_picker"
        private const val TAG_LYRICS_SUGGESTIONS = "lyrics_suggestions"

        fun newInstance(songId: Long): MetadataEditorDialogFragment = newInstance(listOf(songId))

        /** Edición múltiple: una lista con más de un id abre el mismo editor con "Varios valores"
         *  en los campos que no coincidan (ver [isMultiEdit]). */
        fun newInstance(songIds: List<Long>, focusLyrics: Boolean = false): MetadataEditorDialogFragment =
            MetadataEditorDialogFragment().apply {
                arguments = bundleOf(ARG_SONG_IDS to songIds.toLongArray(), ARG_FOCUS_LYRICS to focusLyrics)
            }
    }
}
