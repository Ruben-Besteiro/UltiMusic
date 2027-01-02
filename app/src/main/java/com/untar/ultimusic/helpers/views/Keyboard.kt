package com.untar.ultimusic.helpers.views

import android.view.View
import android.view.ViewTreeObserver
import android.view.inputmethod.InputMethodManager

/** Enseñar y recoger el teclado. */
object Keyboard {

    /** Vale también con la ventana recién abierta: Android ignora la petición hasta que la ventana tiene el
     *  foco, así que entonces se espera a que lo tenga. */
    fun show(field: View) {
        field.requestFocus()
        if (field.hasWindowFocus()) {
            manager(field)?.showSoftInput(field, InputMethodManager.SHOW_IMPLICIT)
            return
        }
        field.viewTreeObserver.addOnWindowFocusChangeListener(object : ViewTreeObserver.OnWindowFocusChangeListener {
            override fun onWindowFocusChanged(hasFocus: Boolean) {
                if (!hasFocus) return
                field.viewTreeObserver.removeOnWindowFocusChangeListener(this)
                // Al siguiente turno: el campo se entera del foco después que este aviso.
                field.post { manager(field)?.showSoftInput(field, InputMethodManager.SHOW_IMPLICIT) }
            }
        })
    }

    /** No quita el foco de [field]: quien lo necesite llama además a `clearFocus`. */
    fun hide(field: View) {
        manager(field)?.hideSoftInputFromWindow(field.windowToken, 0)
    }

    private fun manager(view: View) = view.context.getSystemService(InputMethodManager::class.java)
}
