package com.untar.ultimusic.ui.settings.settingsdialog

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.view.View
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.RadioGroup
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.radiobutton.MaterialRadioButton
import com.untar.ultimusic.R
import com.untar.ultimusic.appearance.DynamicColor
import com.untar.ultimusic.data.AccentThemePreferences
import com.untar.ultimusic.data.BackgroundPreferences
import com.untar.ultimusic.data.DynamicColorPreferences
import com.untar.ultimusic.data.KeepScreenOnPreferences
import com.untar.ultimusic.data.ThemePreferences
import com.untar.ultimusic.helpers.views.AccentTint
import com.untar.ultimusic.ui.library.colorpicker.ColorPickerView
import com.untar.ultimusic.ui.settings.BackgroundPickerAdapter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** El aspecto de la app: imagen de fondo, tema claro u oscuro, color dinámico, color del tema y pantalla encendida. */
class AppearanceSection(fragment: Fragment) : SettingsSection(fragment) {

    private lateinit var backgroundAdapter: BackgroundPickerAdapter
    private lateinit var themeGroup: RadioGroup
    private lateinit var dynamicColorSwitch: MaterialSwitch
    private var dynamicColorSwitchDefaultTrackTint: ColorStateList? = null
    private lateinit var accentThemeGrid: GridLayout
    private lateinit var keepScreenOnSwitch: MaterialSwitch
    private var keepScreenOnSwitchDefaultTrackTint: ColorStateList? = null

    /** Una celda por color de [AccentThemePreferences.PRESETS], en su orden (ver [setupAccentTheme]). */
    private val accentThemeCells = mutableListOf<Pair<Int, View>>()

    /** La última celda: el botón del color picker, que también marca un color elegido con él. */
    private lateinit var accentThemeCustomCell: View

    /** Si los interruptores los está moviendo la app y no el usuario (ver [showSwitch]). */
    private var updatingUi = false

    override fun bind(view: View) {
        themeGroup = view.findViewById(R.id.themeGroup)
        dynamicColorSwitch = view.findViewById(R.id.dynamicColorSwitch)
        dynamicColorSwitchDefaultTrackTint = dynamicColorSwitch.trackTintList
        accentThemeGrid = view.findViewById(R.id.accentThemeGrid)
        keepScreenOnSwitch = view.findViewById(R.id.keepScreenOnSwitch)
        keepScreenOnSwitchDefaultTrackTint = keepScreenOnSwitch.trackTintList

        setupBackground(view.findViewById(R.id.backgroundRecycler))
        setupTheme()
        setupAccentTheme()
        dynamicColorSwitch.setOnCheckedChangeListener { _, checked ->
            if (!updatingUi) DynamicColorPreferences.set(checked)
        }
        keepScreenOnSwitch.setOnCheckedChangeListener { _, checked ->
            if (!updatingUi) KeepScreenOnPreferences.set(checked)
        }
    }

    override fun observe(scope: CoroutineScope) {
        scope.launch { DynamicColorPreferences.enabled.collect { showSwitch(dynamicColorSwitch, it) } }
        scope.launch { AccentThemePreferences.color.collect(::showAccentThemeSelection) }
        scope.launch { KeepScreenOnPreferences.enabled.collect { showSwitch(keepScreenOnSwitch, it) } }
    }

    override fun tint(accent: Int) {
        (accentThemeCells.map { it.second } + accentThemeCustomCell).forEach { cell ->
            AccentTint.stroke(cell, R.id.swatchSelectedRing, accent, R.dimen.flag_selected_stroke_width)
        }
        for (i in 0 until themeGroup.childCount) {
            (themeGroup.getChildAt(i) as? MaterialRadioButton)?.buttonTintList = ColorStateList.valueOf(accent)
        }
        dynamicColorSwitch.trackTintList = DynamicColor.switchTrackTint(accent, dynamicColorSwitchDefaultTrackTint)
        keepScreenOnSwitch.trackTintList = DynamicColor.switchTrackTint(accent, keepScreenOnSwitchDefaultTrackTint)
        if (isFinalAccent(accent)) backgroundAdapter.setAccent(accent)
    }

