package com.untar.ultimusic.helpers.views

import android.widget.EditText
import androidx.core.widget.doAfterTextChanged

/**
 * Caja de texto de un ajuste que es un número entero. Se guarda en caliente mientras lo escrito es un
 * número, y al terminar (tecla "hecho" o perder el foco) se cuadra con lo que de verdad quedó guardado
 * ([current]), por si se quedó vacía, a medio escribir o fuera de rango. Los límites los pone [save].
 */
class IntField(private val field: EditText, private val current: () -> Int, private val save: (Int) -> Unit) {

    /** Para no tomar por algo escrito por el usuario lo que pone [show]. */
    private var updating = false

    init {
        field.doAfterTextChanged { text ->
            if (!updating) text?.toString()?.toIntOrNull()?.let(save)
        }
        field.setOnEditorActionListener { _, _, _ ->
            show(current())
            Keyboard.hide(field)
            field.clearFocus()
            true
        }
        field.setOnFocusChangeListener { _, hasFocus -> if (!hasFocus) show(current()) }
    }

    fun show(value: Int) {
        // Solo se reescribe si dice otra cosa: si no, el cursor saltaría a cada tecla.
        if (field.text.toString() == value.toString()) return
        updating = true
        field.setText(value.toString())
        field.setSelection(field.text.length)
        updating = false
    }
}
