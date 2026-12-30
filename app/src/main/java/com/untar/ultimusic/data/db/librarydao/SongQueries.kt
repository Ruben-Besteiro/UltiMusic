package com.untar.ultimusic.data.db.librarydao

import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.untar.ultimusic.data.db.entities.SongEntity
import com.untar.ultimusic.data.db.relations.SongWithRelations
import kotlinx.coroutines.flow.Flow

/** Leer, editar y borrar canciones sueltas. Forma parte de [LibraryDao]. */
interface SongQueries {

    // --- Lectura reactiva (lo que observa la UI) ---

    @Transaction
    @Query("SELECT * FROM songs WHERE hiddenByGreylist = 0 AND missingSince = 0 ORDER BY LOWER(title)")
    fun observeSongs(): Flow<List<SongWithRelations>>

    // --- Canciones de una ficha de detalle ---
    //
    // El número de disco manda sobre el de pista (un CD2 pista 1 va después de todo el CD1, aunque
    // su número de pista sea menor). Sin disco asignado se trata como disco 1 con COALESCE, para que
    // esas canciones se mezclen con las del disco 1 en vez de irse al final.
    // `sa.trackNumber IS NULL` como criterio de orden aparte es el truco para mandar al final las
    // canciones sin número de pista: en SQLite un booleano vale 0 (falso) o 1 (verdadero), así que
    // las que sí lo tienen (0) van antes que las que no (1).

    /**
     * Canciones de un álbum concreto, en el orden de SU pista/disco dentro de ÉL (ver
     * [com.untar.ultimusic.data.db.entities.SongAlbumCrossRef]): una canción en varios álbumes puede
     * tener una posición distinta en cada uno, así que el `JOIN` fija cuál de todas se usa aquí.
     */
    @Transaction
    @Query(
        """
        SELECT s.* FROM songs s
        JOIN song_album sa ON sa.songId = s.id
        WHERE sa.albumId = :albumId AND s.hiddenByGreylist = 0 AND s.missingSince = 0
        ORDER BY COALESCE(sa.discNumber, 1), sa.trackNumber IS NULL, sa.trackNumber, LOWER(s.title)
        """
    )
    fun observeSongsOfAlbum(albumId: Long): Flow<List<SongWithRelations>>

    /**
     * Canciones de un artista, por el título de la canción (a diferencia de
     * [observeSongsOfAlbum], que respeta el orden de pista/disco: aquí no hay un álbum único del
     * que tomar ese orden, así que se ordena alfabéticamente).
     */
    @Transaction
    @Query(
        """
        SELECT s.* FROM songs s
        JOIN song_artist x ON x.songId = s.id
        WHERE x.artistId = :artistId AND s.hiddenByGreylist = 0 AND s.missingSince = 0
        ORDER BY LOWER(s.title)
        """
    )
    fun observeSongsOfArtist(artistId: Long): Flow<List<SongWithRelations>>

    /**
     * Canciones sueltas por id, sin orden garantizado (quien llame debe reordenarlas). La usa
     * [com.untar.ultimusic.ui.PlayerViewModel] para reconstruir las colas de reproducción
     * al restaurar el estado guardado, ya que solo se persisten los ids, no las canciones enteras.
     */
    @Transaction
    @Query("SELECT * FROM songs WHERE id IN (:ids) AND hiddenByGreylist = 0 AND missingSince = 0")
    suspend fun findSongsByIds(ids: List<Long>): List<SongWithRelations>

    /**
     * Busca una canción por su ruta exacta. La usa `MainActivity` al recibir un archivo por
     * "Abrir con UltiMusic": si ya está en la fonoteca, se reproduce esa fila (con su portada,
     * artistas, letra…) en vez de tratarlo como un archivo suelto sin catalogar.
     */
    @Transaction
    @Query("SELECT * FROM songs WHERE filePath = :path LIMIT 1")
    suspend fun findSongByPath(path: String): SongWithRelations?

    /** Filas crudas (sin relaciones), para [LibraryDao.renameGenre]: los géneros no tienen su propia consulta
     *  filtrada porque viven serializados dentro de la propia fila (ver [SongEntity.genres]). */
    @Query("SELECT * FROM songs")
    suspend fun allSongEntities(): List<SongEntity>

    @Insert
    suspend fun insertSong(song: SongEntity): Long

    @Update
    suspend fun updateSong(song: SongEntity)

    @Query("DELETE FROM songs WHERE filePath IN (:paths)")
    suspend fun deleteSongsByPath(paths: List<String>)

    @Query("DELETE FROM songs WHERE id = :songId")
    suspend fun deleteSongById(songId: Long)

    /**
     * Guarda el enlace del videoclip de una canción. Es un UPDATE de una sola columna (en vez de
     * reescribir la fila entera con [updateSong]) porque lo llama el iPod justo después de que el
     * usuario elija un vídeo en el buscador: allí no hay formulario abierto, así que reescribir la
     * fila completa obligaría a leerla antes y arriesgaría pisar una edición hecha mientras tanto.
     */
    @Query(
        """
        UPDATE songs SET videoUrl = :videoUrl, videoThumbnailName = :videoThumbnailName
        WHERE id = :songId
        """
    )
    suspend fun setVideoUrl(
        songId: Long,
        videoUrl: String?,
        videoThumbnailName: String?
    )

    /**
     * Guarda la letra elegida en el buscador de lrclib.net, mismo motivo que [setVideoUrl]: lo
     * llama el iPod cuando se toca el recuadro de letra vacío, sin ningún formulario abierto de
     * por medio.
     */
    @Query("UPDATE songs SET lyrics = :lyrics WHERE id = :songId")
    suspend fun setLyrics(songId: Long, lyrics: String?)

    /** Ver [com.untar.ultimusic.data.db.entities.SongEntity.lyricsSearchedAt]. */
    @Query("UPDATE songs SET lyricsSearchedAt = :searchedAt WHERE id = :songId")
    suspend fun setLyricsSearchedAt(songId: Long, searchedAt: Long?)

    /** Guarda el idioma deducido de una letra guardada fuera del editor de metadatos, ver
     *  [com.untar.ultimusic.data.libraryrepository.LibraryRepository.setLyrics]. */
    @Query("UPDATE songs SET language = :language WHERE id = :songId")
    suspend fun setLanguage(songId: Long, language: String?)

    /**
     * Guarda el desplazamiento vídeo/audio, mismo motivo que [setVideoUrl]: lo llama el iPod al
     * soltar la regla de desplazamiento del modo vídeo (ver `ValueRuler.onReleased`), sin ningún
     * formulario abierto de por medio.
     */
    @Query("UPDATE songs SET videoOffsetMs = :offsetMs WHERE id = :songId")
    suspend fun setVideoOffsetMs(songId: Long, offsetMs: Long)
}
