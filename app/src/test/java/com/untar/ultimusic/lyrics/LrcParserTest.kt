package com.untar.ultimusic.lyrics

import org.junit.Assert.assertEquals
import org.junit.Test

class LrcParserTest {

    private fun parse(raw: String) = LrcParser.parse(raw).map { it.timeMs to it.text }

    @Test
    fun `lee centesimas, decimas, milesimas y tiempos sin fraccion`() = assertEquals(
        listOf(1_000L to "a", 62_300L to "b", 63_450L to "c", 64_789L to "d", 65_120L to "e"),
        parse("[00:01]a\n[01:02.3]b\n[01:03.45]c\n[01:04.789]d\n[01:05:12]e")
    )

    @Test
    fun `una linea con varios tiempos sale en cada uno, y todo queda en orden`() = assertEquals(
        listOf(5_000L to "estribillo", 10_000L to "estrofa", 20_000L to "estribillo"),
        parse("[00:20.00][00:05.00]estribillo\n[00:10.00]estrofa")
    )

    @Test
    fun `las lineas vacias con tiempo se conservan`() =
        assertEquals(listOf(1_000L to "a", 2_000L to ""), parse("[00:01.00] a \r\n[00:02.00]\r\n"))

    @Test
    fun `las cabeceras y las lineas sin tiempo se ignoran`() =
        assertEquals(listOf(1_000L to "a"), parse("[ar:Queen]\n[length:03:20]\nsin tiempo\n[00:01.00]a"))

    @Test
    fun `una letra normal no es sincronizada`() {
        assertEquals(emptyList<Any>(), parse("Hola\n[Coro]\nadiós"))
        assertEquals(emptyList<Any>(), parse(""))
    }

    @Test
    fun `la linea actual es la ultima que ya ha empezado`() {
        val lines = LrcParser.parse("[00:01.00]a\n[00:02.00]b\n[00:02.00]c\n[00:05.00]d")
        fun at(ms: Long) = LrcParser.currentIndex(lines, ms)
        assertEquals("Antes de la primera no hay ninguna", -1, at(999))
        assertEquals(0, at(1_000))
        assertEquals(0, at(1_999))
        assertEquals(2, at(2_000))
        assertEquals(3, at(999_999))
        assertEquals(-1, LrcParser.currentIndex(emptyList(), 1_000))
    }
}
