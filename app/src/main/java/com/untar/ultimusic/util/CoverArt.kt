package com.untar.ultimusic.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.media.MediaMetadataRetriever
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
import coil.size.Dimension
import com.untar.ultimusic.data.db.UltiMusicDatabase
import com.untar.ultimusic.data.db.relations.CollageCandidateRow
import com.untar.ultimusic.model.Song
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import okio.Buffer
import okio.Path.Companion.toOkioPath
import java.security.MessageDigest
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Resolución de carátulas con la cadena de failsafe de UltiMusic:
 *
 *   imagen personalizada (Song/Album.imageName) → arte embebido del archivo → miniatura de
 *   YouTube cacheada (Song.videoThumbnailName) → recuadro negro.
 *
 * El primer eslabón lo rellena el editor de metadatos: cuando el usuario elige una portada, el
 * archivo se copia a [CoverArt.imagesDir] con un nombre derivado del título/nombre de la
 * canción/álbum/artista al que pertenece, y ese nombre queda en `imageName`. El tercer
 * eslabón lo rellena el mismo editor al guardar un enlace de YouTube: se descarga y recorta la
 * miniatura del vídeo (ver `LibraryRepository.downloadVideoThumbnail`) y su nombre queda en
 * `videoThumbnailName`, en la misma carpeta. Si no hay imagen personalizada se extrae el arte
 * embebido del propio archivo de audio; si tampoco lo hay, se prueba la miniatura; si tampoco,
 * Coil cae en el drawable de error (recuadro negro) configurado en cada ImageView.
 *
 * Para un álbum o artista la cadena tiene un eslabón más, porque ellos no son un archivo
 * de audio: imagen propia → COLLAGE con las carátulas de varias de sus canciones (si hay al menos
 * 4 distintas) → carátula de la primera de esas canciones que tenga alguna → recuadro negro. El
 * collage y ese último eslabón los resuelve [GroupCoverFetcher] bajo demanda (consulta la base de
 * datos y lee los archivos, así que no puede hacerse aquí, que es síncrono); [cover] solo entrega
 * el [GroupCoverSource] que le indica qué álbum/artista resolver. Eso es lo que describe
 * un [CoverRef].
 */
object CoverArt {

    /**
     * Sube cada vez que un editor de metadatos (canción o álbum) termina de guardar una carátula.
     *
     * Hace falta porque las listas de la app (Canciones, Álbumes, Artistas, la ficha de
     * detalle, el buscador...) salen de Room a través de un `StateFlow`, y un `StateFlow` NUNCA
     * reemite un valor estructuralmente IGUAL al anterior. Si la carátula se reemplaza reutilizando
     * el mismo nombre de archivo (el caso normal: ver [reserveFileName]), el `Song`/`Album` que sale
     * de la base de datos es idéntico campo a campo al de antes -solo ha cambiado el CONTENIDO del
     * archivo en disco-, así que ese `StateFlow` se queda callado y ninguna lista se repinta.
     *
     * Quien pinte una de esas listas debe combinar su flujo con [revision] (ver
     * [com.untar.ultimusic.ui.songs.SongsFragment] para el patrón) para forzar ese repintado igual
     * si la lista en sí no ha cambiado: como los nombres de archivo de las carátulas ya llevan la
     * fecha de modificación en la clave de caché de Coil (ver [CoverFileKeyer]/[AudioCoverKeyer]),
     * un repintado de más solo cuesta un `notifyDataSetChanged` y una consulta a la caché en
     * memoria, nunca releer el archivo entero de disco.
     *
     * Es el mismo truco que ya usaba
     * [PlaybackService.coverRevision][com.untar.ultimusic.playback.PlaybackService.coverRevision]
     * para el mini-reproductor y el iPod; este es su equivalente para el resto de la app.
     */
    private val _revision = MutableStateFlow(0)
    val revision: StateFlow<Int> = _revision.asStateFlow()

    /** Ver [revision]. Lo llama cada editor justo después de guardar. */
    fun touch() {
        _revision.value++
    }

    /**
     * Valor centinela de `Song.imageName` que significa "el usuario ha quitado la carátula a
     * propósito": se muestra el placeholder de UltiMusic aunque el archivo tenga arte embebido o la
     * canción una miniatura de YouTube. No corresponde a ningún archivo de `images`, así que nunca
     * hay que intentar abrirlo, borrarlo ni renombrarlo (ver [imageUri], [isRealImage]).
     */
    const val NO_COVER = "__none__"

