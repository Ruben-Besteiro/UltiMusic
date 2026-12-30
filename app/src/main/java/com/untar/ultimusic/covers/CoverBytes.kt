package com.untar.ultimusic.covers

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri

/** Anota si alguna lectura de [extractEmbeddedArt]/[readBytesFromUri] FALLÓ (a diferencia de
 *  "se leyó y no hay imagen"): con un fallo, el resultado no se guarda en [CoverThumbs]. */
internal class ReadErrors {
    var any = false
}

/** Arte embebido de un archivo de audio, o null si no tiene (o no se ha podido leer: eso último se
 * anota en [errors]). Lo usan tanto [AudioCoverFetcher] (una sola canción) como
 * [GroupCoverFetcher] (varias, para el collage), así que vive aparte en vez de duplicarse en los dos. */
internal fun extractEmbeddedArt(context: Context, uri: Uri, errors: ReadErrors): ByteArray? = runCatching {
    val retriever = MediaMetadataRetriever()
    try {
        retriever.setDataSource(context, uri)
        retriever.embeddedPicture
    } finally {
        runCatching { retriever.release() }
    }
}.onFailure { errors.any = true }.getOrNull()

/** Bytes crudos de un [uri] abrible (una imagen ya guardada en `files/images`, o una miniatura
 *  de YouTube cacheada). `openInputStream` acepta tanto `file://` como `content://`. Un fallo se
 *  anota en [errors]. */
internal fun readBytesFromUri(context: Context, uri: Uri, errors: ReadErrors): ByteArray? = runCatching {
    context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
}.onFailure { errors.any = true }.getOrNull()
