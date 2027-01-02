package com.untar.ultimusic.ui.common

import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

/**
 * Para un texto que va directamente sobre la foto de fondo: lo pinta de blanco o negro, lo que se lea.
 * [color] es [BlurredBackground.textColor] o [BlurredBackground.centerTextColor], según dónde esté.
 */
internal fun TextView.followImageColor(owner: LifecycleOwner, color: StateFlow<Int?> = BlurredBackground.centerTextColor) {
    owner.lifecycleScope.launch {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            color.filterNotNull().collect { setTextColor(it) }
        }
    }
}
