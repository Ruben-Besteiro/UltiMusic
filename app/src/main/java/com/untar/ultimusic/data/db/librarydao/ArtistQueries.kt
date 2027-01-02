package com.untar.ultimusic.data.db.librarydao

import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import com.untar.ultimusic.data.db.entities.ArtistEntity
import com.untar.ultimusic.data.db.entities.ProducerEntity
import com.untar.ultimusic.data.db.relations.ArtistCountryStateRow
import com.untar.ultimusic.data.db.relations.PersonSummaryRow
import kotlinx.coroutines.flow.Flow

/** Artistas y productores: resúmenes para pintarlos, su fila y su país. Forma parte de [LibraryDao]. */
interface ArtistQueries {

    // Sobre cómo se calculan las cuentas y qué hace `:id`, ver el comentario de [AlbumQueries].
    @Query(
        """
        SELECT
            ar.id AS id,
            ar.name AS name,
            ar.imageName AS imageName,
            (SELECT COUNT(*) FROM song_artist x
                JOIN songs s ON s.id = x.songId
                WHERE x.artistId = ar.id AND s.hiddenByGreylist = 0 AND s.missingSince = 0) AS songCount,
            (SELECT COUNT(DISTINCT sa.albumId) FROM song_artist x
                JOIN songs s ON s.id = x.songId
                JOIN song_album sa ON sa.songId = s.id
                WHERE x.artistId = ar.id AND s.hiddenByGreylist = 0 AND s.missingSince = 0) AS albumCount,
            (SELECT COALESCE(SUM(s.duration), 0) FROM song_artist x
                JOIN songs s ON s.id = x.songId
                WHERE x.artistId = ar.id AND s.hiddenByGreylist = 0 AND s.missingSince = 0) AS totalDuration,
            -- Popularidad: número de suscriptores del canal de YouTube que más se repite entre las
            -- canciones donde este artista es el PRINCIPAL, ya resueltos y guardados en la propia
            -- fila del artista (ver ArtistEntity.youtubeChannelSubscriberCount y
            -- LibraryRepository.refreshYouTubeStatsIfDue, que es quien calcula la moda de canal y
            -- descarta los que no responden). Null si todavía no se ha resuelto ninguno.
            ar.youtubeChannelSubscriberCount AS popularity,
            ar.country AS country
        FROM artists ar
        WHERE (:id IS NULL OR ar.id = :id)
          AND EXISTS (
              SELECT 1 FROM song_artist x JOIN songs s ON s.id = x.songId
              WHERE x.artistId = ar.id AND s.hiddenByGreylist = 0 AND s.missingSince = 0
          )
        ORDER BY LOWER(ar.name)
        """
    )
    fun observeArtistSummaries(id: Long?): Flow<List<PersonSummaryRow>>

    // Enteros y del más antiguo al más nuevo, para buscar sin distinguir mayúsculas (ver `nameKey`).
    @Query("SELECT * FROM artists ORDER BY id")
    suspend fun allArtists(): List<ArtistEntity>

    @Query("SELECT * FROM producers ORDER BY id")
    suspend fun allProducers(): List<ProducerEntity>

    @Query("SELECT ar.* FROM artists ar JOIN song_artist x ON x.artistId = ar.id WHERE x.songId = :songId")
    suspend fun artistsOfSong(songId: Long): List<ArtistEntity>

    @Query("SELECT p.* FROM producers p JOIN song_producer x ON x.producerId = p.id WHERE x.songId = :songId")
    suspend fun producersOfSong(songId: Long): List<ProducerEntity>

    @Query("SELECT ar.* FROM artists ar JOIN album_artist x ON x.artistId = ar.id WHERE x.albumId = :albumId")
    suspend fun artistsOfAlbum(albumId: Long): List<ArtistEntity>

    // --- Fusión de duplicados (ver [mergeDuplicatePeople]) ---

    @Query("SELECT COUNT(*) FROM song_artist WHERE artistId = :id")
    suspend fun songCountOfArtist(id: Long): Int

    @Query("SELECT COUNT(*) FROM song_producer WHERE producerId = :id")
    suspend fun songCountOfProducer(id: Long): Int