    /** True si [name] es el nombre de un archivo de imagen de verdad (ni vacío, ni [NO_COVER]). */
    fun isRealImage(name: String?): Boolean = !name.isNullOrEmpty() && name != NO_COVER

    /**
     * `files/images` ([AppStorage]), donde viven TODAS las imágenes de la app: las portadas
     * importadas por el usuario y las miniaturas de YouTube cacheadas. Antes era `~/UltiMusic/images`
     * vía SAF; ahora es almacenamiento interno, sin permisos y sin consultas IPC.
     */
    fun imagesDir(context: Context): java.io.File = AppStorage.imagesDir(context)

    /** El archivo de una imagen ya guardada por su nombre, o null si es [NO_COVER]/vacío. */
    fun imageFile(context: Context, name: String?): java.io.File? {
        if (!isRealImage(name)) return null
        return java.io.File(imagesDir(context), name!!)
    }

    /**
     * URI abrible de una imagen ya guardada por su nombre, o null si no está puesta o SU ARCHIVO NO
     * EXISTE. Esto último es lo que hace funcionar la cadena de carátulas tras restaurar la copia
     * automática de Android, que no incluye las imágenes (ver `res/xml/data_extraction_rules.xml`):
     * la fila sigue con su `imageName`, pero aquí sale null y [cover] pasa solo al arte embebido, a
     * la miniatura de YouTube o al placeholder. Un `stat` local por bind es barato (nada que ver con
     * la consulta IPC de cuando era SAF).
     */
    fun imageUri(context: Context, name: String?): Uri? {
        val file = imageFile(context, name) ?: return null
        return if (file.isFile) Uri.fromFile(file) else null
    }

    /** Quita del nombre los caracteres que ningún sistema de archivos admite, para poder nombrar
     * una imagen igual que el título/nombre al que pertenece. */
    fun sanitizeFileName(name: String): String =
        name.replace(Regex("[\\\\/:*?\"<>|]"), "").trim()

    /**
     * Nombre base (sin extensión ni sufijo) de la imagen de una canción o álbum:
     * `"<artistas> - <título>"`, con los artistas separados por ", " en el orden del editor. Sin
     * artistas queda solo el título. Saneado para el sistema de archivos.
     */
    fun imageBaseName(artists: List<String>, title: String): String {
        val who = artists.map { it.trim() }.filter { it.isNotEmpty() }.joinToString(", ")
        val raw = if (who.isEmpty()) title else "$who - $title"
        return sanitizeFileName(raw)
    }

    /**
     * Busca un nombre de archivo libre en `files/images` para `baseName.ext`.
     *
     * Si ese nombre ya lo tiene ESTA MISMA imagen ([currentName], la que ya tenía la
     * canción/álbum/persona antes de guardar), se reutiliza tal cual: así renombrar no dispara una
     * colisión consigo mismo. Si el nombre lo tiene una imagen de otra cosa, se prueba
     * `baseName (2).ext`, `baseName (3).ext`... hasta encontrar uno libre.
     *
     * Es una comprobación de disco, no de la base de datos: para una librería personal (sin
     * escrituras concurrentes) es suficiente y no hace falta ir a consultar quién es cada dueño.
     */
    fun reserveFileName(context: Context, baseName: String, ext: String, currentName: String?): String {
        val dir = imagesDir(context)
        fun taken(name: String) = java.io.File(dir, name).exists()
        var candidate = "$baseName.$ext"
        if (candidate == currentName || !taken(candidate)) return candidate
        var suffix = 2
        while (true) {
            candidate = "$baseName ($suffix).$ext"
            if (candidate == currentName || !taken(candidate)) return candidate
            suffix++
        }
    }

    /** Dato que se pasa a Coil para cargar la carátula de una canción. */
    fun cover(context: Context, song: Song): Any {
        val ref = CoverRef(song.imageName, null, song.filePath, song.videoThumbnailName)
        return cover(context, ref)
    }

