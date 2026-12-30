package com.untar.ultimusic.playback.playbackservice

import android.content.SharedPreferences
import com.untar.ultimusic.ui.EqPreset
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Lo que el usuario ha elegido en el ecualizador: lo recuerda en [prefs] y lo aplica a [effects] mientras
 * esté encendido. Cambiar algo a mano deja de ser el preset que había puesto (ver [USER_MODIFIED]).
 */
class EqualizerSettings(private val prefs: SharedPreferences, val effects: EqualizerEffects) {

    private val bands get() = effects.bands

    private val _enabled = MutableStateFlow(prefs.getBoolean(KEY_ENABLED, false))
    val enabled = _enabled.asStateFlow()

    private val _bandLevels = MutableStateFlow(
        bands.mapIndexed { i, band -> prefs.getInt("$KEY_BAND_PREFIX$i", 0).coerceIn(band.minLevelMb, band.maxLevelMb) }
    )
    val bandLevels = _bandLevels.asStateFlow()

    private val _bassBoost = MutableStateFlow(savedPercent(KEY_BASS_BOOST, 0))
    val bassBoost = _bassBoost.asStateFlow()

    private val _virtualizer = MutableStateFlow(savedPercent(KEY_VIRTUALIZER, 0))
    val virtualizer = _virtualizer.asStateFlow()

    private val _reverbPreset = MutableStateFlow(prefs.getInt(KEY_REVERB_PRESET, 0).coerceIn(0, REVERB_PRESET_NAMES.lastIndex))
    val reverbPreset = _reverbPreset.asStateFlow()

    private val _dynamics = MutableStateFlow(savedPercent(KEY_DYNAMICS, 0))
    val dynamics = _dynamics.asStateFlow()

    /** Sube o baja todas las bandas a la vez; 50 es no tocarlas. */
    private val _preGain = MutableStateFlow(savedPercent(KEY_PRE_GAIN, 50))
    val preGain = _preGain.asStateFlow()

    private val _currentPresetName = MutableStateFlow(prefs.getString(KEY_CURRENT_PRESET, null) ?: FLAT)
    val currentPresetName = _currentPresetName.asStateFlow()

    private val userPresetStore = UserPresetStore(prefs, bands.size)
    private val _userPresets = MutableStateFlow(userPresetStore.load())
    val userPresets = _userPresets.asStateFlow()

    private val predefinedPresets = predefinedEqPresets(bands.size)
    val predefinedPresetNames: List<String> = predefinedPresets.map { it.name }

    init { apply() }

    fun setEnabled(enabled: Boolean) {
        if (enabled == _enabled.value) return
        _enabled.value = enabled
        apply()
        save()
    }

    fun setBandLevel(band: Int, levelMb: Int) {
        val info = bands.getOrNull(band) ?: return
        val clamped = levelMb.coerceIn(info.minLevelMb, info.maxLevelMb)
        val levels = _bandLevels.value
        if (band !in levels.indices || levels[band] == clamped) return
        _bandLevels.value = levels.toMutableList().apply { this[band] = clamped }
        effects.setBand(band, withPreGain(band, clamped))
        savedByHand()
    }

    fun setBassBoost(percent: Int) = change(_bassBoost, percent, 100, effects::setBassBoost)
    fun setVirtualizer(percent: Int) = change(_virtualizer, percent, 100, effects::setVirtualizer)
    fun setReverbPreset(preset: Int) = change(_reverbPreset, preset, REVERB_PRESET_NAMES.lastIndex, effects::setReverb)
    fun setDynamics(percent: Int) = change(_dynamics, percent, 100, effects::setDynamics)
    fun setPreGain(percent: Int) = change(_preGain, percent, 100) { apply() }

    private fun change(setting: MutableStateFlow<Int>, value: Int, max: Int, applyTo: (Int) -> Unit) {
        val clamped = value.coerceIn(0, max)
        if (clamped == setting.value) return
        setting.value = clamped
        applyTo(clamped)
        savedByHand()
    }

    private fun savedByHand() {
        _currentPresetName.value = USER_MODIFIED
        save()
    }

