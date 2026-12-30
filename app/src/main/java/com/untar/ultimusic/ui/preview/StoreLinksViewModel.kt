package com.untar.ultimusic.ui.preview

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.untar.ultimusic.services.deezer.DeezerApi
import com.untar.ultimusic.services.musicbrainz.MusicBrainzApi
import com.untar.ultimusic.helpers.views.LoadingState
import com.untar.ultimusic.model.StoreLink
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Busca las tiendas de descarga de una canción para [StoreLinksDialogFragment]: pide su ISRC a
 * Deezer (identifica la grabación exacta, ver [DeezerApi.isrcOf]) y con él consulta los enlaces de
 * MusicBrainz (ver [MusicBrainzApi.downloadStores]). Si Deezer no da el ISRC, o falla, se sigue
 * igualmente con título+artista.
 */
class StoreLinksViewModel : ViewModel() {

    private class Query(val title: String, val artist: String, val deezerTrackId: Long)

    private val _state = MutableStateFlow<LoadingState<List<StoreLink>>>(LoadingState.Loading)
    val state: StateFlow<LoadingState<List<StoreLink>>> = _state.asStateFlow()

    private var query: Query? = null

    /** Lanza la búsqueda la PRIMERA vez; si el sistema recrea el diálogo (al girar la pantalla) y
     * vuelve a llamar, no la repite — mismo guard que `MetadataSuggestionsViewModel.search`. */
    fun load(title: String, artist: String, deezerTrackId: Long) {
        if (query != null) return
        query = Query(title, artist, deezerTrackId)
        run()
    }

    fun retry() = run()

    private fun run() {
        val q = query ?: return
        viewModelScope.launch {
            _state.value = LoadingState.Loading
            _state.value = LoadingState.ofList(runCatching {
                val isrc = runCatching { DeezerApi.isrcOf(q.deezerTrackId) }.getOrNull()
                MusicBrainzApi.downloadStores(q.title, q.artist, isrc)
            })
        }
    }
}