    /**
     * Ídem para un álbum o artista. Devuelve el primer eslabón disponible de la cadena; el
     * último (el recuadro negro) lo pone Coil como `error(...)` en cada ImageView, porque solo al
     * intentar leer el archivo de audio se sabe si tiene arte embebido o no.
     *
     * Con [CoverRef.group] (siempre presente salvo en el [CoverRef] de una canción suelta), si no
     * hay imagen propia se entrega el propio [GroupCoverSource]: es [GroupCoverFetcher] quien
     * decide, ya de forma asíncrona, si hay collage o toca caer a la carátula de una sola canción.
     */
    fun cover(context: Context, ref: CoverRef): Any {
        // El usuario quitó la carátula a propósito (ver NO_COVER): ni arte embebido ni miniatura.
        // AudioCover sin archivo ni miniatura hace que Coil caiga directo al placeholder.
        if (ref.ownImage == NO_COVER) return AudioCover(null, null)
        imageUri(context, ref.ownImage)?.let { return it }
        ref.group?.let { return it }
        imageUri(context, ref.songImage)?.let { return it }
        val thumbnailUri = imageUri(context, ref.videoThumbnail)
        val songUri = ref.songPath?.let { SafStorage.uriForDomainPath(it) }
        return AudioCover(songUri, thumbnailUri)
    }
}

/**
 * Los eslabones "de datos" de la cadena de carátulas, para poder resolverla igual sea de una
 * canción, un álbum o un artista.
 *
 * @param ownImage nombre de la imagen personalizada del propio elemento, si la tiene.
 * @param songImage nombre de la imagen personalizada de una de sus canciones (solo álbum/persona,
 *   y solo si [group] es null: hoy no se usa, ver [GroupCoverFetcher]).
 * @param songPath ruta de un archivo de audio suyo, del que extraer el arte embebido (solo si
 *   [group] es null).
 * @param videoThumbnail nombre de la miniatura de YouTube de una de sus canciones (o de la propia
 *   canción, si es un [CoverRef] de canción), por si no hay arte embebido (solo si [group] es
 *   null).
 * @param group presente SOLO en un [CoverRef] de álbum/artista (nunca en el de una
 *   canción): qué collage resolver si no hay imagen propia. Ver [GroupCoverSource].
 */
data class CoverRef(
    val ownImage: String?,
    val songImage: String? = null,
    val songPath: String? = null,
    val videoThumbnail: String? = null,
    val group: GroupCoverSource? = null
)

/** Qué álbum/artista resolver en [GroupCoverFetcher]: sus canciones salen de una tabla
 * de cruce distinta según [kind] (ver `LibraryDao.collageCandidatesForAlbum`/`...ForArtist`),
 * que es a qué tabla de cruce se pregunta. */
data class GroupCoverSource(val kind: GroupKind, val id: Long)

enum class GroupKind { ALBUM, ARTIST }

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

/** Anota si alguna lectura de [extractEmbeddedArt]/[readBytesFromUri] FALLÓ (a diferencia de
 *  "se leyó y no hay imagen"): con un fallo, el resultado no se guarda en [CoverThumbs]. */
private class ReadErrors {
    var any = false
}

/** Arte embebido de un archivo de audio, o null si no tiene (o no se ha podido leer: eso último se
 * anota en [errors]). Lo usan tanto [AudioCoverFetcher] (una sola canción) como
 * [GroupCoverFetcher] (varias, para el collage), así que vive aparte en vez de duplicarse en los dos. */
