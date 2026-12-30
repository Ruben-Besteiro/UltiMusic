package com.untar.ultimusic.playback.playbackservice

import com.untar.ultimusic.model.Song
import com.untar.ultimusic.ui.CollectionKind
import com.untar.ultimusic.util.CollectionShuffleStore
import com.untar.ultimusic.util.PlaylistHistoryStore

/**
 * La cola de un álbum que empieza por [current]: el álbum en su orden (con [current] en su
 * sitio, así que las de antes quedan detrás en la cola por si se le da a "anterior"), o, con el
 * aleatorio de los álbumes puesto, [current] primero y todas las demás barajadas detrás.
 * Devuelve la cola y la posición de [current] en ella.
 */
internal fun albumQueue(base: List<Song>, current: Song): Pair<List<Song>, Int> =
    if (CollectionShuffleStore.isOn(CollectionKind.ALBUM)) {
        (listOf(current) + base.filter { it.id != current.id }.shuffled()) to 0
    } else {
        base to base.indexOfFirst { it.id == current.id }.coerceAtLeast(0)
    }

/**
 * Construye la cola de una Lista con su sistema "sin repeticiones" (ver el botón de barajar de
 * `CollectionDetailDialogFragment`): las canciones de [songs] que ya sonaron esta vuelta -según
 * el historial persistido de [playlistName] ([PlaylistHistoryStore])- se colocan ANTES de
 * [current], en el mismo orden en que sonaron -así la última en sonar queda pegada justo delante,
 * en la posición -1, tanto si [current] nunca había sonado como si el usuario está reeligiendo a
 * mano una que ya sonó (ver [PlayQueue.selectFromQueue])-; las que faltan por sonar van detrás, en el orden base de
 * la lista: el orden normal de [songs] (el propio de la lista, manual/de archivo) si el
 * aleatorio de las Listas ([CollectionShuffleStore], uno para todas) está desactivado, recién
 * barajado si está activado.
 *
 * No graba nada en el historial -eso lo hace únicamente [PlayQueue.recordPlayed], el único punto por el que
 * pasa cualquier cambio de canción actual-, así que es segura de llamar tanto para arrancar una
 * vuelta nueva como para solo reordenar lo que queda por sonar sin interrumpir lo que ya suena
 * (ver [PlayQueue]).
 *
 * Devuelve la cola construida junto con el índice de [current] dentro de ella.
 */
internal fun buildListaQueue(songs: List<Song>, playlistName: String, current: Song): Pair<List<Song>, Int> {
    // [songs] ya llega en el orden normal de la lista (manual/de archivo, ver PlaylistRepository)
    // -no hay que ordenarlo aparte-, así que el único caso que toca tocarlo es el barajado.
    val base = if (CollectionShuffleStore.isOn(CollectionKind.LISTA)) songs.shuffled() else songs
    val byId = base.associateBy { it.id }
    val historyIds = PlaylistHistoryStore.getHistory(playlistName)
    val already = historyIds.mapNotNull { id -> if (id != current.id) byId[id] else null }
    val historySet = historyIds.toSet()
    val upcoming = base.filter { it.id != current.id && it.id !in historySet }
    return (already + current + upcoming) to already.size
}
