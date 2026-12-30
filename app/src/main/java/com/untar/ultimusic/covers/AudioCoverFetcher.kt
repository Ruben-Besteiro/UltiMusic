package com.untar.ultimusic.covers

import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import coil.ImageLoader
import coil.decode.DataSource
import coil.decode.ImageSource
import coil.fetch.DrawableResult
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.fetch.SourceResult
import coil.key.Keyer
import coil.request.Options
import com.untar.ultimusic.services.storage.SafStorage
import okio.Buffer

/** Envoltorio para indicarle a Coil que debe extraer el arte embebido de un archivo de audio, con
 * la miniatura de YouTube como reserva si ese archivo no tiene arte embebido. [file] es null si su
 * docPath no se ha podido resolver a un URI abrible (carpeta pendiente de re-conceder): cae
 * directo a la miniatura, igual que si el archivo no tuviera arte embebido. */
data class AudioCover(val file: Uri?, val fallbackThumbnail: Uri?)

/** Fetcher de Coil que extrae la imagen embebida de un archivo de audio en segundo plano, y si no
 * hay, cae en la miniatura de YouTube cacheada (cuando existe). */
class AudioCoverFetcher(
    private val file: Uri?,
    private val fallbackThumbnail: Uri?,
    private val options: Options
) : Fetcher {

    /**
     * Lanza en vez de devolver `null` cuando no hay ni arte embebido ni miniatura: en el
     * vocabulario de Coil, un [Fetcher.fetch] que devuelve `null` NO significa "no hay imagen, pinta
     * el error" -significa "este fetcher declina, prueba el SIGUIENTE fetcher registrado para este
     * mismo tipo de dato" (ver [coil.intercept.EngineInterceptor.fetch], que sigue buscando con
     * `searchIndex + 1`)-. Como [AudioCover] no tiene ningún otro `Fetcher.Factory` registrado
     * detrás del nuestro (ver [CoverLoader]), esa búsqueda se quedaba sin candidatos y Coil lanzaba
     * `IllegalStateException: Unable to create a fetcher that supports: ...` para CUALQUIER canción
     * sin carátula propia, sin arte embebido y sin miniatura de YouTube -el caso más común de
     * todos-, en vez de mostrar limpiamente el recuadro de reserva. Lanzar aquí SÍ hace lo que se
     * quería: la excepción sube tal cual por [coil.intercept.EngineInterceptor.intercept] y se
     * convierte en un `ErrorResult` de verdad, que es lo que dispara `.error(cover_placeholder)`.
     */
    private class NoEmbeddedArt : Exception()

    override suspend fun fetch(): FetchResult? {
        val context = options.context
        // Con un tamaño de destino (una fila, una celda...), la miniatura ya reducida se guarda en
        // disco: el siguiente arranque la lee en vez de volver a extraer el arte del archivo de audio
        // y decodificarlo entero. La clave lleva la fecha de modificación de cada eslabón, así que
        // cambiar la carátula (aquí o con otra app) nunca sirve la vieja (ver [CoverThumbs]).
        val targetPx = thumbSidePx(options)
        val key = targetPx?.let {
            CoverThumbs.keyOrNull {
                "audio|$it|${CoverThumbs.stamp(context, file)}|${CoverThumbs.stamp(context, fallbackThumbnail)}"
            }
        }
        if (key != null) {
            when (val hit = CoverThumbs.lookup(context, key)) {
                CoverThumbs.Lookup.Empty -> throw NoEmbeddedArt()
                is CoverThumbs.Lookup.Hit -> return CoverThumbs.result(hit.file)
                CoverThumbs.Lookup.Miss -> Unit
            }
        }
        val reads = ReadErrors()
        val bytes = file?.let { extractEmbeddedArt(context, it, reads) }
            ?: fallbackThumbnail?.let { readBytesFromUri(context, it, reads) }
        if (bytes == null) {
            // "Sin carátula" solo se recuerda si se pudo leer todo: un fallo pasajero (carpeta
            // pendiente de re-conceder, error de E/S) no debe dejarla sin carátula para siempre.
            if (!reads.any) key?.let { CoverThumbs.storeEmpty(context, it) }
            throw NoEmbeddedArt()
        }
        if (key != null && targetPx != null) {
            val bitmap = decodeSampled(bytes, targetPx, crop = false)
            if (bitmap != null) {
                CoverThumbs.store(context, key, bitmap)
                return DrawableResult(
                    drawable = BitmapDrawable(context.resources, bitmap.forDrawing(options)),
                    isSampled = true,
                    dataSource = DataSource.DISK
                )
            }
        }
        return SourceResult(
            source = ImageSource(
                source = Buffer().apply { write(bytes) },
                context = options.context
            ),
            mimeType = null,
            dataSource = DataSource.DISK
        )
    }

    class Factory : Fetcher.Factory<AudioCover> {
        override fun create(data: AudioCover, options: Options, imageLoader: ImageLoader): Fetcher =
            AudioCoverFetcher(data.file, data.fallbackThumbnail, options)
    }
}

/** Ídem que [CoverFileKeyer] pero para [AudioCover]: incluye la fecha de modificación tanto del
 * archivo de audio (de donde sale el arte embebido) como de la miniatura de reserva. */
class AudioCoverKeyer : Keyer<AudioCover> {
    override fun key(data: AudioCover, options: Options): String {
        val file = data.file
        val thumbnail = data.fallbackThumbnail
        return "$file:${file?.let { SafStorage.contentVersion(it) } ?: 0}:" +
            "$thumbnail:${thumbnail?.let { SafStorage.contentVersion(it) } ?: 0}"
    }
}
