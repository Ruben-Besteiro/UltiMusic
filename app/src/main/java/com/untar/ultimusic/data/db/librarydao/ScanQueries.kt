package com.untar.ultimusic.data.db.librarydao

import androidx.room.Query
import com.untar.ultimusic.data.db.relations.SongPathDurationRow

/** Lo que necesita el escaneo para saber qué archivos hay catalogados, dónde están y cuáles faltan. Forma parte de [LibraryDao]. */
interface ScanQueries {

    @Query("SELECT filePath FROM songs")
    suspend fun allSongPaths(): List<String>

    /** Como [allSongPaths] pero con la duración y el tamaño, para el emparejamiento por contenido de [LibraryDao.reconcile]. */
    @Query("SELECT filePath, duration, size FROM songs")
    suspend fun allSongPathsAndDurations(): List<SongPathDurationRow>

    /** Reapunta una canción a su nueva ruta cuando el usuario ha movido el archivo (ver [LibraryDao.reconcile]). */
    @Query("UPDATE songs SET filePath = :newPath WHERE filePath = :oldPath")
    suspend fun updateSongPath(oldPath: String, newPath: String)

    // --- Canciones perdidas (ver [com.untar.ultimusic.data.db.entities.SongEntity.missingSince]) ---

    @Query("SELECT filePath FROM songs WHERE missingSince > 0")
    suspend fun missingSongPaths(): List<String>

    /** Marca como perdidas las que aún no lo estaban (las ya perdidas conservan su fecha original). */
    @Query("UPDATE songs SET missingSince = :now WHERE missingSince = 0 AND filePath IN (:paths)")
    suspend fun markSongsMissing(now: Long, paths: List<String>)

    @Query("UPDATE songs SET missingSince = 0 WHERE filePath = :path")
    suspend fun clearSongMissing(path: String)

    /** Perdidas desde antes de [before]: ya pasó el plazo de gracia y se borran de verdad. */
    @Query("SELECT filePath FROM songs WHERE missingSince > 0 AND missingSince < :before")
    suspend fun expiredMissingSongPaths(before: Long): List<String>

    /** Ver [com.untar.ultimusic.data.db.entities.SongEntity.size]. */
    @Query("UPDATE songs SET size = :size WHERE filePath = :path")
    suspend fun updateSongSize(path: String, size: Long)
}