private fun extractEmbeddedArt(context: Context, uri: Uri, errors: ReadErrors): ByteArray? = runCatching {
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
private fun readBytesFromUri(context: Context, uri: Uri, errors: ReadErrors): ByteArray? = runCatching {
    context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
}.onFailure { errors.any = true }.getOrNull()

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
    private fun resolveCandidateBytes(
        context: Context,
        candidate: CollageCandidateRow,
        reads: ReadErrors
    ): ByteArray? {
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

/** Lado en píxeles con el que componer el collage (o decodificar la carátula única de reserva):
 * el que pida la vista que lo carga ([Options.size]), o [DEFAULT_COLLAGE_SIDE_PX] si la pide
 * "original" (no tiene sentido componer una imagen sintética a resolución de pantalla completa). */
private fun targetSidePx(options: Options): Int {
    val width = (options.size.width as? Dimension.Pixels)?.px
    val height = (options.size.height as? Dimension.Pixels)?.px
    return (listOfNotNull(width, height).minOrNull() ?: DEFAULT_COLLAGE_SIDE_PX)
        .coerceAtLeast(MIN_COLLAGE_SIDE_PX)
}

/** Lado de la miniatura en disco de una carátula de canción: el menor de los que pide la vista, o
 * null si no pide un tamaño concreto ("original", p. ej. una vista a pantalla completa): esas no se
 * guardan en disco y siguen el camino de siempre. */
private fun thumbSidePx(options: Options): Int? {
    val width = (options.size.width as? Dimension.Pixels)?.px ?: return null
    val height = (options.size.height as? Dimension.Pixels)?.px ?: return null
    return min(width, height).coerceAtLeast(MIN_COLLAGE_SIDE_PX)
}

/** Decodifica [bytes] reduciendo la resolución de origen (con `inSampleSize`) para no cargar una
 * imagen entera cuando la casilla de destino es mucho más pequeña. Con [crop], recortada al cuadrado
 * central (collages); sin él, conserva la proporción y se reduce hasta que su lado menor sea
 * [targetPx] (la miniatura en disco de una canción, ver [AudioCoverFetcher]). */
private fun decodeSampled(bytes: ByteArray, targetPx: Int, crop: Boolean = true): Bitmap? {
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

/**
 * [this] pasado a bitmap de hardware si la petición lo admite (lo normal en Coil), como los que Coil
 * decodifica él mismo. Un bitmap normal se sube a la GPU en el RenderThread al dibujarse por primera
 * vez: medido en el emulador, `Bitmap#prepareToDraw` costaba ~16 ms por miniatura DENTRO del
 * fotograma (tirones al hacer scroll), mientras que la copia a hardware se paga aquí, en el hilo de
 * fondo del fetcher.
 */
private fun Bitmap.forDrawing(options: Options): Bitmap {
    if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.O) return this
    if (options.config != Bitmap.Config.HARDWARE) return this
    val hardware = runCatching { copy(Bitmap.Config.HARDWARE, false) }.getOrNull() ?: return this
    recycle()
    return hardware
}

/** Recorta [this] al cuadrado central, mismo criterio que
 * [com.untar.ultimusic.data.library.LibraryRepository.downloadVideoThumbnail] para la miniatura de
 * YouTube: así ninguna carátula no cuadrada queda estirada. */
private fun Bitmap.centerCropSquare(): Bitmap {
    val side = min(width, height)
    return Bitmap.createBitmap(this, (width - side) / 2, (height - side) / 2, side, side)
}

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

private const val DEFAULT_COLLAGE_SIDE_PX = 512
private const val MIN_COLLAGE_SIDE_PX = 64

/**
 * Claves de caché de Coil que incluyen la versión del contenido del archivo (ver
 * [SafStorage.contentVersion]; antes era su fecha de modificación, que costaba una consulta IPC en el
 * hilo principal por cada bind).
 *
 * El editor de metadatos reutiliza el MISMO nombre de archivo al reemplazar una carátula (ver
 * [LibraryRepository.importCoverImage][com.untar.ultimusic.data.library.LibraryRepository.importCoverImage]):
 * si el título no cambia, el archivo viejo se borra y el nuevo se importa con el mismo nombre. Sin
 * esto, la clave de caché de Coil (por defecto, la ruta del archivo) sería idéntica antes y después,
 * así que la caché en memoria seguiría devolviendo el bitmap viejo en todos los sitios menos en la
 * vista previa del propio editor (que carga el URI recién elegido directamente, sin pasar por Coil).
 */
class CoverFileKeyer : Keyer<Uri> {
    override fun key(data: Uri, options: Options): String =
        "$data:${SafStorage.contentVersion(data)}"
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

/** Provee un [ImageLoader] compartido con soporte para carátulas embebidas de audio. */
object CoverLoader {
    @Volatile
    private var instance: ImageLoader? = null

    /**
     * Mientras es true (se está arrastrando una barra de scroll, ver `attachScrollbarDrag`) ninguna
     * carátula se empieza a cargar: cada salto de la barra enlaza una pantalla entera de filas que
     * solo se ven un fotograma, y cada una lanzaba su extracción de arte (MediaMetadataRetriever,
     * collages...) compitiendo por la CPU con el propio arrastre. Retenidas aquí, Coil las cancela
     * solo en cuanto la fila se vuelve a enlazar; al soltar, se cargan las que siguen en pantalla.
     */
    private val paused = MutableStateFlow(false)

    fun setPaused(value: Boolean) {
        paused.value = value
    }

    private val pauseInterceptor = coil.intercept.Interceptor { chain ->
        if (paused.value) paused.first { !it }
        chain.proceed(chain.request)
    }

    fun get(context: Context): ImageLoader =
        instance ?: synchronized(this) {
            instance ?: ImageLoader.Builder(context.applicationContext)
                .components {
                    add(pauseInterceptor)
                    add(AudioCoverFetcher.Factory())
                    add(GroupCoverFetcher.Factory())
                    add(CoverFileKeyer())
                    add(AudioCoverKeyer())
                    add(GroupCoverKeyer())
                }
                .build()
                .also { instance = it }
        }
}
