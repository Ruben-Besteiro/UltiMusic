package com.untar.ultimusic.covers

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import coil.ImageLoader
import coil.decode.DataSource
import coil.fetch.DrawableResult
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.key.Keyer
import coil.request.Options
import com.untar.ultimusic.data.db.UltiMusicDatabase
import com.untar.ultimusic.data.db.relations.CollageCandidateRow
import com.untar.ultimusic.services.storage.SafStorage
import java.security.MessageDigest
import kotlin.math.sqrt

/**
 * Fetcher de Coil que resuelve la carátula de un álbum o artista SIN imagen propia (ver
 * [CoverArt.cover]): intenta un collage con las carátulas de varias de sus canciones y, si no da
 * para uno, cae en la de una sola. Va en un Fetcher (no en [CoverArt.cover], que es síncrona)
 * porque hace falta consultar la base de datos y leer archivos, y así ese trabajo queda fuera del
 * hilo principal y se cancela solo si la vista que lo pidió se recicla (Coil ya se encarga).
 *
 * Las canciones candidatas llegan YA en el orden en que el usuario las vería al entrar en la
 * ficha (ver `LibraryDao.collageCandidatesForAlbum`/`...ForArtist`/`...ForProducer`): el collage
 * se forma con las primeras que tengan carátula, sin contar duplicadas.
 *
 * Sin tope de tamaño a propósito: sigue creciendo (2×2, 3×3, 4×4...) mientras haya suficientes
 * canciones con carátula DISTINTA. "Distinta" se decide por el CONTENIDO (hash de los bytes), no
 * por de qué canción viene: así un álbum entero con el mismo arte embebido en cada pista no
 * repite la misma imagen varias veces en el collage.
 */
class GroupCoverFetcher(
    private val source: GroupCoverSource,
    private val options: Options
) : Fetcher {

    /** Ver [AudioCoverFetcher.NoEmbeddedArt]: mismo motivo, mismo arreglo. Sin collage ni carátula
     *  de ninguna candidata, hay que LANZAR (no devolver `null`) para que Coil pinte el recuadro de
     *  reserva en vez de decir que no encuentra fetcher para [GroupCoverSource]. */
    private class NoCollage : Exception()

    override suspend fun fetch(): FetchResult? {
        val context = options.context
        val dao = UltiMusicDatabase.get(context).libraryDao()
        val candidates = when (source.kind) {
            GroupKind.ALBUM -> dao.collageCandidatesForAlbum(source.id)
            GroupKind.ARTIST -> dao.collageCandidatesForArtist(source.id)
        }
        val targetPx = targetSidePx(options)

        // El collage depende de qué canciones son candidatas, en qué orden y qué carátula tiene cada
        // una: todo eso va en la clave de la miniatura en disco (ver [CoverThumbs]). Con ella, abrir
        // la app ya no extrae el arte de TODAS las canciones de cada álbum/artista visible.
        var key = CoverThumbs.keyOrNull {
            buildString {
                append("group|").append(targetPx)
                for (candidate in candidates) {
                    append('|').append(candidate.imageName)
                    if (candidate.imageName == CoverArt.NO_COVER) continue
                    append('|').append(CoverThumbs.stamp(context, CoverArt.imageUri(context, candidate.imageName)))
                    append('|').append(CoverThumbs.stamp(context, SafStorage.uriForDomainPath(candidate.filePath)))
                    append('|').append(CoverThumbs.stamp(context, CoverArt.imageUri(context, candidate.videoThumbnailName)))
                }
            }
        }
        if (key != null) {
            when (val hit = CoverThumbs.lookup(context, key)) {
                CoverThumbs.Lookup.Empty -> throw NoCollage()
                is CoverThumbs.Lookup.Hit -> return CoverThumbs.result(hit.file)
                CoverThumbs.Lookup.Miss -> Unit
            }
        }

        val reads = ReadErrors()
        val seenHashes = HashSet<String>()
        val distinctCovers = ArrayList<ByteArray>()
        for (candidate in candidates) {
            val bytes = resolveCandidateBytes(context, candidate, reads) ?: continue
            if (seenHashes.add(md5(bytes))) distinctCovers.add(bytes)
        }
        // Con alguna lectura fallida el collage puede salir incompleto: se muestra, pero no se
        // guarda, para que el próximo intento lo monte entero.
        if (reads.any) key = null

        val side = sqrt(distinctCovers.size.toDouble()).toInt()
        val bitmap = if (side >= 2) {
            composeCollage(distinctCovers.take(side * side), side, targetPx)
        } else {
            distinctCovers.firstOrNull()?.let { decodeSampled(it, targetPx) }
        }
        if (bitmap == null) {
            key?.let { CoverThumbs.storeEmpty(context, it) }
            throw NoCollage()
        }
        key?.let { CoverThumbs.store(context, it, bitmap) }

        return DrawableResult(
            drawable = BitmapDrawable(context.resources, bitmap.forDrawing(options)),
            isSampled = true,
            dataSource = DataSource.DISK
        )
    }

    /** Carátula de UNA canción candidata: misma cadena que [CoverArt.cover] usa para una canción
     * suelta (imagen propia de la canción → arte embebido de su archivo → su miniatura de
     * YouTube), pero devolviendo los BYTES en vez de un dato para Coil, porque aquí hace falta
     * decidir duplicados y componer el collage a mano. */
    private fun resolveCandidateBytes(context: Context, candidate: CollageCandidateRow, reads: ReadErrors): ByteArray? {
        // Carátula quitada a propósito: esta canción no aporta nada al collage.
        if (candidate.imageName == CoverArt.NO_COVER) return null
        CoverArt.imageUri(context, candidate.imageName)?.let { uri ->
            readBytesFromUri(context, uri, reads)?.let { return it }
        }
        SafStorage.uriForDomainPath(candidate.filePath)?.let { uri ->
            extractEmbeddedArt(context, uri, reads)?.let { return it }
        }
        CoverArt.imageUri(context, candidate.videoThumbnailName)?.let { uri ->
            readBytesFromUri(context, uri, reads)?.let { return it }
        }
        return null
    }

    class Factory : Fetcher.Factory<GroupCoverSource> {
        override fun create(data: GroupCoverSource, options: Options, imageLoader: ImageLoader): Fetcher =
            GroupCoverFetcher(data, options)
    }
}

