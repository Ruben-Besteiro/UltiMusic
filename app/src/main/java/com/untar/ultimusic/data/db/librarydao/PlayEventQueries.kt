package com.untar.ultimusic.data.db.librarydao

import androidx.room.Insert
import androidx.room.Query
import com.untar.ultimusic.data.db.entities.PlayEventEntity
import com.untar.ultimusic.data.db.relations.SongPlayTotalsRow
import kotlinx.coroutines.flow.Flow

/** Escuchas, para UltiMusic Recount. Forma parte de [LibraryDao]. */
interface PlayEventQueries {

    // --- UltiMusic Recount (ver PlayEventEntity y RecountRepository) ---
    //
    // Aquí solo hay lo que SQLite hace mejor que Kotlin: agrupar por canción. El resto del Recount
    // (artistas, géneros, tarta) se deriva de estas filas en Kotlin, cruzándolas con la fonoteca del
    // momento, porque los géneros viven serializados dentro de `songs.genres` (ver Converters) y los
    // artistas cuelgan de una tabla de cruce con multiplicidad: en SQL saldría un engendro, y
    // encima habría que rehacerlo cada vez que cambiara la forma de guardar cualquiera de los dos.

    /** Devuelve el id de la fila nueva, para poder actualizar luego su [updatePlayEventPlayedMs]. */
    @Insert
    suspend fun insertPlayEvent(event: PlayEventEntity): Long

    /** Pone al día el tiempo escuchado de una escucha ya anotada (ver `PlayTracker`): se anota en
     *  cuanto llega al umbral y lo que se siga oyendo después se suma aquí al cerrar la sesión. */
    @Query("UPDATE play_events SET playedMs = :playedMs WHERE id = :id")
    suspend fun updatePlayEventPlayedMs(id: Long, playedMs: Long)

    /** Lo que sumó cada canción en [year]. Devuelve TODOS los ids, también los de canciones que ya
     *  no existen o están ocultas: separarlos es cosa de `RecountRepository`, que es quien sabe qué
     *  significa cada caso. */
    @Query(
        """
        SELECT songId AS songId, COUNT(*) AS plays, SUM(playedMs) AS playedMs
        FROM play_events
        WHERE year = :year
        GROUP BY songId
        """
    )
    fun observePlayTotals(year: Int): Flow<List<SongPlayTotalsRow>>

    /** Si hay alguna escucha en [year] que el Recount vaya a contar: las de canciones ocultas por la
     *  lista gris no suman (ver [observeHiddenSongIds]), las de canciones borradas sí. Sin ninguna,
     *  el Recount de ese año se salta (ver RecountReminder). */
    @Query(
        """
        SELECT EXISTS(
            SELECT 1 FROM play_events
            WHERE year = :year
              AND songId NOT IN (SELECT id FROM songs WHERE hiddenByGreylist = 1)
        )
        """
    )
    suspend fun hasPlayEvents(year: Int): Boolean

    /** Cuántas escuchas cuenta el Recount en total, de cualquier año: mismas reglas que
     *  [hasPlayEvents] (las de canciones ocultas por la lista gris no suman, las de borradas sí).
     *  Solo para saber si el usuario ha usado la app de verdad antes de pedirle una valoración (ver
     *  ReviewPrompt). */
    @Query(
        """
        SELECT COUNT(*) FROM play_events
        WHERE songId NOT IN (SELECT id FROM songs WHERE hiddenByGreylist = 1)
        """
    )
    suspend fun countPlayEvents(): Int

    /** Borra las escuchas de los años de Recount anteriores a [year]. Ver `RecountRepository.pruneOldPlayEvents`. */
    @Query("DELETE FROM play_events WHERE year < :year")
    suspend fun deletePlayEventsBefore(year: Int): Int

    /**
     * Los ids de las canciones ocultas por la lista gris. Hace falta EXACTAMENTE para una cosa:
     * distinguir "oculta" de "borrada" en el Recount. Como [SongQueries.observeSongs] ya filtra las ocultas, sin
     * esta consulta las dos situaciones se verían igual desde fuera (un id que no está en la lista de
     * canciones), y una canción oculta acabaría contando como "Canción borrada" cuando la regla es
     * justo la contraria: lo que tapa la lista gris es como si no existiera, no suma ni aparece en
     * ningún sitio, pero sigue ahí para cuando el usuario saque su carpeta de la lista.
     */
    @Query("SELECT id FROM songs WHERE hiddenByGreylist = 1")
    fun observeHiddenSongIds(): Flow<List<Long>>
}
