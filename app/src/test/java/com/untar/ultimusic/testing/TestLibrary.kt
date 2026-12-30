package com.untar.ultimusic.testing

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.untar.ultimusic.data.db.librarydao.LibraryDao
import com.untar.ultimusic.data.db.UltiMusicDatabase
import com.untar.ultimusic.data.db.entities.SongEntity
import com.untar.ultimusic.data.scan.ScannedSong
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.rules.ExternalResource

/** Cuerpo de un test que llama a funciones `suspend`. Devuelve Unit porque JUnit no admite otra cosa. */
fun dbTest(block: suspend () -> Unit) = runBlocking { block() }

/**
 * Una fonoteca de mentira sobre la base de datos DE VERDAD de la app (Room, con sus migraciones y sus
 * claves foráneas). Cada test empieza con ella vacía.
 *
 * [disk] hace de carpetas de música: se cambia con [put], [move] y [remove], y [scan] escanea igual
 * que `LibraryRepository.reconcile`. Así un test cuenta lo que hace el usuario con sus archivos y
 * comprueba lo que queda en la app.
 */
class TestLibrary : ExternalResource() {

    val context: Context get() = ApplicationProvider.getApplicationContext()
    val dao: LibraryDao get() = UltiMusicDatabase.get(context).libraryDao()

    /** Archivos que hay ahora mismo, por ruta. */
    val disk = LinkedHashMap<String, ScannedSong>()

    // La instancia de la BD es estática y sobrevive de un test a otro; los archivos, no.
    override fun before() = UltiMusicDatabase.closeForTests()
    override fun after() = UltiMusicDatabase.closeForTests()

    /** Cierra y vuelve a abrir la app. */
    fun restartApp() = UltiMusicDatabase.closeForTests()

    /** Deja un archivo en [path]. Sin decir nada más, su duración y su tamaño son únicos. */
    fun put(
        path: String,
        title: String = path.substringAfterLast('/').substringBeforeLast('.'),
        artist: String? = "Artista",
        album: String? = null,
        duration: Long = 100_000L + ++uniqueCounter,
        size: Long = 5_000_000L + ++uniqueCounter
    ) {
        disk[path] = ScannedSong(
            filePath = path, title = title, artist = artist, albumArtist = null, album = album,
            genres = emptyList(), year = null, duration = duration, producer = null, trackNumber = null,
            discNumber = null, size = size
        )
    }

    private var uniqueCounter = 0L

    /** Mueve o renombra un archivo; [change] simula que otra app además lo ha modificado. */
    fun move(from: String, to: String, change: (ScannedSong) -> ScannedSong = { it }) {
        disk[to] = change(disk.remove(from) ?: error("No hay ningún archivo en $from")).copy(filePath = to)
    }

    fun remove(path: String): ScannedSong = disk.remove(path) ?: error("No hay ningún archivo en $path")

    /** Escanea. [unreadable]: carpetas que ahora no se pueden leer; sus archivos no se ven. */
    suspend fun scan(vararg unreadable: String) {
        val visible = disk.filterKeys { path -> unreadable.none { path.startsWith("$it/") } }
        val known = dao.allSongPaths().toSet()
        dao.reconcile(
            newSongs = visible.values.filter { it.filePath !in known },
            currentPaths = visible.keys,
            currentSizes = visible.mapValues { it.value.size },
            unreadablePrefixes = unreadable.toList()
        )
    }

    // --- Lo que ve el usuario ---

    /** Todas las filas, también las que no se ven. */
    suspend fun songs(): List<SongEntity> = dao.allSongEntities()

    suspend fun song(path: String): SongEntity =
        songs().singleOrNull { it.filePath == path } ?: error("$path no está en ${songs().map { it.filePath }}")

    suspend fun id(path: String): Long = song(path).id

    suspend fun visiblePaths(): Set<String> = dao.observeSongs().first().mapTo(HashSet()) { it.song.filePath }

    /** Canciones de una lista, por ruta y en orden; null si la lista no existe. */
    suspend fun playlist(name: String): List<String>? {
        val rows = dao.observePlaylistRows().first().filter { it.name == name }
        if (rows.isEmpty()) return null
        val paths = songs().associate { it.id to it.filePath }
        return rows.mapNotNull { it.songId }.map { paths.getValue(it) }
    }

    suspend fun addToPlaylist(name: String, vararg paths: String) = dao.addToPlaylist(name, paths.map { id(it) })

    /** Edita la canción como lo haría el editor de metadatos. */
    suspend fun edit(path: String, title: String) =
        dao.saveSongEdits(song(path).copy(title = title, lyrics = "letra de $title"), listOf("Artista editado"), emptyList(), emptyList())

    /** Hace que las canciones perdidas lleven [days] días así. */
    suspend fun ageMissingSongs(days: Long) {
        val since = System.currentTimeMillis() - days * 24 * 60 * 60 * 1000
        UltiMusicDatabase.get(context).openHelper.writableDatabase
            .execSQL("UPDATE songs SET missingSince = $since WHERE missingSince > 0")
    }
}
