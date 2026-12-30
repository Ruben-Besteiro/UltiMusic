package com.untar.ultimusic.playback.playbackservice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Los presets que trae la app, según cuántas bandas tenga el ecualizador del móvil. */
class EqPresetsTest {

    private fun levels(numBands: Int, name: String) = predefinedEqPresets(numBands).single { it.name == name }.bandLevels

    @Test
    fun `con cinco bandas cada nivel va a su sitio`() {
        assertEquals(listOf(0, 0, 0, 0, 0), levels(5, "Plano"))
        assertEquals(listOf(80, -50, 0, 0, 100), levels(5, "Rock"))
        assertEquals(listOf(0, 0, 50, 0, 0), levels(5, "Clásica"))
        assertEquals(listOf(120, 0, -60, 0, 0), levels(5, "Hip-Hop"))
    }

    @Test
    fun `con una o dos bandas no se sale de las que hay`() {
        assertEquals(listOf(100), levels(1, "Rock"))
        assertEquals(listOf(0), levels(1, "Hip-Hop"))
        assertEquals(listOf(80, 100), levels(2, "Rock"))
        assertEquals(listOf(0, 0), levels(2, "Clásica"))
    }

    @Test
    fun `sin ecualizador no hay presets`() {
        assertTrue(predefinedEqPresets(0).isEmpty())
    }
}
