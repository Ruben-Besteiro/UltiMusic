package com.untar.ultimusic.helpers.text

import org.junit.Assert.assertEquals
import org.junit.Test

class NumberFormatsTest {

    @Test
    fun `duraciones`() {
        assertEquals("3:24", TimeFormat.mmss(204_999))
        assertEquals("0:00", TimeFormat.mmss(-5))
        assertEquals("78:15", TimeFormat.mmss(4_695_000))
        assertEquals("59:59", TimeFormat.hhmmss(3_599_000))
        assertEquals("1:00:00", TimeFormat.hhmmss(3_600_000))
        assertEquals("27:04:05", TimeFormat.hhmmss(97_445_000))
        assertEquals("0:00", TimeFormat.hhmmss(-5))
    }

    @Test
    fun `visitas con tres cifras como mucho`() {
        val expected = mapOf(
            0L to "0", 999L to "999", 1_000L to "1K", 1_234L to "1.23K", 12_345L to "12.3K", 123_456L to "123K",
            999_999L to "1M", 1_500_000L to "1.5M", 999_999_999L to "1B", 14_000_000_000L to "14B"
        )
        assertEquals(expected, expected.mapValues { formatCompactCount(it.key) })
    }
}
