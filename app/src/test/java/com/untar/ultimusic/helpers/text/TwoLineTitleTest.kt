package com.untar.ultimusic.helpers.text

import android.text.TextPaint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TwoLineTitleTest {

    private val paint = TextPaint().apply { textSize = 40f }

    private fun split(title: String, room: Float = 0.6f) =
        TwoLineTitle.split(title, paint, paint.measureText(title) * room)

    @Test
    fun `si cabe se queda en una linea`() {
        assertEquals(listOf("Canciones"), split("Canciones", room = 1f))
        assertEquals(listOf(""), split("", room = 1f))
    }

    @Test
    fun `con espacios se corta por el que deja las lineas mas parejas`() {
        assertEquals(listOf("Daftar", "Putar"), split("Daftar Putar"))
        assertEquals(listOf("Listas de", "canciones"), split("Listas de canciones"))
    }

    @Test
    fun `una sola palabra se corta con guion y sin perder letras`() {
        val (first, second) = split("Etiquetas")
        assertTrue(first, first.endsWith("-"))
        assertEquals("Etiquetas", first.dropLast(1) + second)
        assertTrue("$first/$second", second.length in 3..6)
    }

    @Test
    fun `chino, japones y tailandes se cortan sin guion`() {
        for (title in listOf("播放列表", "プレイリスト", "เพลย์ลิสต์")) {
            val lines = split(title)
            assertEquals(title, 2, lines.size)
            assertEquals(title, lines.joinToString(""))
        }
    }

    @Test
    fun `no separa un acento de su letra`() {
        // Cada letra son dos caracteres: la "e" y el acento combinante.
        val (first, second) = split("e\u0301".repeat(5))
        assertTrue(first, first.dropLast(1).endsWith("\u0301"))
        assertTrue(second, second.startsWith("e"))
    }

    @Test
    fun `una sola letra no se puede partir`() = assertEquals(listOf("W"), split("W"))
}
