package com.untar.ultimusic.playback.playbackservice

import android.content.Context
import com.untar.ultimusic.appearance.DynamicColor
import com.untar.ultimusic.covers.CoverArt
import com.untar.ultimusic.data.AccentThemePreferences
import com.untar.ultimusic.data.DynamicColorPreferences
import com.untar.ultimusic.model.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/** El color de acento de lo que suena: sale de su carátula y sigue los cambios de los ajustes de color. */
class SongAccent(
    private val context: Context,
    private val scope: CoroutineScope,
    private val currentSong: StateFlow<Song?>
) {

    private val _color = MutableStateFlow(DynamicColor.DEFAULT)
    val color = _color.asStateFlow()

    /**
     * Se emite justo DESPUÉS de que [SongAccent.color] tenga el color de [song] ya extraído de su carátula.
     * Sirve para que la interfaz arranque a la vez el fundido del acento y el de la tarjeta de lo que
     * suena (si no, ésta empezaría en cuanto cambia la canción y el acento medio segundo después).
     * [seq] hace que se emita aunque la canción y el color no cambien.
     */
    data class Update(val song: Song?, val seq: Int)

    private val _update = MutableStateFlow(Update(null, 0))
    val updates = _update.asStateFlow()

    private var job: Job? = null

    init {
        // Al encender/apagar el color dinámico en Ajustes, el acento de lo que suena cambia ya.
        scope.launch {
            DynamicColorPreferences.enabled.drop(1).collect { currentSong.value?.let(::update) }
        }
        // Igual con el tema de color: cambia el acento de lo que suena si no tiene carátula (o el
        // color dinámico está apagado) y, si no suena nada, el de toda la app.
        scope.launch {
            AccentThemePreferences.color.drop(1).collect {
                val song = currentSong.value
                if (song != null) {
                    update(song)
                } else {
                    job?.cancel()
                    publish(null, DynamicColor.DEFAULT)
                }
            }
        }
    }

    fun update(song: Song) {
        job?.cancel()
        job = scope.launch { publish(song, DynamicColor.fromCover(context, CoverArt.cover(context, song))) }
    }

    private fun publish(song: Song?, color: Int) {
        _color.value = color
        _update.value = Update(song, _update.value.seq + 1)
    }
}
