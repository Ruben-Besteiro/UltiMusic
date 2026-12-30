package com.untar.ultimusic.ui.common

import com.untar.ultimusic.model.Song
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update

/**
 * Lo marcado en una lista de canciones con buscador (ver [AddSongsDialogFragment]). [songs] da las
 * canciones que se pueden marcar, filtradas por el texto que recibe.
 */
class SongChecklist(private val songs: (query: Flow<String>) -> Flow<List<Song>>) {

    private val query = MutableStateFlow("")
    private val _checked = MutableStateFlow<Set<Long>>(emptySet())
    val checked: StateFlow<Set<Long>> = _checked.asStateFlow()

    /** Las canciones que se ven con lo que hay escrito en el buscador. */
    val shown: Flow<List<Song>> = songs(query)

    fun search(text: String) {
        query.value = text
    }

    fun toggle(songId: Long) = _checked.update { if (songId in it) it - songId else it + songId }

    /** Lo marcado, en el orden de la lista. Se busca entre TODAS las canciones y no entre las que se ven:
     *  se puede marcar una, buscar otra cosa y marcar más. */
    suspend fun selection(): List<Long> {
        val ids = checked.value
        return songs(flowOf("")).first().map { it.id }.filter { it in ids }
    }
}
