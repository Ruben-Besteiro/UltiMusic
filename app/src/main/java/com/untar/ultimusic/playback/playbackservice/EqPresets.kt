package com.untar.ultimusic.playback.playbackservice

import android.content.SharedPreferences
import com.untar.ultimusic.ui.EqPreset

/** Los presets que trae la app, repartidos entre las [numBands] bandas que tenga el móvil. */
internal fun predefinedEqPresets(numBands: Int): List<EqPreset> {
    if (numBands == 0) return emptyList()
    val last = numBands - 1

    /** [levels] son parejas de banda y nivel; con menos de [LOW_MIN_BANDS] bandas, los graves no se tocan. */
    fun preset(name: String, bassBoost: Int, virtualizer: Int, vararg levels: Pair<Int, Int>?) = EqPreset(
        name, MutableList(numBands) { 0 }.apply { levels.filterNotNull().forEach { (band, level) -> set(band, level) } },
        bassBoost, virtualizer
    )
    fun low(level: Int) = (0 to level).takeIf { numBands >= LOW_MIN_BANDS }
    fun mid(band: Int, level: Int) = (band to level).takeIf { numBands >= MID_MIN_BANDS }

    return listOf(
        preset(EqualizerSettings.FLAT, 0, 0),
        preset("Rock", 30, 0, low(80), mid(numBands / 3, -50), last to 100),
        preset("Pop", 20, 10, low(60), last to 70),
        preset("Jazz", 40, 0, low(100), last to -80),
        preset("Clásica", 0, 0, mid(numBands / 2, 50)),
        preset("Heavy Metal", 50, 20, low(150), last to 150),
        preset("Hip-Hop", 60, 0, low(120), mid(numBands / 2, -60)),
        preset("Dance", 50, 30, low(100), mid(numBands / 3, -70), last to 80)
    )
}

private const val LOW_MIN_BANDS = 2
private const val MID_MIN_BANDS = 3

/** Los presets guardados por el usuario. Los de un móvil con otro número de bandas no se cargan. */
internal class UserPresetStore(private val prefs: SharedPreferences, private val numBands: Int) {

    fun load(): List<EqPreset> = orNull {
        (0 until prefs.getInt(KEY_COUNT, 0)).mapNotNull { i ->
            val name = prefs.getString("$KEY_NAME_PREFIX$i", null) ?: return@mapNotNull null
            val levels = prefs.getString("$KEY_LEVELS_PREFIX$i", null)?.split(",")?.mapNotNull { it.toIntOrNull() }
            if (levels?.size != numBands) return@mapNotNull null
            EqPreset(name, levels, prefs.getInt("$KEY_BASS_PREFIX$i", 0), prefs.getInt("$KEY_VIRTUALIZER_PREFIX$i", 0))
        }
    }.orEmpty()

    fun save(presets: List<EqPreset>) {
        val editor = prefs.edit().putInt(KEY_COUNT, presets.size)
        presets.forEachIndexed { i, preset ->
            editor.putString("$KEY_NAME_PREFIX$i", preset.name)
            editor.putString("$KEY_LEVELS_PREFIX$i", preset.bandLevels.joinToString(","))
            editor.putInt("$KEY_BASS_PREFIX$i", preset.bassBoostStrength)
            editor.putInt("$KEY_VIRTUALIZER_PREFIX$i", preset.virtualizerStrength)
        }
        editor.apply()
    }

    private companion object {
        const val KEY_COUNT = "user_preset_count"
        const val KEY_NAME_PREFIX = "user_preset_name_"
        const val KEY_LEVELS_PREFIX = "user_preset_levels_"
        const val KEY_BASS_PREFIX = "user_preset_bass_"
        const val KEY_VIRTUALIZER_PREFIX = "user_preset_virt_"
    }
}