    /** [keepId] hereda de [dupId] solo lo que no tenga. El canal de YouTube y sus suscriptores van juntos. */
    @Query(
        """
        UPDATE artists
        SET imageName = COALESCE(imageName, (SELECT imageName FROM artists WHERE id = :dupId)),
            country = COALESCE(country, (SELECT country FROM artists WHERE id = :dupId)),
            youtubeChannelSubscriberCount = CASE WHEN youtubeChannelId IS NULL
                THEN (SELECT youtubeChannelSubscriberCount FROM artists WHERE id = :dupId)
                ELSE youtubeChannelSubscriberCount END,
            youtubeChannelId = COALESCE(youtubeChannelId, (SELECT youtubeChannelId FROM artists WHERE id = :dupId))
        WHERE id = :keepId
        """
    )
    suspend fun fillArtistGaps(keepId: Long, dupId: Long)

    @Query(
        """
        UPDATE producers
        SET imageName = COALESCE(imageName, (SELECT imageName FROM producers WHERE id = :dupId))
        WHERE id = :keepId
        """
    )
    suspend fun fillProducerGaps(keepId: Long, dupId: Long)

    @Query("DELETE FROM artists WHERE id = :id")
    suspend fun deleteArtistById(id: Long)

    @Query("DELETE FROM producers WHERE id = :id")
    suspend fun deleteProducerById(id: Long)

    /** Búsqueda por el nombre VISIBLE (el editable) escrito exactamente así, no por el de la etiqueta. Es el
     *  atajo de [LibraryEditor] para no leer la tabla entera en el caso normal. */
    @Query("SELECT * FROM artists WHERE name = :name LIMIT 1")
    suspend fun findArtistByName(name: String): ArtistEntity?

    @Query("SELECT * FROM artists WHERE id = :id LIMIT 1")
    suspend fun findArtistById(id: Long): ArtistEntity?

    /** Nombre actual y nombre con el que se buscó el país de cada artista, para que
     *  [com.untar.ultimusic.data.ArtistCountryFetcher] decida a quién le toca buscar. Se observa
     *  para enterarse sola de los artistas nuevos (escaneo, editor) y de los renombrados. */
    @Query("SELECT id, name, countryLookupName FROM artists")
    fun observeArtistCountryStates(): Flow<List<ArtistCountryStateRow>>

    /**
     * Guarda el país encontrado para [lookupName]. El `AND name = :lookupName` es a propósito: si el
     * artista se renombró mientras se preguntaba a MusicBrainz, el resultado ya no vale y no se
     * guarda; la fila sigue pendiente y se busca otra vez con el nombre nuevo.
     */
    @Query("UPDATE artists SET country = :country, countryLookupName = :lookupName WHERE id = :id AND name = :lookupName")
    suspend fun setArtistCountry(id: Long, lookupName: String, country: String?)

    /** Deja a todos los artistas pendientes de volver a buscar su país (sin borrar el que tienen,
     *  que se sigue viendo hasta que llegue el nuevo). Ver `ArtistCountryFetcher.RULE_VERSION`. */
    @Query("UPDATE artists SET countryLookupName = NULL")
    suspend fun resetArtistCountryLookups()

    /** Títulos de canciones de un artista, para desempatar homónimos en MusicBrainz (ver
     *  `MusicBrainzApi.artistCountry`). Primero aquellas en las que es el artista principal. */
    @Query(
        """
        SELECT s.title FROM songs s JOIN song_artist x ON x.songId = s.id
        WHERE x.artistId = :artistId
        GROUP BY s.title ORDER BY MIN(x.position) LIMIT :limit
        """
    )
    suspend fun songTitlesOfArtist(artistId: Long, limit: Int): List<String>

    @Query("SELECT * FROM producers WHERE name = :name LIMIT 1")
    suspend fun findProducerByName(name: String): ProducerEntity?

    @Query("SELECT name FROM artists ORDER BY LOWER(name)")
    fun observeArtistNames(): Flow<List<String>>

    @Query("SELECT name FROM producers ORDER BY LOWER(name)")
    fun observeProducerNames(): Flow<List<String>>

    @Insert
    suspend fun insertArtist(artist: ArtistEntity): Long

    @Insert
    suspend fun insertProducer(producer: ProducerEntity): Long

    @Update
    suspend fun updateArtist(artist: ArtistEntity)

    @Update
    suspend fun updateProducer(producer: ProducerEntity)
}
