package com.untar.ultimusic.helpers.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextMatchTest {

    @Test
    fun `dos fuentes escriben la misma cancion de formas distintas`() {
        assertTrue(TextMatch.looselyEqual("PinocchioP", "Pinocchio-P"))
        assertTrue(TextMatch.looselyEqual("Hello", "Hello (Radio Edit)"))
        assertTrue(TextMatch.looselyEqual("Hello (feat. Alguien)", "HELLO"))
        assertTrue(TextMatch.looselyEqual("ピノキオピー", "ピノキオピー"))
        assertFalse(TextMatch.looselyEqual("Hello", "Goodbye"))
    }

    @Test
    fun `un texto vacio, o solo de signos, no coincide con nada`() {
        assertFalse(TextMatch.looselyEqual("", "Hello"))
        assertFalse(TextMatch.looselyEqual("Hello", "???"))
        assertFalse(TextMatch.looselyEqual("", ""))
    }

    @Test
    fun `el buscador no distingue tildes ni mayusculas`() {
        assertTrue(TextSearch.contains("Canción", TextSearch.normalize("CANCION")))
        assertTrue(TextSearch.contains("Bjork", TextSearch.normalize("björk")))
        assertTrue("Tilde escrita aparte", TextSearch.contains("Cancio\u0301n", TextSearch.normalize("canción")))
        assertFalse(TextSearch.contains("Canción", TextSearch.normalize("cancioness")))
        assertFalse(TextSearch.contains(null, "a"))
        assertEquals("", TextSearch.normalize(""))
    }
}
