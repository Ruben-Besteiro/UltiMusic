package com.untar.ultimusic.services.mlkit

import java.util.Locale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** El idioma se guarda siempre en español, se escriba como se escriba. */
@RunWith(RobolectricTestRunner::class)
class LanguageNamesTest {

    private val original = Locale.getDefault()
    @Before fun french() = Locale.setDefault(Locale.FRANCE)
    @After fun restore() = Locale.setDefault(original)

    @Test
    fun `se entiende en espanol, en ingles, en el idioma de la app y en el propio`() {
        for (name in listOf("Japonés", " japonés ", "Japanese", "japonais", "日本語")) {
            assertEquals(name, "ja", LanguageDetector.tagFromName(name))
            assertEquals(name, "Japonés", LanguageDetector.canonicalName(name))
        }
    }

    @Test
    fun `se ensena en el idioma de la app`() {
        assertEquals("Japonais", LanguageDetector.localizedName("Japonés"))
        Locale.setDefault(Locale.ENGLISH)
        assertEquals("Japanese", LanguageDetector.localizedName("Japonés"))
    }

    @Test
    fun `lo que no es un idioma se deja como esta`() {
        assertEquals("Idioma inventado", LanguageDetector.canonicalName("Idioma inventado"))
        assertEquals("Idioma inventado", LanguageDetector.localizedName("Idioma inventado"))
        assertNull(LanguageDetector.tagFromName(" "))
        assertNull(LanguageDetector.canonicalName(null))
        assertEquals("", LanguageDetector.localizedName(""))
    }
}
