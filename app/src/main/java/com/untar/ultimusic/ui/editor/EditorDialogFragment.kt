package com.untar.ultimusic.ui.editor

import android.content.res.ColorStateList
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.Toast
import androidx.activity.ComponentDialog
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.CallSuper
import androidx.annotation.LayoutRes
import androidx.annotation.StringRes
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.DrawableCompat
import androidx.core.view.children
import androidx.core.widget.addTextChangedListener
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import coil.load
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import com.google.android.material.textfield.TextInputLayout
import com.untar.ultimusic.R
import com.untar.ultimusic.helpers.dialogs.ConfirmDialog
import com.untar.ultimusic.helpers.dialogs.FullScreenDialog
import com.untar.ultimusic.helpers.views.AccentTint
import com.untar.ultimusic.ui.PlayerViewModel
import com.untar.ultimusic.helpers.network.NetworkImage
import com.untar.ultimusic.helpers.network.blockedByHermeticMode
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Lo común a los dos editores a pantalla completa, el de canciones y el de álbumes: la barra con
 * "Guardar", el aviso de cambios sin guardar, la portada, los campos que tienen los dos (título,
 * artistas, año y géneros) y el autorrelleno.
 *
 * El layout de cada uno tiene que usar los mismos ids (`editorRoot`, `editorToolbar`, `editorCover`...).
 */
abstract class EditorDialogFragment(@LayoutRes private val layout: Int) : DialogFragment() {

    protected val playerViewModel: PlayerViewModel by activityViewModels()

    /** Si hay un guardado en marcha, ver [attemptCloseNow]. */
    protected abstract val isSaving: StateFlow<Boolean>

    protected abstract fun save()
    protected abstract fun openMetadataSuggestions()

    /** Imagen elegida en esta sesión de edición; no se copia a disco hasta que se guarda. */
    protected var pickedImage: Uri? = null

    /** El formulario solo se rellena con la primera emisión: si no, escribir sería imposible. */
    private var formLoaded = false

    private var isAppWriting = false

    /**
     * Si es la app quien está escribiendo los campos (ver [fillFields]), para que eso no se confunda con
     * un cambio del usuario. Antes de rellenar el formulario siempre lo es: al recrear la pantalla (girar
     * el móvil, por ejemplo) Android devuelve a cada campo el texto que tenía, y tomarlo por escrito
     * hacía que una edición múltiple guardase "Varios valores" en todas las canciones.
     */
    protected val isFillingForm: Boolean get() = isAppWriting || !formLoaded

    /** True en cuanto el usuario cambia algo (texto o portada). Controla si al intentar salir
     *  (flecha de la toolbar o "atrás") hace falta pedir confirmación, ver [attemptClose]. */
    private var isDirty = false

    protected var accentColor: Int = 0
        private set

    /** Los campos del formulario que siguen el color dinámico. Quien cree uno en caliente tiene que
     *  pasar por [addFields]. */
    protected val textFields = mutableListOf<TextInputLayout>()
    protected val editTexts = mutableListOf<EditText>()

    protected lateinit var cover: ImageView
    private lateinit var btnPickCover: ImageButton
    protected lateinit var fabAutofill: FloatingActionButton
    protected lateinit var inputTitle: EditText
    protected lateinit var inputArtists: MaterialAutoCompleteTextView
    protected lateinit var inputYear: EditText
    protected lateinit var inputGenres: EditText

    /**
     * Selector de fotos del sistema. Es el moderno ([ActivityResultContracts.PickVisualMedia]): no
     * exige ningún permiso porque el usuario elige la foto en una pantalla del propio sistema y solo
     * nos devuelve esa.
     */
    private val pickImage = registerForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            onImagePicked(uri)
            markDirty()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        FullScreenDialog.setStyle(this)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(layout, container, false)

    override fun onStart() {
        super.onStart()
        FullScreenDialog.expand(dialog)
    }

    @CallSuper
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        cover = view.findViewById(R.id.editorCover)
        btnPickCover = view.findViewById(R.id.btnPickCover)
        fabAutofill = view.findViewById(R.id.fabAutofill)
        inputTitle = view.findViewById(R.id.inputTitle)
        inputArtists = view.findViewById(R.id.inputArtists)
        inputYear = view.findViewById(R.id.inputYear)
        inputGenres = view.findViewById(R.id.inputGenres)

        setupToolbar(view)
        setupBackHandling()

        val layouts = mutableListOf<TextInputLayout>()
        val fields = mutableListOf<EditText>()
        collectFields(view, layouts, fields)
        ArtistSplitter.fillHelperTexts(requireContext(), layouts)
        addFields(layouts, fields)

        btnPickCover.setOnClickListener {
            pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }
        fabAutofill.setOnClickListener {
            if (!requireContext().blockedByHermeticMode()) openMetadataSuggestions()
        }
        childFragmentManager.setFragmentResultListener(
            MetadataSuggestionsDialogFragment.RESULT_KEY,
            viewLifecycleOwner
        ) { _, bundle -> onSuggestionPicked(bundle) }

