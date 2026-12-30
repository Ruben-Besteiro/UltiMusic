package com.untar.ultimusic.data.libraryrepository

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import coil.request.ImageRequest
import com.untar.ultimusic.data.db.librarydao.LibraryDao
import com.untar.ultimusic.helpers.text.YouTubeUrl
import com.untar.ultimusic.services.storage.AppStorage
import com.untar.ultimusic.covers.CoverArt
import com.untar.ultimusic.covers.CoverLoader
import com.untar.ultimusic.services.storage.SafStorage
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** Los archivos de imagen de canciones y álbumes: carátulas importadas y miniaturas de YouTube. */
internal class LibraryImages(
    private val dao: LibraryDao,
    private val appContext: Context
) {
    /**
     * Reenlaza, UNA sola vez por instalación, las imágenes de `files/images` que ninguna fila
     * tiene asignadas, a las canciones y álbumes SIN imagen cuyo nombre esperado
     * (`<artistas> - <título>.img`, ver [CoverArt.imageBaseName]) coincide exactamente con un archivo.
     * Recupera las carátulas de filas que se borraron y volvieron a catalogarse de cero (ver
     * [com.untar.ultimusic.data.db.entities.SongEntity.missingSince]); el archivo seguía en disco y
     * solo faltaba el enlace.
     *
     * Conservador a propósito: solo nombre EXACTO con extensión `img`; nunca pisa una imagen ya
     * asignada; un nombre que reclamarían dos canciones distintas se salta (no se sabe de cuál es);
     * y un archivo solo se da a UN dueño (primero canciones, luego álbumes) porque renombrar o borrar
     * la imagen de uno afectaría al otro. Devuelve cuántas filas ha reenlazado.
     */
    suspend fun relinkOrphanImages(): Int = withContext(Dispatchers.IO) {
        if (SafStorage.isOrphanImageRelinkDone(appContext)) return@withContext 0
        // Hasta que no se hayan copiado las imágenes de la antigua carpeta UltiMusic no hay nada
        // que reenlazar (ver migrateLegacyUltiMusicFolder): se reintenta en la siguiente llamada.
        if (!SafStorage.isStorageMigrated(appContext)) return@withContext 0
        val files = CoverArt.imagesDir(appContext).listFiles().orEmpty()
            .filter { it.isFile }.mapTo(HashSet()) { it.name }
        if (files.isEmpty()) {
            SafStorage.markOrphanImageRelinkDone(appContext)
            return@withContext 0
        }

        val taken = dao.allUsedImageNames().toHashSet()
        var relinked = 0

        suspend fun relink(
            rows: List<com.untar.ultimusic.data.db.relations.TitledRow>,
            artistRows: List<com.untar.ultimusic.data.db.relations.OwnerNameRow>,
            assign: suspend (Long, String) -> Unit
        ) {
            val artistsByOwner = artistRows.groupBy({ it.ownerId }, { it.name })
            val wanted = rows.map { it to "${CoverArt.imageBaseName(artistsByOwner[it.id].orEmpty(), it.title)}.img" }
            val claims = wanted.groupingBy { it.second }.eachCount()
            for ((row, name) in wanted) {
                if (name !in files || name in taken || claims[name] != 1) continue
                assign(row.id, name)
                taken.add(name)
                relinked++
            }
        }
        relink(dao.songsWithoutImage(), dao.songArtistNames()) { id, name -> dao.setSongImageIfEmpty(id, name) }
        relink(dao.albumsWithoutImage(), dao.albumArtistNames()) { id, name -> dao.setAlbumImageIfEmpty(id, name) }

        SafStorage.markOrphanImageRelinkDone(appContext)
        relinked
    }

    /**
     * Imágenes propias cuyo archivo ya no está en `files/images`: pasa tras restaurar la copia
     * automática de Android, que no las incluye (límite de 25 MB, ver
     * `res/xml/data_extraction_rules.xml`). Se quita el nombre de la fila para que la cadena de
     * carátulas siga sola: arte embebido del archivo → miniatura de YouTube → placeholder (ver
     * [CoverArt.cover]; aunque no se quitara, [CoverArt.imageUri] ya devuelve null sin archivo, pero
     * así un nombre viejo no choca con uno nuevo al importar otra carátula). Las miniaturas de
     * YouTube que falten se vuelven a descargar si la canción conserva su enlace.
     */
    suspend fun repairMissingImages() {
        val dir = CoverArt.imagesDir(appContext)
        val present = dir.listFiles().orEmpty().filter { it.isFile }.mapTo(HashSet()) { it.name }

        val missingOwn = dao.allOwnImageNames().filter { CoverArt.isRealImage(it) && it !in present }
        if (missingOwn.isNotEmpty()) dao.clearImageNames(missingOwn)

        val missingThumbnails = dao.songsWithVideoThumbnail().filter { it.videoThumbnailName !in present }
        if (missingThumbnails.isEmpty()) {
            if (missingOwn.isNotEmpty()) CoverArt.touch()
            return
        }
        val artistsBySong = dao.songArtistNames().groupBy({ it.ownerId }, { it.name })
        for (row in missingThumbnails) {
            val videoId = YouTubeUrl.videoId(row.videoUrl)
            if (videoId == null) {
                dao.setVideoThumbnailName(row.id, null)
                continue
            }
            // Sin red (o vídeo borrado) se deja el nombre tal cual: se reintenta en el próximo
            // arranque, y mientras tanto imageUri devuelve null y la cadena sigue sola.
            val name = downloadVideoThumbnail(videoId, CoverArt.imageBaseName(artistsBySong[row.id].orEmpty(), row.title))
            if (name != null) dao.setVideoThumbnailName(row.id, name)
        }
        CoverArt.touch()
    }

    /**
     * Copia la imagen elegida por el usuario a `files/images` (ver [CoverArt.imagesDir]) y
     * devuelve el nombre de archivo resultante (lo que se guarda en `imageName`), nombrado como
     * [title].
     *
     * Se copia en vez de guardar la URI del sistema porque una URI del selector de fotos es un
     * permiso temporal: en cuanto el usuario borra o mueve la foto —o simplemente al reiniciar—
     * dejaría de poder leerse y la portada se rompería. Con la copia, la carátula es nuestra.
     *
     * Si la canción ya tenía una carátula propia, quien llame debe borrarla ANTES de llamar aquí
     * (ver [deleteCoverImage]): así, cuando el título no ha cambiado, el nombre vuelve a estar
     * libre y esta imagen ocupa el mismo hueco en vez de acabar en "Título (2).img".
     *
     * Se escribe en un temporal y se renombra al final: Coil nunca ve una imagen a medias, y un
     * fallo a mitad no deja un archivo roto con el nombre bueno.
     */
    suspend fun importCoverImage(uri: Uri, baseName: String): String = withContext(Dispatchers.IO) {
        val dir = CoverArt.imagesDir(appContext)
        val name = CoverArt.reserveFileName(appContext, baseName, "img", null)
        val dest = File(dir, name)
        val tmp = AppStorage.tempFileIn(dir)
        try {
            appContext.contentResolver.openInputStream(uri)?.use { input ->
                tmp.outputStream().use { output -> input.copyTo(output) }
            } ?: error("No se ha podido leer la imagen seleccionada")
            if (!tmp.renameTo(dest)) error("No se ha podido escribir la carátula")
        } finally {
            tmp.delete()
        }
        SafStorage.bumpVersion(dest)
        name
    }

    /**
     * Renombra una imagen ya guardada (carátula propia o miniatura de YouTube) para que coincida
     * con un título nuevo, sin volver a copiarla ni descargarla. Best-effort: si el archivo ya no
     * existe, no hace nada y devuelve el nombre tal cual estaba.
     *
     * @param baseName nombre ya compuesto con [CoverArt.imageBaseName] (`"<artistas> - <título>"`).
     * @param suffix lo que va detrás, p. ej. `" (video)"` para una miniatura o `""` para la
     *   carátula propia.
     */
    suspend fun renameImage(oldName: String, baseName: String, suffix: String, ext: String): String =
        withContext(Dispatchers.IO) {
            val dir = CoverArt.imagesDir(appContext)
            val old = File(dir, oldName)
            if (!old.isFile) return@withContext oldName
            val baseName = baseName + suffix
            val newName = CoverArt.reserveFileName(appContext, baseName, ext, null)
            if (newName == oldName) return@withContext oldName
            val renamed = File(dir, newName)
            if (!old.renameTo(renamed)) return@withContext oldName
            SafStorage.bumpVersion(old)
            SafStorage.bumpVersion(renamed)
            newName
        }

    /**
     * Descarga la miniatura del vídeo [videoId], la recorta al cuadrado central y la guarda en
     * `files/images` nombrada como [title]. Best-effort: si algo falla (sin red, vídeo
     * borrado...) devuelve null y la canción se queda sin miniatura, cayendo al recuadro negro.
     */
    suspend fun downloadVideoThumbnail(videoId: String, baseName: String): String? =
        withContext(Dispatchers.IO) {
            runCatching {
                val request = ImageRequest.Builder(appContext)
                    .data("https://img.youtube.com/vi/$videoId/hqdefault.jpg")
                    .allowHardware(false)
                    .build()
                val bitmap = (CoverLoader.get(appContext).execute(request).drawable as? BitmapDrawable)
                    ?.bitmap ?: return@runCatching null

                val side = minOf(bitmap.width, bitmap.height)
                val cropped = Bitmap.createBitmap(
                    bitmap, (bitmap.width - side) / 2, (bitmap.height - side) / 2, side, side
                )

                val dir = CoverArt.imagesDir(appContext)
                val name = CoverArt.reserveFileName(appContext, "$baseName (video)", "jpg", null)
                val dest = File(dir, name)
                // Temporal + renombrar, mismo motivo que en importCoverImage.
                val tmp = AppStorage.tempFileIn(dir)
                try {
                    tmp.outputStream().use { out -> cropped.compress(Bitmap.CompressFormat.JPEG, 90, out) }
                    if (!tmp.renameTo(dest)) return@runCatching null
                } finally {
                    tmp.delete()
                }
                SafStorage.bumpVersion(dest)
                name
            }.getOrNull()
        }

    /** Borra una carátula importada que ya no usa nadie (best-effort). */
    suspend fun deleteCoverImage(imageName: String) = withContext(Dispatchers.IO) {
        CoverArt.imageFile(appContext, imageName)?.let { file ->
            runCatching { file.delete() }
            SafStorage.bumpVersion(file)
        }
        Unit
    }

    /** Gemela de [deleteCoverImage], para la miniatura de YouTube cacheada. */
    suspend fun deleteVideoThumbnail(name: String) = withContext(Dispatchers.IO) {
        deleteCoverImage(name)
    }
}
