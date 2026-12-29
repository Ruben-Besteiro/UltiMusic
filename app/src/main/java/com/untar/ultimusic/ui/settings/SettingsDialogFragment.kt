package com.untar.ultimusic.ui.settings

import android.Manifest
import android.content.Context
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.net.Uri
import android.text.TextUtils
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.inputmethod.InputMethodManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.radiobutton.MaterialRadioButton
import com.google.android.material.slider.Slider
import com.untar.ultimusic.R
import com.untar.ultimusic.data.AccentThemePreferences
import com.untar.ultimusic.data.ArtistSeparatorPreferences
import com.untar.ultimusic.data.DynamicColorPreferences
import com.untar.ultimusic.data.KeepScreenOnPreferences
import com.untar.ultimusic.data.MinDurationPreferences
import com.untar.ultimusic.data.BackgroundPreferences
import com.untar.ultimusic.data.SleepTimerPreferences
import com.untar.ultimusic.data.ThemePreferences
import com.untar.ultimusic.data.backup.BackupArchive
import com.untar.ultimusic.data.remote.GeniusTokenStore
import com.untar.ultimusic.data.remote.YouTubeApiKeyStore
import com.untar.ultimusic.model.GreylistFolder
import com.untar.ultimusic.model.LibraryRoot
import com.untar.ultimusic.ui.BOOST_LIMIT_PERCENT
import com.untar.ultimusic.ui.BOOST_MAX_PERCENT
import com.untar.ultimusic.ui.BOOST_MIN_PERCENT
import com.untar.ultimusic.ui.EqPreset
import com.untar.ultimusic.ui.PlayerViewModel
import com.untar.ultimusic.recount.RecountReminder
import com.untar.ultimusic.ui.recount.RecountDialogFragment
import com.untar.ultimusic.ui.common.ValueRuler
import com.untar.ultimusic.ui.editor.GeniusTokenDialogFragment
import com.untar.ultimusic.ui.sort.YouTubeApiKeyDialogFragment
import com.untar.ultimusic.util.AccentTint
import com.untar.ultimusic.util.AppLocale
import com.untar.ultimusic.util.DynamicColor
import com.untar.ultimusic.util.Headphones
import com.untar.ultimusic.util.SafStorage
import kotlinx.coroutines.launch

/**
 * Pantalla de ajustes, la del engranaje de la barra superior. Está dividida en tres grupos, uno
 * detrás de otro: **ajustes auditivos** (el **amplificador de volumen** y el **ecualizador**),
 * **ajustes visuales** (la casilla de **etiquetas en la pestaña Canciones**, las **carpetas de la
 * fonoteca** y la **lista gris** de subcarpetas) y **servicios externos** (el token de **Genius**,
 * la clave de la **YouTube Data API** y la de la **Cloud Translation API**, ver el bloque de más
 * abajo).
 *
 * Es un [DialogFragment] a pantalla completa, como el buscador o el editor de metadatos: se abre
 * encima de la principal sin cambiar de Activity, así que la música no se corta y el botón "atrás"
 * devuelve a la pestaña en la que se estaba.
 *
 * Aquí **no** vive el estado: la amplificación, el ecualizador y el límite los guarda
 * [PlayerViewModel], que es quien tiene el reproductor y aplica de verdad los efectos. Esta clase
 * solo pinta ese estado y le manda los cambios. Por eso usa `activityViewModels()`: es el mismo
 * ViewModel que el mini-reproductor, no una copia.
 *
 * ### Los dos mandos del amplificador
 *
 * - Con el límite puesto (lo normal) se ve un **slider** del 100 % al 150 %.
 * - Al desactivar el límite, el slider se cambia por un [ValueRuler], una cinta métrica que se
 *   arrastra. El motivo es que un slider **dibuja su recorrido**, así que necesita un máximo
 *   cercano; con el rango que se abre al quitar el límite, un píxel valdría decenas de unidades y el
 *   slider sería inservible.
 *
 * En los dos casos, el número exacto sale a la derecha en una caja de texto editable, por si se
 * quiere clavar un valor sin pelearse con el dedo.
 *
 * ### El ecualizador
 *
 * Un interruptor maestro, un desplegable de presets, un slider vertical por cada banda que
 * reporte el dispositivo (ver [PlayerViewModel.eqBands]: su número y rango no son fijos de la
 * aplicación) y una ganancia maestra. Tocar cualquier control a mano cambia el desplegable a
 * "Usuario"; guardar esa configuración con un nombre la añade al final del desplegable, después de
 * los predefinidos.
 *
 * Hay dos capas de ocultación, una dentro de la otra:
 *
 * - El interruptor maestro oculta **todo** lo demás de la sección ([eqOptionsContainer]: presets,
 *   bandas, ganancia previa, reinicio y la casilla "Opciones adicionales" con su contenido). Con
 *   el ecualizador apagado no tiene sentido enseñar controles que no van a sonar.
 * - Dentro de eso, la casilla "Opciones adicionales" oculta o enseña cuatro efectos que no son
 *   bandas del ecualizador: refuerzo de graves, sonido envolvente, reverberación y compresor de
 *   rango dinámico (los dos últimos, novedad frente al ecualizador clásico, se explican en el
 *   bloque "Ecualizador" de [PlayerViewModel]). Van agrupados y ocultos por defecto porque se
 *   tocan poco, y cada uno lleva su propio botón "(?)" —el mismo icono que la ayuda de la
 *   actividad principal— que abre un diálogo explicando qué hace y por qué no basta con los
 *   sliders verticales.
 *
 * ### Servicios externos
 *
 * Genius y la YouTube Data API piden un token/clave que pone cada usuario (ver [GeniusTokenStore] y
 * [YouTubeApiKeyStore]) mediante un diálogo de "Acción requerida" —[GeniusTokenDialogFragment],
 * [YouTubeApiKeyDialogFragment]— que solo sale la primera vez que hace falta: al tocar la varita del
 * editor de canción o al elegir "Popularidad" en el diálogo de ordenar. Si ahí se le da a "Salir",
 * esa entrada no vuelve a ofrecerse sola (`setupDeclined` queda fijo en disco a propósito, para no
 * insistir). Esta sección es la única puerta para volver a abrir esos diálogos después de eso —haya
 * token/clave ya puestos (para cambiarlos) o no (para configurarlos por fin)—, así que aquí se
 * llaman directamente, sin pasar por `shouldOfferSetup`: eso es solo para las ofertas automáticas de
 * los otros sitios, no para una acción que el usuario pide a propósito.
 *
 * La traducción de letras (botón "あ" del iPod) NO está aquí: usa Lingva Translate (ver
 * [com.untar.ultimusic.util.LyricsTranslator]), que no pide clave ni cuenta, así que no tiene nada
 * que configurar.
 */
class SettingsDialogFragment : DialogFragment() {

    private val playerViewModel: PlayerViewModel by activityViewModels()
    private val settingsViewModel: SettingsViewModel by viewModels()

    private lateinit var audioSectionTitle: TextView
    private lateinit var visualSectionTitle: TextView
    private lateinit var languageTitle: TextView
    private lateinit var languageGrid: GridLayout
    private lateinit var scriptSpinner: Spinner
    /** Una celda por idioma, en el orden de [AppLocale.LANGUAGES] (ver [setupLanguage]). */
    private val languageCells = mutableListOf<Pair<AppLocale.Language, View>>()
    private lateinit var boostTitle: TextView
    private lateinit var slider: Slider
    private lateinit var ruler: ValueRuler
    private lateinit var valueInput: EditText
    private lateinit var noLimitCheck: MaterialCheckBox
    private lateinit var libraryRootsTitle: TextView
    private lateinit var libraryRootAdapter: LibraryRootAdapter
    private lateinit var greylistTitle: TextView
    private lateinit var greylistAdapter: GreylistAdapter
    private lateinit var artistGroupingTitle: TextView
    private lateinit var artistGroupingValue: EditText
    private lateinit var addAllLyricsTitle: TextView

    private lateinit var eqTitle: TextView
    private lateinit var eqUnavailable: View
    private lateinit var eqSwitch: MaterialSwitch

    /** Gris de fábrica de [eqSwitch], capturado antes de pisar su `trackTintList` la primera vez
     *  (ver [com.untar.ultimusic.util.DynamicColor.switchTrackTint]). */
    private var eqSwitchDefaultTrackTint: ColorStateList? = null
    private lateinit var eqOptionsContainer: View
    private lateinit var eqPresetsSpinner: Spinner
    private lateinit var btnSavePreset: View
    private lateinit var btnDeletePreset: View
    private lateinit var preGainSlider: Slider
    private lateinit var btnResetEq: View
    private lateinit var additionalOptionsCheck: MaterialCheckBox
    private lateinit var additionalOptionsContainer: View
    private lateinit var bassBoostSlider: Slider
    private lateinit var bassBoostUnsupported: View
    private lateinit var virtualizerSlider: Slider
    private lateinit var virtualizerUnsupported: View
    private lateinit var reverbSpinner: Spinner
    private lateinit var reverbUnsupported: View
    private lateinit var dynamicsSlider: Slider
    private lateinit var dynamicsUnsupported: View

