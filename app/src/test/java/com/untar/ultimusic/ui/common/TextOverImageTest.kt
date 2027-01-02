package com.untar.ultimusic.ui.common

import android.graphics.Bitmap
import android.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** El color (blanco o negro) del resumen de Canciones, que va directamente sobre la foto de fondo. */
@RunWith(RobolectricTestRunner::class)
class TextOverImageTest {

    /** Imagen de 40 px de alto: [top] en las 10 primeras filas (el primer cuarto) y [rest] debajo. */
    private fun image(top: Int, rest: Int): Bitmap =
        Bitmap.createBitmap(20, 40, Bitmap.Config.ARGB_8888).apply {
            for (y in 0 until 40) for (x in 0 until 20) setPixel(x, y, if (y < 10) top else rest)
        }

    @Test
    fun `sobre una foto oscura el texto es blanco`() =
        assertEquals(Color.WHITE, BlurredBackground.textColorOver(image(0xFF4D4D4D.toInt(), 0xFF4D4D4D.toInt())))

    @Test
    fun `sobre una foto clara el texto es negro`() =
        assertEquals(Color.BLACK, BlurredBackground.textColorOver(image(0xFFE0E0E0.toInt(), 0xFFE0E0E0.toInt())))

    @Test
    fun `solo cuenta la parte de arriba, donde esta el texto`() {
        assertEquals(Color.WHITE, BlurredBackground.textColorOver(image(Color.BLACK, Color.WHITE)))
        assertEquals(Color.BLACK, BlurredBackground.textColorOver(image(Color.WHITE, Color.BLACK)))
    }

    @Test
    fun `para los avisos del centro cuenta el centro`() {
        assertEquals(Color.WHITE, BlurredBackground.textColorOver(image(Color.WHITE, Color.BLACK), center = true))
        assertEquals(Color.BLACK, BlurredBackground.textColorOver(image(Color.BLACK, Color.WHITE), center = true))
    }

    @Test
    fun `una imagen de un pixel no falla`() {
        val pixel = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).apply { setPixel(0, 0, Color.WHITE) }
        assertEquals(Color.BLACK, BlurredBackground.textColorOver(pixel))
        assertEquals(Color.BLACK, BlurredBackground.textColorOver(pixel, center = true))
    }
}
