package com.untar.ultimusic.data.db

import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.untar.ultimusic.data.db.entities.PlaylistEntity
import com.untar.ultimusic.data.db.entities.PlaylistEntryEntity
import com.untar.ultimusic.data.db.librarydao.LibraryDao
import com.untar.ultimusic.data.playlist.entriesToImport
import com.untar.ultimusic.data.playlist.mergeVisibleOrder
import kotlinx.coroutines.flow.Flow

/** Una entrada de una lista; [songId] null si la lista está vacía o la entrada está pendiente. */
data class PlaylistSongRow(val name: String, val songId: Long?)

data class SongIdPathRow(val id: Long, val filePath: String)

/**
 * La parte de [LibraryDao] que toca las listas. No es un DAO aparte porque el borrado de una canción
 * y la reconciliación tienen que tocarlas en su misma transacción.
 */
abstract class PlaylistDao {

    // --- Lectura ---

    @Query(
        """
        SELECT p.name AS name, e.songId AS songId
        FROM playlists p LEFT JOIN playlist_entries e ON e.playlistId = p.id
        ORDER BY p.id, e.position, e.id
        """
    )
    abstract fun observePlaylistRows(): Flow<List<PlaylistSongRow>>

    @Query("SELECT DISTINCT songId FROM playlist_entries WHERE songId IS NOT NULL")
    abstract fun observeSongIdsInPlaylists(): Flow<List<Long>>

    @Query("SELECT * FROM playlists")
    abstract suspend fun allPlaylists(): List<PlaylistEntity>

    @Query("SELECT * FROM playlist_entries WHERE playlistId = :playlistId ORDER BY position, id")
    abstract suspend fun playlistEntries(playlistId: Long): List<PlaylistEntryEntity>

    /** Primero las canciones que se ven (ver [importPlaylist]). */
    @Query("SELECT id, filePath FROM songs ORDER BY hiddenByGreylist, missingSince, LOWER(title) DESC")
    abstract suspend fun songPathsVisibleFirst(): List<SongIdPathRow>

    /** Las listas viejas no distinguían mayúsculas: gana el nombre exacto y, si no, el que solo
     *  difiera en ellas. */
    suspend fun findPlaylist(name: String): PlaylistEntity? {
        val all = allPlaylists()
        return all.firstOrNull { it.name == name } ?: all.firstOrNull { it.name.equals(name, ignoreCase = true) }
    }

    // --- Escrituras sueltas ---

    @Insert
    abstract suspend fun insertPlaylist(playlist: PlaylistEntity): Long

    @Query("UPDATE playlists SET name = :name WHERE id = :id")
    abstract suspend fun setPlaylistName(id: Long, name: String)

    @Query("DELETE FROM playlists WHERE id = :id")
    abstract suspend fun deletePlaylistById(id: Long)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertPlaylistEntries(entries: List<PlaylistEntryEntity>)

    @Query("UPDATE playlist_entries SET position = :position WHERE id = :entryId")
    abstract suspend fun setEntryPosition(entryId: Long, position: Int)

    @Query("DELETE FROM playlist_entries WHERE id = :entryId")
    abstract suspend fun deleteEntry(entryId: Long)

    @Query("DELETE FROM playlist_entries WHERE playlistId = :playlistId AND songId IN (:songIds)")
    abstract suspend fun deleteEntriesOf(playlistId: Long, songIds: List<Long>): Int

    @Query("DELETE FROM playlist_entries WHERE songId = :songId")
    abstract suspend fun deleteEntriesOfSong(songId: Long)

    @Query("SELECT p.* FROM playlists p JOIN playlist_entries e ON e.playlistId = p.id WHERE e.songId = :songId")
    abstract suspend fun playlistsWithSong(songId: Long): List<PlaylistEntity>

    @Query("SELECT COUNT(*) FROM playlist_entries WHERE playlistId = :playlistId")
    abstract suspend fun entryCount(playlistId: Long): Int

    @Query("SELECT * FROM playlist_entries WHERE songId IS NULL ORDER BY id")
    abstract suspend fun pendingEntries(): List<PlaylistEntryEntity>

    /** Devuelve 0 si no se ha podido porque la canción ya estaba en esa lista. */
    @Query("UPDATE OR IGNORE playlist_entries SET songId = :songId WHERE id = :entryId")
    abstract suspend fun linkEntry(entryId: Long, songId: Long): Int

    @Query("UPDATE playlist_entries SET filename = :filename WHERE songId = (SELECT id FROM songs WHERE filePath = :path)")
    abstract suspend fun setEntryFilenameByPath(path: String, filename: String)

    // --- Operaciones ---

    /** Crea la lista [name]. Devuelve false si ya había una con ese nombre (sin mirar mayúsculas). */
    @Transaction
    open suspend fun createPlaylist(name: String): Boolean {
        if (findPlaylist(name) != null) return false
        insertPlaylist(PlaylistEntity(name = name))
        return true
    }

