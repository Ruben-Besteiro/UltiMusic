package com.untar.ultimusic.appearance

import android.graphics.Color
import androidx.core.graphics.ColorUtils
import com.untar.ultimusic.R
import com.untar.ultimusic.data.AccentThemePreferences
import com.untar.ultimusic.data.ThemePreferences
import com.untar.ultimusic.testing.TestApp
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** El fondo de la tarjeta de lo que suena, con el texto de la fila encima. */
@RunWith(RobolectricTestRunner::class)
class NowPlayingColorTest {

    @get:Rule val app = TestApp()

    private lateinit var before: ThemePreferences.Mode

    @Before
    fun setUp() { before = ThemePreferences.mode.value }

    @After
    fun tearDown() = ThemePreferences.set(before)

    private val accents = (0 until 360 step 15).flatMap { hue ->
        listOf(0.45f, 0.6f, 0.72f).map { ColorUtils.HSLToColor(floatArrayOf(hue.toFloat(), 0.9f, it)) }
    } + AccentThemePreferences.GRAY + 0xFFFBC10E.toInt()

    /** Cuánto se distingue a la vista la tarjeta de lo que suena de las demás (distancia en CIELAB). */
    private fun difference(accent: Int): Double {
        val playing = DoubleArray(3).also { ColorUtils.colorToLAB(DynamicColor.nowPlaying(accent), it) }
        val normal = DoubleArray(3).also { ColorUtils.colorToLAB(DynamicColor.dark(accent), it) }
        return ColorUtils.distanceEuclidean(playing, normal)
    }

    @Test
    fun `se distingue de las demas tarjetas con cualquier color y en los dos temas`() {
        for (mode in listOf(ThemePreferences.Mode.LIGHT, ThemePreferences.Mode.DARK)) {
            ThemePreferences.set(mode)
            for (accent in accents) {
                val difference = difference(accent)
                assertTrue("$mode ${Integer.toHexString(accent)}: $difference", difference >= 20)
            }
        }
    }

    @Test
    fun `en el tema claro la luminosidad es la misma con cualquier color`() {
        ThemePreferences.set(ThemePreferences.Mode.LIGHT)
        val hsl = FloatArray(3)
        for (accent in accents) {
            ColorUtils.colorToHSL(DynamicColor.nowPlaying(accent), hsl)
            assertEquals(Integer.toHexString(accent), 0.6f, hsl[2], 0.01f)
        }
    }

    @Test
    @Config(qualifiers = "notnight")
    fun `en el tema claro se lee el texto de la fila`() {
        ThemePreferences.set(ThemePreferences.Mode.LIGHT)
        val text = app.context.getColor(R.color.um_on_background)
        for (accent in accents) {
            val contrast = ColorUtils.calculateContrast(text, DynamicColor.nowPlaying(accent))
            assertTrue("${Integer.toHexString(accent)}: $contrast", contrast >= 3.5)
        }
    }

    @Test
    fun `en el oscuro es el mismo de las cabeceras`() {
        ThemePreferences.set(ThemePreferences.Mode.DARK)
        for (accent in accents) assertEquals(DynamicColor.asBackground(accent), DynamicColor.nowPlaying(accent))
    }

    @Test
    fun `es opaco`() {
        ThemePreferences.set(ThemePreferences.Mode.LIGHT)
        for (accent in accents) assertEquals(255, Color.alpha(DynamicColor.nowPlaying(accent)))
    }
}
