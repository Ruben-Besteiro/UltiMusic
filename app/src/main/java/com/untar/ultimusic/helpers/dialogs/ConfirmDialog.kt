package com.untar.ultimusic.helpers.dialogs

import android.content.Context
import android.text.TextUtils
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import com.untar.ultimusic.R
import com.untar.ultimusic.helpers.views.AccentTint

/** Diálogo de "¿seguro?": un texto, un botón que lo hace y otro que no hace nada. */
object ConfirmDialog {

    fun show(
        context: Context,
        @StringRes title: Int,
        message: CharSequence,
        accent: Int,
        @StringRes positive: Int = R.string.dialog_ok,
        @StringRes negative: Int = R.string.dialog_cancel,
        onConfirm: () -> Unit
    ): AlertDialog {
        val dialog = AlertDialog.Builder(context)
            .setTitle(title)
            .setMessage(message)
            .setNegativeButton(negative, null)
            .setPositiveButton(positive) { _, _ -> onConfirm() }
            .show()
        AccentTint.buttons(dialog, accent)
        return dialog
    }

    /** El texto [message] con [name] en su hueco (`^1`), conservando la negrita del recurso. */
    fun textAbout(context: Context, @StringRes message: Int, name: String): CharSequence =
        TextUtils.expandTemplate(context.getText(message), name)
}