    /** Cambiar solo mayúsculas/minúsculas ("rock" → "Rock") sí se permite. */
    @Transaction
    open suspend fun renamePlaylist(oldName: String, newName: String): Boolean {
        val playlist = findPlaylist(oldName) ?: return false
        if (allPlaylists().any { it.id != playlist.id && it.name.equals(newName, ignoreCase = true) }) return false
        setPlaylistName(playlist.id, newName)
        return true
    }

    @Transaction
    open suspend fun deletePlaylist(name: String) {
        findPlaylist(name)?.let { deletePlaylistById(it.id) }
    }

    /** Añade [songIds] al final, en ese orden, saltándose las que ya estén. Crea la lista si no existe. */
    @Transaction
    open suspend fun addToPlaylist(name: String, songIds: List<Long>) {
        val playlistId = findPlaylist(name)?.id ?: insertPlaylist(PlaylistEntity(name = name))
        val current = playlistEntries(playlistId)
        val present = current.mapNotNullTo(HashSet()) { it.songId }
        val paths = songPathsVisibleFirst().associate { it.id to it.filePath }
        var position = (current.lastOrNull()?.position ?: -1) + 1
        val added = songIds.mapNotNull { id ->
            // Sin ruta: la canción se ha borrado mientras el diálogo estaba abierto.
            val path = paths[id] ?: return@mapNotNull null
            if (!present.add(id)) return@mapNotNull null
            PlaylistEntryEntity(
                playlistId = playlistId, songId = id, filename = path.substringAfterLast('/'), position = position++
            )
        }
        if (added.isNotEmpty()) insertPlaylistEntries(added)
    }

    /** Quita [songIds]. Si la lista se queda sin nada se borra entera, y entonces devuelve true. */
    @Transaction
    open suspend fun removeFromPlaylist(name: String, songIds: List<Long>): Boolean {
        val playlist = findPlaylist(name) ?: return false
        val removed = songIds.chunked(500).sumOf { deleteEntriesOf(playlist.id, it) }
        return removed > 0 && deletePlaylistIfEmpty(playlist.id)
    }

    /** Quita [songId] de todas las listas. Devuelve las que se han borrado por quedarse sin nada. */
    protected suspend fun removeFromAllPlaylists(songId: Long): List<String> {
        val touched = playlistsWithSong(songId)
        deleteEntriesOfSong(songId)
        return touched.filter { deletePlaylistIfEmpty(it.id) }.map { it.name }
    }

    private suspend fun deletePlaylistIfEmpty(playlistId: Long): Boolean {
        if (entryCount(playlistId) > 0) return false
        deletePlaylistById(playlistId)
        return true
    }

    /** Guarda el orden nuevo de las canciones que se ven; las demás conservan su sitio (ver
     *  [mergeVisibleOrder]). */
    @Transaction
    open suspend fun reorderPlaylist(name: String, visibleSongIds: List<Long>) {
        val current = playlistEntries((findPlaylist(name) ?: return).id)
        val entryBySong = current.filter { it.songId != null }.associate { it.songId to it.id }
        val merged = mergeVisibleOrder(current.map { it.id }, visibleSongIds.mapNotNull { entryBySong[it] })
        val oldPositions = current.associate { it.id to it.position }
        merged.forEachIndexed { index, id -> if (oldPositions[id] != index) setEntryPosition(id, index) }
    }

    /**
     * Trae una lista de un `.txt` antiguo: un nombre de archivo por línea. Si la lista ya existe solo
     * añade lo que le falte, así que repetir la importación no duplica nada. Lo que no case con
     * ninguna canción entra como pendiente.
     */
    @Transaction
    open suspend fun importPlaylist(name: String, filenames: List<String>) {
        val playlistId = allPlaylists().firstOrNull { it.name == name }?.id
            ?: insertPlaylist(PlaylistEntity(name = name))
        // Con nombres repetidos en varias carpetas se queda la primera: la misma que enseñaba la lista.
        val songByFilename = HashMap<String, Long>()
        for (row in songPathsVisibleFirst()) songByFilename.putIfAbsent(row.filePath.substringAfterLast('/'), row.id)
        val added = entriesToImport(playlistId, playlistEntries(playlistId), filenames, songByFilename)
        if (added.isNotEmpty()) insertPlaylistEntries(added)
    }

    /**
     * Enlaza las entradas pendientes con los archivos recién aparecidos en [paths]. Solo con esos, no
     * con toda la fonoteca: "01.mp3" puede haber en veinte carpetas, y una entrada pendiente no debe
     * acabar apuntando a otra canción que ya estaba ahí.
     */
    internal suspend fun relinkPendingEntries(paths: Collection<String>) {
        if (paths.isEmpty()) return
        val pending = pendingEntries()
        if (pending.isEmpty()) return
        val appeared = paths.toHashSet()
        val byFilename = songPathsVisibleFirst().filter { it.filePath in appeared }
            .groupBy({ it.filePath.substringAfterLast('/') }, { it.id })
        for (entry in pending) {
            val songId = byFilename[entry.filename]?.first() ?: continue
            if (linkEntry(entry.id, songId) == 0) deleteEntry(entry.id)
        }
    }
}
