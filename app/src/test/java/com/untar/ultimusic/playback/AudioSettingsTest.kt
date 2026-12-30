package com.untar.ultimusic.playback

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import com.untar.ultimusic.testing.TestApp
import com.untar.ultimusic.testing.TestPlayer
import com.untar.ultimusic.ui.BOOST_LIMIT_PERCENT
import com.untar.ultimusic.ui.BOOST_MIN_PERCENT
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.AudioDeviceInfoBuilder

/** Lo que se elige en el amplificador y el ecualizador, y que siga ahí al volver a abrir la app. */
@RunWith(RobolectricTestRunner::class)
class AudioSettingsTest {

    @get:Rule val app = TestApp()

    private lateinit var player: TestPlayer
    private val view get() = player.view

    @Before
    fun setUp() { player = TestPlayer(app.context).apply { start() } }

    @After
    fun tearDown() = player.stop()

    private fun restart() {
        player.stop()
        player.start()
    }

    private fun plugHeadphones() {
        val headphones = AudioDeviceInfoBuilder.newBuilder().setType(AudioDeviceInfo.TYPE_WIRED_HEADPHONES).build()
        shadowOf(app.context.getSystemService(Context.AUDIO_SERVICE) as AudioManager)
            .addOutputDevice(headphones, /* notifyAudioDeviceCallbacks = */ true)
        player.settle()
    }

    @Test
    fun `el amplificador respeta el limite y se recuerda`() {
        player.does { setVolumeBoost(9_999) }
        assertEquals(BOOST_LIMIT_PERCENT, view.volumeBoost.value)
        restart()
        assertEquals(BOOST_LIMIT_PERCENT, view.volumeBoost.value)
        player.does { setVolumeBoost(0) }
        assertEquals(BOOST_MIN_PERCENT, view.volumeBoost.value)
    }

    @Test
    fun `volver a poner el limite baja lo que se pasaba`() {
        player.does { setLimitDisabled(true) }
        player.does { setVolumeBoost(BOOST_LIMIT_PERCENT + 50) }
        restart()
        assertEquals(BOOST_LIMIT_PERCENT + 50, view.volumeBoost.value)
        player.does { setLimitDisabled(false) }
        assertEquals(BOOST_LIMIT_PERCENT, view.volumeBoost.value)
    }

    @Test
    fun `al enchufar los auriculares vuelve el limite`() {
        player.does { setLimitDisabled(true) }
        player.does { setVolumeBoost(BOOST_LIMIT_PERCENT + 50) }
        plugHeadphones()
        assertFalse(view.limitDisabled.value)
        assertEquals(BOOST_LIMIT_PERCENT, view.volumeBoost.value)
        player.does { setLimitDisabled(true) }
        assertFalse(view.limitDisabled.value)
    }

    @Test
    fun `los ajustes del ecualizador se recuerdan dentro de su rango`() {
        player.does {
            setEqEnabled(true)
            setBassBoostStrength(40)
            setVirtualizerStrength(500)
            setReverbPreset(3)
            setDynamicsStrength(-5)
            setEqPreGain(70)
        }
        restart()
        assertTrue(view.eqEnabled.value)
        assertEquals(
            listOf(40, 100, 3, 0, 70),
            view.run { listOf(bassBoostStrength, virtualizerStrength, reverbPreset, dynamicsStrength, eqPreGain) }.map { it.value }
        )
        assertEquals(view.userModifiedPresetName, view.currentPresetName.value)
        player.does { resetEqualizer() }
        assertEquals(
            listOf(0, 0, 0, 0, 50),
            view.run { listOf(bassBoostStrength, virtualizerStrength, reverbPreset, dynamicsStrength, eqPreGain) }.map { it.value }
        )
        assertNotEquals(view.userModifiedPresetName, view.currentPresetName.value)
    }

    @Test
    fun `los presets del usuario se guardan, se aplican y se borran`() {
        player.does { setBassBoostStrength(40) }
        player.does { saveUserPreset("Mío") }
        assertEquals("Mío", view.currentPresetName.value)
        player.does { setBassBoostStrength(10) }
        player.does { saveUserPreset("Otro") }
        restart()
        assertEquals(listOf("Mío", "Otro"), view.userPresets.value.map { it.name })
        player.does { applyPreset("Mío") }
        assertEquals(40, view.bassBoostStrength.value)
        player.does { deleteUserPreset("Mío") }
        restart()
        assertEquals(listOf("Otro"), view.userPresets.value.map { it.name })
        assertNotEquals("Mío", view.currentPresetName.value)
    }
}
