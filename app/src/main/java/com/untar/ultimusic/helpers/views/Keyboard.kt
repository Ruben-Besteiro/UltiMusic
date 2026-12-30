package com.untar.ultimusic.helpers.views

import android.view.View
import android.view.inputmethod.InputMethodManager

/** Enseñar y recoger el teclado. */
object Keyboard {

    fun show(field: View) {
        field.requestFocus()
        manager(field)?.showSoftInput(field, InputMethodManager.SHOW_IMPLICIT)
    }

    /** No quita el foco de [field]: quien lo necesite llama además a `clearFocus`. */
    fun hide(field: View) {
        manager(field)?.hideSoftInputFromWindow(field.windowToken, 0)
    }

    private fun manager(view: View) = view.context.getSystemService(InputMethodManager::class.java)
}
