package com.untar.ultimusic.ui.settings.settingsdialog

import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.Spinner
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import com.untar.ultimusic.R
import com.untar.ultimusic.appearance.AppLocale
import com.untar.ultimusic.helpers.views.AccentTint

/** El selector de idioma: la cuadrícula de banderas y, si el idioma tiene varios alfabetos, su desplegable. */
class LanguageSection(fragment: Fragment) : SettingsSection(fragment) {

    private lateinit var languageGrid: GridLayout
    private lateinit var scriptSpinner: Spinner

    /** Una casilla por idioma, en el orden de [AppLocale.LANGUAGES] (ver [fillGrid]). */
    private val languageCells = mutableListOf<Pair<AppLocale.Language, View>>()

    /** El idioma cuyas opciones tiene ahora mismo el desplegable de alfabeto (null si ninguno). */
    private var spinnerChoice: AppLocale.ScriptChoice? = null

    override fun bind(view: View) {
        languageGrid = view.findViewById(R.id.languageGrid)
        scriptSpinner = view.findViewById(R.id.scriptSpinner)
        fillGrid()
        setupScriptSpinner()
    }

    override fun tint(accent: Int) {
        languageCells.forEach { (_, cell) ->
            AccentTint.stroke(cell, R.id.flagSelectedBorder, accent, R.dimen.flag_selected_stroke_width)
        }
    }

    /**
     * La cuadrícula de banderas del selector de idioma (ver [AppLocale]): 5 columnas x 6 filas, en el
     * orden de [AppLocale.LANGUAGES]. Tocar una cambia el idioma de toda la aplicación al instante
     * -[AppLocale.select] recrea sola cualquier Activity viva- y mueve el borde marcado a la bandera
     * recién elegida. Tocar la que ya está seleccionada no hace nada.
     */
    private fun fillGrid() {
        languageGrid.removeAllViews()
        languageCells.clear()
        AppLocale.LANGUAGES.forEachIndexed { index, language ->
            val cell = languageGrid.addOption(R.layout.item_language_flag, index, language.nativeName) {
                AppLocale.select(language)
                updateLanguageSelection()
            }
            cell.findViewById<ImageView>(R.id.flagImage).setImageResource(language.flag)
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
        val adapter = ArrayAdapter(context, android.R.layout.simple_spinner_item, labels)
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
        fillGrid()
        tint(playerViewModel.accentColor.value)
    }

    private fun updateLanguageSelection() {
        val current = AppLocale.current()
        bindScriptSpinner(AppLocale.scriptChoice(current))
        languageCells.forEach { (language, cell) ->
            cell.findViewById<View>(R.id.flagSelectedBorder).isVisible = language == current
        }
    }
}
