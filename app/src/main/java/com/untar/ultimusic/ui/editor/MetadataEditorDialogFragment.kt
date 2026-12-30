package com.untar.ultimusic.ui.editor

import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.core.widget.NestedScrollView
import androidx.core.widget.addTextChangedListener
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import coil.load
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import com.google.android.material.textfield.TextInputLayout
import com.untar.ultimusic.R
import com.untar.ultimusic.data.LyricsAutoFetcher
import com.untar.ultimusic.data.remote.GeniusTokenStore
import com.untar.ultimusic.helpers.text.YouTubeUrl
import com.untar.ultimusic.helpers.views.AccentTint
import com.untar.ultimusic.helpers.views.Keyboard
import com.untar.ultimusic.model.Song
import com.untar.ultimusic.model.SongAlbumEntry
import com.untar.ultimusic.model.SuggestionKind
import com.untar.ultimusic.ui.common.ValueRuler
import com.untar.ultimusic.ui.player.VideoPickerDialogFragment
import com.untar.ultimusic.util.ArtistSplitter
import com.untar.ultimusic.util.CoverArt
import com.untar.ultimusic.util.CoverLoader
import com.untar.ultimusic.util.LanguageDetector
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
 * [addAlbumGroup]) duplica ese grupo de campos para el siguiente. Lo que se escribe aquí se guarda
 * en Room, de modo que persiste aunque se cierre la aplicación y el escaneo del disco no lo pisa.
 *
 * Se abre siempre igual, ocupando toda la pantalla, sea cual sea el sitio desde el que se lanza
 * (Canciones, una ficha de álbum/artista, el buscador o el iPod).
 */
class MetadataEditorDialogFragment : EditorDialogFragment(R.layout.dialog_metadata_editor) {

    private val viewModel: MetadataEditorViewModel by viewModels()
    override val isSaving get() = viewModel.isSaving

    private var editorScrollAnimator: android.animation.ValueAnimator? = null

    /**
     * Ids de las canciones que se están editando, en el orden en que llegaron (ver [newInstance]).
     * Casi siempre una sola; más de una es una edición múltiple (selección en la pestaña
     * Canciones, ver [com.untar.ultimusic.helpers.songs.SongMenu.showForSelection]).
     */
    private val songIds: LongArray by lazy { requireArguments().getLongArray(ARG_SONG_IDS) ?: LongArray(0) }
    private val isMultiEdit: Boolean get() = songIds.size > 1

    /**
     * Campos que el usuario ha tocado de verdad en esta sesión (solo importa en edición múltiple,
     * ver [buildEditedFields]): un campo que se quede en "Varios valores" sin que nadie lo escriba
     * NO se aplica a ninguna canción, cada una conserva lo suyo (ver
     * [com.untar.ultimusic.ui.editor.MetadataEditorViewModel.saveMulti]).
     */
    private val touchedFields = mutableSetOf<EditText>()

    /**
     * Campos que AHORA MISMO muestran "Varios valores" como CONTENIDO (no como hint: ver el
     * javadoc de [fillMultiField] sobre por qué) en gris, a la espera de que el usuario los toque.
     * En cuanto eso pasa (ver [restoreFieldColor]) se quitan de aquí y su texto vuelve al color
     * normal -y, si fue por foco, se vacían del todo para que se pueda escribir un valor real sin
     * tener que borrar "Varios valores" a mano primero.
     */
    private val placeholderFields = mutableSetOf<EditText>()

    /** Color de texto original de cada campo (el de su XML/tema), para devolvérselo al salir de
     *  "Varios valores" (ver [placeholderFields]/[restoreFieldColor]). */
    private val originalTextColors = mutableMapOf<EditText, ColorStateList?>()

    /** Últimos títulos de álbum conocidos (ver [viewModel.albumTitles]), para poder ofrecerlos en el
     *  desplegable de un grupo de álbum recién creado sin esperar a la siguiente emisión del flujo. */
    private var albumTitleSuggestions: List<String> = emptyList()

    private lateinit var albumGroupsContainer: LinearLayout
    private lateinit var linkAddAlbum: TextView

    /** Vistas de un grupo de álbum "extra" (más allá del principal, que usa los campos fijos
     *  [inputAlbum]/[inputDiscNumber]/[inputTrackNumber]): uno por cada "+ Añadir otro álbum"
     *  pulsado, o ya reconstruidos al abrir una canción que estuviera en más de un álbum (ver
     *  [fillForm]). */
    private data class AlbumGroupViews(
        val root: View,
        val album: MaterialAutoCompleteTextView,
        val discNumber: EditText,
        val trackNumber: EditText
    )

    private val extraAlbumGroups = mutableListOf<AlbumGroupViews>()

    /** Se activa mientras se sincronizan entre sí cada regla de desplazamiento y su caja de texto
     * (ver [setupOffsetControls]: vale tanto para vídeo como para letra), para que ese repintado
     * no se confunda con un cambio del usuario y entre en bucle (mismo patrón que
     * `IPodDialogFragment.openVideoSettings` usaba antes de mudarse aquí). */
    private var updatingOffsetUi = false

