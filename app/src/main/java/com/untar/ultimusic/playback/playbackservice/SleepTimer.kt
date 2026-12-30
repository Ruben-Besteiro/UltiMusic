package com.untar.ultimusic.playback.playbackservice

import android.os.SystemClock
import com.untar.ultimusic.data.SleepTimerPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Temporizador de apagado (ver [SleepTimerPreferences]): con un valor distinto de 0, la cuenta
 * empieza al ponerse a sonar y, al acabar, pausa. Una pausa manual NO la cancela (si se reanuda
 * de madrugada, sigue queriendo apagarse); al vencer se reinicia y vuelve a empezar con la
 * siguiente reproducción. Cambiar el número en Ajustes la reinicia, y 0 la cancela.
 *
 * `collectLatest` sobre (minutos, sonando) hace todo eso solo: un cambio de minutos cancela la
 * cuenta en curso, y `deadline` conserva el plazo entre pausas y reanudaciones.
 */
class SleepTimer(scope: CoroutineScope, isPlaying: Flow<Boolean>, pause: () -> Unit) {

    /** Momento (`elapsedRealtime`) en que vence, o 0 si no hay cuenta. */
    private var deadline = 0L

    init {
        scope.launch {
            SleepTimerPreferences.minutes.collectLatest { minutes ->
                deadline = 0L
                if (minutes <= 0) return@collectLatest
                isPlaying.collectLatest inner@{ playing ->
                    if (!playing && deadline == 0L) return@inner
                    if (deadline == 0L) {
                        deadline = SystemClock.elapsedRealtime() + minutes * 60_000L
                    }
                    val remaining = deadline - SystemClock.elapsedRealtime()
                    if (remaining > 0) delay(remaining)
                    deadline = 0L
                    pause()
                }
            }
        }
    }
}
