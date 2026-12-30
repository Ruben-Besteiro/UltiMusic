package com.untar.ultimusic.playback.playbackservice

import android.media.audiofx.BassBoost
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.Equalizer
import android.media.audiofx.PresetReverb
import android.media.audiofx.Virtualizer
import android.os.Build
import com.untar.ultimusic.ui.EqBand

/** Crear o tocar un efecto de audio falla en algunos móviles, o si no quedan recursos: se sigue sin él. */
internal inline fun <T> orNull(block: () -> T): T? = try { block() } catch (e: Exception) { null }

/**
 * Los cinco efectos de Android del ecualizador, sobre la sesión de audio [sessionId]. Al crearse averigua
 * cuáles admite el móvil; solo se cogen de verdad entre [acquire] y [release], porque son un recurso
 * escaso del sistema. Los porcentajes van de 0 a 100.
 */
class EqualizerEffects(private val sessionId: Int) {

    /** Las bandas que tiene el ecualizador de este móvil; vacía si no tiene. */
    val bands: List<EqBand>
    val bassBoostSupported: Boolean
    val virtualizerSupported: Boolean
    val reverbSupported: Boolean
    val dynamicsSupported: Boolean

    private var equalizer: Equalizer? = null
    private var bassBoost: BassBoost? = null
    private var virtualizer: Virtualizer? = null
    private var reverb: PresetReverb? = null
    private var dynamics: DynamicsProcessing? = null

    init {
        acquire()
        bands = orNull { equalizer?.let(::bandsOf) }.orEmpty()
        bassBoostSupported = orNull { bassBoost?.strengthSupported } == true
        virtualizerSupported = orNull { virtualizer?.strengthSupported } == true
        reverbSupported = reverb != null
        dynamicsSupported = dynamics != null
        release()
    }

    fun acquire() {
        if (equalizer == null) equalizer = orNull { Equalizer(0, sessionId) }
        if (bassBoost == null) bassBoost = orNull { BassBoost(0, sessionId) }
        if (virtualizer == null) virtualizer = orNull { Virtualizer(0, sessionId) }
        if (reverb == null) reverb = orNull { PresetReverb(0, sessionId) }
        if (dynamics == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            dynamics = orNull { DynamicsProcessing(0, sessionId, dynamicsConfig()) }
        }
    }

    fun release() {
        equalizer?.release(); equalizer = null
        bassBoost?.release(); bassBoost = null
        virtualizer?.release(); virtualizer = null
        reverb?.release(); reverb = null
        dynamics?.release(); dynamics = null
    }

    fun enable() {
        orNull { equalizer?.enabled = true }
        orNull { bassBoost?.enabled = true }
        orNull { virtualizer?.enabled = true }
        orNull { reverb?.enabled = true }
        orNull { dynamics?.enabled = true }
    }

    fun setBand(band: Int, levelMb: Int) { orNull { equalizer?.setBandLevel(band.toShort(), levelMb.toShort()) } }
    fun setBassBoost(percent: Int) { orNull { bassBoost?.setStrength((percent * 10).toShort()) } }
    fun setVirtualizer(percent: Int) { orNull { virtualizer?.setStrength((percent * 10).toShort()) } }
    fun setReverb(preset: Int) { orNull { reverb?.preset = preset.toShort() } }
    fun setDynamics(percent: Int) { orNull { dynamics?.setMbcBandAllChannelsTo(0, compressorBand(percent)) } }

    private fun bandsOf(equalizer: Equalizer): List<EqBand> {
        val range = equalizer.bandLevelRange
        return (0 until equalizer.numberOfBands).map { band ->
            EqBand(
                centerFreqHz = equalizer.getCenterFreq(band.toShort()) / 1000,
                minLevelMb = range[0].toInt(),
                maxLevelMb = range[1].toInt()
            )
        }
    }

    private fun compressorBand(percent: Int): DynamicsProcessing.MbcBand {
        val t = percent / 100f
        return DynamicsProcessing.MbcBand(
            /* enabled = */ true,
            /* cutoffFrequency = */ 0f,
            /* attackTime = */ 10f,
            /* releaseTime = */ 150f,
            /* ratio = */ 1f + 3f * t,
            /* threshold = */ -10f - 20f * t,
            /* kneeWidth = */ 5f,
            /* noiseGateThreshold = */ -90f,
            /* expanderRatio = */ 1f,
            /* preGain = */ 0f,
            /* postGain = */ 6f * t
        )
    }

    private fun dynamicsConfig(): DynamicsProcessing.Config =
        DynamicsProcessing.Config.Builder(
            DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
            /* channelCount = */ 2,
            /* preEqInUse = */ false, /* preEqBandCount = */ 0,
            /* mbcInUse = */ true, /* mbcBandCount = */ 1,
            /* postEqInUse = */ false, /* postEqBandCount = */ 0,
            /* limiterInUse = */ true
        ).build()
}