    private lateinit var inputAlbum: MaterialAutoCompleteTextView
    private lateinit var inputProducers: MaterialAutoCompleteTextView
    private lateinit var inputLyrics: EditText
    private lateinit var btnClearLyrics: ImageButton
    private lateinit var lyricsOffsetRuler: ValueRuler
    private lateinit var lyricsOffsetValue: EditText
    private lateinit var inputLanguage: EditText
    private lateinit var inputComment: EditText
    private lateinit var inputVideoUrl: EditText
    private lateinit var btnClearVideoUrl: ImageButton
    private lateinit var linkVideoUrl: TextView
    private lateinit var offsetRuler: ValueRuler
    private lateinit var offsetValue: EditText
    private lateinit var inputTrackNumber: EditText
    private lateinit var inputDiscNumber: EditText
    private lateinit var inputOgTitle: EditText
    private lateinit var inputOgArtist: EditText
    private lateinit var inputOgYear: EditText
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
        // En edición múltiple, el título dice cuántas canciones hay detrás; en el caso normal (una
        // sola) se deja el fijo de siempre, tal cual lo trae el XML.
        if (isMultiEdit) {
            view.findViewById<MaterialToolbar>(R.id.editorToolbar).title =
                getString(R.string.metadata_editor_title_multi, songIds.size)
        }

