package com.untar.ultimusic.data.playlist

import android.content.Context
import androidx.annotation.VisibleForTesting
import com.untar.ultimusic.data.db.librarydao.LibraryDao
import com.untar.ultimusic.data.db.UltiMusicDatabase
import com.untar.ultimusic.data.db.entities.PlaylistEntryEntity
import com.untar.ultimusic.services.storage.AppStorage
import com.untar.ultimusic.util.PlaylistHistoryStore
import com.untar.ultimusic.util.PlaylistResumeStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Aplica a [current] (la lista entera, tal como está guardada) el orden nuevo de los elementos
 * [visible]: cada hueco que ocupaba uno visible lo ocupa el que toque según [visible], y los que no
 * están en [visible] no se mueven. Nunca añade ni pierde nada: lo que venga en [visible] y ya no
 * esté en la lista se ignora.
 */
internal fun <T> mergeVisibleOrder(current: List<T>, visible: List<T>): List<T> {
    val inList = current.toSet()
    val moving = visible.filter { it in inList }
    val movingSet = moving.toSet()
    val next = moving.iterator()
    val merged = current.mapNotNull { if (it !in movingSet) it else if (next.hasNext()) next.next() else null }
    // Solo si [visible] traía repetidos que la lista no: nada se queda fuera por ello.
    return merged + (movingSet - merged.toSet())
}

/** Las entradas que hay que añadir a una lista que ya tiene [existing] para que contenga las canciones
 *  de [filenames], en su orden. Las que no están en [songByFilename] entran pendientes. */
internal fun entriesToImport(
    playlistId: Long,
    existing: List<PlaylistEntryEntity>,
    filenames: List<String>,
    songByFilename: Map<String, Long>
): List<PlaylistEntryEntity> {
    val songs = existing.mapNotNullTo(HashSet()) { it.songId }
    val pending = existing.filter { it.songId == null }.mapTo(HashSet()) { it.filename }
    var position = (existing.maxOfOrNull { it.position } ?: -1) + 1
    return filenames.mapNotNull { filename ->
        val songId = songByFilename[filename]
        val isNew = if (songId != null) songs.add(songId) else pending.add(filename)
        if (!isNew) return@mapNotNull null
        PlaylistEntryEntity(playlistId = playlistId, songId = songId, filename = filename, position = position++)
    }
}

/** Una lista y los ids de sus canciones, en orden. Incluye canciones que ahora no se ven (lista gris,
 *  perdidas...): quien pinte debe cruzarla con `LibraryRepository.songs`. */
data class PlaylistContent(val name: String, val songIds: List<Long>)

/**
 * Listas de reproducción. Viven en la BD (`playlists` y `playlist_entries`) y guardan cada canción por
 * su id, así que renombrar o mover un archivo no la saca de sus listas. El resto de la app se refiere
 * a una lista por su nombre, que es único.
 *
 * Hasta la v36 cada lista era un `.txt` en `files/playlists` con un nombre de archivo por línea (ver
 * [importLegacyFiles]).
 */
class PlaylistRepository @VisibleForTesting internal constructor(private val appContext: Context) {

    // Perezoso: [init] se llama en el hilo principal al arrancar y esto abre la BD.
    private val dao: LibraryDao by lazy { UltiMusicDatabase.get(appContext).libraryDao() }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Todas las listas, por orden alfabético sin mirar mayúsculas. Reemite sola con cada cambio. */
    val playlists: Flow<List<PlaylistContent>> by lazy {
        dao.observePlaylistRows()
            .distinctUntilChanged()
            .map { rows ->
                rows.groupBy({ it.name }, { it.songId })
                    .map { (name, ids) -> PlaylistContent(name, ids.filterNotNull()) }
                    .sortedBy { it.name.lowercase() }
            }
            .shareIn(scope, SharingStarted.WhileSubscribed(5_000, replayExpirationMillis = 0), replay = 1)
    }

    /** Cada lista y si contiene TODAS las canciones [songIds] (las casillas de "Añadir a lista"). */
    suspend fun membership(songIds: List<Long>): List<Pair<String, Boolean>> =
        playlists.first().map { it.name to (songIds.isNotEmpty() && it.songIds.toSet().containsAll(songIds)) }

    /** Crea una lista vacía. Devuelve false si el nombre no es válido o ya existía. */
    suspend fun createPlaylist(name: String): Boolean {
        val clean = name.trim()
        return clean.isNotEmpty() && isValidName(clean) && dao.createPlaylist(clean)
    }

