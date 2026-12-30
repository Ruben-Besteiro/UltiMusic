package com.untar.ultimusic.covers

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import coil.decode.DataSource
import coil.decode.ImageSource
import coil.fetch.FetchResult
import coil.fetch.SourceResult
import com.untar.ultimusic.services.storage.SafStorage
import java.security.MessageDigest
import okio.Path.Companion.toOkioPath

/**
 * Miniaturas de carátulas ya reducidas al tamaño de la vista que las pidió, en
 * `cacheDir/cover_thumbs`. Sin ellas, cada arranque en frío volvía a abrir cada archivo de audio
 * visible con `MediaMetadataRetriever`, a decodificar su arte entero (a menudo de 1000-3000 px) y, para
 * cada álbum o artista, a hacerlo con TODAS sus canciones para montar el collage.
 *
 * La clave de cada miniatura (ver [stamp]) lleva, de cada archivo del que sale, su fecha de
 * modificación (persistente) y su [SafStorage.contentVersion] (la que sube la propia app al editar):
 * una carátula cambiada desde la app o desde fuera da otra clave y nunca se sirve la vieja. Las
 * entradas viejas no se borran una a una: se van al recortar la carpeta ([MAX_BYTES], las más
 * antiguas primero), y Android puede vaciarla entera si le falta espacio, que solo cuesta volver a
 * extraerlas.
 *
 * "Este archivo no tiene carátula" también se guarda (un archivo vacío), para no volver a abrir con
 * `MediaMetadataRetriever` en cada arranque las canciones sin arte embebido, que son muchas.
 */
internal object CoverThumbs {
    private const val DIR = "cover_thumbs"
    private const val MAX_BYTES = 96L * 1024 * 1024
    private const val TRIM_TO_BYTES = 64L * 1024 * 1024

    sealed interface Lookup {
        data class Hit(val file: java.io.File) : Lookup
        data object Empty : Lookup
        data object Miss : Lookup
    }

    @Volatile
    private var trimmed = false

    /** Versión de [uri] para la clave: dónde está, cuándo se modificó y su versión en esta sesión.
     *  Lanza [UnknownVersion] si no se sabe cuándo se modificó: sin eso la clave no detectaría un
     *  cambio hecho fuera de la app, así que quien llame no debe usar la caché en disco.
     *  Hace E/S (ver [SafStorage.lastModified]): solo desde el fetcher, nunca en el hilo principal. */
    fun stamp(context: Context, uri: Uri?): String {
        if (uri == null) return "-"
        val modified = SafStorage.lastModified(context, uri)
        if (modified <= 0L) throw UnknownVersion()
        return "$uri@$modified#${SafStorage.contentVersion(uri)}"
    }

    class UnknownVersion : Exception()

    /** La clave de [build], o null si alguno de sus archivos no tiene fecha (ver [stamp]). */
    inline fun keyOrNull(build: () -> String): String? =
        try {
            build()
        } catch (_: UnknownVersion) {
            null
        }

    private fun dir(context: Context) = java.io.File(context.cacheDir, DIR)

    private fun fileFor(context: Context, key: String): java.io.File {
        val digest = MessageDigest.getInstance("SHA-1").digest(key.toByteArray())
        val name = digest.joinToString("") { "%02x".format(it) }
        return java.io.File(dir(context), name)
    }

    fun lookup(context: Context, key: String): Lookup {
        val file = fileFor(context, key)
        if (!file.exists()) return Lookup.Miss
        return if (file.length() == 0L) Lookup.Empty else Lookup.Hit(file)
    }

    fun result(file: java.io.File): FetchResult = SourceResult(
        source = coil.decode.ImageSource(file = file.toOkioPath()),
        mimeType = null,
        dataSource = DataSource.DISK
    )

    fun store(context: Context, key: String, bitmap: Bitmap) = write(context, key) { out ->
        val format = if (bitmap.hasAlpha()) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
        bitmap.compress(format, THUMB_QUALITY, out)
    }

    fun storeEmpty(context: Context, key: String) = write(context, key) { }

    /** Escribe a un temporal y lo renombra: quien lea a la vez nunca ve una miniatura a medias. */
    private fun write(context: Context, key: String, body: (java.io.OutputStream) -> Unit) {
        runCatching {
            val target = fileFor(context, key)
            target.parentFile?.mkdirs()
            val tmp = java.io.File(target.parentFile, "${target.name}.${Thread.currentThread().id}.tmp")
            tmp.outputStream().buffered().use(body)
            if (!tmp.renameTo(target)) tmp.delete()
        }
        if (!trimmed) {
            trimmed = true
            trim(context)
        }
    }

    /** Una vez por proceso: si la carpeta pasa de [MAX_BYTES], borra las más antiguas hasta
     *  [TRIM_TO_BYTES]. */
    private fun trim(context: Context) = runCatching {
        val files = dir(context).listFiles() ?: return@runCatching
        var total = files.sumOf { it.length() }
        if (total <= MAX_BYTES) return@runCatching
        for (file in files.sortedBy { it.lastModified() }) {
            if (total <= TRIM_TO_BYTES) break
            total -= file.length()
            file.delete()
        }
    }

    private const val THUMB_QUALITY = 90
}
