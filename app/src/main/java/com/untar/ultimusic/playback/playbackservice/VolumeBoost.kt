package com.untar.ultimusic.playback.playbackservice

import android.content.Context
import android.content.SharedPreferences
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.audiofx.LoudnessEnhancer
import android.os.Handler
import android.os.Looper
import com.untar.ultimusic.services.android.Headphones
import com.untar.ultimusic.ui.BOOST_LIMIT_PERCENT
import com.untar.ultimusic.ui.BOOST_MAX_PERCENT
import com.untar.ultimusic.ui.BOOST_MIN_PERCENT
import com.untar.ultimusic.ui.boostGainDb
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * El amplificador de volumen: el porcentaje elegido, su tope (que con auriculares no se puede quitar) y
 * el efecto de Android que lo aplica a la sesión de audio [sessionId].
 */
class VolumeBoost(private val context: Context, private val prefs: SharedPreferences, private val sessionId: Int) {

    private var enhancer: LoudnessEnhancer? = null

    private val _percent = MutableStateFlow(BOOST_MIN_PERCENT)
    val percent = _percent.asStateFlow()

    private val _limitDisabled = MutableStateFlow(prefs.getBoolean(KEY_LIMIT_DISABLED, false))
    val limitDisabled = _limitDisabled.asStateFlow()

    private val _limitForcedByHeadphones = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val limitForcedByHeadphones = _limitForcedByHeadphones.asSharedFlow()

    private val max get() = if (_limitDisabled.value) BOOST_MAX_PERCENT else BOOST_LIMIT_PERCENT

    private val audioManager get() = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = enforceHeadphoneLimit()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {}
    }

    init {
        _percent.value = prefs.getInt(KEY_PERCENT, BOOST_MIN_PERCENT).coerceIn(BOOST_MIN_PERCENT, max)
        apply()
        audioManager.registerAudioDeviceCallback(deviceCallback, Handler(Looper.getMainLooper()))
        enforceHeadphoneLimit()
    }

    fun set(percent: Int) {
        val clamped = percent.coerceIn(BOOST_MIN_PERCENT, max)
        if (clamped == _percent.value) return
        _percent.value = clamped
        apply()
        save()
    }

    fun setLimitDisabled(disabled: Boolean): Headphones.Check {
        if (disabled) {
            val check = Headphones.check(context)
            if (check != Headphones.Check.NONE) return check
        }
        _limitDisabled.value = disabled
        if (!disabled && _percent.value > BOOST_LIMIT_PERCENT) {
            _percent.value = BOOST_LIMIT_PERCENT
            apply()
        }
        save()
        return Headphones.Check.NONE
    }

    fun release() {
        audioManager.unregisterAudioDeviceCallback(deviceCallback)
        enhancer?.release()
        enhancer = null
    }

    private fun enforceHeadphoneLimit() {
        if (!_limitDisabled.value) return
        if (Headphones.check(context) == Headphones.Check.NONE) return
        setLimitDisabled(false)
        _limitForcedByHeadphones.tryEmit(Unit)
    }

    private fun apply() {
        val percent = _percent.value
        if (percent <= BOOST_MIN_PERCENT) {
            enhancer?.release()
            enhancer = null
            return
        }
        // Si el efecto se ha muerto (sin recursos de audio), se sigue oyendo sin amplificar.
        orNull {
            val effect = enhancer ?: LoudnessEnhancer(sessionId).also { enhancer = it }
            effect.setTargetGain((boostGainDb(percent) * 100.0).roundToInt())
            effect.enabled = true
        }
    }

    private fun save() = prefs.edit()
        .putInt(KEY_PERCENT, _percent.value)
        .putBoolean(KEY_LIMIT_DISABLED, _limitDisabled.value)
        .apply()

    private companion object {
        const val KEY_PERCENT = "volume_boost"
        const val KEY_LIMIT_DISABLED = "limit_disabled"
    }
}