    /** Borra la lista, y con ella su "Posición actual" y su historial de "ya reproducidas": si no, una
     *  lista nueva con el mismo nombre los heredaría. */
    suspend fun deletePlaylist(name: String) {
        dao.deletePlaylist(name)
        forgetPlaybackOf(name)
    }

    /** Devuelve false si el nombre no es válido o ya lo tiene otra lista. */
    suspend fun renamePlaylist(oldName: String, newName: String): Boolean {
        val clean = newName.trim()
        if (clean.isEmpty() || !isValidName(clean) || !dao.renamePlaylist(oldName, clean)) return false
        PlaylistResumeStore.rename(oldName, clean)
        PlaylistHistoryStore.rename(oldName, clean)
        return true
    }

    /** Añade canciones al final, saltándose las que ya estén. Si la lista no existe, la crea. */
    suspend fun addSongs(name: String, songIds: List<Long>) = dao.addToPlaylist(name, songIds)

    /** Quita canciones de la lista; si no queda ninguna, la lista se borra. */
    suspend fun removeSongs(name: String, songIds: List<Long>) {
        if (dao.removeFromPlaylist(name, songIds)) forgetPlaybackOf(name)
    }

    /** Guarda el orden nuevo de las canciones que se ven; las que no se ven conservan su sitio. */
    suspend fun reorder(name: String, visibleSongIds: List<Long>) = dao.reorderPlaylist(name, visibleSongIds)

    /**
     * Trae a la BD las listas `.txt` que haya en `files/playlists`. Las hay al actualizar desde una
     * versión anterior a la v37 y al restaurar una copia hecha con ella, por eso se mira en cada
     * arranque en vez de una sola vez.
     *
     * Cada archivo importado se aparta a [AppStorage.IMPORTED_PLAYLISTS] en vez de borrarse: es un
     * dato del usuario. Si algo falla, el archivo se queda en su sitio y se reintenta en el siguiente
     * arranque.
     */
    suspend fun importLegacyFiles() = withContext(Dispatchers.IO) {
        val files = AppStorage.dir(appContext, AppStorage.PLAYLISTS).listFiles().orEmpty()
            .filter { it.isFile && it.name.endsWith(EXT) }
        for (file in files) {
            val imported = runCatching {
                val filenames = file.readLines(Charsets.UTF_8).map { it.trim() }.filter { it.isNotEmpty() }
                dao.importPlaylist(file.name.removeSuffix(EXT), filenames)
            }.isSuccess
            if (!imported) continue
            val done = AppStorage.dir(appContext, AppStorage.IMPORTED_PLAYLISTS)
            val target = File(done, file.name).takeIf { !it.exists() }
                ?: File(done, "${file.name.removeSuffix(EXT)} ${System.currentTimeMillis()}$EXT")
            // Si se quedara aquí se volvería a importar en cada arranque, y las canciones que el
            // usuario quite de la lista reaparecerían.
            if (!file.renameTo(target)) file.delete()
        }
    }

    /**
     * Rechaza los caracteres que no admite un nombre de archivo. Ya no hay un archivo por lista, pero
     * se mantiene para que las listas se puedan exportar a uno.
     *
     * Público para que la UI valide antes y pueda avisar con un toast.
     */
    fun isValidName(name: String): Boolean = INVALID_NAME_CHARS.none { it in name }

    companion object {
        private const val EXT = ".txt"
        private val INVALID_NAME_CHARS = charArrayOf('/', '\\', ':', '*', '?', '"', '<', '>', '|')

        /** Olvida la "Posición actual" y el historial de una lista que ya no existe. */
        fun forgetPlaybackOf(name: String) {
            PlaylistResumeStore.clear(name)
            PlaylistHistoryStore.clear(name)
        }

        @Volatile
        private var instance: PlaylistRepository? = null

        /** La llama [com.untar.ultimusic.UltiMusicApp], para que el resto de la app pueda pedir la
         *  instancia con [get] sin un [Context]. */
        fun init(context: Context) {
            if (instance != null) return
            synchronized(this) {
                if (instance == null) instance = PlaylistRepository(context.applicationContext)
            }
        }

        /** Suelta la instancia, que se queda con la base de datos del test que la creó. */
        @VisibleForTesting
        internal fun closeForTests() {
            instance = null
        }

        fun get(): PlaylistRepository =
            instance ?: error("PlaylistRepository.init no se ha llamado todavía")
    }
}
