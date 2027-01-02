package com.untar.ultimusic.helpers.network

import android.content.Context
import android.widget.Toast
import com.untar.ultimusic.R
import com.untar.ultimusic.data.HermeticModePreferences
import java.io.IOException

/**
 * El usuario ha cerrado la app al exterior (ver [HermeticModePreferences]). Es una [IOException] para que
 * quien ya sabe quedarse sin conexión no necesite nada especial, y un tipo propio para no reintentar ni
 * dar por buscado algo que nadie ha buscado.
 */
class HermeticModeException : IOException("Modo hermético activado")

/** La barrera: la llama todo lo que esté a punto de salir a internet, justo antes ([HttpClient.open]). */
fun ensureNotHermetic() {
    if (HermeticModePreferences.isOn) throw HermeticModeException()
}

/**
 * Para los botones que necesitan internet: con el modo hermético activado avisa de que no están
 * disponibles y devuelve `true`, y entonces no hay que abrir nada.
 */
fun Context.blockedByHermeticMode(): Boolean {
    if (!HermeticModePreferences.isOn) return false
    Toast.makeText(this, R.string.hermetic_mode_blocked, Toast.LENGTH_LONG).show()
    return true
}
