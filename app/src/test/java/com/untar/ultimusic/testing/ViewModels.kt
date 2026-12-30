package com.untar.ultimusic.testing

import android.os.Looper
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.job
import org.robolectric.Shadows.shadowOf

/** Deja avanzar el hilo principal hasta que se cumpla [condition]; falla si tarda demasiado. */
fun waitUntil(condition: () -> Boolean) {
    val deadline = System.nanoTime() + 10_000_000_000
    while (true) {
        shadowOf(Looper.getMainLooper()).idle()
        if (condition()) return
        check(System.nanoTime() < deadline) { "No ha llegado a pasar lo que se esperaba" }
        Thread.sleep(5)
    }
}

/** Espera a que acabe todo lo que el ViewModel tiene en marcha, también lo cancelado. */
fun ViewModel.finishWork() = waitUntil { viewModelScope.coroutineContext.job.children.none() }
