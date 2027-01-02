package com.untar.ultimusic.ui.search

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.ListPopupWindow
import android.widget.TextView
import androidx.core.view.isVisible
import com.untar.ultimusic.R
import com.untar.ultimusic.ui.common.BlurredBackground
import com.untar.ultimusic.helpers.dialogs.ConfirmDialog
import com.untar.ultimusic.ui.PlayerViewModel

/**
 * Modo SQL de la barra de búsqueda: la caja es una consola contra la BD en vez de un buscador.
 *
 * Pinta el botón "SQL", el desplegable de sugerencias y el resultado de cada comando, y pide
 * confirmación antes de los que cambian datos. Qué es cada comando y qué se sugiere lo decide
 * [SqlConsole]; ejecutarlo, [SearchViewModel]. Cuándo se entra, se sale o se ejecuta lo decide
 * [SearchBarController], que es quien conoce la barra; esta clase no sabe nada de él.
 *
 * @param isExpanded si el buscador está abierto: cerrado no se pinta ni se sugiere nada.
 * @param showRows pone filas en la lista de resultados.
 */
class SqlModeController(
    private val activity: Activity,
    private val searchInput: EditText,
    private val searchBar: View,
    private val btnSearchSql: TextView,
    private val emptyView: TextView,
    private val viewModel: SearchViewModel,
    private val playerViewModel: PlayerViewModel,
    private val isExpanded: () -> Boolean,
    private val showRows: (List<SearchResult>) -> Unit
) {
    var isOn = false
        private set

    /** Último texto ya procesado al perder el foco, para no repetir (ni volver a preguntar) si no cambió. */
    private var lastHandledSql: String? = null

    private var suggestions = SqlConsole.Suggestions(0, emptyList())

    private val suggestionPopup: ListPopupWindow by lazy {
        ListPopupWindow(activity).apply {
            anchorView = searchBar
            isModal = false // no debe robarle el foco (ni el teclado) a la caja
            inputMethodMode = ListPopupWindow.INPUT_METHOD_NOT_NEEDED
            width = ViewGroup.LayoutParams.MATCH_PARENT
            height = ViewGroup.LayoutParams.WRAP_CONTENT
            setBackgroundDrawable(ColorDrawable(activity.getColor(R.color.um_surface)))
            setOnItemClickListener { _, _, position, _ -> applySuggestion(position) }
        }
    }

    /** Entra o sale del modo, con la caja vacía. Al salir, volver a pintar la búsqueda es cosa de quien llama. */
    fun setOn(on: Boolean) {
        if (isOn == on) return
        isOn = on
        dismissSuggestions()
        lastHandledSql = null
        viewModel.clearSql()
        viewModel.setQuery("")
        searchInput.setText("")
        searchInput.setHint(if (on) R.string.sql_hint else R.string.search_hint)
        updateToggleColor()
        if (!on) return
        viewModel.loadSqlSchema()
        if (isExpanded()) render()
        updateSuggestions()
    }

    /** Activo = color dinámico; apagado = gris apagado. */
    fun updateToggleColor() {
        btnSearchSql.setTextColor(
            if (isOn) playerViewModel.accentTarget.value else activity.getColor(R.color.um_on_surface_muted)
        )
    }

    /** La caja ha recibido el foco: se puede volver a ejecutar el mismo comando. */
    fun onFocus() {
        lastHandledSql = null
        if (isOn) updateSuggestions()
    }

    /** Pinta el resultado del último comando (o la ayuda si todavía no hay ninguno). */
    fun render() {
        val overImage = BlurredBackground.centerTextColor.value ?: activity.getColor(R.color.um_on_background)
        when (val outcome = viewModel.sqlOutcome.value) {
            is SqlOutcome.Rows -> {
                showRows(outcome.rows)
                emptyView.isVisible = false
            }
            is SqlOutcome.Done -> showText(outcome.message, overImage)
            is SqlOutcome.Error -> showText(
                outcome.message,
                activity.getColor(if (overImage == Color.WHITE) R.color.um_error_over_dark else R.color.um_error)
            )
            null -> showText(activity.getString(R.string.sql_help), overImage)
        }
    }

    private fun showText(text: String, color: Int) {
        showRows(emptyList())
        emptyView.text = text
        emptyView.setTextColor(color)
        emptyView.isVisible = true
    }

    /** Clasifica el comando escrito y lo ejecuta, pide confirmación o muestra por qué no vale. */
    fun execute() {
        val sql = searchInput.text.toString()
        if (sql.isBlank() || sql == lastHandledSql) return
        lastHandledSql = sql

        when (val plan = SqlConsole.plan(sql)) {
            is SqlPlan.Invalid -> viewModel.showSqlError(
                if (plan.arg != null) activity.getString(plan.messageRes, plan.arg) else activity.getString(plan.messageRes)
            )
            SqlPlan.ReadOnly -> viewModel.runSql(sql)
            is SqlPlan.Write -> {
                val message = activity.getString(plan.explanation) + "\n\n" +
                    activity.getString(R.string.sql_confirm_command) + "\n" + sql.trim()
                ConfirmDialog.show(
                    activity, R.string.sql_confirm_title, message, playerViewModel.accentTarget.value,
                    positive = R.string.sql_confirm_run
                ) { viewModel.runSql(sql) }
            }
        }
    }

    /** Recalcula y enseña (o esconde) el desplegable según lo escrito hasta el cursor. */
    fun updateSuggestions() {
        if (!isOn || !isExpanded() || !searchInput.hasFocus()) {
            dismissSuggestions()
            return
        }
        val text = searchInput.text.toString()
        val cursor = searchInput.selectionStart.let { if (it < 0) text.length else it.coerceAtMost(text.length) }
        suggestions = SqlConsole.suggest(text.substring(0, cursor), viewModel.sqlSchema.value)
        if (suggestions.options.isEmpty()) {
            dismissSuggestions()
            return
        }
        suggestionPopup.setAdapter(SuggestionAdapter(suggestions.options))
        suggestionPopup.show()
    }

    fun dismissSuggestions() = suggestionPopup.dismiss()

    private fun applySuggestion(position: Int) {
        val option = suggestions.options.getOrNull(position) ?: return
        val editable = searchInput.text ?: return
        val cursor = searchInput.selectionStart.let { if (it < 0) editable.length else it }
        val start = suggestions.replaceStart.coerceAtMost(cursor)
        editable.replace(start, cursor, option.text + if (option.text.endsWith("(")) "" else " ")
    }

    private class SuggestionAdapter(private val options: List<SqlConsole.Suggestion>) : BaseAdapter() {
        override fun getCount() = options.size
        override fun getItem(position: Int) = options[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView ?: LayoutInflater.from(parent.context).inflate(R.layout.item_sql_suggestion, parent, false)
            val option = options[position]
            view.findViewById<TextView>(R.id.suggestionText).text = option.text
            view.findViewById<TextView>(R.id.suggestionHint).apply {
                text = option.hint.orEmpty()
                isVisible = option.hint != null
            }
            return view
        }
    }
}