        // Al enfocar cualquier campo/elemento del editor, se desplaza para dejarlo centrado en la
        // pantalla. Se espera un poco para que el teclado ya haya redimensionado el área visible;
        // si no, se centraría respecto a una altura que luego cambia.
        val editorScroll = view.findViewById<NestedScrollView>(R.id.editorScroll)
        val focusListener = ViewTreeObserver.OnGlobalFocusChangeListener { _, newFocus ->
            if (newFocus == null || newFocus === editorScroll) return@OnGlobalFocusChangeListener
            var inside = false
            var p = newFocus.parent
            while (p != null) {
                if (p === editorScroll) { inside = true; break }
                p = p.parent
            }
            if (!inside) return@OnGlobalFocusChangeListener
            // Se centra respecto al centro FÍSICO de la pantalla (no del área visible tras el
            // teclado): queda un poco por encima del teclado y no hace falta esperar a que este
            // redimensione nada. Animación con ease out.
            val loc = IntArray(2)
            newFocus.getLocationOnScreen(loc)
            val delta = loc[1] + newFocus.height / 2 - resources.displayMetrics.heightPixels / 2
            val from = editorScroll.scrollY
            val to = (from + delta).coerceAtLeast(0)
            if (to == from) return@OnGlobalFocusChangeListener
            editorScrollAnimator?.cancel()
            editorScrollAnimator = android.animation.ValueAnimator.ofInt(from, to).apply {
                duration = 300
                interpolator = android.view.animation.DecelerateInterpolator()
                addUpdateListener { editorScroll.scrollTo(0, it.animatedValue as Int) }
                start()
            }
        }
        view.viewTreeObserver.addOnGlobalFocusChangeListener(focusListener)
        viewLifecycleOwner.lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
            override fun onDestroy(owner: androidx.lifecycle.LifecycleOwner) {
                if (view.viewTreeObserver.isAlive) view.viewTreeObserver.removeOnGlobalFocusChangeListener(focusListener)
            }
        })

        bindViews(view)

        // Dos reglas idénticas en funcionamiento (ver [setupOffsetControls]): la del vídeo
        // ([offsetRuler]) y la de la letra ([lyricsOffsetRuler], justo debajo del campo de letra).
        setupOffsetControls(offsetRuler, offsetValue)
        setupOffsetControls(lyricsOffsetRuler, lyricsOffsetValue)

        // "Varios valores" (edición múltiple, ver [fillMultiField]) se pone como CONTENIDO en gris,
        // no como hint: así la etiqueta de arriba ("Título", "Álbum"...) se queda fija y en pequeño
        // -como si el campo ya tuviera algo escrito, que es justo el caso- y el usuario sabe en todo
        // momento qué campo es cada uno. offsetValue/lyricsOffsetValue quedan fuera: ya tienen su
        // propio listener de foco (ver [setupOffsetControls]) y no llevan esa etiqueta de todos
        // modos. En cuanto se enfoca un campo con "Varios valores" puesto, se vacía solo para poder
        // escribir sin tener que borrarlo a mano.
        val placeholderCapableFields = editTexts.filterNot { it === offsetValue || it === lyricsOffsetValue }
        placeholderCapableFields.forEach { field -> originalTextColors[field] = field.textColors }
        placeholderCapableFields.forEach { field ->
            field.setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus && field in placeholderFields) {
                    restoreFieldColor(field)
                    // Envuelto en isFillingForm: vaciar el campo al ENFOCARLO no es "tocarlo" de
                    // verdad -el usuario puede entrar y salir sin escribir nada-, así que no debe
                    // marcarlo como sucio (ver el TextWatcher genérico de arriba). Solo cuenta como
                    // tocado en cuanto escribe algo de verdad, que dispara ese mismo TextWatcher
                    // con isFillingForm ya de vuelta a false.
                    isFillingForm = true
                    if (field is MaterialAutoCompleteTextView) field.setText("", false) else field.setText("")
                    isFillingForm = false
                }
            }
        }

        // El autorrelleno busca en iTunes/Genius por el título y artista de UNA canción: no tiene
        // sentido en edición múltiple (¿de cuál de las seleccionadas?), así que se esconde entero.
        if (isMultiEdit) fabAutofill.visibility = View.GONE

        // "+ Añadir otro álbum" tampoco tiene sentido en edición múltiple: cada canción seleccionada
        // conserva sus álbumes adicionales tal cual (ver Song.mergeUnedited), sin que el formulario
        // los toque -mismo motivo que el autorrelleno de arriba, ¿a cuál de las seleccionadas se le
        // añadiría?-.
        if (isMultiEdit) {
            linkAddAlbum.visibility = View.GONE
        } else {
            linkAddAlbum.setOnClickListener {
                addAlbumGroup()
                markDirty()
            }
        }

        btnRemoveCover.setOnClickListener {
            pickedImage = null
            removeCover = true
            cover.load(
                CoverArt.cover(requireContext(), com.untar.ultimusic.util.CoverRef(CoverArt.NO_COVER)),
                CoverLoader.get(requireContext())
            )
            markDirty()
        }

        // El campo no se escribe a mano: se pulsa y abre el mismo buscador de YouTube que usa el
        // iPod (ver [VideoPickerDialogFragment]); al elegir un vídeo se rellena con su enlace.
        // Ya se puede escribir a mano; la lupa es la que abre el buscador.
        view.findViewById<View>(R.id.btnSearchVideoUrl).setOnClickListener { openVideoPicker() }
        childFragmentManager.setFragmentResultListener(
            VideoPickerDialogFragment.RESULT_KEY,
            viewLifecycleOwner
        ) { _, bundle ->
            val videoId = bundle.getString(VideoPickerDialogFragment.RESULT_VIDEO_ID)
            if (videoId != null) {
                // Antes del setText: si el campo llevaba "Varios valores" puesto, así el color
                // vuelve al normal ANTES de escribir el enlace de verdad (ver [restoreFieldColor]).
                restoreFieldColor(inputVideoUrl)
                inputVideoUrl.setText(YouTubeUrl.watchUrl(videoId))
            }
        }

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

        // Papelera para vaciar letra y URL del vídeo: al no ser campos que se escriban a mano
        // (se pulsan y abren un buscador), tocarlos otra vez no sirve para borrarlos. Va en un
        // ImageButton aparte -no el icono final de TextInputLayout- para poder clavarla en la
        // esquina de ARRIBA en vez de centrada en todo el alto de la caja (ver el FrameLayout que
        // envuelve a cada campo en el XML). Solo se ve mientras el campo tiene algo que borrar -y
        // "Varios valores" (edición múltiple, ver [showPlaceholderText]) NO cuenta como algo: no es
        // un valor de verdad, así que mientras esté puesto la papelera se queda escondida.
        listOf(btnClearLyrics to inputLyrics, btnClearVideoUrl to inputVideoUrl).forEach { (button, field) ->
            button.isVisible = field.text?.isNotEmpty() == true && field !in placeholderFields
            button.setOnClickListener {
                restoreFieldColor(field)
                field.setText("")
            }
            field.addTextChangedListener {
                button.isVisible = it?.isNotEmpty() == true && field !in placeholderFields
            }
        }

        // Enlace "Abrir" bajo el campo de vídeo: solo aparece con una URL de YouTube reconocible
        // dentro (ver YouTubeUrl.videoId), no con cualquier texto no vacío. En la práctica el campo
        // solo se rellena desde el buscador de VideoPickerDialogFragment, así que siempre lo será,
        // pero comprobarlo de verdad evita un enlace roto si ese contrato cambiase.
        val updateVideoUrlLink = {
            linkVideoUrl.isVisible = YouTubeUrl.videoId(inputVideoUrl.text?.toString()) != null
        }
        updateVideoUrlLink()
        inputVideoUrl.addTextChangedListener { updateVideoUrlLink() }
        linkVideoUrl.setOnClickListener {
            val url = inputVideoUrl.text?.toString().orEmpty()
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        }

        // Igual que el campo de vídeo: no se escribe a mano, se pulsa y abre el buscador de
        // lrclib.net (ver [LyricsSuggestionsDialogFragment]); al elegir una letra se rellena con
        // ella. Es la ÚNICA forma de poner letra a una canción.
        view.findViewById<View>(R.id.btnSearchLyrics).setOnClickListener { openLyricsPicker() }

        // La letra hace scroll por dentro (maxLines): sin esto el ScrollView del editor se queda el
        // gesto y la caja nunca se desplaza. Solo se lo pedimos al padre si la caja puede moverse.
        inputLyrics.setOnTouchListener { v, event ->
            if (v.canScrollVertically(1) || v.canScrollVertically(-1)) {
                v.parent.requestDisallowInterceptTouchEvent(true)
                if (event.action == MotionEvent.ACTION_UP || event.action == MotionEvent.ACTION_CANCEL) {
                    v.parent.requestDisallowInterceptTouchEvent(false)
                }
            }
            false
        }
        childFragmentManager.setFragmentResultListener(
            LyricsSuggestionsDialogFragment.RESULT_KEY,
            viewLifecycleOwner
        ) { _, bundle ->
            val lyrics = bundle.getString(LyricsSuggestionsDialogFragment.RESULT_LYRICS)
            if (lyrics != null) {
                restoreFieldColor(inputLyrics)
                inputLyrics.setText(lyrics)
            }
        }

        // El campo "Idioma" se autorrellena deduciéndolo de la letra cada vez que esta cambia,
        // tanto al elegirla en el buscador como al vaciarla con la papelera, pero el usuario puede
        // sobrescribirlo a mano después. Durante el volcado inicial (isFillingForm) NO se recalcula:
        // se respeta el idioma que ya traía guardado la canción.
        inputLyrics.doAfterTextChanged { text ->
            if (!isFillingForm) updateLanguageFromLyrics(text?.toString())
        }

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
                        albumTitleSuggestions = titles
                        setSuggestions(inputAlbum, titles)
                        extraAlbumGroups.forEach { setSuggestions(it.album, titles) }
                    }
                }
                launch {
                    viewModel.producerNames.collect { names -> setSuggestions(inputProducers, names) }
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
                            // Ya se han aplicado (los que se tocaran): un guardado posterior sin
                            // tocar nada más no debe repetirlos.
                            touchedFields.clear()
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
        offsetRuler.accentColor = accent
        lyricsOffsetRuler.accentColor = accent
        AccentTint.background(view, R.id.btnRemoveCover, accent)
        AccentTint.contentOnAccent(btnRemoveCover, accent)
        // linkVideoUrl (texto e icono) no lleva el acento: ver su comentario en el
        // XML, tinte fijo puesto ya en el propio layout.
        linkAddAlbum.setTextColor(accent)
    }

    /** Solo importa en edición múltiple (ver [buildEditedFields]), pero no cuesta nada llevar la cuenta
     *  siempre: es la única forma de distinguir "el usuario ha escrito exactamente lo mismo que ya
     *  había" de "no ha tocado este campo". */
    override fun onFieldEdited(field: EditText) {
        super.onFieldEdited(field)
        touchedFields.add(field)
    }

    override fun onSaved() {
        super.onSaved()
        removeCover = false
    }

    /**
     * Añade un grupo de álbum al final de [albumGroupsContainer]: vacío al tocar
     * "+ Añadir otro álbum", o ya relleno con [prefill] al reconstruir los álbumes adicionales de una
     * canción que ya estuviera en más de uno (ver [fillForm]). Sus campos se enganchan a los mismos
     * mecanismos que si hubieran estado en el XML desde el principio: color dinámico ([styleTextField]/
     * [styleEditTextHandles], aplicados YA con el acento actual, sin esperar al próximo cambio de
     * canción), seguimiento de "sucio" ([addFields]) y sugerencias de álbum
     * ([albumTitleSuggestions]).
     *
     * No hace falta más -no hay "Varios valores" que gestionar aquí (ver [placeholderFields]): estos
     * grupos solo existen en edición de UNA sola canción, [isMultiEdit] los esconde por completo-.
     */
    private fun addAlbumGroup(prefill: SongAlbumEntry? = null) {
        val root = LayoutInflater.from(requireContext())
            .inflate(R.layout.item_editor_album_group, albumGroupsContainer, false)
        val albumLayout = root.findViewById<TextInputLayout>(R.id.groupLayoutAlbum)
        val albumInput = root.findViewById<MaterialAutoCompleteTextView>(R.id.groupInputAlbum)
        val discLayout = root.findViewById<TextInputLayout>(R.id.groupLayoutDiscNumber)
        val discInput = root.findViewById<EditText>(R.id.groupInputDiscNumber)
        val trackLayout = root.findViewById<TextInputLayout>(R.id.groupLayoutTrackNumber)
        val trackInput = root.findViewById<EditText>(R.id.groupInputTrackNumber)
        val removeButton = root.findViewById<ImageButton>(R.id.btnRemoveAlbumGroup)

        if (prefill != null) {
            albumInput.setText(prefill.album.title, false)
            discInput.setText(prefill.discNumber?.toString().orEmpty())
            trackInput.setText(prefill.trackNumber?.toString().orEmpty())
        }
        setSuggestions(albumInput, albumTitleSuggestions)

        val group = AlbumGroupViews(root, albumInput, discInput, trackInput)
        extraAlbumGroups.add(group)
        albumGroupsContainer.addView(root)

        val layouts = listOf(albumLayout, discLayout, trackLayout)
        val fields = listOf(albumInput, discInput, trackInput)
        addFields(layouts, fields)
        layouts.forEach { styleTextField(it, accentColor) }
        fields.forEach { styleEditTextHandles(it, accentColor) }

        removeButton.setOnClickListener {
            extraAlbumGroups.remove(group)
            albumGroupsContainer.removeView(root)
            textFields.removeAll(layouts)
            editTexts.removeAll(fields)
            markDirty()
        }
    }

    private fun bindViews(view: View) {
        btnRemoveCover = view.findViewById(R.id.btnRemoveCover)
        inputAlbum = view.findViewById(R.id.inputAlbum)
        inputProducers = view.findViewById(R.id.inputProducers)
        inputLyrics = view.findViewById(R.id.inputLyrics)
        btnClearLyrics = view.findViewById(R.id.btnClearLyrics)
        lyricsOffsetRuler = view.findViewById(R.id.lyricsOffsetRuler)
        lyricsOffsetValue = view.findViewById(R.id.lyricsOffsetValue)
        inputLanguage = view.findViewById(R.id.inputLanguage)
        inputComment = view.findViewById(R.id.inputComment)
        inputVideoUrl = view.findViewById(R.id.inputVideoUrl)
        btnClearVideoUrl = view.findViewById(R.id.btnClearVideoUrl)
        linkVideoUrl = view.findViewById(R.id.linkVideoUrl)
        offsetRuler = view.findViewById(R.id.offsetRuler)
        offsetValue = view.findViewById(R.id.offsetValue)
        inputTrackNumber = view.findViewById(R.id.inputTrackNumber)
        inputDiscNumber = view.findViewById(R.id.inputDiscNumber)
        albumGroupsContainer = view.findViewById(R.id.albumGroupsContainer)
        linkAddAlbum = view.findViewById(R.id.linkAddAlbum)
        inputOgTitle = view.findViewById(R.id.inputOgTitle)
        inputOgArtist = view.findViewById(R.id.inputOgArtist)
        inputOgYear = view.findViewById(R.id.inputOgYear)
    }

    /**
     * Engancha [ruler] y [value] entre sí y con [markDirty], para que se comporten como una sola
     * regla de desplazamiento: la usan tanto [offsetRuler]/[offsetValue] (vídeo) como
     * [lyricsOffsetRuler]/[lyricsOffsetValue] (letra), que solo difieren en a qué campo de la
     * canción acaban escribiendo (ver [save]).
     *
     * La regla trabaja en "muescas" de [OFFSET_STEP_MS]: cada unidad suya son 100 ms de
     * desplazamiento real, no 1 ms. Con 1 ms por unidad, la separación fija entre marcas de
     * [ValueRuler] (ver su cabecera) obligaría a arrastrar metros para cambios de unos pocos
     * cientos de milisegundos, que es el caso normal de una desincronización.
     */
    private fun setupOffsetControls(ruler: ValueRuler, value: EditText) {
        ruler.minValue = -OFFSET_MAX_MS / OFFSET_STEP_MS
        ruler.maxValue = OFFSET_MAX_MS / OFFSET_STEP_MS
        ruler.onValueChanged = { notch ->
            if (!updatingOffsetUi) {
                showOffset(ruler, value, notch * OFFSET_STEP_MS)
                markDirty()
            }
        }
        // La caja admite cualquier milisegundo exacto escrito a mano; se refleja en la regla
        // cuadrando a la muesca de 100 ms más cercana (ver [showOffset] para el camino contrario).
        value.doAfterTextChanged { text ->
            if (updatingOffsetUi || isFillingForm) return@doAfterTextChanged
            val typed = text?.toString()?.toIntOrNull() ?: return@doAfterTextChanged
            updatingOffsetUi = true
            val notch = Math.round(typed / OFFSET_STEP_MS.toFloat())
            if (ruler.currentValue != notch) ruler.setValue(notch, notify = false)
            updatingOffsetUi = false
        }
        // Al pulsar "hecho" la caja se cuadra dentro del rango (por si quedó a medio escribir un
        // "-" o se pasó del tope) y se cierra el teclado, igual que SettingsDialogFragment.
        value.setOnEditorActionListener { _, _, _ ->
            showOffset(ruler, value, clampedOffsetOrZero(value))
            Keyboard.hide(value)
            value.clearFocus()
            true
        }
        value.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) showOffset(ruler, value, clampedOffsetOrZero(value))
        }
    }

    /**
     * Refleja [ms] en [ruler] y en [value] a la vez, cuadrando la regla a su muesca de
     * [OFFSET_STEP_MS] más cercana. [updatingOffsetUi] evita que este repintado se confunda
     * con un cambio del usuario (ver [setupOffsetControls]).
     */
    private fun showOffset(ruler: ValueRuler, value: EditText, ms: Int) {
        updatingOffsetUi = true
        val notch = Math.round(ms / OFFSET_STEP_MS.toFloat())
        if (ruler.currentValue != notch) ruler.setValue(notch, notify = false)
        if (value.text.toString() != ms.toString()) {
            value.setText(ms.toString())
            value.setSelection(value.text.length)
        }
        updatingOffsetUi = false
    }

    /** Lo escrito en [value], dentro del rango permitido; 0 si está vacío o a medio escribir. */
    private fun clampedOffsetOrZero(value: EditText): Int =
        value.text.toString().toIntOrNull()
            ?.coerceIn(-OFFSET_MAX_MS, OFFSET_MAX_MS) ?: 0

    /** Vuelca la canción en los campos. Solo la primera vez (ver [fillOnce]). */
    private fun fillForm(song: Song) {
        val filled = fillOnce {
            // Sin error(...): si Coil no encuentra carátula, deja el ImageView sin imagen y se ve el
            // mismo fondo cover_placeholder que en las listas de canciones/álbumes (item_song.xml,
            // item_album_card.xml...), en vez de estirar ese drawable como si fuera la foto en sí.
            if (pickedImage == null) {
                cover.load(CoverArt.cover(requireContext(), song), CoverLoader.get(requireContext()))
            }

            inputTitle.setText(song.title)
            // El segundo parámetro (`filter = false`) evita que rellenar el campo abra el desplegable.
            inputAlbum.setText(song.album?.title.orEmpty(), false)
            inputArtists.setText(song.artists.joinToString(ArtistSplitter.joiner()) { it.name }, false)
            inputProducers.setText(song.producers.joinToString(ArtistSplitter.joiner()) { it.name }, false)
            inputYear.setText(song.year?.toString().orEmpty())
            inputGenres.setText(song.genres.joinToString(ArtistSplitter.joiner()))
            inputTrackNumber.setText(song.trackNumber?.toString().orEmpty())
            inputDiscNumber.setText(song.discNumber?.toString().orEmpty())
            // El primero de song.albums ya está en los campos fijos de arriba (song.album/trackNumber/
            // discNumber, el principal); el resto ("+ Añadir otro álbum") se reconstruye aquí, uno por
            // cada álbum adicional que ya tuviera guardado.
            song.albums.drop(1).forEach { addAlbumGroup(it) }
            inputLyrics.setText(song.lyrics.orEmpty())
            inputLanguage.setText(LanguageDetector.localizedName(song.language).orEmpty())
            inputComment.setText(song.comment.orEmpty())
            inputVideoUrl.setText(song.videoUrl.orEmpty())
            showOffset(offsetRuler, offsetValue, song.videoOffsetMs.toInt())
            showOffset(lyricsOffsetRuler, lyricsOffsetValue, song.lyricsOffsetMs.toInt())
            inputOgTitle.setText(song.ogTitle.orEmpty())
            inputOgArtist.setText(song.ogArtist.orEmpty())
            inputOgYear.setText(song.ogYear?.toString().orEmpty())
        }
        if (filled) autoFillLyrics(song)
    }

    /**
     * Si la canción no tiene letra, la busca sola en lrclib.net ([LyricsAutoFetcher], la misma
     * búsqueda que al reproducirla) y la mete en el campo. NO se guarda hasta pulsar "Guardar", como
     * cualquier otro campo del formulario; si el usuario ya ha escrito algo en el campo mientras
     * tanto, no se le pisa. Al rellenarlo se dispara solo el TextWatcher que deduce el idioma.
     */
    private fun autoFillLyrics(song: Song) {
        if (!LyricsAutoFetcher.needsSearch(song)) return
        val search = LyricsAutoFetcher.search(requireContext(), song)
        viewLifecycleOwner.lifecycleScope.launch {
            val outcome = search.await() as? LyricsAutoFetcher.Outcome.Found ?: return@launch
            if (!LyricsAutoFetcher.hasLyrics(inputLyrics.text?.toString())) {
                restoreFieldColor(inputLyrics)
                inputLyrics.setText(outcome.lyrics)
            }
        }
    }

    /**
     * Igual que [fillForm] pero para varias canciones a la vez (ver [isMultiEdit]). Cada campo se
     * rellena con su valor común SOLO si las `songs` seleccionadas coinciden en él; si no, se deja
     * en blanco con el hint "Varios valores" (ver [fillMultiField]) y no se toca en el guardado
     * mientras el usuario no escriba nada de verdad ahí (ver [buildEditedFields]).
     */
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

            fillMultiField(inputTitle, songs.map { it.title })
            fillMultiField(inputAlbum, songs.map { it.album?.title.orEmpty() })
            fillMultiField(inputArtists, songs.map { it.artists.joinToString(ArtistSplitter.joiner()) { a -> a.name } })
            fillMultiField(inputProducers, songs.map { it.producers.joinToString(ArtistSplitter.joiner()) { p -> p.name } })
            fillMultiField(inputYear, songs.map { it.year?.toString().orEmpty() })
            fillMultiField(inputGenres, songs.map { it.genres.joinToString(ArtistSplitter.joiner()) })
            fillMultiField(inputTrackNumber, songs.map { it.trackNumber?.toString().orEmpty() })
            fillMultiField(inputDiscNumber, songs.map { it.discNumber?.toString().orEmpty() })
            fillMultiField(inputLyrics, songs.map { it.lyrics.orEmpty() })
            fillMultiField(inputLanguage, songs.map { LanguageDetector.localizedName(it.language).orEmpty() })
            fillMultiField(inputComment, songs.map { it.comment.orEmpty() })
            fillMultiField(inputVideoUrl, songs.map { it.videoUrl.orEmpty() })
            fillMultiOffset(offsetRuler, offsetValue, songs.map { it.videoOffsetMs })
            fillMultiOffset(lyricsOffsetRuler, lyricsOffsetValue, songs.map { it.lyricsOffsetMs })
            fillMultiField(inputOgTitle, songs.map { it.ogTitle.orEmpty() })
            fillMultiField(inputOgArtist, songs.map { it.ogArtist.orEmpty() })
            fillMultiField(inputOgYear, songs.map { it.ogYear?.toString().orEmpty() })
        }
    }

    /**
     * Rellena un campo de texto con su valor común entre todas las canciones seleccionadas, o
     * pone "Varios valores" como CONTENIDO (no como hint) si no coinciden -ver [showPlaceholderText]
     * sobre por qué-. `values` va en el mismo orden que las canciones, uno por una.
     */
    private fun fillMultiField(field: EditText, values: List<String>) {
        val allEqual = values.distinct().size <= 1
        if (allEqual) {
            val text = values.firstOrNull().orEmpty()
            if (field is MaterialAutoCompleteTextView) field.setText(text, false) else field.setText(text)
        } else {
            showPlaceholderText(field)
        }
    }

    /**
     * Igual que [fillMultiField] pero para una regla de desplazamiento (vídeo/letra): si todas las
     * canciones comparten el mismo desplazamiento se refleja tal cual; si no, se deja la regla y la
     * caja a 0 -sin texto de "Varios valores": estos dos campos van sueltos, sin la etiqueta de un
     * TextInputLayout al lado que pudiera confundirse con un valor real (ver [placeholderFields])-.
     * Arrastrar la regla o escribir un valor cuenta como tocar el campo igual que con cualquier
     * otro (ver el TextWatcher genérico que llena [touchedFields]).
     */
    private fun fillMultiOffset(ruler: ValueRuler, value: EditText, offsetsMs: List<Long>) {
        if (offsetsMs.distinct().size <= 1) {
            showOffset(ruler, value, offsetsMs.firstOrNull()?.toInt() ?: 0)
        } else {
            showOffset(ruler, value, 0)
            value.setText("")
        }
    }

    /**
     * Pone "Varios valores" como texto DE VERDAD (no como hint de [TextInputLayout]) en [field],
     * en gris, y lo marca en [placeholderFields] hasta que el usuario lo toque (ver el listener de
     * foco de [onViewCreated] y [restoreFieldColor]).
     *
     * Se hace así -y no con el hint- porque el hint de un TextInputLayout con Material vive en DOS
     * sitios a la vez (su propia etiqueta flotante y el del EditText que envuelve, ver
     * [com.google.android.material.textfield.TextInputLayout.editText]): cambiarlo en caliente deja
     * uno de los dos con el texto viejo y el otro con el nuevo, y los dos se acaban dibujando a la
     * vez, superpuestos. Poniendo el texto de verdad, la etiqueta de arriba ("Título", "Álbum"...)
     * se queda fija -como si el campo llevara algo escrito, que es justo el caso- y no hay
     * ambigüedad sobre qué campo es cada uno.
     */
    private fun showPlaceholderText(field: EditText) {
        val text = getString(R.string.editor_multiple_values)
        if (field is MaterialAutoCompleteTextView) field.setText(text, false) else field.setText(text)
        field.setTextColor(ContextCompat.getColor(requireContext(), R.color.um_on_surface_muted))
        placeholderFields.add(field)
    }

    /** Saca [field] de [placeholderFields] y le devuelve su color de texto normal (ver
     *  [originalTextColors]). Se llama al enfocarlo (ver [onViewCreated]) y también al rellenarlo
     *  con un valor de verdad desde fuera del teclado -letra o vídeo elegidos en su buscador, ver
     *  los `setFragmentResultListener` correspondientes-, que no pasan por el foco. */
    private fun restoreFieldColor(field: EditText) {
        if (!placeholderFields.remove(field)) return
        field.setTextColor(originalTextColors[field] ?: field.textColors)
    }

    /**
     * Qué campos ha tocado de verdad el usuario en esta sesión (ver [touchedFields]), en el mismo
     * orden que [EditedFields]. Solo se usa en edición múltiple (ver [saveMulti]).
     */
    private fun buildEditedFields(): EditedFields = EditedFields(
        title = inputTitle in touchedFields,
        album = inputAlbum in touchedFields,
        artists = inputArtists in touchedFields,
        producers = inputProducers in touchedFields,
        year = inputYear in touchedFields,
        genres = inputGenres in touchedFields,
        lyrics = inputLyrics in touchedFields,
        language = inputLanguage in touchedFields,
        comment = inputComment in touchedFields,
        videoUrl = inputVideoUrl in touchedFields,
        videoOffsetMs = offsetValue in touchedFields,
        lyricsOffsetMs = lyricsOffsetValue in touchedFields,
        trackNumber = inputTrackNumber in touchedFields,
        discNumber = inputDiscNumber in touchedFields,
        ogTitle = inputOgTitle in touchedFields,
        ogArtist = inputOgArtist in touchedFields,
        ogYear = inputOgYear in touchedFields
    )

    /**
     * Deduce el idioma a partir de [lyrics] con [LanguageDetector] y lo vuelca en [inputLanguage].
     * Letra vacía limpia el campo sin más (no hay de dónde deducir nada); si ML Kit no consigue
     * decidirse, también lo deja vacío en vez de dejar el idioma de una letra anterior.
     *
     * La detección es asíncrona: para cuando responde, la letra pudo haber cambiado otra vez (o el
     * editor pudo haberse cerrado), así que el resultado solo se aplica si [inputLyrics] sigue
     * teniendo exactamente el mismo texto que se mandó a analizar.
     */
    private fun updateLanguageFromLyrics(lyrics: String?) {
        val text = lyrics.orEmpty().trim()
        if (text.isEmpty()) {
            inputLanguage.setText("")
            return
        }
        LanguageDetector.detect(text) { language ->
            if (isAdded && inputLyrics.text.toString().trim() == text) {
                inputLanguage.setText(language.orEmpty())
            }
        }
    }

    /**
     * Abre el buscador de YouTube con "Título Artista" ya escrito, igual que hace el iPod (ver
     * [com.untar.ultimusic.ui.player.IPodNanoDialogFragment.searchQuery]). Se lee de los campos del
     * formulario, no de la canción cargada, para que la búsqueda tenga en cuenta lo que se esté
     * escribiendo aunque todavía no se haya guardado.
     */
    private fun openVideoPicker() {
        val title = inputTitle.text.toString().trim()
        val artist = inputArtists.splitValues().firstOrNull()
        val query = listOfNotNull(title.takeIf { it.isNotEmpty() }, artist).joinToString(" ")
        VideoPickerDialogFragment.newInstance(query).show(childFragmentManager, TAG_VIDEO_PICKER)
    }

    /** La primera vez pasa por [GeniusTokenDialogFragment]: el autorrelleno de canción usa Genius
     * para los productores, el remix y el videoclip, y ese token lo pone cada usuario (ver
     * [com.untar.ultimusic.data.remote.GeniusTokenStore] sobre por qué). La comprobación va después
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
     * [com.untar.ultimusic.data.remote.GeniusApi]), y llegan vacíos si no. La canción original (og*) y
     * el videoclip no forman parte de la sugerencia: Genius se equivocaba con demasiada frecuencia
     * rellenándolos, así que se quedan como campos de edición manual únicamente.
     */
    override fun fillFromSuggestion(bundle: Bundle) {
        super.fillFromSuggestion(bundle)

        val album = bundle.getString(MetadataSuggestionsDialogFragment.RESULT_ALBUM).orEmpty()
        if (album.isNotEmpty()) inputAlbum.setText(album, false)

        replaceValues(inputProducers, bundle.getString(MetadataSuggestionsDialogFragment.RESULT_PRODUCERS).orEmpty())
        fillNumber(inputTrackNumber, bundle, MetadataSuggestionsDialogFragment.RESULT_TRACK_NUMBER)
        fillNumber(inputDiscNumber, bundle, MetadataSuggestionsDialogFragment.RESULT_DISC_NUMBER)
    }

    override fun save() {
        val title = inputTitle.text.toString().trim()
        if (isMultiEdit) {
            // En edición múltiple, un título vacío solo es un problema si el usuario lo ha tocado
            // de verdad (y por tanto va a sobrescribir el de TODAS las seleccionadas): si lo dejó
            // en "Varios valores" sin tocarlo, no se toca y cada canción conserva el suyo.
            val edited = buildEditedFields()
            if (edited.title && title.isEmpty()) {
                toast(R.string.editor_title_required)
                return
            }
            viewModel.saveMulti(collectForm(title), edited, pickedImage, removeCover)
            return
        }

        if (title.isEmpty()) {
            toast(R.string.editor_title_required)
            return
        }
        viewModel.save(collectForm(title), pickedImage, removeCover)
    }

    /** Lo que hay AHORA MISMO en el formulario, ya limpio (recortado, vacíos a null, multivalor
     *  partido por comas). En edición múltiple, [buildEditedFields] dice cuáles de estos campos se
     *  aplican de verdad (ver [MetadataEditorViewModel.saveMulti]); en el caso normal se aplican
     *  todos, como siempre. */
    private fun collectForm(title: String): EditorForm = EditorForm(
        title = title,
        album = inputAlbum.textOrNull(),
        artists = inputArtists.splitValues(),
        producers = inputProducers.splitValues(),
        year = inputYear.intOrNull(),
        genres = inputGenres.splitValues(),
        lyrics = inputLyrics.textOrNull(),
        language = inputLanguage.textOrNull(),
        comment = inputComment.textOrNull(),
        videoUrl = inputVideoUrl.textOrNull(),
        videoOffsetMs = clampedOffsetOrZero(offsetValue).toLong(),
        lyricsOffsetMs = clampedOffsetOrZero(lyricsOffsetValue).toLong(),
        trackNumber = inputTrackNumber.intOrNull(),
        discNumber = inputDiscNumber.intOrNull(),
        ogTitle = inputOgTitle.textOrNull(),
        ogArtist = inputOgArtist.textOrNull(),
        ogYear = inputOgYear.intOrNull(),
        extraAlbums = extraAlbumGroups.map { group ->
            AlbumSlot(
                title = group.album.textOrNull(),
                trackNumber = group.trackNumber.intOrNull(),
                discNumber = group.discNumber.intOrNull()
            )
        }
    )

    companion object {
        private const val ARG_SONG_IDS = "songIds"
        private const val TAG_VIDEO_PICKER = "video_picker"
        private const val TAG_LYRICS_SUGGESTIONS = "lyrics_suggestions"

        /**
         * Tope del desplazamiento (vídeo/audio o letra/audio), en cada sentido. Como el del
         * amplificador de volumen sin límite, no está para proteger al usuario sino porque
         * [ValueRuler] necesita un máximo (ver su cabecera): 30 segundos son muchísimo más que
         * cualquier desincronización real, así que arrastrando no se llega nunca por accidente.
         *
         * `internal` (no `private`) porque `IPodDialogFragment` también lo necesita para su
         * propia regla de desplazamiento del modo vídeo.
         */
        internal const val OFFSET_MAX_MS = 30_000

        /** Cuántos milisegundos avanza cada regla de desplazamiento por cada muesca (ver
         * [showOffset]). `internal` por el mismo motivo que [OFFSET_MAX_MS]: `IPodDialogFragment`
         * también lo necesita para su propia regla de desplazamiento del modo vídeo. */
        internal const val OFFSET_STEP_MS = 100

        fun newInstance(songId: Long): MetadataEditorDialogFragment = newInstance(listOf(songId))

        /** Edición múltiple: una lista con más de un id abre el mismo editor con "Varios valores"
         *  en los campos que no coincidan (ver [isMultiEdit]/[fillFormMulti]). */
        fun newInstance(songIds: List<Long>): MetadataEditorDialogFragment =
            MetadataEditorDialogFragment().apply {
                arguments = Bundle().apply { putLongArray(ARG_SONG_IDS, songIds.toLongArray()) }
            }
    }
}
