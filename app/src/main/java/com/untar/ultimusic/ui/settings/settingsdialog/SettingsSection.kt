package com.untar.ultimusic.ui.settings.settingsdialog

import android.content.Context
import android.content.res.ColorStateList
import android.view.View
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import com.google.android.material.slider.Slider
import com.untar.ultimusic.ui.PlayerViewModel
import kotlinx.coroutines.CoroutineScope

/**
 * Un trozo de la pantalla de ajustes con sus propias vistas y su propio estado. Las secciones no se
 * conocen entre ellas: [SettingsDialogFragment] las crea, y les avisa de lo que pasa en la pantalla.
 *
 * Hay que crearlas como campos del fragmento: las que abren un selector del sistema lo registran al
 * crearse, y `registerForActivityResult` exige hacerlo **antes** de que el fragmento llegue a STARTED.
 */
abstract class SettingsSection(protected val fragment: Fragment) {

    protected val playerViewModel: PlayerViewModel by fragment.activityViewModels()

    protected val context: Context get() = fragment.requireContext()

    /** Busca sus vistas dentro de [view], la pantalla entera, y les pone sus acciones. */
    abstract fun bind(view: View)

    /**
     * Lanza en [scope] la escucha de los datos que pinta. El scope solo vive mientras la pantalla
     * está a la vista: se cancela al irse a segundo plano y al volver se llama otra vez.
     */
    open fun observe(scope: CoroutineScope) {}

    /** Tiñe sus mandos con [accent], el color de la canción que suena. Los títulos los tiñe el fragmento. */
    open fun tint(accent: Int) {}

    /**
     * Si [accent] es ya el color definitivo y no uno intermedio del fundido entre dos canciones. Para
     * lo que es caro de repintar, como una lista entera.
     */
    protected fun isFinalAccent(accent: Int) = accent == playerViewModel.accentTarget.value

    protected fun toast(resId: Int) {
        Toast.makeText(context, resId, Toast.LENGTH_LONG).show()
    }

    protected fun Slider.tint(accent: Int) {
        val tint = ColorStateList.valueOf(accent)
        trackActiveTintList = tint
        thumbTintList = tint
    }
}
