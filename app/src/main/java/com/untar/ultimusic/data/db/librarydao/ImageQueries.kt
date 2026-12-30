package com.untar.ultimusic.data.db.librarydao

import androidx.room.Query
import androidx.room.Transaction
import com.untar.ultimusic.data.db.relations.OwnerNameRow
import com.untar.ultimusic.data.db.relations.TitledRow
import com.untar.ultimusic.data.db.relations.VideoThumbnailRow
import com.untar.ultimusic.data.db.relations.CollageCandidateRow
import kotlinx.coroutines.flow.Flow

/** Qué imagen usa cada cosa: collages, imágenes huérfanas y las que ya no existen. Forma parte de [LibraryDao]. */
interface ImageQueries {

    // --- Candidatas al collage de carátulas (álbum/artista sin imagen propia) ---
    //
    // Lectura puntual (suspend, no Flow): las pide bajo demanda `GroupCoverFetcher` (ver
    // CoverArt.kt) al resolver la carátula, no la observa ninguna pantalla. Solo trae las tres
    // columnas de las que sale la carátula de cada canción (ver CoverArt.cover(context, song)),
    // en el mismo orden que vería el usuario al entrar en la ficha (mismo ORDER BY que
    // observeSongsOfAlbum/observeSongsOfArtist), para que el collage se forme con las primeras
    // canciones que se listan. Sin LIMIT a propósito: el collage no tiene tope de tamaño, así que
    // hace falta poder mirar todas las candidatas si hiciera falta.

    @Query(
        """
        SELECT s.imageName AS imageName, s.filePath AS filePath,
            s.videoThumbnailName AS videoThumbnailName
        FROM songs s
        JOIN song_album sa ON sa.songId = s.id
        WHERE sa.albumId = :albumId AND s.hiddenByGreylist = 0 AND s.missingSince = 0
        ORDER BY COALESCE(sa.discNumber, 1), sa.trackNumber IS NULL, sa.trackNumber, LOWER(s.title)
        """
    )
    suspend fun collageCandidatesForAlbum(albumId: Long): List<CollageCandidateRow>

    @Query(
        """
        SELECT s.imageName AS imageName, s.filePath AS filePath,
            s.videoThumbnailName AS videoThumbnailName
        FROM songs s
        JOIN song_artist x ON x.songId = s.id
        WHERE x.artistId = :artistId AND s.hiddenByGreylist = 0 AND s.missingSince = 0
        -- Mismo orden que observeSongsOfArtist (ver su comentario): así el collage se forma con
        -- las mismas primeras canciones que ve el usuario en la ficha.
        ORDER BY LOWER(s.title)
        """
    )
    suspend fun collageCandidatesForArtist(artistId: Long): List<CollageCandidateRow>

    // --- Reenlazado de imágenes huérfanas (ver LibraryRepository.relinkOrphanImages) ---

    @Query("SELECT id, title FROM songs WHERE imageName IS NULL")
    suspend fun songsWithoutImage(): List<TitledRow>

    @Query("SELECT sa.songId AS ownerId, a.name AS name FROM song_artist sa JOIN artists a ON a.id = sa.artistId ORDER BY sa.songId, sa.position")
    suspend fun songArtistNames(): List<OwnerNameRow>

    @Query("SELECT id, title FROM albums WHERE imageName IS NULL")
    suspend fun albumsWithoutImage(): List<TitledRow>

    @Query("SELECT aa.albumId AS ownerId, a.name AS name FROM album_artist aa JOIN artists a ON a.id = aa.artistId ORDER BY aa.albumId, aa.position")
    suspend fun albumArtistNames(): List<OwnerNameRow>

    /** Todos los nombres de imagen que ya tiene algún dueño (canción, álbum, artista o productor). */
    @Query("SELECT imageName FROM songs WHERE imageName IS NOT NULL UNION SELECT imageName FROM albums WHERE imageName IS NOT NULL UNION SELECT imageName FROM artists WHERE imageName IS NOT NULL")
    suspend fun allUsedImageNames(): List<String>

    @Query("UPDATE songs SET imageName = :imageName WHERE id = :id AND imageName IS NULL")
    suspend fun setSongImageIfEmpty(id: Long, imageName: String)

    @Query("UPDATE albums SET imageName = :imageName WHERE id = :id AND imageName IS NULL")
    suspend fun setAlbumImageIfEmpty(id: Long, imageName: String)

    // --- Imágenes cuyo archivo ya no existe (ver LibraryRepository.repairMissingImages) ---

    /** Quita la imagen propia que apunte a uno de [names] en canciones, álbumes, artistas y
     *  productores: así la cadena de carátulas pasa sola a la siguiente opción. */
    @Transaction
    suspend fun clearImageNames(names: List<String>) {
        if (names.isEmpty()) return
        names.chunked(500).forEach { chunk ->
            clearSongImageNames(chunk)
            clearAlbumImageNames(chunk)
            clearArtistImageNames(chunk)
            clearProducerImageNames(chunk)
        }
    }

    @Query("UPDATE songs SET imageName = NULL WHERE imageName IN (:names)")
    suspend fun clearSongImageNames(names: List<String>)

    @Query("UPDATE albums SET imageName = NULL WHERE imageName IN (:names)")
    suspend fun clearAlbumImageNames(names: List<String>)

    @Query("UPDATE artists SET imageName = NULL WHERE imageName IN (:names)")
    suspend fun clearArtistImageNames(names: List<String>)

    @Query("UPDATE producers SET imageName = NULL WHERE imageName IN (:names)")
    suspend fun clearProducerImageNames(names: List<String>)

    /** Canciones con miniatura de YouTube guardada, para comprobar si su archivo sigue ahí. */
    @Query("SELECT id, title, videoUrl, videoThumbnailName FROM songs WHERE videoThumbnailName IS NOT NULL")
    suspend fun songsWithVideoThumbnail(): List<VideoThumbnailRow>

    @Query("UPDATE songs SET videoThumbnailName = :name WHERE id = :songId")
    suspend fun setVideoThumbnailName(songId: Long, name: String?)

    /** Igual que [allUsedImageNames] pero incluyendo productores (ver [clearImageNames]). */
    @Query("SELECT imageName FROM songs WHERE imageName IS NOT NULL UNION SELECT imageName FROM albums WHERE imageName IS NOT NULL UNION SELECT imageName FROM artists WHERE imageName IS NOT NULL UNION SELECT imageName FROM producers WHERE imageName IS NOT NULL")
    suspend fun allOwnImageNames(): List<String>
}
