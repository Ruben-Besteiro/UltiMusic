package com.untar.ultimusic.helpers.dialogs

import android.app.Dialog
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.fragment.app.DialogFragment
import com.untar.ultimusic.R
import com.untar.ultimusic.helpers.views.SystemBars

/** Lo que necesita un [DialogFragment] para ocupar toda la pantalla, también por detrás de la hora. */
object FullScreenDialog {

    /** En `onCreate`. */
    fun setStyle(fragment: DialogFragment) =
        fragment.setStyle(DialogFragment.STYLE_NO_FRAME, R.style.Theme_UltiMusic_FullScreenDialog)

    /** En `onStart`. */
    fun expand(dialog: Dialog?) {
        val window = dialog?.window ?: return
        window.setLayout(MATCH_PARENT, MATCH_PARENT)
        // Sin esto, el sistema dejaría la vista por debajo de la barra de estado aunque el tema la
        // pinte transparente, y el color de arriba no llegaría hasta el borde de la pantalla.
        SystemBars.edgeToEdge(window)
    }

    /**
     * En `onViewCreated`: aparta [root] de las barras del sistema. El hueco de la hora y la batería va
     * solo a [topBar], para que su color llegue hasta arriba del todo. Con [keyboard] se aparta también
     * del teclado.
     */
    fun avoidSystemBars(root: View, topBar: View, keyboard: Boolean = false) {
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val keyboardHeight = if (keyboard) insets.getInsets(WindowInsetsCompat.Type.ime()).bottom else 0
            v.setPadding(bars.left, 0, bars.right, maxOf(bars.bottom, keyboardHeight))
            topBar.updatePadding(top = bars.top)
            insets
        }
    }
}
