package com.untar.ultimusic.data.db.librarydao

import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import com.untar.ultimusic.data.db.entities.AlbumArtistCrossRef
import com.untar.ultimusic.data.db.entities.AlbumEntity
import com.untar.ultimusic.data.db.relations.AlbumGroupRow
import com.untar.ultimusic.data.db.relations.AlbumSummaryRow
import kotlinx.coroutines.flow.Flow

/** Álbumes: resúmenes para pintarlos, su fila y la fusión de duplicados. Forma parte de [LibraryDao]. */
interface AlbumQueries {

    // --- Resúmenes de las pestañas Álbumes / Artistas ---
    //
    // Las cuentas y sumas se calculan EN SQLite con subconsultas, no en Kotlin: traerse todas las
    // canciones de cada álbum solo para contarlas sería mucho más lento y gastaría memoria de más.
    //
    // El parámetro `:id` sirve para dos cosas con una sola consulta: pasando null se obtiene la
    // lista entera (la rejilla), y pasando un id concreto, la ficha de detalle de ese elemento.
    // Se hace así para no duplicar estos SELECT tan largos.

    @Query(
        """
        SELECT
            a.id AS id,
            a.title AS title,
            a.imageName AS imageName,
            a.genres AS genres,
            -- Si el usuario no ha puesto año, cae al de su primera canción: un fallback SOLO para
            -- pintar (y ordenar), nunca se escribe en la fila del álbum.
            COALESCE(a.year, (SELECT s.year FROM songs s
                JOIN song_album sa ON sa.songId = s.id
                WHERE sa.albumId = a.id AND s.hiddenByGreylist = 0 AND s.missingSince = 0
                ORDER BY COALESCE(sa.discNumber, 1), sa.trackNumber IS NULL, sa.trackNumber, LOWER(s.title)
                LIMIT 1)) AS year,
            -- Si el álbum tiene artistas propios enlazados (filas en album_artist) se listan TODOS,
            -- en el orden en que se enlazaron, no solo el primero (GROUP_CONCAT sobre la subconsulta
            -- ya ordenada por posición; ver también [LibraryRepository.albumArtistNames], que trae
            -- la misma lista para la ficha de detalle). Si el álbum no tiene ninguno enlazado, el
            -- fallback es el artista de la etiqueta original ([AlbumEntity.tagAlbumArtist], que no se
            -- toca al reenlazar artistas y por eso sobrevive aunque el usuario vacíe el álbum); si
            -- tampoco hay eso, el artista que más se repite entre las canciones del álbum, no el
            -- primero que salga: GROUP BY + ORDER BY COUNT(*) DESC halla la moda. Empate a nombre más
            -- corto (si una canción es una colaboración "A, B" y otra es solo "A", gana "A", que es
            -- el artista real del álbum); si hasta la longitud empata, a menor id de artista, para
            -- que el resultado sea determinista.
            COALESCE(
                (SELECT GROUP_CONCAT(name, ', ') FROM (
                    SELECT ar.name AS name FROM album_artist aa
                        JOIN artists ar ON ar.id = aa.artistId
                        WHERE aa.albumId = a.id ORDER BY aa.position
                )),
                NULLIF(a.tagAlbumArtist, ''),
                (SELECT ar.name FROM song_artist x
                    JOIN songs s ON s.id = x.songId
                    JOIN song_album sa ON sa.songId = s.id
                    JOIN artists ar ON ar.id = x.artistId
                    WHERE sa.albumId = a.id AND s.hiddenByGreylist = 0 AND s.missingSince = 0
                    GROUP BY x.artistId
                    ORDER BY COUNT(*) DESC, LENGTH(ar.name), x.artistId
                    LIMIT 1)
            ) AS artistName,
            (SELECT COUNT(*) FROM songs s
                JOIN song_album sa ON sa.songId = s.id
                WHERE sa.albumId = a.id AND s.hiddenByGreylist = 0 AND s.missingSince = 0) AS songCount,
            (SELECT COALESCE(SUM(s.duration), 0) FROM songs s
                JOIN song_album sa ON sa.songId = s.id
                WHERE sa.albumId = a.id AND s.hiddenByGreylist = 0 AND s.missingSince = 0) AS totalDuration
        FROM albums a
        WHERE (:id IS NULL OR a.id = :id)
          AND EXISTS (
              SELECT 1 FROM songs s
              JOIN song_album sa ON sa.songId = s.id
              WHERE sa.albumId = a.id AND s.hiddenByGreylist = 0 AND s.missingSince = 0
          )
        ORDER BY LOWER(a.title)
        """
    )
    fun observeAlbumSummaries(id: Long?): Flow<List<AlbumSummaryRow>>

