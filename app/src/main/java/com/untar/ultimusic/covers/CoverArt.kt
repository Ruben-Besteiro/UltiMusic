package com.untar.ultimusic.covers

import android.content.Context
import android.net.Uri
import com.untar.ultimusic.model.Song
import com.untar.ultimusic.services.storage.AppStorage
import com.untar.ultimusic.services.storage.SafStorage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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
