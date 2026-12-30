package com.untar.ultimusic.playback.playbackservice

import android.content.Context
import com.untar.ultimusic.data.libraryrepository.LibraryRepository
import com.untar.ultimusic.model.Song
import com.untar.ultimusic.ui.CollectionKind

/** Recuerda la cola y por dónde iba la canción de una vez que se abre la app a la siguiente. */
class PlaybackStateStore(context: Context, private val library: LibraryRepository) {

    private val prefs = context.getSharedPreferences("playback_state", Context.MODE_PRIVATE)

    class Saved(val queue: PlayQueue.State, val positionMs: Long)

    fun clear() = prefs.edit().clear().apply()

    /** Solo se guardan los ids: al volver, las canciones se leen de la base de datos, ya al día. */
    fun save(state: PlayQueue.State, positionMs: Long) {
        val currentId = state.songs.getOrNull(state.index)?.id ?: return
        val growing = state.growing
        prefs.edit()
            .putString(KEY_QUEUE, state.songs.ids())
            .putLong(KEY_CURRENT_SONG_ID, currentId)
            .putLong(KEY_POSITION_MS, positionMs)
            .putString(KEY_PLAYLIST_NAME, state.playlistName)
            .putString(KEY_COLLECTION_KIND, state.kind?.name)
            .putBoolean(KEY_RANDOM_CONTINUATION, state.isLoose)
            // La cola que crece (ver [Growing]): sin esto, al volver a abrir la aplicación la
            // cola de un artista se quedaría en lo que ya había y no seguiría alargándose.
            .putString(KEY_GROWING_POOL, growing?.pool?.ids())
            .putString(KEY_GROWING_USED, growing?.used?.joinToString(","))
            .putInt(KEY_GROWING_CURSOR, growing?.cursor ?: -1)
            .putString(KEY_COLLECTION_BASE, state.collectionBase?.ids())
            .apply()
    }

    val isEmpty: Boolean get() = prefs.getString(KEY_QUEUE, null).isNullOrEmpty()

    /** Lo guardado, sin las canciones que ya no se pueden reproducir; null si no queda ninguna. */
    suspend fun load(): Saved? {
        val currentId = prefs.getLong(KEY_CURRENT_SONG_ID, -1L)
        val positionMs = prefs.getLong(KEY_POSITION_MS, 0L)
        val playlistName = prefs.getString(KEY_PLAYLIST_NAME, null)
        val kind = prefs.getString(KEY_COLLECTION_KIND, null)?.let { runCatching { CollectionKind.valueOf(it) }.getOrNull() }
        val isLoose = prefs.getBoolean(KEY_RANDOM_CONTINUATION, false)
        val poolIds = ids(KEY_GROWING_POOL)
        val used = ids(KEY_GROWING_USED).toSet()
        val cursor = prefs.getInt(KEY_GROWING_CURSOR, -1)
        val baseIds = ids(KEY_COLLECTION_BASE)

        // Sin repetidas: las versiones anteriores podían guardarlas (ver [PlayQueue]).
        val songs = playable(ids(KEY_QUEUE).asReversed().distinct().asReversed())
        if (songs.isEmpty()) return null
        val pool = playable(poolIds)
        val base = playable(baseIds)
        return Saved(
            PlayQueue.State(
                songs = songs,
                index = songs.indexOfFirst { it.id == currentId }.coerceAtLeast(0),
                isLoose = isLoose,
                playlistName = playlistName,
                kind = kind,
                growing = if (kind != null && kind.grows && pool.isNotEmpty()) {
                    Growing(kind, pool, used, cursor)
                } else {
                    null
                },
                collectionBase = base.takeIf { it.isNotEmpty() && kind?.grows != true && !isLoose }
            ),
            positionMs
        )
    }

    /** Solo lo reproducible, igual que la lista de Canciones: nada que no se pueda abrir. */
    private suspend fun playable(ids: List<Long>): List<Song> = library.playableOnly(library.songsByIds(ids))

    private fun ids(key: String): List<Long> = prefs.getString(key, null)?.split(",")?.mapNotNull { it.toLongOrNull() }.orEmpty()

    private fun List<Song>.ids() = joinToString(",") { it.id.toString() }

    private companion object {
        // No se pueden cambiar: son los que ya hay guardados en los móviles.
        const val KEY_QUEUE = "queue_ids"
        const val KEY_CURRENT_SONG_ID = "current_song_id"
        const val KEY_POSITION_MS = "position_ms"
        const val KEY_PLAYLIST_NAME = "playlist_name"
        const val KEY_COLLECTION_KIND = "collection_kind"
        const val KEY_RANDOM_CONTINUATION = "random_continuation"
        const val KEY_GROWING_POOL = "growing_pool"
        const val KEY_GROWING_USED = "growing_used"
        const val KEY_GROWING_CURSOR = "growing_cursor"
        const val KEY_COLLECTION_BASE = "collection_base"
    }
}
