package com.untar.ultimusic.helpers.dialogs

import android.content.Context
import android.content.res.ColorStateList
import android.view.WindowManager
import android.widget.EditText
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.widget.doAfterTextChanged
import com.untar.ultimusic.R
import com.untar.ultimusic.helpers.views.AccentTint

/** Diálogo de "escribe un nombre": crear o renombrar una lista, un artista o un género. */
object NameDialog {

    /** [onAccept] recibe el nombre sin espacios alrededor, nunca vacío. */
    fun show(
        context: Context,
        @StringRes title: Int,
        @StringRes hint: Int,
        accent: Int,
        initial: String = "",
        @StringRes positive: Int = R.string.dialog_ok,
        onAccept: (String) -> Unit
    ) {
        val input = EditText(context).apply {
            setText(initial)
            setHint(hint)
            setSingleLine()
            // La rayita de debajo es el `background` de un EditText normal (no lleva
            // TextInputLayout): por defecto Android la pinta con colorControlActivated al enfocar,
            // que en este tema es el amarillo fijo (ver AccentTint.underline).
            backgroundTintList = AccentTint.underline(context, accent)
        }
        val padding = (context.resources.displayMetrics.density * 20).toInt()
        val dialog = AlertDialog.Builder(context)
            .setTitle(title)
            .setView(input, padding, padding / 2, padding, 0)
            .setNegativeButton(R.string.dialog_cancel, null)
            .setPositiveButton(positive) { _, _ ->
                input.text.toString().trim().takeIf { it.isNotEmpty() }?.let(onAccept)
            }
            .create()
        requireName(dialog, input, accent)
        // El campo recibe el foco con el cursor al final y sale el teclado, sin tener que tocarlo.
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
        input.requestFocus()
        input.setSelection(input.text.length)
    }

    /** Desactiva el botón de aceptar de [dialog] mientras [input] esté vacío y lo tiñe todo con
     *  [accent]. Hay que llamarlo antes de enseñar el diálogo. */
    fun requireName(dialog: AlertDialog, input: EditText, accent: Int) {
        dialog.setOnShowListener {
            val ok = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            ok.isEnabled = input.text.isNotBlank()
            input.doAfterTextChanged { ok.isEnabled = !it.isNullOrBlank() }
            // Con un color plano, el botón desactivado se vería igual que activado: necesita los dos.
            val muted = ContextCompat.getColor(dialog.context, R.color.um_on_surface_muted)
            ok.setTextColor(
                ColorStateList(
                    arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
                    intArrayOf(muted, accent)
                )
            )
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(ColorStateList.valueOf(accent))
            AccentTint.title(dialog, accent)
        }
    }
}
