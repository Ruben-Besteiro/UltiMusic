package com.untar.ultimusic.playback.playbackservice

import com.untar.ultimusic.model.Song
import com.untar.ultimusic.ui.CollectionKind
import com.untar.ultimusic.util.CollectionShuffleStore

/**
 * Cola que CRECE de una en una: la de un artista, un género o una etiqueta (ver [PlayQueue]).
 * En vez de meter todas sus canciones de golpe, la cola empieza con la tocada y, cada vez que
 * se acaba, se elige la siguiente en ese momento (ver [next]). Nunca se repite ninguna,
 * y cuando se acaban la cola se para.
 *
 * @property kind de qué tipo de ficha viene (decide qué aleatorio mira, ver [CollectionShuffleStore]).
 * @property pool todas sus canciones, en el orden del ojo de la ficha en el momento de tocarla.
 * @property used las que ya han entrado en la cola en esta sesión (la tocada incluida).
 * @property cursor posición en [pool] de la última que entró: sin aleatorio se sigue desde ahí.
 */
data class Growing(
    val kind: CollectionKind,
    val pool: List<Song>,
    val used: Set<Long>,
    val cursor: Int
) {

    /**
     * La próxima canción que aún no ha sonado, con su posición en [pool]: al azar
     * con el aleatorio de su tipo puesto; si no, la primera que venga DESPUÉS de [cursor] en
     * el orden del ojo. Sin aleatorio nunca se vuelve atrás: si se tocó la 5 de 20, suenan de la 5
     * a la 20 y ahí se acaba. Null si no queda ninguna.
     *
     * Tampoco elige ninguna que ya esté en [queue] (p. ej. añadida a mano): sonaría dos veces.
     * Con [peek] solo se pregunta si queda alguna (ver [PlayQueue.canGrow]): devuelve la primera sin sortear.
     */
    fun next(queue: List<Song>, peek: Boolean = false): Pair<Int, Song>? {
        val inQueue = queue.mapTo(HashSet()) { it.id }
        val shuffle = CollectionShuffleStore.isOn(kind)
        val candidates = pool.withIndex().filter { (index, song) ->
            song.id !in used && song.id !in inQueue && (shuffle || index > cursor)
        }
        if (candidates.isEmpty()) return null
        val chosen = if (shuffle && !peek) candidates.random() else candidates.first()
        return chosen.index to chosen.value
    }
}