    fun reset() {
        _bandLevels.value = bands.map { 0 }
        _bassBoost.value = 0
        _virtualizer.value = 0
        _reverbPreset.value = 0
        _dynamics.value = 0
        _preGain.value = 50
        _currentPresetName.value = FLAT
        apply()
        save()
    }

    fun applyPreset(name: String) {
        val preset = predefinedPresets.find { it.name == name } ?: _userPresets.value.find { it.name == name } ?: return
        if (preset.bandLevels.size != bands.size) return
        _currentPresetName.value = name
        _bandLevels.value = preset.bandLevels.mapIndexed { i, level -> level.coerceIn(bands[i].minLevelMb, bands[i].maxLevelMb) }
        _bassBoost.value = preset.bassBoostStrength.coerceIn(0, 100)
        _virtualizer.value = preset.virtualizerStrength.coerceIn(0, 100)
        apply()
        save()
    }

    fun saveUserPreset(name: String) {
        val preset = EqPreset(name, _bandLevels.value, _bassBoost.value, _virtualizer.value)
        _currentPresetName.value = name
        setUserPresets(_userPresets.value.filter { it.name != name } + preset)
    }

    fun deleteUserPreset(name: String) {
        if (_currentPresetName.value == name) _currentPresetName.value = FLAT
        setUserPresets(_userPresets.value.filter { it.name != name })
    }

    private fun setUserPresets(presets: List<EqPreset>) {
        _userPresets.value = presets
        userPresetStore.save(presets)
        save()
    }

    fun release() = effects.release()

    /** Pone los efectos como dicen los ajustes, o los suelta si el ecualizador está apagado. */
    private fun apply() {
        if (!_enabled.value) return effects.release()
        effects.acquire()
        _bandLevels.value.forEachIndexed { band, level -> effects.setBand(band, withPreGain(band, level)) }
        effects.setBassBoost(_bassBoost.value)
        effects.setVirtualizer(_virtualizer.value)
        effects.setReverb(_reverbPreset.value)
        effects.setDynamics(_dynamics.value)
        effects.enable()
    }

    private fun withPreGain(band: Int, levelMb: Int): Int =
        (levelMb + (_preGain.value - 50) * 20).coerceIn(bands[band].minLevelMb, bands[band].maxLevelMb)

    private fun savedPercent(key: String, default: Int) = prefs.getInt(key, default).coerceIn(0, 100)

    private fun save() {
        val editor = prefs.edit()
            .putBoolean(KEY_ENABLED, _enabled.value)
            .putInt(KEY_BASS_BOOST, _bassBoost.value)
            .putInt(KEY_VIRTUALIZER, _virtualizer.value)
            .putInt(KEY_REVERB_PRESET, _reverbPreset.value)
            .putInt(KEY_DYNAMICS, _dynamics.value)
            .putInt(KEY_PRE_GAIN, _preGain.value)
            .putString(KEY_CURRENT_PRESET, _currentPresetName.value)
        _bandLevels.value.forEachIndexed { index, level -> editor.putInt("$KEY_BAND_PREFIX$index", level) }
        editor.apply()
    }

    companion object {
        const val FLAT = "Plano"

        /** El "preset" que sale puesto al cambiar algo a mano. */
        const val USER_MODIFIED = "Usuario"

        val REVERB_PRESET_NAMES = listOf(
            "Ninguno", "Habitación pequeña", "Habitación mediana", "Sala grande",
            "Salón mediano", "Salón grande", "Plancha"
        )

        // No se pueden cambiar: son los que ya hay guardados en los móviles.
        private const val KEY_ENABLED = "eq_enabled"
        private const val KEY_BAND_PREFIX = "eq_band_"
        private const val KEY_BASS_BOOST = "bass_boost"
        private const val KEY_VIRTUALIZER = "virtualizer"
        private const val KEY_REVERB_PRESET = "reverb_preset"
        private const val KEY_DYNAMICS = "dynamics_strength"
        private const val KEY_PRE_GAIN = "eq_pre_gain"
        private const val KEY_CURRENT_PRESET = "current_preset"
    }
}
