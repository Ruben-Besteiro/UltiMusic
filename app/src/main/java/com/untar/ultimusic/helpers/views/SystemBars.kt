package com.untar.ultimusic.helpers.views

import android.graphics.Color
import android.view.Window
import androidx.core.view.WindowCompat
import com.untar.ultimusic.R
import com.untar.ultimusic.appearance.DynamicColor

/** La barra de estado (hora, batería...) cuando el contenido de la app llega hasta detrás de ella. */
object SystemBars {

    /** El contenido ocupa la pantalla entera y los iconos se leen sobre el fondo normal del tema. */
    fun edgeToEdge(window: Window) {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        // En código y no con windowLightStatusBar en el tema: ese también valdría para la pantalla de
        // arranque, que es negra siempre.
        iconsOver(window, window.context.getColor(R.color.um_surface))
    }

    /** Iconos oscuros o claros, los que se lean sobre [background]. */
    fun iconsOver(window: Window, background: Int) {
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars =
            DynamicColor.onColor(background) == Color.BLACK
    }
}
