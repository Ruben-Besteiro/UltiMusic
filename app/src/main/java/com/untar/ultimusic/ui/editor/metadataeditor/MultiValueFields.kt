package com.untar.ultimusic.ui.editor.metadataeditor

import android.content.res.ColorStateList
import android.view.View
import android.widget.EditText
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.core.widget.addTextChangedListener
import com.google.android.material.textfield.TextInputLayout
import com.untar.ultimusic.R
import com.untar.ultimusic.ui.editor.setValue

/**
 * Los campos al editar varias canciones a la vez: cuáles muestran "Varios valores" porque las canciones
 * no coinciden, y cuáles ha tocado de verdad el usuario, que son los únicos que se guardan.
 *
 * "Varios valores" se pone como texto DE VERDAD, en gris, y no con el hint, porque el hint de un
 * [TextInputLayout] con Material vive en DOS sitios a la vez (su propia etiqueta flotante y el del
 * EditText que envuelve): cambiarlo en caliente deja uno de los dos con el texto viejo y el otro con el
 * nuevo, y los dos se acaban dibujando a la vez, superpuestos. Poniendo el texto de verdad, la etiqueta
 * de arriba ("Título", "Álbum"...) se queda fija -como si el campo llevara algo escrito, que es justo el
 * caso- y no hay ambigüedad sobre qué campo es cada uno.
 *
 * [fillFields] ejecuta un cambio hecho por la app, para que no cuente como que el campo se ha tocado.
 */
class MultiValueFields(private val fillFields: (() -> Unit) -> Unit) {

    private val touched = mutableSetOf<EditText>()

    /** Los que AHORA MISMO muestran "Varios valores", con el color de texto que hay que devolverles. */
    private val mixed = mutableMapOf<EditText, ColorStateList>()

    /**
     * Hace que cada uno de [fields] se vacíe solo al enfocarlo si lleva "Varios valores", para poder
     * escribir sin tener que borrarlo a mano. Eso no es tocarlo: se puede entrar y salir sin escribir.
     */
    fun watch(fields: List<EditText>) = fields.forEach { field ->
        field.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus && isMixed(field)) fillFields { write(field, "") }
        }
    }

    fun isMixed(field: EditText) = field in mixed

    fun touch(field: EditText) { touched.add(field) }
    fun isTouched(field: EditText) = field in touched

    /** Ya se han guardado: un guardado posterior sin tocar nada más no debe repetirlos. */
    fun clearTouched() = touched.clear()

    /** El valor común de todas las canciones ([values] trae el de cada una) o, si no coinciden, "Varios valores". */
    fun fill(field: EditText, values: List<String>) {
        if (values.distinct().size <= 1) return write(field, values.firstOrNull().orEmpty())
        // Antes que el texto: quien escuche sus cambios tiene que saber ya que no es un valor de verdad.
        if (!isMixed(field)) mixed[field] = field.textColors
        field.setValue(field.context.getString(R.string.editor_multiple_values))
        field.setTextColor(ContextCompat.getColor(field.context, R.color.um_on_surface_muted))
    }

    /** Pone en [field] un valor de verdad, con su color normal si llevaba "Varios valores". */
    fun write(field: EditText, text: String) {
        mixed.remove(field)?.let(field::setTextColor)
        field.setValue(text)
    }

    /**
     * Papelera para vaciar letra y URL del vídeo. Va en un
     * ImageButton aparte -no el icono final de TextInputLayout- para poder clavarla en la
     * esquina de ARRIBA en vez de centrada en todo el alto de la caja (ver el FrameLayout que
     * envuelve a cada campo en el XML). Solo se ve mientras el campo tiene algo que borrar -y
     * "Varios valores" NO cuenta como algo: no es
     * un valor de verdad, así que mientras esté puesto la papelera se queda escondida.
     */
    fun setupClearButton(button: View, field: EditText) {
        button.isVisible = field.text.isNotEmpty() && !isMixed(field)
        button.setOnClickListener { write(field, "") }
        field.addTextChangedListener { button.isVisible = !it.isNullOrEmpty() && !isMixed(field) }
    }
}
