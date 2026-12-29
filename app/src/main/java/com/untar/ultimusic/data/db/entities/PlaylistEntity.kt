package com.untar.ultimusic.data.db.entities

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Una lista de reproducción. Hasta la v36 cada lista era un `.txt` en `files/playlists` (ver
 * `PlaylistRepository.importLegacyFiles`, que los trae aquí). El nombre es único: es la clave con la
 * que el resto de la app se refiere a una lista.
 */
@Entity(tableName = "playlists", indices = [Index(value = ["name"], unique = true)])
data class PlaylistEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val name: String
)

/**
 * Una canción dentro de una lista, en la posición [position] (creciente, puede tener huecos).
 *
 * Se enlaza por [songId], así que mover o renombrar el archivo no la saca de la lista. [filename] es
 * solo el respaldo de las entradas PENDIENTES ([songId] null): las que venían en un `.txt` sin casar
 * con ninguna canción y las de canciones que se dieron de baja por llevar demasiado tiempo perdidas.
 * No se ven, pero si vuelve a aparecer un archivo con ese nombre recuperan su sitio (ver
 * `PlaylistDao.relinkPendingEntries`). Por eso la clave foránea es SET NULL y no CASCADE; el borrado
 * que pide el usuario sí las quita (ver `LibraryDao.deleteSong`).
 */
@Entity(
    tableName = "playlist_entries",
    foreignKeys = [
        ForeignKey(
            entity = PlaylistEntity::class,
            parentColumns = ["id"],
            childColumns = ["playlistId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = SongEntity::class,
            parentColumns = ["id"],
            childColumns = ["songId"],
            onDelete = ForeignKey.SET_NULL
        )
    ],
    // Única: una canción está como mucho una vez en cada lista (los null no cuentan como repetidos).
    indices = [Index(value = ["playlistId", "songId"], unique = true), Index("songId")]
)
data class PlaylistEntryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val playlistId: Long,
    val songId: Long?,
    val filename: String,
    val position: Int
)