/** Huella MD5 de [bytes], en hexadecimal: suficiente para decidir "misma imagen" sin tener que
 * comparar arrays enteros a mano. */
private fun md5(bytes: ByteArray): String =
    MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }

/** Compone [cells] (ya cuadradas, ver [decodeSampled]) en un único bitmap de [side] × [side]
 * casillas, cada una de [targetSidePx] / [side] píxeles de lado. */
private fun composeCollage(cells: List<ByteArray>, side: Int, targetSidePx: Int): Bitmap {
    val cellPx = (targetSidePx / side).coerceAtLeast(1)
    val collage = Bitmap.createBitmap(cellPx * side, cellPx * side, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(collage)
    cells.forEachIndexed { index, bytes ->
        val cell = decodeSampled(bytes, cellPx) ?: return@forEachIndexed
        val row = index / side
        val col = index % side
        val dest = Rect(col * cellPx, row * cellPx, (col + 1) * cellPx, (row + 1) * cellPx)
        canvas.drawBitmap(cell, null, dest, null)
    }
    return collage
}

/**
 * Clave de caché para [GroupCoverSource]. Sin ella, Coil no le pone ninguna clave a este tipo de
 * dato (solo sabe derivarla de un [Uri]/[AudioCover]: ver [CoverFileKeyer]/[AudioCoverKeyer]) y
 * por tanto NO cachea el collage en memoria: [GroupCoverFetcher] se ejecutaría entero (consulta a
 * la base de datos, lectura de archivos, hash y composición del bitmap) en cada bind de la vista,
 * aunque nada haya cambiado -por ejemplo, al hacer scroll arriba y abajo por la rejilla de álbumes.
 *
 * Se incluye [CoverArt.revision] en la clave para que la caché siga siendo correcta: es el mismo
 * contador que ya sube cada vez que un editor guarda una carátula (ver su comentario), así que
 * editar la carátula de una canción invalida al instante el collage de su álbum/artista
 * -y el de cualquier otro, ya que el contador es único para toda la app-, mientras que cualquier
 * repintado que NO venga de una edición (scroll, rotar la pantalla...) sí reaprovecha el bitmap ya
 * compuesto.
 */
class GroupCoverKeyer : Keyer<GroupCoverSource> {
    override fun key(data: GroupCoverSource, options: Options): String =
        "${data.kind}:${data.id}:${CoverArt.revision.value}"
}
