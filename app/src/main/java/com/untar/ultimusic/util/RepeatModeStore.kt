package com.untar.ultimusic.util

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Los tres estados del botón de repetir del mini-reproductor, en el orden en que se pasa de uno a
 * otro al tocarlo (igual que Spotify):
 * - [OFF]: al acabarse la cola, se para.
 * - [ALL]: al acabarse la cola, se borra y vuelve a empezar desde la primera canción del álbum,
 *   artista, lista, etc. que sonaba (rebarajada si su aleatorio está puesto), ver
 *   `PlaybackService.repeatContext`.
 * - [ONE]: la canción actual se repite sin fin. Darle a siguiente/anterior a mano pasa a [ALL].
 */
enum class RepeatMode { OFF, ALL, ONE }

/**
 * El modo de repetir, global para toda la aplicación y persistido entre arranques. Lo lee
 * `PlaybackService` al acabarse una canción o la cola, y lo pinta el mini-reproductor.
 */
object RepeatModeStore {

    private const val PREFS_NAME = "repeat_mode"
    private const val KEY_MODE = "mode"

    @Volatile
    private var prefs: SharedPreferences? = null

    private val _mode = MutableStateFlow(RepeatMode.OFF)
    val mode: StateFlow<RepeatMode> = _mode.asStateFlow()

    /** La llama [com.untar.ultimusic.UltiMusicApp], igual que al resto de *Store. */
    fun init(context: Context) {
        if (prefs != null) return
        synchronized(this) {
            if (prefs != null) return
            val p = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs = p
            _mode.value = p.getString(KEY_MODE, null)
                ?.let { runCatching { RepeatMode.valueOf(it) }.getOrNull() }
                ?: RepeatMode.OFF
        }
    }

    fun set(mode: RepeatMode) {
        prefs?.edit()?.putString(KEY_MODE, mode.name)?.apply()
        _mode.value = mode
    }

    /**
     * Un toque al botón: OFF → ALL → ONE → OFF. Avisa con un Toast de cómo ha quedado, igual que el
     * aleatorio de las fichas (ver [CollectionShuffleStore.toggle]).
     */
    fun cycle(context: Context) {
        val next = when (_mode.value) {
            RepeatMode.OFF -> RepeatMode.ALL
            RepeatMode.ALL -> RepeatMode.ONE
            RepeatMode.ONE -> RepeatMode.OFF
        }
        set(next)
        android.widget.Toast.makeText(
            context,
            when (next) {
                RepeatMode.OFF -> com.untar.ultimusic.R.string.repeat_mode_toast_off
                RepeatMode.ALL -> com.untar.ultimusic.R.string.repeat_mode_toast_all
                RepeatMode.ONE -> com.untar.ultimusic.R.string.repeat_mode_toast_one
            },
            android.widget.Toast.LENGTH_SHORT
        ).show()
    }
}
