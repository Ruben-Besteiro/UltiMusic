package com.untar.ultimusic.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.untar.ultimusic.data.SortPreferences
import com.untar.ultimusic.data.libraryrepository.LibraryRepository
import com.untar.ultimusic.helpers.songs.SongSelection
import com.untar.ultimusic.model.Song
import com.untar.ultimusic.model.LibraryTab
import com.untar.ultimusic.model.SortOption
import com.untar.ultimusic.model.sortedByOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Expone la lista de canciones observando la base de datos (vía [LibraryRepository]). Así las
 * ediciones se ven al instante y los datos sobreviven al cierre de la app. La reconciliación con
 * el filesystem (altas/bajas de archivos) se dispara con [loadIfNeeded]/[reload].
 */
class SongsViewModel(app: Application) : AndroidViewModel(app) {

    private val repository = LibraryRepository.get(app)

    /** Criterio de orden de la pestaña, persistido (ver [SortPreferences]) y aplicado en Kotlin sobre
     *  lo que ya llega ordenado por SQL, porque Room no admite un `ORDER BY` dinámico. Lo cambia
     *  [setSort], que abre [com.untar.ultimusic.ui.sort.SortDialogFragment]. */
    private val _sort = MutableStateFlow(SortPreferences.get(LibraryTab.SONGS))
    val sort: StateFlow<SortOption> = _sort.asStateFlow()

    /** Solo lectura; es lo que exponemos a la UI, ya reordenada. */
    val songs: StateFlow<List<Song>> = combine(repository.songs, _sort) { list, option ->
        list.sortedByOption(option)
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun setSort(option: SortOption) {
        _sort.value = option
        SortPreferences.save(LibraryTab.SONGS, option)
    }

    /** Compartido por TODA la aplicación (ver [LibraryRepository.reconciling]): así se refleja aquí
     *  igual una reconciliación disparada por esta pantalla que una disparada, por ejemplo, al añadir
     *  una carpeta raíz desde Ajustes. */
    val loading: StateFlow<Boolean> =
        repository.reconciling.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    val progress: StateFlow<Int> =
        repository.reconcileProgress.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    /**
     * Ids de las canciones marcadas en la pestaña Canciones (pulsación larga; ver [SongsAdapter] y
     * [SongsFragment]). No vacío = selección múltiple activa, que es lo que [MainActivity] mira
     * para sustituir el ojo de ordenar de la toolbar por un menú de 3 puntos (ver su
     * `setupToolbar`). Vive aquí -no en un estado propio del fragmento- porque `MainActivity` y
     * `SongsFragment` comparten esta MISMA instancia (`by activityViewModels()` / `by viewModels()`
     * de ámbito de actividad), que es justo lo que hace falta para que la toolbar (de la actividad)
     * se entere de lo que pasa en la lista (del fragmento).
     */
    val selection = SongSelection()

    /**
     * Reconciliación en curso, si la hay. `onCreate` y `onResume` llaman a [loadIfNeeded] casi a la
     * vez en el arranque en frío; sin este job, las dos llamadas lanzarían dos escaneos
     * completos en paralelo.
     */
    private var reconcileJob: Job? = null

    /** Reconcilia cada vez que se llama (arranque y cada vuelta a primer plano), salvo si ya hay una en curso. */
    fun loadIfNeeded() {
        if (reconcileJob != null) return
        reload()
    }

    /** Reconcilia siempre (detecta archivos nuevos/borrados). Cancela cualquier reconciliación en curso
     *  pedida desde ESTA pantalla (ver [LibraryRepository.reconcile] sobre por qué cancelar esto no
     *  aborta el escaneo si lo hubiera disparado otra pantalla). */
    fun reload() {
        reconcileJob?.cancel()
        reconcileJob = viewModelScope.launch {
            runCatching { repository.reconcile() }
            // Una sola vez: recupera carátulas cuyo enlace se perdió pero cuyo archivo sigue en images/.
            runCatching { repository.relinkOrphanImages() }
            // Al terminar cada reconciliación, no solo la primera: es la señal más parecida a
            // "abrir la aplicación" que hay, y refreshYouTubeStatsIfDue ya se encarga de no repetir
            // el refresco más de una vez al día por su cuenta.
            repository.refreshYouTubeStatsIfDue()
            reconcileJob = null
        }
    }
}