    private lateinit var servicesSectionTitle: TextView
    private lateinit var backupSectionTitle: TextView
    private lateinit var geniusTitle: TextView
    private lateinit var geniusStatus: TextView
    private lateinit var btnConfigureGenius: TextView
    private lateinit var youtubeTitle: TextView
    private lateinit var recountSectionTitle: TextView
    private lateinit var youtubeStatus: TextView
    private lateinit var btnConfigureYoutube: TextView

    /** Un slider por banda del ecualizador, en el mismo orden que [PlayerViewModel.eqBands]. */
    private var eqBandSliders: List<Slider> = emptyList()

    /**
     * Nombres que pinta [eqPresetsSpinner], en orden: los predefinidos, "Usuario" (una entrada fija
     * que indica que hay cambios sin guardar; elegirla a mano no hace nada, ver
     * [PlayerViewModel.applyPreset]) y al final los guardados por el usuario.
     */
    private lateinit var presetsAdapter: ArrayAdapter<String>

    /** Evita que [eqPresetsSpinner] dispare `applyPreset` al repintarse desde el propio ViewModel. */
    private var updatingPresetSpinner = false

    /**
     * Bandera de "lo estoy cambiando yo".
     *
     * Los tres controles (slider, regla y caja de texto) muestran el mismo número, así que al mover
     * uno hay que actualizar los otros dos. Sin esta bandera se entraría en bucle: el slider avisa,
     * eso escribe en la caja, la caja avisa de que ha cambiado, eso mueve el slider... Mientras está
     * en true, las reacciones de los otros controles se ignoran.
     */
    private var updatingUi = false

    /** Misma bandera que [updatingUi] pero para los controles del ecualizador, independiente de ella. */
    private var updatingEqUi = false

    /** Misma bandera que [updatingUi] pero para [artistGroupingValue], independiente de ella. */
    private var updatingArtistGroupingUi = false

    private lateinit var btnRefreshLibrary: TextView
    private lateinit var sleepTimerTitle: TextView
    private lateinit var sleepTimerValue: EditText
    private lateinit var backgroundTitle: TextView
    private lateinit var backgroundAdapter: BackgroundPickerAdapter
    private lateinit var themeTitle: TextView
    private lateinit var themeGroup: RadioGroup
    private lateinit var dynamicColorTitle: TextView
    private lateinit var dynamicColorSwitch: MaterialSwitch
    private var dynamicColorSwitchDefaultTrackTint: ColorStateList? = null
    private lateinit var accentThemeTitle: TextView
    private lateinit var accentThemeGrid: GridLayout
    /** Una celda por color de [AccentThemePreferences.PRESETS], en su orden (ver [setupAccentTheme]). */
    private val accentThemeCells = mutableListOf<Pair<Int, View>>()
    /** La última celda: el botón del color picker, que también marca un color elegido con él. */
    private lateinit var accentThemeCustomCell: View
    private lateinit var keepScreenOnSwitch: MaterialSwitch
    private var keepScreenOnSwitchDefaultTrackTint: ColorStateList? = null
    private lateinit var minDurationValue: EditText
    private lateinit var artistSeparatorsGroup: ChipGroup
    private lateinit var artistSeparatorInput: EditText

