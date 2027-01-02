package com.untar.ultimusic.ui.ipod

import android.view.View
import android.widget.Toast
import androidx.annotation.StringRes
import com.untar.ultimusic.data.HermeticModePreferences
import com.untar.ultimusic.helpers.network.errorWithReason
import com.untar.ultimusic.lyrics.LyricsCache
import com.untar.ultimusic.model.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Lo que comparten traducir y romanizar la letra: pedirla a [LyricsCache], bloquear [button] mientras
 * tanto, avisar si falla y descartar lo que llega tarde.
 */
class LyricsConversion(
    private val scope: CoroutineScope,
    private val button: View,
    private val kind: LyricsCache.Kind,
    @StringRes private val workingText: Int,
    @StringRes private val failedText: Int
) {

    /** Sube con cada petición y cada [discard]: un resultado que llega con otro valor ya no vale. */
    private var request = 0

    var isWorking = false
        private set(value) {
            field = value
            // isEnabled a secas no se nota a la vista (el botón no tiene un estado "deshabilitado"
            // propio), y un toque que SÍ ha hecho algo se vería igual que uno que no ha hecho nada.
            button.isEnabled = !value
            button.alpha = if (value) 0.4f else 1f
        }

    /**
     * Lo que esté en marcha ya no se enseñará, y el botón queda libre para pedir otra cosa. No se
     * cancela: al terminar se guarda en la caché igualmente y la próxima vez saldrá al instante.
     */
    fun discard() {
        request++
        isWorking = false
    }

    /** Convierte [lines] (con sus [timesMs] si la letra está sincronizada) y se lo da a [onDone]. */
    fun start(
        song: Song,
        lines: List<String>,
        timesMs: List<Long>?,
        suffix: String,
        convert: suspend () -> Result<List<String>>,
        onDone: (List<String>) -> Unit
    ) {
        val context = button.context
        val current = ++request
        isWorking = true
        scope.launch {
            val result = LyricsCache.getOrCompute(
                context, song, kind, suffix, lines, timesMs,
                // Con el resultado ya guardado no hay petición ni aviso: es instantáneo.
                // Con el modo hermético tampoco se pide nada: si hace falta internet, lo dirá el error.
                onMiss = {
                    if (!HermeticModePreferences.isOn) Toast.makeText(context, workingText, Toast.LENGTH_SHORT).show()
                },
                compute = convert
            )
            if (current != request) return@launch
            isWorking = false
            result.onSuccess(onDone).onFailure { error ->
                Toast.makeText(context, context.errorWithReason(failedText, error), Toast.LENGTH_LONG).show()
            }
        }
    }
}
