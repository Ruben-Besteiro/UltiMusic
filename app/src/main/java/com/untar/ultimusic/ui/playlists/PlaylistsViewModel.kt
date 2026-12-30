package com.untar.ultimusic.ui.playlists

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.untar.ultimusic.data.libraryrepository.LibraryRepository
import com.untar.ultimusic.data.SortPreferences
import com.untar.ultimusic.data.playlist.PlaylistRepository
import com.untar.ultimusic.model.PlaylistSummary
import com.untar.ultimusic.model.Song
import com.untar.ultimusic.model.LibraryTab
import com.untar.ultimusic.model.SortOption
import com.untar.ultimusic.helpers.text.TextSearch
import com.untar.ultimusic.model.sortedByOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Estado de la pestaña de Listas. Vive en el ámbito de la ACTIVIDAD (`by activityViewModels()`) para
 * que lo compartan la pestaña, la ficha de una lista y los diálogos de "añadir a lista".
 *
 * [PlaylistRepository] reemite solo con cada cambio, así que aquí no hay que refrescar nada a mano:
 * basta cruzar los ids de cada lista con las canciones que se ven ahora mismo.
 */
class PlaylistsViewModel(app: Application) : AndroidViewModel(app) {

    private val repository = PlaylistRepository.get()
    private val library = LibraryRepository.get(app)

    /** Criterio de orden de la pestaña, persistido (ver [SortPreferences]), igual que en
     *  [com.untar.ultimusic.ui.SongsViewModel] y [com.untar.ultimusic.ui.library.LibraryViewModel]. */
    private val _sort = MutableStateFlow(SortPreferences.get(LibraryTab.PLAYLISTS))
    val sort: StateFlow<SortOption> = _sort.asStateFlow()

    /** Resúmenes de todas las listas (nombre, nº de canciones, duración total), ya ordenados. */
    val playlists: StateFlow<List<PlaylistSummary>> =
        combine(repository.playlists, library.songs, _sort) { lists, songs, sort ->
            val byId = songs.associateBy { it.id }
            lists.map { list ->
                val resolved = list.songIds.mapNotNull { byId[it] }
                PlaylistSummary(list.name, resolved.size, resolved.sumOf { it.duration })
            }.sortedByOption(sort)
        }
            .flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun setSort(option: SortOption) {
        _sort.value = option
        SortPreferences.save(LibraryTab.PLAYLISTS, option)
    }

    /** Canciones de UNA lista, en su orden. Vacío si no existe. */
    fun songsOf(name: String): Flow<List<Song>> =
        combine(repository.playlists, library.songs) { lists, songs ->
            val byId = songs.associateBy { it.id }
            lists.firstOrNull { it.name == name }?.songIds.orEmpty().mapNotNull { byId[it] }
        }.distinctUntilChanged().flowOn(Dispatchers.Default)

    /**
     * Canciones que TODAVÍA no están en la lista [name], filtradas por [query] (buscador de
     * [AddSongsToPlaylistDialogFragment]): con la caja de búsqueda vacía salen todas las que le falten.
     * Mismo criterio "sin tildes/mayúsculas" que el resto de buscadores de la app (ver [TextSearch]).
     */
    fun songsNotIn(name: String, query: Flow<String>): Flow<List<Song>> =
        combine(repository.playlists, library.songs, query) { lists, songs, rawQuery ->
            val inPlaylist = lists.firstOrNull { it.name == name }?.songIds.orEmpty().toSet()
            val normalized = TextSearch.normalize(rawQuery)
            songs.filter { it.id !in inPlaylist && TextSearch.contains(it.title, normalized) }
        }.flowOn(Dispatchers.Default)

    // --- Mutaciones ---

    fun create(name: String) = launch { repository.createPlaylist(name) }
    fun rename(oldName: String, newName: String) = launch { repository.renamePlaylist(oldName, newName) }
    fun delete(name: String) = launch { repository.deletePlaylist(name) }

    /** Si la lista no existe, la crea. */
    fun addSongs(name: String, songIds: List<Long>) = launch { repository.addSongs(name, songIds) }
    fun removeSongs(name: String, songIds: List<Long>) = launch { repository.removeSongs(name, songIds) }

    /** [songIds]: solo las que se ven en la ficha; las demás conservan su sitio (ver
     *  [PlaylistRepository.reorder]). */
    fun reorder(name: String, songIds: List<Long>) = launch { repository.reorder(name, songIds) }

    private fun launch(block: suspend () -> Unit) {
        viewModelScope.launch { block() }
    }
}
