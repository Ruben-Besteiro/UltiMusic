package com.untar.ultimusic.helpers.views

import android.animation.ValueAnimator
import android.view.View
import android.view.ViewTreeObserver
import android.view.animation.DecelerateInterpolator
import androidx.core.widget.NestedScrollView
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner

/**
 * Al enfocar cualquier campo de dentro, se desplaza para dejarlo centrado en la pantalla. [owner] es
 * quien decide hasta cuándo.
 */
fun NestedScrollView.centerOnFocus(owner: LifecycleOwner) {
    var animator: ValueAnimator? = null
    val listener = ViewTreeObserver.OnGlobalFocusChangeListener { _, newFocus ->
        if (newFocus == null || newFocus === this || !newFocus.isInside(this)) return@OnGlobalFocusChangeListener
        // Se centra respecto al centro FÍSICO de la pantalla (no del área visible tras el
        // teclado): queda un poco por encima del teclado y no hace falta esperar a que este
        // redimensione nada. Animación con ease out.
        val location = IntArray(2)
        newFocus.getLocationOnScreen(location)
        val delta = location[1] + newFocus.height / 2 - resources.displayMetrics.heightPixels / 2
        val from = scrollY
        val to = (from + delta).coerceAtLeast(0)
        if (to == from) return@OnGlobalFocusChangeListener
        animator?.cancel()
        animator = ValueAnimator.ofInt(from, to).apply {
            duration = 300
            interpolator = DecelerateInterpolator()
            addUpdateListener { scrollTo(0, it.animatedValue as Int) }
            start()
        }
    }
    viewTreeObserver.addOnGlobalFocusChangeListener(listener)
    owner.lifecycle.addObserver(object : DefaultLifecycleObserver {
        override fun onDestroy(owner: LifecycleOwner) {
            if (viewTreeObserver.isAlive) viewTreeObserver.removeOnGlobalFocusChangeListener(listener)
        }
    })
}

private fun View.isInside(ancestor: View): Boolean = generateSequence(parent) { it.parent }.any { it === ancestor }
