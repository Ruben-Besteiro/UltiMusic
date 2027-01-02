package com.untar.ultimusic.data.db.librarydao

import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.untar.ultimusic.data.db.entities.AlbumArtistCrossRef
import com.untar.ultimusic.data.db.entities.SongAlbumCrossRef
import com.untar.ultimusic.data.db.entities.SongArtistCrossRef
import com.untar.ultimusic.data.db.entities.SongProducerCrossRef

/** Los enlaces de canciones y álbumes con sus artistas, álbumes y productores. Forma parte de [LibraryDao]. */
interface LinkQueries {

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertSongArtist(ref: SongArtistCrossRef)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertSongAlbum(ref: SongAlbumCrossRef)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertSongProducer(ref: SongProducerCrossRef)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAlbumArtist(ref: AlbumArtistCrossRef)

    // --- Desenlazado (el editor rehace los enlaces de una canción o de un álbum desde cero) ---

    @Query("DELETE FROM song_artist WHERE songId = :songId")
    suspend fun clearSongArtists(songId: Long)

    @Query("DELETE FROM song_album WHERE songId = :songId")
    suspend fun clearSongAlbums(songId: Long)

    @Query("DELETE FROM song_producer WHERE songId = :songId")
    suspend fun clearSongProducers(songId: Long)

    @Query("DELETE FROM album_artist WHERE albumId = :albumId")
    suspend fun clearAlbumArtists(albumId: Long)

    // Un artista puede quedarse sin ninguna canción propia (song_artist) y aun así seguir siendo
    // el artista de un álbum entero (album_artist) — el caso típico es precisamente el álbum
    // recién editado en AlbumEditorViewModel.save: se enlaza el artista al álbum y, si esta poda
    // solo mirara song_artist, lo borraría ahí mismo (misma transacción) llevándose por delante,
    // por el CASCADE de AlbumArtistCrossRef, el enlace álbum↔artista que se acababa de crear.
    @Query(
        """
        DELETE FROM artists
        WHERE id NOT IN (SELECT artistId FROM song_artist)
          AND id NOT IN (SELECT artistId FROM album_artist)
        """
    )
    suspend fun pruneOrphanArtists()

    @Query("DELETE FROM albums WHERE id NOT IN (SELECT albumId FROM song_album)")
    suspend fun pruneOrphanAlbums()

    @Query("DELETE FROM producers WHERE id NOT IN (SELECT producerId FROM song_producer)")
    suspend fun pruneOrphanProducers()

    /** Quita lo que se ha quedado sin canciones. Los álbumes van antes que los artistas: mientras el
     *  álbum exista, su enlace con el artista (`album_artist`) lo mantendría vivo. */
    suspend fun pruneOrphans() {
        pruneOrphanAlbums()
        pruneOrphanArtists()
        pruneOrphanProducers()
    }

    /** Reapunta las filas de `song_album` del duplicado al álbum que sobrevive. `OR IGNORE` +
     * [deleteSongAlbumLinksOf] por el mismo motivo que [moveAlbumArtistLinksTo]: si una canción ya
     * estaba enlazada a los DOS álbumes a la vez (no debería, pero por si acaso), reapuntar su fila
     * de [dupId] chocaría con la clave primaria compuesta `(songId, albumId)` que ya tiene para
     * [keepId]. */
    @Query("UPDATE OR IGNORE song_album SET albumId = :keepId WHERE albumId = :dupId")
    suspend fun moveSongAlbumLinksTo(keepId: Long, dupId: Long)

    @Query("DELETE FROM song_album WHERE albumId = :dupId")
    suspend fun deleteSongAlbumLinksOf(dupId: Long)

    @Query("UPDATE OR IGNORE album_artist SET albumId = :keepId WHERE albumId = :dupId")
    suspend fun moveAlbumArtistLinksTo(keepId: Long, dupId: Long)

    @Query("DELETE FROM album_artist WHERE albumId = :dupId")
    suspend fun deleteAlbumArtistLinksOf(dupId: Long)

    /** Gemelas de las dos de arriba pero reapuntando por el lado del ARTISTA en vez del álbum -las
     *  usa [moveArtistLinks] al fundir dos artistas en uno: aquí `keepId`/`dupId` son ids de ARTISTA, la
     *  columna que cambia es `artistId`, no `albumId`/`songId`. `OR IGNORE` + limpieza por el mismo
     *  motivo que las de álbum: ni una canción ni un álbum pueden llevar el mismo artista enlazado
     *  dos veces (claves primarias compuestas `(songId, artistId)`/`(albumId, artistId)`). */
    @Query("UPDATE OR IGNORE song_artist SET artistId = :keepId WHERE artistId = :dupId")
    suspend fun moveSongArtistLinksTo(keepId: Long, dupId: Long)

    @Query("DELETE FROM song_artist WHERE artistId = :dupId")
    suspend fun deleteSongArtistLinksOf(dupId: Long)

    @Query("UPDATE OR IGNORE album_artist SET artistId = :keepId WHERE artistId = :dupId")
    suspend fun moveArtistAlbumLinksTo(keepId: Long, dupId: Long)

    @Query("DELETE FROM album_artist WHERE artistId = :dupId")
    suspend fun deleteArtistAlbumLinksOf(dupId: Long)

    @Query("UPDATE OR IGNORE song_producer SET producerId = :keepId WHERE producerId = :dupId")
    suspend fun moveSongProducerLinksTo(keepId: Long, dupId: Long)

    @Query("DELETE FROM song_producer WHERE producerId = :dupId")
    suspend fun deleteSongProducerLinksOf(dupId: Long)
}
