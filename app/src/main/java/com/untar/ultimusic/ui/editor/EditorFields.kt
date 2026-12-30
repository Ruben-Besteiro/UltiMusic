package com.untar.ultimusic.ui.editor

import android.text.Editable
import android.text.TextWatcher
import android.widget.EditText
import androidx.core.widget.addTextChangedListener
import com.google.android.material.textfield.MaterialAutoCompleteTextView

// Ayudas para leer y rellenar los campos de los editores.

/** Texto recortado, o null si el usuario lo dejó vacío (así la columna queda a NULL en la BD). */
internal fun EditText.textOrNull(): String? = text.toString().trim().takeIf { it.isNotEmpty() }

internal fun EditText.intOrNull(): Int? = text.toString().trim().toIntOrNull()

/** Escribe [text]. En los campos con desplegable, sin que rellenarlos lo abra (`filter = false`). */
internal fun EditText.setValue(text: String) =
    if (this is MaterialAutoCompleteTextView) setText(text, false) else setText(text)

/** Parte un campo multivalor por los separadores de Ajustes (ver [ArtistSplitter]). */
internal fun EditText.splitValues(): List<String> = ArtistSplitter.split(text.toString())

/**
 * Carga las sugerencias del desplegable y hace que elegir una sustituya SOLO el valor que se está
 * escribiendo (el que va detrás de la última coma), no la línea entera. El widget, por su cuenta,
 * reemplazaría todo el texto: por eso lo reescribimos nosotros después.
 */
internal fun setSuggestions(field: MaterialAutoCompleteTextView, names: List<String>) {
    field.setSimpleItems(names.toTypedArray())
    field.setOnItemClickListener { parent, _, position, _ ->
        val chosen = parent.getItemAtPosition(position).toString()
        val prefix = ArtistSplitter.prefixBeforeLast((field.tag as? String).orEmpty())
        val merged = if (prefix.isBlank()) chosen else "${prefix.trim()}${ArtistSplitter.joiner()}$chosen"
        field.setText(merged, false)
        field.setSelection(merged.length)
    }
    // El widget pisa el texto ANTES de avisar al listener, así que en cada cambio guardamos en
    // el `tag` de la vista el texto PREVIO: es el que tiene los valores ya escritos.
    field.addPreviousTextTracker { previous -> field.tag = previous }
}

/**
 * Avisa con el texto que había JUSTO ANTES de cada cambio (`beforeTextChanged`). Un [TextWatcher]
 * es la forma estándar de escuchar a un EditText; aquí solo interesa ese primer callback.
 */
private fun EditText.addPreviousTextTracker(onBeforeChange: (String) -> Unit) {
    addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {
            onBeforeChange(s?.toString().orEmpty())
        }

        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        override fun afterTextChanged(s: Editable?) = Unit
    })
}

/**
 * Sustituye el contenido de un campo multivalor (artistas, productores) por el que traiga una
 * sugerencia, normalizando de paso el separador al del editor. Un valor vacío no borra nada: la fuente
 * no sabía de ese campo, que no es lo mismo que decir que está vacío.
 *
 * Se SUSTITUYE, no se acumula. Acumular parece más prudente, pero acaba dejando el mismo artista escrito
 * de dos formas ("ピノキオピー" junto a "PinocchioP") — y aquí eso no es un campo de texto feo, es un
 * perfil de más en la pestaña de Artistas, que además hay que ir a borrar a mano. Como el editor no
 * guarda nada hasta que se pulsa Guardar, cualquier colaborador que falte se puede volver a escribir.
 */
internal fun replaceValues(field: MaterialAutoCompleteTextView, incoming: String) {
    // La sugerencia llega unida por comas (formato interno), no con los separadores del usuario.
    val values = incoming.split(',').map { it.trim() }.filter { it.isNotEmpty() }
    if (values.isEmpty()) return
    field.setText(ArtistSplitter.join(values), false)
}
