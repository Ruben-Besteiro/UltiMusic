package com.untar.ultimusic.covers

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import coil.request.Options
import coil.size.Dimension
import kotlin.math.min

private const val DEFAULT_COLLAGE_SIDE_PX = 512
private const val MIN_COLLAGE_SIDE_PX = 64

/** Lado en píxeles con el que componer el collage (o decodificar la carátula única de reserva):
 * el que pida la vista que lo carga ([Options.size]), o [DEFAULT_COLLAGE_SIDE_PX] si la pide
 * "original" (no tiene sentido componer una imagen sintética a resolución de pantalla completa). */
internal fun targetSidePx(options: Options): Int {
    val width = (options.size.width as? Dimension.Pixels)?.px
    val height = (options.size.height as? Dimension.Pixels)?.px
    return (listOfNotNull(width, height).minOrNull() ?: DEFAULT_COLLAGE_SIDE_PX)
        .coerceAtLeast(MIN_COLLAGE_SIDE_PX)
}

/** Lado de la miniatura en disco de una carátula de canción: el menor de los que pide la vista, o
 * null si no pide un tamaño concreto ("original", p. ej. una vista a pantalla completa): esas no se
 * guardan en disco y siguen el camino de siempre. */
internal fun thumbSidePx(options: Options): Int? {
    val width = (options.size.width as? Dimension.Pixels)?.px ?: return null
    val height = (options.size.height as? Dimension.Pixels)?.px ?: return null
    return min(width, height).coerceAtLeast(MIN_COLLAGE_SIDE_PX)
}

/** Decodifica [bytes] reduciendo la resolución de origen (con `inSampleSize`) para no cargar una
 * imagen entera cuando la casilla de destino es mucho más pequeña. Con [crop], recortada al cuadrado
 * central (collages); sin él, conserva la proporción y se reduce hasta que su lado menor sea
 * [targetPx] (la miniatura en disco de una canción, ver [AudioCoverFetcher]). */
internal fun decodeSampled(bytes: ByteArray, targetPx: Int, crop: Boolean = true): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

    var sample = 1
    while (bounds.outWidth / (sample * 2) >= targetPx && bounds.outHeight / (sample * 2) >= targetPx) {
        sample *= 2
    }
    val bitmap = BitmapFactory.decodeByteArray(
        bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }
    ) ?: return null
    if (crop) return bitmap.centerCropSquare()
    val shortSide = min(bitmap.width, bitmap.height)
    if (shortSide <= targetPx * 5 / 4) return bitmap
    val scale = targetPx.toFloat() / shortSide
    return Bitmap.createScaledBitmap(
        bitmap,
        (bitmap.width * scale).toInt().coerceAtLeast(1),
        (bitmap.height * scale).toInt().coerceAtLeast(1),
        true
    ).also { if (it !== bitmap) bitmap.recycle() }
}

/**
 * [this] pasado a bitmap de hardware si la petición lo admite (lo normal en Coil), como los que Coil
 * decodifica él mismo. Un bitmap normal se sube a la GPU en el RenderThread al dibujarse por primera
 * vez: medido en el emulador, `Bitmap#prepareToDraw` costaba ~16 ms por miniatura DENTRO del
 * fotograma (tirones al hacer scroll), mientras que la copia a hardware se paga aquí, en el hilo de
 * fondo del fetcher.
 */
internal fun Bitmap.forDrawing(options: Options): Bitmap {
    if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.O) return this
    if (options.config != Bitmap.Config.HARDWARE) return this
    val hardware = runCatching { copy(Bitmap.Config.HARDWARE, false) }.getOrNull() ?: return this
    recycle()
    return hardware
}

/** Recorta [this] al cuadrado central, mismo criterio que
 * [com.untar.ultimusic.data.libraryrepository.LibraryRepository.downloadVideoThumbnail] para la miniatura de
 * YouTube: así ninguna carátula no cuadrada queda estirada. */
private fun Bitmap.centerCropSquare(): Bitmap {
    val side = min(width, height)
    return Bitmap.createBitmap(this, (width - side) / 2, (height - side) / 2, side, side)
}