    /**
     * La fila cruda del álbum (no el resumen calculado de [observeAlbumSummaries]): la usa el editor
     * de metadatos de álbum, que necesita el título editable, el año, los géneros y la portada tal
     * cual están guardados, no cifras agregadas de sus canciones.
     */
    @Query("SELECT * FROM albums WHERE id = :id")
    fun observeAlbumEntity(id: Long): Flow<AlbumEntity?>

    /**
     * Nombres de los artistas enlazados a un álbum, para rellenar su editor de metadatos. Van en el
     * orden en que se enlazaron ([AlbumArtistCrossRef.position]), no alfabético: es el mismo orden
     * en el que el usuario los escribió.
     */
    @Query(
        """
        SELECT ar.name FROM album_artist aa JOIN artists ar ON ar.id = aa.artistId
        WHERE aa.albumId = :albumId ORDER BY aa.position
        """
    )
    fun observeAlbumArtistNames(albumId: Long): Flow<List<String>>

    @Query("SELECT a.* FROM albums a JOIN song_album x ON x.albumId = a.id WHERE x.songId = :songId")
    suspend fun albumsOfSong(songId: Long): List<AlbumEntity>

    @Query("SELECT * FROM albums WHERE title = :title LIMIT 1")
    suspend fun findAlbumByTitle(title: String): AlbumEntity?

    @Query("SELECT title FROM albums ORDER BY LOWER(title)")
    fun observeAlbumTitles(): Flow<List<String>>

    @Insert
    suspend fun insertAlbum(album: AlbumEntity): Long

    @Update
    suspend fun updateAlbum(album: AlbumEntity)

    /** [AlbumGroupRow.firstArtistId] sale de `album_artist` en la posición 0, el mismo criterio con
     * el que [LibraryDao.reconcile] enlaza el primer artista al crear el álbum. */
    @Query(
        """
        SELECT a.id AS id, a.title AS title, a.title != a.tagTitle AS renamed,
            (SELECT aa.artistId FROM album_artist aa
                WHERE aa.albumId = a.id ORDER BY aa.position LIMIT 1) AS firstArtistId
        FROM albums a
        """
    )
    suspend fun albumGroupKeys(): List<AlbumGroupRow>

    /** Antes de fundir, el álbum que sobrevive ([keepId]) hereda el año/géneros/portada del duplicado
     * ([dupId]) SOLO si no tenía ya uno propio: nunca se pisa un valor que el usuario haya puesto. */
    @Query(
        """
        UPDATE albums
        SET year = COALESCE(year, (SELECT year FROM albums WHERE id = :dupId)),
            genres = CASE WHEN genres = '' THEN (SELECT genres FROM albums WHERE id = :dupId) ELSE genres END,
            imageName = COALESCE(imageName, (SELECT imageName FROM albums WHERE id = :dupId))
        WHERE id = :keepId
        """
    )
    suspend fun fillAlbumGaps(keepId: Long, dupId: Long)

    @Query("DELETE FROM albums WHERE id = :id")
    suspend fun deleteAlbumById(id: Long)

    @Query("SELECT * FROM albums ORDER BY id")
    suspend fun allAlbumEntities(): List<AlbumEntity>
}
