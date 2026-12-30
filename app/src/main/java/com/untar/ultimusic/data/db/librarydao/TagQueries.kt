package com.untar.ultimusic.data.db.librarydao

import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.untar.ultimusic.data.db.entities.SongTagCrossRef
import com.untar.ultimusic.data.db.entities.TagEntity
import kotlinx.coroutines.flow.Flow

/** Etiquetas del usuario y predefinidas. Forma parte de [LibraryDao]. */
interface TagQueries {

    // --- Etiquetas ---
    //
    // Crear/renombrar/recolorear/borrar la ETIQUETA en sí (la fila de `tags`) es esto de aquí abajo;
    // añadir/quitar una canción de una etiqueta YA existente es insertSongTag/deleteSongTag, más
    // abajo. Ver LibraryRepository.resolveSongsOfTag sobre cómo se combinan estas dos con la
    // biblioteca.

    @Query("SELECT * FROM tags ORDER BY sortOrder")
    fun observeTags(): Flow<List<TagEntity>>

    /** Lectura puntual (no un [Flow]) de una etiqueta predefinida por su [SystemTagKey], para
     *  [com.untar.ultimusic.data.libraryrepository.LibraryRepository.syncRemixCoverTag]: solo hace falta su id en el
     *  momento de guardar el título original, no seguirla en vivo. */
    @Query("SELECT * FROM tags WHERE systemKey = :key LIMIT 1")
    suspend fun findTagBySystemKey(key: String): TagEntity?

    /** Lectura puntual por nombre EXACTO, para el "crea la etiqueta a no ser que ya exista" de
     *  [com.untar.ultimusic.data.libraryrepository.LibraryRepository.syncLanguageTag]: no hay índice único sobre
     *  [com.untar.ultimusic.data.db.entities.TagEntity.name] (nunca lo hubo, ver el comentario de esa
     *  entidad), así que puede haber más de una fila con el mismo nombre si el usuario ya tenía una
     *  personalizada igual; `LIMIT 1` se queda con la primera y la reutiliza tal cual. */
    @Query("SELECT * FROM tags WHERE name = :name LIMIT 1")
    suspend fun findTagByName(name: String): TagEntity?

    @Insert
    suspend fun insertTag(tag: TagEntity): Long

    /** `WHERE systemKey IS NULL AND isAutoAssigned = 0` como cinturón de seguridad: la UI ya no deja
     *  llegar hasta aquí para una etiqueta predefinida (Vídeo sincronizado, Debug...) ni para una de
     *  idioma (ver [com.untar.ultimusic.data.db.entities.TagEntity.isAutoAssigned]), pero así un bug
     *  de la UI tampoco podría renombrarlas/recolorearlas por accidente. */
    @Query("UPDATE tags SET name = :name, colorArgb = :colorArgb WHERE id = :id AND systemKey IS NULL AND isAutoAssigned = 0")
    suspend fun updateTag(id: Long, name: String, colorArgb: Int)

    /** Mismo cinturón de seguridad que [updateTag]. `song_tag` se limpia sola vía el
     *  `ON DELETE CASCADE` de `SongTagCrossRef.tagId`, no hace falta borrar sus filas a mano. */
    @Query("DELETE FROM tags WHERE id = :id AND systemKey IS NULL AND isAutoAssigned = 0")
    suspend fun deleteTag(id: Long)

    /** Para insertar la próxima etiqueta personalizada al final de la lista (ver
     *  LibraryRepository.createTag). `COALESCE` porque el `MAX` de una tabla vacía da `NULL`. */
    @Query("SELECT COALESCE(MAX(sortOrder), -1) FROM tags")
    suspend fun maxTagSortOrder(): Int

    @Query("SELECT * FROM song_tag")
    fun observeSongTagCrossRefs(): Flow<List<SongTagCrossRef>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertSongTag(ref: SongTagCrossRef)

    /** Borra la pareja EXACTA, no "todas las etiquetas de esta canción" (a diferencia de
     *  `clearSongArtists`/`clearSongProducers`): aquí cada etiqueta se quita una a una, con su propia
     *  X, no se rehace la lista entera de golpe como en el editor de metadatos. */
    @Query("DELETE FROM song_tag WHERE songId = :songId AND tagId = :tagId")
    suspend fun deleteSongTag(songId: Long, tagId: Long)
}
