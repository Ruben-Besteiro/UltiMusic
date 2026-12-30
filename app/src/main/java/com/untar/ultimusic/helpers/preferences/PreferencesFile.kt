package com.untar.ultimusic.helpers.preferences

import android.content.Context
import android.content.SharedPreferences

/**
 * Un archivo de preferencias que se abre una sola vez, al arrancar la app ([open]), y luego se lee sin
 * necesitar un `Context`.
 *
 * [name] no se puede cambiar: es el del archivo que ya hay en los móviles de los usuarios y en sus
 * copias de seguridad (ver `PreferenceNamesTest`).
 */
class PreferencesFile(private val name: String) {

    /** Null hasta que se llama a [open]. */
    @Volatile
    var prefs: SharedPreferences? = null
        private set

    /** Solo hace algo la primera vez. [onOpen] es para cargar lo guardado. */
    fun open(context: Context, onOpen: (SharedPreferences) -> Unit = {}) {
        if (prefs != null) return
        synchronized(this) {
            if (prefs != null) return
            val opened = context.applicationContext.getSharedPreferences(name, Context.MODE_PRIVATE)
            prefs = opened
            onOpen(opened)
        }
    }
}