    /** Para no reaccionar a los cambios que se hacen por código en los controles nuevos. */
    private var updatingExtraUi = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NO_FRAME, R.style.Theme_UltiMusic_FullScreenDialog)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.dialog_settings, container, false)

    override fun onStart() {
        super.onStart()
        val window = dialog?.window ?: return
        window.setLayout(MATCH_PARENT, MATCH_PARENT)
        WindowCompat.setDecorFitsSystemWindows(window, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val root = view.findViewById<View>(R.id.settingsRoot)
        val toolbar = view.findViewById<MaterialToolbar>(R.id.settingsToolbar)
        audioSectionTitle = view.findViewById(R.id.audioSectionTitle)
        visualSectionTitle = view.findViewById(R.id.visualSectionTitle)
        languageTitle = view.findViewById(R.id.languageTitle)
        languageGrid = view.findViewById(R.id.languageGrid)
        scriptSpinner = view.findViewById(R.id.scriptSpinner)
        boostTitle = view.findViewById(R.id.boostTitle)
        slider = view.findViewById(R.id.boostSlider)
        ruler = view.findViewById(R.id.boostRuler)
        valueInput = view.findViewById(R.id.boostValue)
        noLimitCheck = view.findViewById(R.id.boostNoLimit)
        libraryRootsTitle = view.findViewById(R.id.libraryRootsTitle)
        val libraryRootsRecycler = view.findViewById<android.widget.LinearLayout>(R.id.libraryRootsRecycler)
        val addLibraryRootButton = view.findViewById<View>(R.id.btnAddLibraryRoot)
        greylistTitle = view.findViewById(R.id.greylistTitle)
        val greylistRecycler = view.findViewById<RecyclerView>(R.id.greylistRecycler)
        val addGreylistFolderButton = view.findViewById<View>(R.id.btnAddGreylistFolder)
        artistGroupingTitle = view.findViewById(R.id.artistGroupingTitle)
        artistGroupingValue = view.findViewById(R.id.artistGroupingValue)
        addAllLyricsTitle = view.findViewById(R.id.addAllLyricsTitle)
        eqTitle = view.findViewById(R.id.eqTitle)
        eqUnavailable = view.findViewById(R.id.eqUnavailable)
        eqSwitch = view.findViewById(R.id.eqSwitch)
        eqSwitchDefaultTrackTint = eqSwitch.trackTintList
        eqOptionsContainer = view.findViewById(R.id.eqOptionsContainer)
        eqPresetsSpinner = view.findViewById(R.id.eqPresetsSpinner)
        btnSavePreset = view.findViewById(R.id.btnSavePreset)
        btnDeletePreset = view.findViewById(R.id.btnDeletePreset)
        preGainSlider = view.findViewById(R.id.preGainSlider)
        val eqBandsContainer = view.findViewById<LinearLayout>(R.id.eqBandsContainer)
        btnResetEq = view.findViewById(R.id.btnResetEq)
        additionalOptionsCheck = view.findViewById(R.id.additionalOptionsCheck)
        additionalOptionsContainer = view.findViewById(R.id.additionalOptionsContainer)
        bassBoostSlider = view.findViewById(R.id.bassBoostSlider)
        bassBoostUnsupported = view.findViewById(R.id.bassBoostUnsupported)
        virtualizerSlider = view.findViewById(R.id.virtualizerSlider)
        virtualizerUnsupported = view.findViewById(R.id.virtualizerUnsupported)
        reverbSpinner = view.findViewById(R.id.reverbSpinner)
        reverbUnsupported = view.findViewById(R.id.reverbUnsupported)
        dynamicsSlider = view.findViewById(R.id.dynamicsSlider)
        dynamicsUnsupported = view.findViewById(R.id.dynamicsUnsupported)
        servicesSectionTitle = view.findViewById(R.id.servicesSectionTitle)
        backupSectionTitle = view.findViewById(R.id.backupSectionTitle)
        geniusTitle = view.findViewById(R.id.geniusTitle)
        geniusStatus = view.findViewById(R.id.geniusStatus)
        btnConfigureGenius = view.findViewById(R.id.btnConfigureGenius)
        youtubeTitle = view.findViewById(R.id.youtubeTitle)
        youtubeStatus = view.findViewById(R.id.youtubeStatus)
        btnConfigureYoutube = view.findViewById(R.id.btnConfigureYoutube)
        recountSectionTitle = view.findViewById(R.id.recountSectionTitle)
        val openRecountButton = view.findViewById<TextView>(R.id.btnOpenRecount)
        btnRefreshLibrary = view.findViewById(R.id.btnRefreshLibrary)
        sleepTimerTitle = view.findViewById(R.id.sleepTimerTitle)
        sleepTimerValue = view.findViewById(R.id.sleepTimerValue)
        backgroundTitle = view.findViewById(R.id.backgroundTitle)
        themeTitle = view.findViewById(R.id.themeTitle)
        themeGroup = view.findViewById(R.id.themeGroup)
        dynamicColorTitle = view.findViewById(R.id.dynamicColorTitle)
        dynamicColorSwitch = view.findViewById(R.id.dynamicColorSwitch)
        dynamicColorSwitchDefaultTrackTint = dynamicColorSwitch.trackTintList
        accentThemeTitle = view.findViewById(R.id.accentThemeTitle)
        accentThemeGrid = view.findViewById(R.id.accentThemeGrid)
        keepScreenOnSwitch = view.findViewById(R.id.keepScreenOnSwitch)
        keepScreenOnSwitchDefaultTrackTint = keepScreenOnSwitch.trackTintList
        minDurationValue = view.findViewById(R.id.minDurationValue)
        artistSeparatorsGroup = view.findViewById(R.id.artistSeparatorsGroup)
        artistSeparatorInput = view.findViewById(R.id.artistSeparatorInput)

        // La barra de estado es transparente en este tema, así que la toolbar se aparta ella sola
        // de la hora y la batería con un padding del tamaño de ese hueco.
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val keyboard = insets.getInsets(WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, 0, bars.right, maxOf(bars.bottom, keyboard.bottom))
            toolbar.updatePadding(top = bars.top)
            insets
        }

        toolbar.setNavigationOnClickListener { dismiss() }

        ruler.minValue = BOOST_MIN_PERCENT
        // El tope existe por obligación técnica, no de diseño: está tan lejos que arrastrando no se
        // llega nunca por accidente (ver la cabecera de ValueRuler).
        ruler.maxValue = BOOST_MAX_PERCENT

        setupBoostControls()
        setupLanguage()
        setupScriptSpinner()
        setupLibraryRoots(libraryRootsRecycler, addLibraryRootButton)
        setupGreylist(greylistRecycler, addGreylistFolderButton)
        setupArtistGrouping()
        setupEqualizer(eqBandsContainer)
        setupServices()
        setupRecount(openRecountButton)
        setupBackup(view.findViewById(R.id.btnExportBackup), view.findViewById(R.id.btnImportBackup))
        setupRefreshLibrary()
        setupSleepTimer()
        setupBackground(view.findViewById(R.id.backgroundRecycler))
        setupTheme()
        setupDynamicColor()
        setupAccentTheme()
        setupKeepScreenOn()
        setupMinDuration()
        setupArtistSeparators(view.findViewById(R.id.btnAddArtistSeparator))
        observeState()
    }

    private fun setupRefreshLibrary() {
        btnRefreshLibrary.setOnClickListener { settingsViewModel.refreshLibrary() }
    }

    private fun showRefreshProgress(progress: Int?) {
        btnRefreshLibrary.isEnabled = progress == null
        btnRefreshLibrary.alpha = if (progress == null) 1f else 0.6f
        btnRefreshLibrary.text =
            if (progress == null) getString(R.string.settings_refresh_library)
            else getString(R.string.settings_refresh_library_progress, progress)
    }

    /**
     * Caja numérica de un ajuste entero (temporizador, duración mínima): mismo patrón que
     * [setupArtistGrouping]. Se guarda en caliente mientras lo escrito es un número, y al terminar
     * (tecla "hecho" o perder el foco) se cuadra con lo que de verdad quedó guardado.
     */
    private fun setupIntField(field: EditText, current: () -> Int, save: (Int) -> Unit) {
        fun normalize() = showIntValue(field, current())
        field.doAfterTextChanged { text ->
            if (updatingExtraUi) return@doAfterTextChanged
            text?.toString()?.toIntOrNull()?.let(save)
        }
        field.setOnEditorActionListener { _, _, _ ->
            normalize()
            val imm = requireContext().getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.hideSoftInputFromWindow(field.windowToken, 0)
            field.clearFocus()
            true
        }
        field.setOnFocusChangeListener { _, hasFocus -> if (!hasFocus) normalize() }
    }

    private fun showIntValue(field: EditText, value: Int) {
        if (field.text.toString() == value.toString()) return
        updatingExtraUi = true
        field.setText(value.toString())
        updatingExtraUi = false
    }

    private fun setupSleepTimer() {
        setupIntField(sleepTimerValue, { SleepTimerPreferences.minutes.value }, SleepTimerPreferences::set)
    }

    private fun setupMinDuration() {
        setupIntField(minDurationValue, { MinDurationPreferences.seconds.value }, MinDurationPreferences::set)
    }

    private fun setupBackground(recycler: RecyclerView) {
        backgroundAdapter = BackgroundPickerAdapter(onUpload = {
            pickBackgroundLauncher.launch(
                androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
            )
        })
        backgroundAdapter.setUploads(BackgroundPreferences.uploads.value)
        backgroundAdapter.setSelected(BackgroundPreferences.selected.value)
        recycler.adapter = backgroundAdapter
        viewLifecycleOwner.lifecycleScope.launch {
            launch {
                var count = BackgroundPreferences.uploads.value.size
                BackgroundPreferences.uploads.collect { names ->
                    backgroundAdapter.setUploads(names)
                    // La recién subida queda al final, justo antes del "+": que se vea.
                    if (names.size > count) recycler.smoothScrollToPosition(backgroundAdapter.itemCount - 1)
                    count = names.size
                }
            }
            launch { BackgroundPreferences.selected.collect { backgroundAdapter.setSelected(it) } }
        }
    }

    /**
     * Selector de fotos del sistema, como el de las carátulas del editor: sin permisos, el usuario
     * elige la imagen en una pantalla del propio sistema. La copia (reducida) se hace fuera del hilo
     * principal y la deja elegida; MainActivity cambia el fondo en cuanto cambia la elección.
     */
    private val pickBackgroundLauncher =
        registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            if (uri == null) return@registerForActivityResult
            val appContext = requireContext().applicationContext
            lifecycleScope.launch {
                val ok = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    BackgroundPreferences.importImage(appContext, uri)
                }
                if (!ok && isAdded) toast(R.string.settings_background_upload_error)
            }
        }

    private fun setupTheme() {
        val ids = mapOf(
            ThemePreferences.Mode.SYSTEM to R.id.themeSystem,
            ThemePreferences.Mode.LIGHT to R.id.themeLight,
            ThemePreferences.Mode.DARK to R.id.themeDark,
        )
        themeGroup.check(ids.getValue(ThemePreferences.mode.value))
        themeGroup.setOnCheckedChangeListener { _, checkedId ->
            ids.entries.firstOrNull { it.value == checkedId }?.key?.let(ThemePreferences::set)
        }
    }

    private fun setupDynamicColor() {
        dynamicColorSwitch.setOnCheckedChangeListener { _, checked ->
            if (!updatingExtraUi) DynamicColorPreferences.set(checked)
        }
    }

    /**
     * El selector del tema de color ([AccentThemePreferences]): 2 filas de 7 círculos, los 13 colores
     * fijos y, al final, el botón del color picker (un arcoíris; con un color propio elegido, ese color
     * en el centro del arcoíris). El anillo de seleccionado lo mueve [showAccentThemeSelection].
     */
    private fun setupAccentTheme() {
        val inflater = LayoutInflater.from(accentThemeGrid.context)
        val names = listOf(
            R.string.accent_color_red, R.string.accent_color_orange, R.string.accent_color_yellow,
            R.string.accent_color_lime, R.string.accent_color_green, R.string.accent_color_turquoise,
            R.string.accent_color_light_blue, R.string.accent_color_blue, R.string.accent_color_navy,
            R.string.accent_color_purple, R.string.accent_color_fuchsia, R.string.accent_color_pink,
            R.string.accent_color_gray,
        )
        val columns = accentThemeGrid.columnCount
        val rowGap = resources.getDimensionPixelSize(R.dimen.language_grid_row_gap)
        val cellSize = (44 * resources.displayMetrics.density).toInt()
        fun addCell(index: Int, description: String, onClick: () -> Unit): View {
            val cell = inflater.inflate(R.layout.item_accent_swatch, accentThemeGrid, false)
            cell.contentDescription = description
            cell.setOnClickListener { onClick() }
            // Tamaño fijo (el del XML), no wrap_content: con columnas de peso, una celda que se
            // mide "a lo que quepa" se come la fila entera.
            cell.layoutParams = GridLayout.LayoutParams(
                GridLayout.spec(index / columns),
                GridLayout.spec(index % columns, 1f),
            ).apply {
                width = cellSize
                height = cellSize
                setGravity(Gravity.CENTER)
                if (index >= columns) topMargin = rowGap
            }
            accentThemeGrid.addView(cell)
            return cell
        }

        accentThemeGrid.removeAllViews()
        accentThemeCells.clear()
        AccentThemePreferences.PRESETS.forEachIndexed { index, color ->
            val cell = addCell(index, getString(names[index])) { AccentThemePreferences.set(color) }
            cell.findViewById<View>(R.id.swatchColor).background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(color)
            }
            accentThemeCells += color to cell
        }
        accentThemeCustomCell = addCell(
            AccentThemePreferences.PRESETS.size,
            getString(R.string.settings_accent_theme_custom),
            ::showAccentColorPicker,
        )
    }

    /** Anillo en el círculo del color actual (o en el del picker si es uno propio) y su relleno. */
    private fun showAccentThemeSelection(current: Int) {
        val isCustom = current !in AccentThemePreferences.PRESETS
        accentThemeCells.forEach { (color, cell) ->
            cell.findViewById<View>(R.id.swatchSelectedRing).isVisible = color == current
        }
        accentThemeCustomCell.findViewById<View>(R.id.swatchSelectedRing).isVisible = isCustom
        accentThemeCustomCell.findViewById<View>(R.id.swatchColor).background =
            customSwatchDrawable(if (isCustom) current else null)
    }

    /**
     * El círculo del botón del color picker: un arcoíris (todos los matices en círculo) y, si
     * [custom] no es null, un círculo más pequeño de ese color en el centro.
     */
    private fun customSwatchDrawable(custom: Int?): android.graphics.drawable.Drawable {
        val rainbow = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            gradientType = GradientDrawable.SWEEP_GRADIENT
            colors = intArrayOf(
                Color.RED, Color.YELLOW, Color.GREEN, Color.CYAN, Color.BLUE, Color.MAGENTA, Color.RED,
            )
        }
        if (custom == null) return rainbow
        val center = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(custom)
        }
        val inset = (6 * resources.displayMetrics.density).toInt()
        return android.graphics.drawable.LayerDrawable(arrayOf(rainbow, center)).apply {
            setLayerInset(1, inset, inset, inset, inset)
        }
    }

    /**
     * El color picker del tema (el mismo [com.untar.ultimusic.ui.library.colorpicker.ColorPickerView]
     * de las etiquetas). Lo elegido pasa por [DynamicColor.forTheme] antes de guardarse.
     */
    private fun showAccentColorPicker() {
        val accent = playerViewModel.accentTarget.value
        val picker = com.untar.ultimusic.ui.library.colorpicker.ColorPickerView(requireContext())
        val padding = (20 * resources.displayMetrics.density).toInt()
        val content = android.widget.FrameLayout(requireContext()).apply {
            setPadding(padding, padding / 2, padding, 0)
            addView(picker)
        }
        picker.setAccentTint(accent)
        picker.setColor(AccentThemePreferences.color.value)
        val dialog = androidx.appcompat.app.AlertDialog.Builder(requireContext())
            .setTitle(R.string.settings_accent_theme_custom)
            .setView(content)
            .setNegativeButton(R.string.dialog_cancel, null)
            .setPositiveButton(R.string.dialog_ok) { _, _ ->
                AccentThemePreferences.set(DynamicColor.forTheme(picker.getColor()))
            }
            .create()
        dialog.setOnShowListener {
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE)?.setTextColor(accent)
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEGATIVE)?.setTextColor(accent)
            AccentTint.title(dialog, accent)
        }
        dialog.show()
    }

    private fun setupKeepScreenOn() {
        keepScreenOnSwitch.setOnCheckedChangeListener { _, checked ->
            if (!updatingExtraUi) KeepScreenOnPreferences.set(checked)
        }
    }

    private fun setupArtistSeparators(addButton: View) {
        fun add() {
            val typed = artistSeparatorInput.text.toString()
            if (ArtistSeparatorPreferences.add(typed)) {
                artistSeparatorInput.setText("")
            } else {
                toast(R.string.settings_artist_separators_invalid)
            }
        }
        addButton.setOnClickListener { add() }
        artistSeparatorInput.setOnEditorActionListener { _, _, _ -> add(); true }
    }

    private fun showArtistSeparators(separators: List<String>) {
        artistSeparatorsGroup.removeAllViews()
        val accent = playerViewModel.accentTarget.value
        separators.forEach { separator ->
            val chip = Chip(requireContext()).apply {
                text = separator
                isCloseIconVisible = true
                closeIconContentDescription = getString(R.string.settings_artist_separators_remove_desc, separator)
                chipStrokeColor = ColorStateList.valueOf(accent)
                chipStrokeWidth = resources.displayMetrics.density
                setOnCloseIconClickListener {
                    if (!ArtistSeparatorPreferences.remove(separator)) toast(R.string.settings_artist_separators_last)
                }
            }
            artistSeparatorsGroup.addView(chip)
        }
    }

    private fun showSwitch(switch: MaterialSwitch, checked: Boolean) {
        if (switch.isChecked == checked) return
        updatingExtraUi = true
        switch.isChecked = checked
        updatingExtraUi = false
    }

    /**
     * La cuadrícula de banderas del selector de idioma (ver [AppLocale]): 5 columnas x 6 filas, en el
     * orden de [AppLocale.LANGUAGES]. Tocar una cambia el idioma de toda la aplicación al instante
     * -[AppLocale.select] recrea sola cualquier Activity viva- y mueve el borde marcado a la bandera
     * recién elegida. Tocar la que ya está seleccionada no hace nada.
     */
    private fun setupLanguage() {
        val inflater = LayoutInflater.from(languageGrid.context)
        val rowGap = resources.getDimensionPixelSize(R.dimen.language_grid_row_gap)
        languageGrid.removeAllViews()
        languageCells.clear()
        AppLocale.LANGUAGES.forEachIndexed { index, language ->
            val cell = inflater.inflate(R.layout.item_language_flag, languageGrid, false)
            cell.findViewById<ImageView>(R.id.flagImage).setImageResource(language.flag)
            cell.contentDescription = language.nativeName
            cell.setOnClickListener {
                AppLocale.select(language)
                updateLanguageSelection()
            }
            val columns = languageGrid.columnCount
            cell.layoutParams = GridLayout.LayoutParams(
                GridLayout.spec(index / columns),
                GridLayout.spec(index % columns, 1f),
            ).apply {
                setGravity(Gravity.CENTER)
                if (index >= columns) topMargin = rowGap
            }
            languageGrid.addView(cell)
            languageCells += language to cell
        }
        updateLanguageSelection()
    }

    /**
     * Desplegable del alfabeto del idioma activo, si tiene varios ([AppLocale.scriptChoice]:
     * serbocroata, persa, uzbeco, chino). Solo se ve mientras uno de ellos es el idioma activo, y sus
     * opciones las monta [updateLanguageSelection] según cuál sea. El valor inicial es el elegido
     * antes o, si no hay, el que toca por el país del usuario ([AppLocale.script]).
     */
    private fun setupScriptSpinner() {
        scriptSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val choice = spinnerChoice ?: return
                // El Spinner dispara esto al montarse con lo que ya había: no hay nada que cambiar.
                if (position == scriptPosition(choice)) return
                AppLocale.setScript(choice, choice.options[position].code)
                rebuildLanguageGrid()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    /** El idioma cuyas opciones tiene ahora mismo el desplegable de alfabeto (null si ninguno). */
    private var spinnerChoice: AppLocale.ScriptChoice? = null

    private fun scriptPosition(choice: AppLocale.ScriptChoice): Int =
        choice.options.indexOfFirst { it.code == AppLocale.script(choice) }.coerceAtLeast(0)

    /** Pone en el desplegable las opciones de [choice], con la suya marcada, si no las tenía ya. */
    private fun bindScriptSpinner(choice: AppLocale.ScriptChoice?) {
        scriptSpinner.isVisible = choice != null
        if (choice == null || choice === spinnerChoice) return
        spinnerChoice = choice
        val labels = choice.options.map { it.label }
        // Sin texto que traducir, a propósito: cada opción va en su propia escritura.
        scriptSpinner.contentDescription = labels.joinToString(" / ")
        val adapter = ArrayAdapter(requireContext(), android.R.layout.simple_spinner_item, labels)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        scriptSpinner.adapter = adapter
        scriptSpinner.setSelection(scriptPosition(choice))
    }

    /**
     * Reconstruye la cuadrícula de banderas: la celda de un idioma con varios alfabetos pasa a ser
     * otro objeto al cambiar el suyo y la selección se decide por igualdad. Se le vuelve a poner el
     * acento, que de otro modo solo se aplica al llegar un color nuevo.
     */
    private fun rebuildLanguageGrid() {
        setupLanguage()
        val accent = playerViewModel.accentColor.value
        languageCells.forEach { (_, cell) ->
            AccentTint.stroke(cell, R.id.flagSelectedBorder, accent, R.dimen.flag_selected_stroke_width)
        }
    }

    private fun updateLanguageSelection() {
        val current = AppLocale.current()
        bindScriptSpinner(AppLocale.scriptChoice(current))
        languageCells.forEach { (language, cell) ->
            cell.findViewById<View>(R.id.flagSelectedBorder).isVisible = language == current
        }
    }

    /**
     * Monta la lista de carpetas raíz adicionales, el botón que pide una carpeta NUEVA con el
     * selector del propio sistema (`ActivityResultContracts.OpenDocumentTree`: a diferencia de la
     * lista gris, aquí sí hace falta un permiso nuevo, ver [com.untar.ultimusic.util.SafStorage]) y la
     * papelera de cada fila.
     */
    private fun setupLibraryRoots(container: android.widget.LinearLayout, addFolderButton: View) {
        libraryRootAdapter = LibraryRootAdapter(container, onDelete = { root -> showRemoveLibraryRootDialog(root) })

        // Con null Android abriría el selector en la última carpeta usada (`UltiMusic`): se pide que
        // empiece en la raíz del almacenamiento interno, igual que los diálogos de MainActivity.
        addFolderButton.setOnClickListener {
            addLibraryRootLauncher.launch(com.untar.ultimusic.util.SafStorage.musicPickerInitialUri())
        }
    }

    private val addLibraryRootLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri == null) return@registerForActivityResult
            when (settingsViewModel.tryAddLibraryRoot(uri)) {
                SettingsViewModel.AddLibraryRootResult.SUCCESS -> Unit
                SettingsViewModel.AddLibraryRootResult.ALREADY_COVERED ->
                    toast(R.string.settings_library_root_error_nested)
            }
        }

    /**
     * Confirmación antes de quitar una carpeta raíz: a diferencia de la lista gris, aquí sí hay
     * riesgo real de perder datos (la próxima reconciliación borra de verdad las canciones exclusivas
     * de esa carpeta si no reaparecen con el mismo nombre en otra vigilada, ver
     * [com.untar.ultimusic.data.library.LibraryRepository.removeLibraryRoot]).
     */
    private fun showRemoveLibraryRootDialog(root: LibraryRoot) {
        val treeUri = Uri.parse(root.path)
        val name = SafStorage.docPathOfTree(treeUri)?.substringAfterLast('/') ?: root.path
        val dialog = AlertDialog.Builder(requireContext())
            .setTitle(R.string.settings_library_root_delete_desc)
            .setMessage(TextUtils.expandTemplate(resources.getText(R.string.settings_library_roots_remove_confirm), name))
            .setNegativeButton(R.string.dialog_cancel, null)
            .setPositiveButton(R.string.dialog_ok) { _, _ -> settingsViewModel.removeLibraryRoot(treeUri) }
            .show()
        AccentTint.buttons(dialog, playerViewModel.accentTarget.value)
    }

    /**
     * Monta la lista de subcarpetas, el botón que abre el explorador de carpetas y la papelera de
     * cada fila. El resultado del explorador ([FolderPickerDialogFragment]) se escucha en el
     * `childFragmentManager`, porque se abre encima de esta pantalla con `show(childFragmentManager, ...)`.
     */
    private fun setupGreylist(recycler: RecyclerView, addFolderButton: View) {
        greylistAdapter = GreylistAdapter(
            onToggle = { folder, excluded -> settingsViewModel.setGreylistFolderExcluded(folder.path, excluded) },
            onDelete = { folder -> showRemoveGreylistFolderDialog(folder) }
        )
        recycler.layoutManager = LinearLayoutManager(requireContext())
        recycler.adapter = greylistAdapter

        addFolderButton.setOnClickListener {
            FolderPickerDialogFragment.newInstance().show(childFragmentManager, FolderPickerDialogFragment.TAG)
        }

        childFragmentManager.setFragmentResultListener(
            FolderPickerDialogFragment.RESULT_KEY,
            viewLifecycleOwner
        ) { _, bundle ->
            bundle.getString(FolderPickerDialogFragment.RESULT_PATH)?.let(settingsViewModel::addGreylistFolder)
        }
    }

    /** Confirmación antes de quitar una subcarpeta, dejando claro que no se borra del dispositivo. */
    private fun showRemoveGreylistFolderDialog(folder: GreylistFolder) {
        val name = folder.path.substringAfterLast('/')
        val dialog = AlertDialog.Builder(requireContext())
            .setTitle(R.string.settings_greylist_delete_desc)
            .setMessage(TextUtils.expandTemplate(resources.getText(R.string.settings_greylist_remove_confirm), name))
            .setNegativeButton(R.string.dialog_cancel, null)
            .setPositiveButton(R.string.dialog_ok) { _, _ -> settingsViewModel.removeGreylistFolder(folder.path) }
            .show()
        AccentTint.buttons(dialog, playerViewModel.accentTarget.value)
    }

    /**
     * Cablea los botones de Genius y YouTube: cada uno abre su diálogo de "Acción requerida" de
     * siempre —[GeniusTokenDialogFragment], [YouTubeApiKeyDialogFragment]— directamente, sin mirar
     * `shouldOfferSetup` (eso es solo para la oferta automática de los otros sitios). Es la única
     * forma de volver a entrar ahí si el usuario rechazó la configuración en su momento, ver la
     * cabecera de la clase.
     */
    private fun setupServices() {
        refreshServiceStatus()

        btnConfigureGenius.setOnClickListener {
            if (childFragmentManager.findFragmentByTag(GeniusTokenDialogFragment.TAG) == null) {
                GeniusTokenDialogFragment.newInstance()
                    .show(childFragmentManager, GeniusTokenDialogFragment.TAG)
            }
        }
        btnConfigureYoutube.setOnClickListener {
            if (childFragmentManager.findFragmentByTag(YouTubeApiKeyDialogFragment.TAG) == null) {
                YouTubeApiKeyDialogFragment.newInstance()
                    .show(childFragmentManager, YouTubeApiKeyDialogFragment.TAG)
            }
        }
        // Los dos diálogos avisan de cómo han acabado tanto si se configura como si se rechaza (ver
        // su RESULT_KEY); aquí interesan los dos casos por igual, porque los dos pueden cambiar lo
        // que hay que pintar (un token/clave nuevo, o un rechazo que vuelve a dejarlo en "No
        // configurado").
        childFragmentManager.setFragmentResultListener(
            GeniusTokenDialogFragment.RESULT_KEY, viewLifecycleOwner
        ) { _, _ -> refreshServiceStatus() }
        childFragmentManager.setFragmentResultListener(
            YouTubeApiKeyDialogFragment.RESULT_KEY, viewLifecycleOwner
        ) { _, _ -> refreshServiceStatus() }
    }

    /** Repinta el estado ("Configurado"/"No configurado") y el texto del botón de cada servicio.
     *  Se llama al abrir la pantalla y después de cada vuelta de sus diálogos. */
    private fun refreshServiceStatus() {
        geniusStatus.setText(
            if (GeniusTokenStore.hasUserToken) R.string.settings_service_status_configured
            else R.string.settings_service_status_not_configured
        )
        btnConfigureGenius.setText(
            if (GeniusTokenStore.hasUserToken) R.string.settings_genius_reconfigure
            else R.string.settings_genius_configure
        )
        youtubeStatus.setText(
            if (YouTubeApiKeyStore.hasUserKey) R.string.settings_service_status_configured
            else R.string.settings_service_status_not_configured
        )
        btnConfigureYoutube.setText(
            if (YouTubeApiKeyStore.hasUserKey) R.string.settings_youtube_reconfigure
            else R.string.settings_youtube_configure
        )
    }

    /**
     * Infla un [R.layout.item_eq_band] por cada banda que reporte [PlayerViewModel.eqBands] (su
     * número y rango dependen del dispositivo, por eso no están fijos en el XML) y cablea todos los
     * mandos del ecualizador. Si el dispositivo no tiene el efecto, la sección entera se deshabilita
     * en vez de dejar sliders que no hacen nada.
     */
    private fun setupEqualizer(bandsContainer: LinearLayout) {
        val bands = playerViewModel.eqBands
        eqUnavailable.isVisible = bands.isEmpty()
        eqSwitch.isEnabled = bands.isNotEmpty()

        val inflater = LayoutInflater.from(requireContext())
        eqBandSliders = bands.map { band ->
            val row = inflater.inflate(R.layout.item_eq_band, bandsContainer, false)
            val bandSlider = row.findViewById<Slider>(R.id.eqBandSlider)
            row.findViewById<TextView>(R.id.eqBandFreq).text = formatFreq(band.centerFreqHz)
            bandSlider.valueFrom = band.minLevelMb.toFloat()
            bandSlider.valueTo = band.maxLevelMb.toFloat()
            bandsContainer.addView(row)
            bandSlider
        }
        eqBandSliders.forEachIndexed { index, bandSlider ->
            bandSlider.addOnChangeListener { _, value, fromUser ->
                if (!fromUser || updatingEqUi) return@addOnChangeListener
                playerViewModel.setEqBandLevel(index, value.toInt())
            }
        }

        eqSwitch.setOnCheckedChangeListener { _, checked ->
            if (updatingEqUi) return@setOnCheckedChangeListener
            playerViewModel.setEqEnabled(checked)
        }

        setupEqPresets()

        preGainSlider.addOnChangeListener { _, value, fromUser ->
            if (!fromUser || updatingEqUi) return@addOnChangeListener
            playerViewModel.setEqPreGain(value.toInt())
        }

        bassBoostUnsupported.isVisible = !playerViewModel.bassBoostSupported
        bassBoostSlider.addOnChangeListener { _, value, fromUser ->
            if (!fromUser || updatingEqUi) return@addOnChangeListener
            playerViewModel.setBassBoostStrength(value.toInt())
        }

        virtualizerUnsupported.isVisible = !playerViewModel.virtualizerSupported
        virtualizerSlider.addOnChangeListener { _, value, fromUser ->
            if (!fromUser || updatingEqUi) return@addOnChangeListener
            playerViewModel.setVirtualizerStrength(value.toInt())
        }

        btnResetEq.isEnabled = bands.isNotEmpty()
        btnResetEq.setOnClickListener { playerViewModel.resetEqualizer() }

        setupAdditionalOptions()
    }

    /**
     * Refuerzo de graves, sonido envolvente, reverberación y compresor de rango dinámico: los
     * cuatro efectos que no son bandas del ecualizador (ver el bloque "Ecualizador" de
     * [PlayerViewModel]). Van tras la casilla "Opciones adicionales", ocultos hasta que se marca, y
     * cada uno lleva un botón de ayuda que explica qué hace y por qué no basta con los sliders
     * verticales.
     */
    private fun setupAdditionalOptions() {
        additionalOptionsContainer.isVisible = additionalOptionsCheck.isChecked
        additionalOptionsCheck.setOnCheckedChangeListener { _, checked ->
            additionalOptionsContainer.isVisible = checked
        }

        requireView().findViewById<View>(R.id.btnHelpBassBoost).setOnClickListener {
            showHelpDialog(R.string.settings_eq_bass_boost_help_title, R.string.settings_eq_bass_boost_help_body)
        }
        requireView().findViewById<View>(R.id.btnHelpVirtualizer).setOnClickListener {
            showHelpDialog(R.string.settings_eq_virtualizer_help_title, R.string.settings_eq_virtualizer_help_body)
        }
        requireView().findViewById<View>(R.id.btnHelpReverb).setOnClickListener {
            showHelpDialog(R.string.settings_eq_reverb_help_title, R.string.settings_eq_reverb_help_body)
        }
        requireView().findViewById<View>(R.id.btnHelpDynamics).setOnClickListener {
            showHelpDialog(R.string.settings_eq_dynamics_help_title, R.string.settings_eq_dynamics_help_body)
        }

        val reverbAdapter = ArrayAdapter(
            requireContext(), android.R.layout.simple_spinner_item, playerViewModel.reverbPresetNames
        )
        reverbAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        reverbSpinner.adapter = reverbAdapter
        reverbSpinner.isEnabled = playerViewModel.reverbSupported
        reverbUnsupported.isVisible = !playerViewModel.reverbSupported
        reverbSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (updatingEqUi) return
                playerViewModel.setReverbPreset(position)
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        dynamicsUnsupported.isVisible = !playerViewModel.dynamicsProcessingSupported
        dynamicsSlider.addOnChangeListener { _, value, fromUser ->
            if (!fromUser || updatingEqUi) return@addOnChangeListener
            playerViewModel.setDynamicsStrength(value.toInt())
        }
    }

    /** Diálogo de ayuda de un control del ecualizador: qué hace y por qué está ahí. */
    private fun showHelpDialog(titleRes: Int, bodyRes: Int) {
        val dialog = AlertDialog.Builder(requireContext())
            .setTitle(titleRes)
            .setMessage(bodyRes)
            .setPositiveButton(R.string.dialog_ok, null)
            .show()
        AccentTint.buttons(dialog, playerViewModel.accentTarget.value)
    }

    /**
     * Monta el desplegable de presets: los predefinidos, luego "Usuario" (el que se selecciona
     * solo al tocar cualquier control a mano, ver [PlayerViewModel.markEqAsModified]) y al final
     * los guardados por el usuario. Elegir uno aplica sus valores; el propio ViewModel decide si
     * lo que se ha elegido es un preset de verdad o el aviso "Usuario" (que no hace nada).
     */
    private fun setupEqPresets() {
        presetsAdapter = ArrayAdapter(requireContext(), android.R.layout.simple_spinner_item)
        presetsAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        eqPresetsSpinner.adapter = presetsAdapter
        eqPresetsSpinner.isEnabled = playerViewModel.eqBands.isNotEmpty()
        btnSavePreset.isEnabled = playerViewModel.eqBands.isNotEmpty()

        refreshPresetSpinnerItems(playerViewModel.userPresets.value)
        selectPresetInSpinner(playerViewModel.currentPresetName.value)

        eqPresetsSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (updatingPresetSpinner) return
                presetsAdapter.getItem(position)?.let(playerViewModel::applyPreset)
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        btnSavePreset.setOnClickListener { showSavePresetDialog() }
        btnDeletePreset.setOnClickListener { showDeletePresetConfirm() }
    }

    /** Reconstruye la lista de nombres del desplegable: predefinidos, "Usuario", guardados. */
    private fun refreshPresetSpinnerItems(userPresets: List<EqPreset>) {
        val items = mutableListOf<String>()
        items.addAll(playerViewModel.predefinedPresetNames)
        items.add(playerViewModel.userModifiedPresetName)
        items.addAll(userPresets.map { it.name })
        presetsAdapter.clear()
        presetsAdapter.addAll(items)
    }

    /** Pone [name] como seleccionado en el desplegable sin disparar `applyPreset`. */
    private fun selectPresetInSpinner(name: String) {
        val position = presetsAdapter.getPosition(name)
        if (position < 0) return
        updatingPresetSpinner = true
        eqPresetsSpinner.setSelection(position)
        updatingPresetSpinner = false
    }

    /** La papelera de borrar preset solo tiene sentido si lo seleccionado es un preset guardado. */
    private fun updateDeletePresetButtonVisibility(currentName: String, userPresetNames: List<String>) {
        btnDeletePreset.isVisible = currentName in userPresetNames
    }

    /** Pide un nombre y guarda la configuración actual (bandas + refuerzos) como preset nuevo. */
    private fun showSavePresetDialog() {
        val padding = (16 * resources.displayMetrics.density).toInt()
        val accent = playerViewModel.accentTarget.value
        val input = EditText(requireContext()).apply {
            hint = getString(R.string.settings_eq_save_preset_name)
            val current = playerViewModel.currentPresetName.value
            if (current != playerViewModel.userModifiedPresetName) setText(current)
            // Mismo tinte por estados que en PlaylistsFragment.showNameDialog para la rayita de
            // debajo del campo: sin esto se queda en el amarillo fijo de colorControlActivated.
            backgroundTintList = AccentTint.underline(requireContext(), accent)
        }
        val container = FrameLayout(requireContext()).apply {
            setPadding(padding, padding / 2, padding, 0)
            addView(input)
        }
        val dialog = AlertDialog.Builder(requireContext())
            .setTitle(R.string.settings_eq_save_preset)
            .setView(container)
            .setNegativeButton(R.string.dialog_cancel, null)
            .setPositiveButton(R.string.dialog_ok) { _, _ ->
                val name = input.text.toString().trim()
                val reserved = playerViewModel.predefinedPresetNames + playerViewModel.userModifiedPresetName
                if (name.isEmpty() || name in reserved) {
                    toast(R.string.settings_eq_preset_name_invalid)
                } else {
                    playerViewModel.saveUserPreset(name)
                    toast(R.string.settings_eq_preset_saved)
                }
            }
            .show()
        AccentTint.buttons(dialog, playerViewModel.accentTarget.value)
    }

    /** Confirmación antes de borrar el preset guardado que esté seleccionado ahora mismo. */
    private fun showDeletePresetConfirm() {
        val name = playerViewModel.currentPresetName.value
        if (playerViewModel.userPresets.value.none { it.name == name }) return
        val dialog = AlertDialog.Builder(requireContext())
            .setTitle(R.string.settings_eq_delete_preset)
            .setMessage(TextUtils.expandTemplate(resources.getText(R.string.settings_eq_delete_preset_confirm), name))
            .setNegativeButton(R.string.dialog_cancel, null)
            .setPositiveButton(R.string.dialog_ok) { _, _ ->
                playerViewModel.deleteUserPreset(name)
                toast(R.string.settings_eq_preset_deleted)
            }
            .show()
        AccentTint.buttons(dialog, playerViewModel.accentTarget.value)
    }

    /** "230" -> "230 Hz", "1200" -> "1.2 kHz". Con Locale.ROOT para que el punto no cambie con el idioma. */
    private fun formatFreq(hz: Int): String =
        if (hz >= 1000) String.format(java.util.Locale.ROOT, "%.1f kHz", hz / 1000f) else "$hz Hz"

    /**
     * Con el interruptor apagado, [eqOptionsContainer] entero se oculta (presets, bandas, ganancia
     * previa, reinicio y "Opciones adicionales"): es la primera de las dos capas de ocultación de
     * la sección. La segunda es [additionalOptionsContainer], que depende de
     * [additionalOptionsCheck] y no de este interruptor.
     *
     * Los refuerzos (graves, envolvente, reverberación, dinámica) además se deshabilitan si el
     * dispositivo no los soporta, aunque el interruptor esté encendido: eso es independiente de la
     * visibilidad y ya se anuncia con el texto "no disponible" de cada uno.
     */
    private fun applyEqInteractivity(enabled: Boolean) {
        eqOptionsContainer.isVisible = enabled
        bassBoostSlider.isEnabled = enabled && playerViewModel.bassBoostSupported
        virtualizerSlider.isEnabled = enabled && playerViewModel.virtualizerSupported
        reverbSpinner.isEnabled = enabled && playerViewModel.reverbSupported
        dynamicsSlider.isEnabled = enabled && playerViewModel.dynamicsProcessingSupported
    }

    private fun setupBoostControls() {
        // `fromUser` distingue mover el slider con el dedo de moverlo por código: solo el primero es
        // un cambio de verdad del usuario.
        slider.addOnChangeListener { _, value, fromUser ->
            if (!fromUser || updatingUi) return@addOnChangeListener
            playerViewModel.setVolumeBoost(value.toInt())
        }

        ruler.onValueChanged = { value ->
            if (!updatingUi) playerViewModel.setVolumeBoost(value)
        }

        valueInput.doAfterTextChanged { text ->
            if (updatingUi) return@doAfterTextChanged
            // Solo se aplica si lo escrito ya es un número válido. Mientras se teclea "120" se pasa
            // por "1" y por "12": corregirlos al vuelo al mínimo pelearía con el usuario, así que
            // los valores fuera de rango se dejan estar y se cuadran al terminar (ver
            // [normalizeInput]).
            val typed = text?.toString()?.toIntOrNull() ?: return@doAfterTextChanged
            if (typed >= BOOST_MIN_PERCENT) playerViewModel.setVolumeBoost(typed)
        }

        // Al pulsar "hecho" o al perder el foco, lo escrito se cuadra con lo que de verdad se ha
        // aplicado (por si se quedó "5" o "9999" con el límite puesto).
        valueInput.setOnEditorActionListener { _, _, _ ->
            normalizeInput()
            hideKeyboard()
            true
        }
        valueInput.setOnFocusChangeListener { _, hasFocus -> if (!hasFocus) normalizeInput() }

        // setOnClickListener y no setOnCheckedChangeListener: hay que poder devolver la casilla a su
        // sitio cuando se rechaza el cambio, y con el listener de "checked" eso volvería a
        // dispararlo y entraría en bucle.
        noLimitCheck.setOnClickListener { tryDisableLimit(noLimitCheck.isChecked) }
    }

    /**
     * Pide al ViewModel quitar (o reponer) el tope y reacciona a lo que conteste.
     *
     * Reponerlo siempre se puede. Quitarlo depende de por dónde esté saliendo el sonido:
     *
     * - **Nada en la oreja** (altavoz del móvil, altavoz Bluetooth, coche…) — se aplica.
     * - **Auriculares** — se rechaza y se explica.
     * - **Bluetooth sin identificar** — no se rechaza del todo: falta el permiso para preguntarle al
     *   aparato qué es, así que se le pide al usuario y, si lo concede, se vuelve a intentar. Es
     *   mejor que dar un «no» sin explicación cuando lo conectado es un altavoz.
     */
    private fun tryDisableLimit(wanted: Boolean) {
        when (playerViewModel.setLimitDisabled(wanted)) {
            Headphones.Check.NONE -> Unit  // Aplicado; la casilla ya está donde toca.

            Headphones.Check.CONNECTED -> {
                noLimitCheck.isChecked = false
                toast(R.string.settings_boost_no_limit_headphones)
            }

            Headphones.Check.UNKNOWN_BLUETOOTH -> {
                noLimitCheck.isChecked = false
                // Antes de Android 12 no hay ningún permiso que pedir: si aun así no se ha podido
                // identificar el aparato, no hay nada más que hacer que explicarlo.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    requestBluetoothPermission.launch(Manifest.permission.BLUETOOTH_CONNECT)
                } else {
                    toast(R.string.settings_boost_device_unknown)
                }
            }
        }
    }

    /**
     * Petición del permiso de Bluetooth. Se registra como campo porque `registerForActivityResult`
     * exige hacerlo **antes** de que el fragmento llegue a STARTED: si se llamara desde el clic de
     * la casilla, ya sería tarde y reventaría.
     *
     * Si el usuario concede, se reintenta quitar el tope: ahora la comprobación ya sabrá si el
     * aparato es un altavoz (y entonces se aplica) o unos auriculares (y entonces se rechaza con su
     * aviso). Si no concede, se explica por qué se queda el tope.
     */
    private val requestBluetoothPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                // Si sale bien, la casilla se marca sola: el cambio llega por el flujo
                // `limitDisabled` y lo pinta showMode().
                tryDisableLimit(true)
            } else {
                toast(R.string.settings_boost_bluetooth_denied)
            }
        }

    private fun toast(resId: Int) {
        Toast.makeText(requireContext(), resId, Toast.LENGTH_LONG).show()
    }

    /** Deja en la caja de texto el valor que de verdad está aplicado. */
    private fun normalizeInput() {
        updatingUi = true
        valueInput.setText(playerViewModel.volumeBoost.value.toString())
        updatingUi = false
    }

    /**
     * Caja de texto del umbral de "Otros" (ver [ArtistGroupingPreferences][com.untar.ultimusic.data.ArtistGroupingPreferences]).
     * Mismo patrón que [valueInput]/[normalizeInput] pero sin slider ni regla que sincronizar: se
     * aplica en caliente mientras lo escrito ya es un número válido, y al terminar (tecla "hecho" o
     * perder el foco) se cuadra con lo que de verdad quedó guardado, por si se quedó vacío o a medio
     * escribir.
     */
    private fun setupArtistGrouping() {
        artistGroupingValue.doAfterTextChanged { text ->
            if (updatingArtistGroupingUi) return@doAfterTextChanged
            val typed = text?.toString()?.toIntOrNull() ?: return@doAfterTextChanged
            settingsViewModel.setArtistGroupingThreshold(typed)
        }
        artistGroupingValue.setOnEditorActionListener { _, _, _ ->
            normalizeArtistGroupingInput()
            val imm = requireContext().getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.hideSoftInputFromWindow(artistGroupingValue.windowToken, 0)
            artistGroupingValue.clearFocus()
            true
        }
        artistGroupingValue.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) normalizeArtistGroupingInput()
        }
    }

    private fun showArtistGroupingValue(value: Int) {
        updatingArtistGroupingUi = true
        if (artistGroupingValue.text.toString() != value.toString()) {
            artistGroupingValue.setText(value.toString())
        }
        updatingArtistGroupingUi = false
    }

    private fun normalizeArtistGroupingInput() {
        showArtistGroupingValue(settingsViewModel.artistGroupingThreshold.value)
    }

    /**
     * Sigue el estado del [PlayerViewModel] y repinta los controles.
     *
     * `repeatOnLifecycle(STARTED)` hace que la escucha se pare al irse la pantalla a segundo plano y
     * se reanude al volver, en vez de quedarse recibiendo cambios para una vista que no se ve.
     */
    /**
     * El acceso a UltiMusic Recount, el último de la pantalla. No tiene estado que refrescar (a
     * diferencia de Genius/YouTube, que enseñan si están configurados): es solo una puerta.
     *
     * Se abre sobre el `childFragmentManager` y no sobre el de la actividad porque este diálogo ya
     * está a pantalla completa y el Recount se muestra ENCIMA, dentro de él: el mismo criterio que
     * sigue [FolderPickerDialogFragment] aquí mismo. Al cerrarlo se vuelve a Ajustes, no a la
     * biblioteca.
     */
    private fun setupRecount(openButton: TextView) {
        // Solo existe cuando hay Recount: en diciembre y con escuchas este año, igual que la
        // notificación y el aviso de arranque (ver RecountReminder.isAvailable). Se decide al abrir
        // Ajustes; arranca oculto hasta que responde la BD para que no aparezca y desaparezca.
        val recountGroup = requireView().findViewById<View>(R.id.recountGroup)
        recountGroup.visibility = View.GONE
        viewLifecycleOwner.lifecycleScope.launch {
            val available = RecountReminder.isAvailable(requireContext().applicationContext)
            recountGroup.visibility = if (available) View.VISIBLE else View.GONE
        }
        openButton.setOnClickListener {
            // Entrar desde aquí también apaga el aviso de este año (ver RecountReminder.markSeen).
            RecountReminder.markSeen(requireContext())
            RecountDialogFragment.show(childFragmentManager)
        }
    }

    // --- Copia de seguridad (ver BackupArchive) ---

    private val exportBackupLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
            if (uri == null) return@registerForActivityResult
            runBackupTask { app ->
                val ok = BackupArchive.export(app, uri)
                Toast.makeText(
                    app,
                    if (ok) R.string.settings_backup_export_done else R.string.settings_backup_export_failed,
                    Toast.LENGTH_LONG
                ).show()
            }
        }

    private val importBackupLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@registerForActivityResult
            val dialog = AlertDialog.Builder(requireContext())
                .setTitle(R.string.settings_backup_import)
                .setMessage(R.string.settings_backup_import_confirm)
                .setNegativeButton(R.string.dialog_cancel, null)
                .setPositiveButton(R.string.dialog_ok) { _, _ -> importBackup(uri) }
                .show()
            AccentTint.buttons(dialog, playerViewModel.accentTarget.value)
        }

    private fun setupBackup(exportButton: TextView, importButton: TextView) {
        exportButton.setOnClickListener {
            if (!backupInProgress) exportBackupLauncher.launch(BackupArchive.suggestedName())
        }
        importButton.setOnClickListener {
            // Algunos gestores de archivos no etiquetan los .zip como application/zip.
            if (!backupInProgress) importBackupLauncher.launch(arrayOf("application/zip", "application/octet-stream", "application/x-zip-compressed"))
        }
    }

    private fun importBackup(uri: Uri) = runBackupTask { app ->
        when (BackupArchive.import(app, uri)) {
            BackupArchive.ImportResult.OK -> {
                // Como al restaurar la antigua copia de la BD: la nueva solo entra al arrancar de
                // cero (ver UltiMusicDatabase.restoreFromBackupIfNeeded), así que se reinicia ya.
                Toast.makeText(app, R.string.settings_backup_import_done, Toast.LENGTH_LONG).show()
                kotlinx.coroutines.delay(1000)   // que dé tiempo a verse antes de que muera el proceso
                app.packageManager.getLaunchIntentForPackage(app.packageName)?.let {
                    app.startActivity(
                        it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    )
                }
                android.os.Process.killProcess(android.os.Process.myPid())
            }
            BackupArchive.ImportResult.TOO_NEW -> Toast.makeText(app, R.string.settings_backup_import_too_new, Toast.LENGTH_LONG).show()
            BackupArchive.ImportResult.INVALID -> Toast.makeText(app, R.string.settings_backup_import_invalid, Toast.LENGTH_LONG).show()
        }
    }

    /**
     * Lanza [block] con un aviso de "trabajando" y sin permitir otra a la vez. Va en [backupScope]
     * (de proceso), no en el del fragmento: si el usuario cierra Ajustes a mitad, la importación
     * tiene que llegar igual al reinicio, y el aviso final salir igual (con el contexto de la app).
     */
    private fun runBackupTask(block: suspend (Context) -> Unit) {
        val app = requireContext().applicationContext
        backupInProgress = true
        Toast.makeText(app, R.string.settings_backup_working, Toast.LENGTH_SHORT).show()
        backupScope.launch {
            try {
                block(app)
            } finally {
                backupInProgress = false
            }
        }
    }

    private fun observeState() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    playerViewModel.volumeBoost.collect { percent -> showValue(percent) }
                }
                launch {
                    settingsViewModel.visibleRoots.collect { roots -> libraryRootAdapter.submit(roots) }
                }
                launch {
                    settingsViewModel.greylistFolders.collect { folders -> greylistAdapter.submit(folders) }
                }
                launch {
                    settingsViewModel.artistGroupingThreshold.collect { value -> showArtistGroupingValue(value) }
                }
                launch { settingsViewModel.refreshProgress.collect(::showRefreshProgress) }
                launch { SleepTimerPreferences.minutes.collect { showIntValue(sleepTimerValue, it) } }
                launch { MinDurationPreferences.seconds.collect { showIntValue(minDurationValue, it) } }
                launch { DynamicColorPreferences.enabled.collect { showSwitch(dynamicColorSwitch, it) } }
                launch { AccentThemePreferences.color.collect(::showAccentThemeSelection) }
                launch { KeepScreenOnPreferences.enabled.collect { showSwitch(keepScreenOnSwitch, it) } }
                launch { ArtistSeparatorPreferences.separators.collect(::showArtistSeparators) }
                launch {
                    playerViewModel.limitDisabled.collect { disabled ->
                        showMode(disabled)
                        // Se vuelve a pintar el valor porque al cambiar de mando hay que pasárselo
                        // al que acaba de aparecer.
                        showValue(playerViewModel.volumeBoost.value)
                    }
                }
                launch {
                    playerViewModel.eqEnabled.collect { enabled ->
                        updatingEqUi = true
                        eqSwitch.isChecked = enabled
                        updatingEqUi = false
                        applyEqInteractivity(enabled)
                    }
                }
                launch {
                    playerViewModel.eqBandLevels.collect { levels ->
                        updatingEqUi = true
                        levels.forEachIndexed { index, level ->
                            eqBandSliders.getOrNull(index)?.let { s ->
                                val clamped = level.toFloat().coerceIn(s.valueFrom, s.valueTo)
                                if (s.value != clamped) s.value = clamped
                            }
                        }
                        updatingEqUi = false
                    }
                }
                launch {
                    playerViewModel.bassBoostStrength.collect { percent ->
                        updatingEqUi = true
                        bassBoostSlider.value = percent.toFloat()
                        updatingEqUi = false
                    }
                }
                launch {
                    playerViewModel.virtualizerStrength.collect { percent ->
                        updatingEqUi = true
                        virtualizerSlider.value = percent.toFloat()
                        updatingEqUi = false
                    }
                }
                launch {
                    playerViewModel.reverbPreset.collect { preset ->
                        updatingEqUi = true
                        if (reverbSpinner.selectedItemPosition != preset) reverbSpinner.setSelection(preset)
                        updatingEqUi = false
                    }
                }
                launch {
                    playerViewModel.dynamicsStrength.collect { percent ->
                        updatingEqUi = true
                        dynamicsSlider.value = percent.toFloat()
                        updatingEqUi = false
                    }
                }
                launch {
                    playerViewModel.eqPreGain.collect { percent ->
                        updatingEqUi = true
                        preGainSlider.value = percent.toFloat()
                        updatingEqUi = false
                    }
                }
                // El desplegable de presets y la papelera de borrar siguen tanto el preset activo
                // como la lista de guardados: cualquiera de los dos puede cambiar por separado (un
                // preset nuevo guardado, o simplemente tocar una banda a mano y pasar a "Usuario").
                launch {
                    playerViewModel.currentPresetName.collect { name ->
                        selectPresetInSpinner(name)
                        updateDeletePresetButtonVisibility(name, playerViewModel.userPresets.value.map { it.name })
                    }
                }
                launch {
                    playerViewModel.userPresets.collect { presets ->
                        refreshPresetSpinnerItems(presets)
                        selectPresetInSpinner(playerViewModel.currentPresetName.value)
                        updateDeletePresetButtonVisibility(playerViewModel.currentPresetName.value, presets.map { it.name })
                    }
                }
                // Los mandos se tiñen con el color de la canción que suena, como las pestañas y el
                // mini-reproductor (ver `MainActivity.setupDynamicColor`). Los títulos de sección y
                // subsección y los interruptores (ecualizador, cada carpeta de la lista gris)
                // llevaban el amarillo fijo del XML/tema aunque sonara una canción de otro color;
                // ahora siguen el mismo acento que el resto.
                launch {
                    playerViewModel.accentColor.collect { accent ->
                        val tint = ColorStateList.valueOf(accent)
                        audioSectionTitle.setTextColor(accent)
                        visualSectionTitle.setTextColor(accent)
                        languageTitle.setTextColor(accent)
                        languageCells.forEach { (_, cell) ->
                            AccentTint.stroke(cell, R.id.flagSelectedBorder, accent, R.dimen.flag_selected_stroke_width)
                        }
                        boostTitle.setTextColor(accent)
                        slider.trackActiveTintList = tint
                        slider.thumbTintList = tint
                        ruler.accentColor = accent
                        noLimitCheck.buttonTintList = tint
                        additionalOptionsCheck.buttonTintList = tint
                        libraryRootsTitle.setTextColor(accent)
                        greylistTitle.setTextColor(accent)
                        // Solo al terminar el fundido: setAccent hace notifyDataSetChanged.
                        if (accent == playerViewModel.accentTarget.value) greylistAdapter.setAccent(accent)
                        addAllLyricsTitle.setTextColor(accent)
                        eqTitle.setTextColor(accent)
                        // Solo se tiñe la pista (parte exterior) y solo en el estado encendido; el
                        // pomo se deja con el tinte por defecto del tema y el estado apagado
                        // mantiene su gris de fábrica en vez del acento.
                        eqSwitch.trackTintList = DynamicColor.switchTrackTint(accent, eqSwitchDefaultTrackTint)
                        eqBandSliders.forEach { s ->
                            s.trackActiveTintList = tint
                            s.thumbTintList = tint
                        }
                        preGainSlider.trackActiveTintList = tint
                        preGainSlider.thumbTintList = tint
                        bassBoostSlider.trackActiveTintList = tint
                        bassBoostSlider.thumbTintList = tint
                        virtualizerSlider.trackActiveTintList = tint
                        virtualizerSlider.thumbTintList = tint
                        dynamicsSlider.trackActiveTintList = tint
                        dynamicsSlider.thumbTintList = tint
                        servicesSectionTitle.setTextColor(accent)
                        backupSectionTitle.setTextColor(accent)
                        geniusTitle.setTextColor(accent)
                        youtubeTitle.setTextColor(accent)
                        recountSectionTitle.setTextColor(accent)
                        sleepTimerTitle.setTextColor(accent)
                        backgroundTitle.setTextColor(accent)
                        themeTitle.setTextColor(accent)
                        dynamicColorTitle.setTextColor(accent)
                        accentThemeTitle.setTextColor(accent)
                        (accentThemeCells.map { it.second } + accentThemeCustomCell).forEach { cell ->
                            AccentTint.stroke(cell, R.id.swatchSelectedRing, accent, R.dimen.flag_selected_stroke_width)
                        }
                        for (i in 0 until themeGroup.childCount) {
                            (themeGroup.getChildAt(i) as? MaterialRadioButton)?.buttonTintList = tint
                        }
                        dynamicColorSwitch.trackTintList = DynamicColor.switchTrackTint(accent, dynamicColorSwitchDefaultTrackTint)
                        keepScreenOnSwitch.trackTintList = DynamicColor.switchTrackTint(accent, keepScreenOnSwitchDefaultTrackTint)
                        if (accent == playerViewModel.accentTarget.value) {
                            backgroundAdapter.setAccent(accent)
                            for (i in 0 until artistSeparatorsGroup.childCount) {
                                (artistSeparatorsGroup.getChildAt(i) as? Chip)?.chipStrokeColor = tint
                            }
                        }
                    }
                }
                // Si se conectan auriculares con el límite quitado, el ViewModel lo repone solo; aquí
                // solo hay que contarlo, porque el cambio de la casilla ya llega por el flujo de arriba.
                launch {
                    playerViewModel.limitForcedByHeadphones.collect {
                        Toast.makeText(
                            requireContext(),
                            R.string.settings_boost_no_limit_headphones,
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        }
    }

    /** Enseña el mando que toca: slider con límite, regla sin él. */
    private fun showMode(limitDisabled: Boolean) {
        updatingUi = true
        noLimitCheck.isChecked = limitDisabled
        slider.isVisible = !limitDisabled
        ruler.isVisible = limitDisabled
        updatingUi = false
    }

    /** Pone [percent] en los tres controles sin que se avisen entre ellos. */
    private fun showValue(percent: Int) {
        updatingUi = true
        // El slider revienta si se le da un valor fuera de su rango, así que se recorta: con el
        // límite quitado el valor puede pasar de 150 mientras el slider sigue existiendo (oculto).
        slider.value = percent.coerceIn(BOOST_MIN_PERCENT, BOOST_LIMIT_PERCENT).toFloat()
        if (ruler.currentValue != percent) ruler.setValue(percent, notify = false)
        // Solo se reescribe la caja si dice otra cosa: si no, escribir en ella movería el cursor al
        // principio a cada tecla.
        if (valueInput.text.toString() != percent.toString()) {
            valueInput.setText(percent.toString())
            valueInput.setSelection(valueInput.text.length)
        }
        updatingUi = false
    }

    private fun hideKeyboard() {
        val imm = requireContext().getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(valueInput.windowToken, 0)
        valueInput.clearFocus()
    }

    companion object {
        const val TAG = "settings"

        /** Ver [runBackupTask]: sobrevive al fragmento. */
        private val backupScope = kotlinx.coroutines.CoroutineScope(
            kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main
        )

        @Volatile
        private var backupInProgress = false    }
}
