package com.untar.ultimusic.playback.playbackservice

import com.untar.ultimusic.model.Song
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Las canciones de la cola y cuál de ellas suena. Todo lo que la recoloca deja sonando la misma
 * canción: la vuelve a encontrar por su id, así que no puede haber dos iguales.
 */
class QueueList {

    private val _songs = MutableStateFlow<List<Song>>(emptyList())
    val songs = _songs.asStateFlow()

    private val _index = MutableStateFlow(0)
    val index = _index.asStateFlow()

    val current: Song? get() = _songs.value.getOrNull(_index.value)
    val hasNext: Boolean get() = _index.value < _songs.value.lastIndex
    val hasPrevious: Boolean get() = _index.value > 0

    fun set(songs: List<Song>, index: Int) {
        _songs.value = songs
        _index.value = index
    }

    fun moveTo(index: Int) {
        _index.value = index
    }

    /** Pone [song] al final y pasa a ella. Si ya estaba, se mueve en vez de repetirse. */
    fun appendAndMoveTo(song: Song) {
        _songs.value = _songs.value.filter { it.id != song.id } + song
        _index.value = _songs.value.lastIndex
    }

    /** Pone [added] al final, moviendo las que ya estaban. La que suena no puede venir entre ellas. */
    fun append(added: List<Song>) {
        val ids = added.mapTo(HashSet()) { it.id }
        val others = _songs.value.filter { it.id !in ids }
        // Primero la posición: con las canciones ya cambiadas, [current] sería otra.
        _index.value = positionOfCurrentIn(others)
        _songs.value = others + added
    }

    /** Las mismas canciones en otro orden, o sin algunas (nunca sin la que suena). */
    fun rearrange(songs: List<Song>) {
        val index = positionOfCurrentIn(songs)
        _songs.value = songs
        _index.value = index
    }

    /** Cambia una canción por su versión más reciente. */
    fun replace(fresh: Song) {
        _songs.value = _songs.value.map { if (it.id == fresh.id) fresh else it }
    }

    private fun positionOfCurrentIn(songs: List<Song>): Int {
        val id = current?.id
        return songs.indexOfFirst { it.id == id }.let { if (it >= 0) it else _index.value }
    }
}
