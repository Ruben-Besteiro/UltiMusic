package com.untar.ultimusic.helpers.songs

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Estado de selección múltiple por pulsación larga: ids marcados, no vacío = selección activa.
 * Nació en la pestaña Canciones (ver [com.untar.ultimusic.ui.SongsViewModel]) y lo reutiliza
 * cualquier otra lista de canciones de la aplicación (ficha de álbum/artista, ficha de
 * lista/género/etiqueta, cola del iPod) para no repetir la misma máquina de estados en cada
 * ViewModel.
 */
class SongSelection {
    private val _selectedIds = MutableStateFlow<Set<Long>>(emptySet())
    val selectedIds: StateFlow<Set<Long>> = _selectedIds.asStateFlow()

    /** Si hay una selección en marcha. */
    val isActive: Boolean get() = _selectedIds.value.isNotEmpty()

    /** Marca o desmarca un id. El primero que se marca (pulsación larga) empieza la selección, y al
     *  quedarse sin ninguno termina sola. */
    fun toggle(id: Long) {
        _selectedIds.value = _selectedIds.value.toMutableSet().apply {
            if (!add(id)) remove(id)
        }
    }

    fun clear() {
        _selectedIds.value = emptySet()
    }
}