    private fun showSwitch(switch: MaterialSwitch, checked: Boolean) {
        if (switch.isChecked == checked) return
        updatingUi = true
        switch.isChecked = checked
        updatingUi = false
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
        fragment.viewLifecycleOwner.lifecycleScope.launch {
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
        fragment.registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            if (uri == null) return@registerForActivityResult
            val appContext = context.applicationContext
            fragment.lifecycleScope.launch {
                val ok = withContext(Dispatchers.IO) {
                    BackgroundPreferences.importImage(appContext, uri)
                }
                if (!ok && fragment.isAdded) toast(R.string.settings_background_upload_error)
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

    /**
     * El selector del tema de color ([AccentThemePreferences]): 2 filas de 7 círculos, los 13 colores
     * fijos y, al final, el botón del color picker (un arcoíris; con un color propio elegido, ese color
     * en el centro del arcoíris). El anillo de seleccionado lo mueve [showAccentThemeSelection].
     */
    private fun setupAccentTheme() {
        val names = listOf(
            R.string.accent_color_red, R.string.accent_color_orange, R.string.accent_color_yellow,
            R.string.accent_color_lime, R.string.accent_color_green, R.string.accent_color_turquoise,
            R.string.accent_color_light_blue, R.string.accent_color_blue, R.string.accent_color_navy,
            R.string.accent_color_purple, R.string.accent_color_fuchsia, R.string.accent_color_pink,
            R.string.accent_color_gray,
        )
        // Tamaño fijo (el del XML), no wrap_content: con columnas de peso, una celda que se
        // mide "a lo que quepa" se come la fila entera.
        val cellSize = (44 * context.resources.displayMetrics.density).toInt()
        fun addCell(index: Int, description: Int, onClick: () -> Unit) =
            accentThemeGrid.addOption(R.layout.item_accent_swatch, index, context.getString(description), cellSize, onClick)

        accentThemeGrid.removeAllViews()
        accentThemeCells.clear()
        AccentThemePreferences.PRESETS.forEachIndexed { index, color ->
            val cell = addCell(index, names[index]) { AccentThemePreferences.set(color) }
            cell.findViewById<View>(R.id.swatchColor).background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(color)
            }
            accentThemeCells += color to cell
        }
        accentThemeCustomCell = addCell(
            AccentThemePreferences.PRESETS.size,
            R.string.settings_accent_theme_custom,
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
    private fun customSwatchDrawable(custom: Int?): Drawable {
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
        val inset = (6 * context.resources.displayMetrics.density).toInt()
        return LayerDrawable(arrayOf(rainbow, center)).apply {
            setLayerInset(1, inset, inset, inset, inset)
        }
    }

    /**
     * El color picker del tema (el mismo [com.untar.ultimusic.ui.library.colorpicker.ColorPickerView]
     * de las etiquetas). Lo elegido pasa por [DynamicColor.forTheme] antes de guardarse.
     */
    private fun showAccentColorPicker() {
        val accent = playerViewModel.accentTarget.value
        val picker = ColorPickerView(context)
        val padding = (20 * context.resources.displayMetrics.density).toInt()
        val content = FrameLayout(context).apply {
            setPadding(padding, padding / 2, padding, 0)
            addView(picker)
        }
        picker.setAccentTint(accent)
        picker.setColor(AccentThemePreferences.color.value)
        val dialog = AlertDialog.Builder(context)
            .setTitle(R.string.settings_accent_theme_custom)
            .setView(content)
            .setNegativeButton(R.string.dialog_cancel, null)
            .setPositiveButton(R.string.dialog_ok) { _, _ ->
                AccentThemePreferences.set(DynamicColor.forTheme(picker.getColor()))
            }
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(accent)
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(accent)
            AccentTint.title(dialog, accent)
        }
        dialog.show()
    }
}