        // El amarillo dinámico del botón de portada, del contorno de los campos al enfocarlos y del
        // cursor de texto sigue el color de lo que suena: por defecto Material usa colorPrimary
        // (amarillo fijo) para las tres cosas.
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                playerViewModel.accentColor.collect { accent -> onAccentColor(view, accent) }
            }
        }
    }

    private fun setupToolbar(view: View) {
        val toolbar = view.findViewById<MaterialToolbar>(R.id.editorToolbar)
        FullScreenDialog.avoidSystemBars(view.findViewById(R.id.editorRoot), toolbar)
        toolbar.setNavigationOnClickListener { attemptClose() }
        toolbar.inflateMenu(R.menu.menu_metadata_editor)
        toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_save -> { save(); true }
                else -> false
            }
        }
    }

    // --- Salir ---

    /**
     * El botón "atrás" del sistema/gesto tiene que pasar por la misma confirmación que la flecha
     * de la toolbar (ver [attemptClose]). El despachador es el del DIÁLOGO, no el de la actividad
     * (mismo motivo que en [com.untar.ultimusic.ui.ipod.VideoPickerDialogFragment]): un
     * DialogFragment se dibuja en su propia ventana y es esa la que recibe el "atrás".
     */
    private fun setupBackHandling() {
        (dialog as? ComponentDialog)?.onBackPressedDispatcher?.addCallback(
            viewLifecycleOwner,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() = attemptClose()
            }
        )
    }

    /** Punto único de salida del editor: si hay cambios sin guardar pide confirmación antes de
     * cerrar; si no, intenta cerrar directamente. El aviso de guardado en curso NO se salta este
     * diálogo: va en [attemptCloseNow], que es por donde pasa tanto esta salida directa como el botón
     * "Salir" del propio diálogo, para que de ninguna de las dos formas se pueda interrumpir un
     * guardado. */
    private fun attemptClose() {
        if (!isDirty) return attemptCloseNow()
        ConfirmDialog.show(
            requireContext(), R.string.editor_unsaved_changes_title,
            getString(R.string.editor_unsaved_changes_message), accentColor, positive = R.string.editor_leave
        ) { attemptCloseNow() }
    }

    /** Último paso antes de cerrar de verdad: si el guardado sigue en marcha no se cierra -cerrar ahora
     * no cortaría el guardado en sí, que sigue protegido con NonCancellable, pero sí dejaría a este
     * fragmento sin oír el resultado- y solo se avisa con un toast en vez de dejar salir. */
    private fun attemptCloseNow() {
        if (isSaving.value) toast(R.string.editor_saving_wait) else dismiss()
    }

    /** El usuario ha cambiado algo desde que se abrió el editor: si intenta salir ahora, hará
     * falta pedir confirmación (ver [attemptClose]). */
    protected fun markDirty() {
        isDirty = true
    }

    /** Se ha guardado. El editor no se cierra: el usuario sigue editando, pero ya no hay cambios sin
     *  guardar (así salir ahora mismo no pediría confirmación). */
    @CallSuper
    protected open fun onSaved() {
        toast(R.string.editor_saved)
        isDirty = false
        // Ya se importó a disco: si no se vuelve a null, un guardado posterior sin tocar la portada la
        // reimportaría de nuevo por nada.
        pickedImage = null
    }

    protected fun toast(@StringRes message: Int) =
        Toast.makeText(requireContext(), message, Toast.LENGTH_SHORT).show()

    // --- Campos ---

    /** Rellena el formulario con [fill] solo la primera vez; `false` si ya estaba relleno. */
    protected fun fillOnce(fill: () -> Unit): Boolean {
        if (formLoaded) return false
        fillFields(fill)
        formLoaded = true
        return true
    }

    /** Ejecuta un cambio en los campos que no ha hecho el usuario. */
    protected fun fillFields(write: () -> Unit) {
        val before = isAppWriting
        isAppWriting = true
        write()
        isAppWriting = before
    }

    /** El usuario ha escrito en [field]. */
    @CallSuper
    protected open fun onFieldEdited(field: EditText) = markDirty()

    /** Recorre el árbol de vistas recogiendo todos los campos (visibles o no: los de las secciones
     * plegables siguen inflados aunque estén ocultos). Los [MaterialAutoCompleteTextView] también son
     * EditText. */
    private fun collectFields(view: View, layouts: MutableList<TextInputLayout>, fields: MutableList<EditText>) {
        if (view is TextInputLayout) layouts.add(view)
        if (view is EditText) fields.add(view)
        if (view is ViewGroup) view.children.forEach { collectFields(it, layouts, fields) }
    }

    /** Engancha campos al color dinámico y al seguimiento de cambios, igual estén ya en el XML o se
     *  hayan creado en caliente. */
    protected fun addFields(layouts: List<TextInputLayout>, fields: List<EditText>) {
        textFields.addAll(layouts)
        editTexts.addAll(fields)
        fields.forEach { field ->
            field.addTextChangedListener { if (!isFillingForm) onFieldEdited(field) }
        }
    }

    @CallSuper
    protected open fun onAccentColor(view: View, accent: Int) {
        accentColor = accent
        AccentTint.background(view, R.id.btnPickCover, accent)
        AccentTint.contentOnAccent(btnPickCover, accent)
        fabAutofill.backgroundTintList = ColorStateList.valueOf(accent)
        AccentTint.contentOnAccent(fabAutofill, accent)
        textFields.forEach { styleTextField(it, accent) }
        editTexts.forEach { styleEditTextHandles(it, accent) }
    }

    /** Tiñe [field] con el color dinámico [accent]: el contorno al enfocarlo, la etiqueta flotante y
     * -desde Android 10- la rayita del cursor. */
    protected fun styleTextField(field: TextInputLayout, accent: Int) {
        val defaultStroke = ContextCompat.getColor(requireContext(), R.color.um_divider)
        val strokeColors = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()),
            intArrayOf(accent, defaultStroke)
        )
        field.setBoxStrokeColorStateList(strokeColors)
        field.setHintTextColor(ColorStateList.valueOf(accent))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            field.setCursorColor(ColorStateList.valueOf(accent))
        }
    }

    /**
     * Gemela de [styleTextField] pero para la gota de selección de [field] (API de `View`, no de
     * `TextInputLayout`): solo tiene API pública para recolorearse desde Android 10, igual que el
     * cursor de arriba -por debajo de esa versión no se toca, para que no quede una en el acento y la
     * otra en el blanco fijo del tema-.
     */
    protected fun styleEditTextHandles(field: EditText, accent: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // Instancia nueva por cada llamada: si una selección muestra la gota izquierda y la
            // derecha a la vez y comparten Drawable, cada una pisaría los bounds de la otra al
            // posicionarse.
            field.setTextSelectHandle(handleDrawable(accent))
            field.setTextSelectHandleLeft(handleDrawable(accent))
            field.setTextSelectHandleRight(handleDrawable(accent))
        }
    }

    /** "Gota" que se arrastra para mover el cursor o seleccionar texto, del color [color]. Sustituye
     * al dibujo nativo del sistema (que no se puede recolorear) por nuestra propia forma de gota
     * (ver drawable/handle_teardrop), retiñéndola con el acento. */
    private fun handleDrawable(color: Int): Drawable {
        val drawable = AppCompatResources.getDrawable(requireContext(), R.drawable.handle_teardrop)!!
            .mutate()
        DrawableCompat.setTint(drawable, color)
        return drawable
    }

    // --- Portada y autorrelleno ---

    @CallSuper
    protected open fun onImagePicked(uri: Uri) {
        pickedImage = uri
        cover.load(uri)
    }

    /** Título y primer artista que hay AHORA en los campos (no los guardados): así una búsqueda tiene en
     *  cuenta lo que se esté escribiendo. Si están vacíos los dos, avisa con [missing] y da null. */
    protected fun searchTerms(@StringRes missing: Int): Pair<String, String>? {
        val title = inputTitle.text.toString().trim()
        val artist = inputArtists.splitValues().firstOrNull().orEmpty()
        if (title.isNotEmpty() || artist.isNotEmpty()) return title to artist
        toast(missing)
        return null
    }

    /** Vuelca la sugerencia elegida en [MetadataSuggestionsDialogFragment]. */
    @CallSuper
    protected open fun onSuggestionPicked(bundle: Bundle) {
        fillFields { fillFromSuggestion(bundle) }
        markDirty()

        // La portada se descarga aparte y de forma asíncrona: si tarda o falla, el resto de los
        // campos ya se han rellenado igualmente (ver NetworkImage.download, best-effort). La URL
        // llega ya en su resolución final y con la fuente decidida, así que aquí no hay nada que
        // ajustar (ver MetadataSuggestionsDialogFragment.coverUrlFor).
        val coverUrl = bundle.getString(MetadataSuggestionsDialogFragment.RESULT_COVER_URL).orEmpty()
        if (coverUrl.isNotEmpty()) {
            viewLifecycleOwner.lifecycleScope.launch {
                NetworkImage.download(requireContext(), coverUrl)?.let(::onImagePicked)
            }
        }
    }

    /** Lo que la fuente no sepa llega vacío y no se toca. */
    @CallSuper
    protected open fun fillFromSuggestion(bundle: Bundle) {
        val title = bundle.getString(MetadataSuggestionsDialogFragment.RESULT_TITLE).orEmpty()
        if (title.isNotEmpty()) inputTitle.setText(title)

        replaceValues(inputArtists, bundle.getString(MetadataSuggestionsDialogFragment.RESULT_ARTIST).orEmpty())

        val genres = bundle.getString(MetadataSuggestionsDialogFragment.RESULT_GENRES).orEmpty()
        if (genres.isNotEmpty()) inputGenres.setText(genres)

        fillNumber(inputYear, bundle, MetadataSuggestionsDialogFragment.RESULT_YEAR)
    }

    protected fun fillNumber(field: EditText, bundle: Bundle, key: String) {
        val number = bundle.getInt(key, MetadataSuggestionsDialogFragment.NO_VALUE)
        if (number > 0) field.setText(number.toString())
    }

    protected companion object {
        const val TAG_SUGGESTIONS = "metadata_suggestions"
    }
}
