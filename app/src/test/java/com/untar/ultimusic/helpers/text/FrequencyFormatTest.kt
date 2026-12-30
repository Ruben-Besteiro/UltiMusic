package com.untar.ultimusic.helpers.text

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class FrequencyFormatTest {

    @Test
    fun `por debajo de mil van en Hz y desde mil en kHz`() {
        assertEquals("60 Hz", formatFrequency(60))
        assertEquals("999 Hz", formatFrequency(999))
        assertEquals("1.0 kHz", formatFrequency(1000))
        assertEquals("14.0 kHz", formatFrequency(14000))
    }

    @Test
    fun `el punto no cambia con el idioma`() {
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("es-ES"))
            assertEquals("3.6 kHz", formatFrequency(3600))
        } finally {
            Locale.setDefault(before)
        }
    }
}
