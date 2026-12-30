package com.untar.ultimusic.playback.playbackservice

import com.untar.ultimusic.model.Song
import com.untar.ultimusic.ui.CollectionKind
import com.untar.ultimusic.util.CollectionShuffleStore
import com.untar.ultimusic.util.PlaylistHistoryStore
import com.untar.ultimusic.util.PlaylistResumeStore
import com.untar.ultimusic.util.RepeatMode
import com.untar.ultimusic.util.RepeatModeStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * La cola: qué suena, qué viene después y qué pasa al acabarse. Solo decide canciones; de reproducirlas se
 * encarga quien la crea, a quien se le pide con [load] cada vez que [current] pasa a ser otra (o la misma
 * desde el principio). [load] recibe si tiene que sonar o quedarse en pausa, o null para seguir como esté.
 *
 * Una canción no puede estar dos veces: todo lo que recoloca la cola la busca por su id.
 *
 * [librarySongs] son todas las canciones de la biblioteca, de donde salen las que suenan al azar.
 */
class PlayQueue(
    private val scope: CoroutineScope,
    librarySongs: Flow<List<Song>>,
    private val load: (shouldPlay: Boolean?) -> Unit
) {

    private val list = QueueList()
    val queue = list.songs
    val currentIndex = list.index

    /** La canción a la que le toca sonar. */
    val current: Song? get() = list.current

    /** Si viene de tocar una canción suelta: al acabarse sigue con otras al azar. */
    private val _isLooseQueue = MutableStateFlow(false)
    val isLooseQueue = _isLooseQueue.asStateFlow()

    private val _currentPlaylistName = MutableStateFlow<String?>(null)
    val currentPlaylistName = _currentPlaylistName.asStateFlow()

    private val _currentCollectionKind = MutableStateFlow<CollectionKind?>(null)
    val currentCollectionKind = _currentCollectionKind.asStateFlow()

    private val librarySongsPool = MutableStateFlow<List<Song>>(emptyList())

    private var growing: Growing? = null

    /**
     * Si la cola que crece todavía tiene canciones por sonar al acabarse lo que hay en la cola. La
     * usan el iPod (para avisar de que la cola seguirá sola en vez de decir que se ha acabado) y
     * "siguiente" de la notificación (ver [hasNext]).
     */
    private val _canGrow = MutableStateFlow(false)
    val canGrow = _canGrow.asStateFlow()

    /**
     * Las canciones de un álbum o una lista en su orden de verdad, tal como llegaron a
     * [playCollection]: si su aleatorio se quita a mitad de reproducción, lo que queda por sonar
     * vuelve a este orden (ver [onShuffleChanged]). Null si la cola no es de un álbum ni de una lista.
     */
    private var collectionBase: List<Song>? = null

    private val _currentSongAddedToQueue = MutableSharedFlow<Song>(extraBufferCapacity = 1)
    val currentSongAddedToQueue = _currentSongAddedToQueue.asSharedFlow()

    private val _songsAddedToQueue = MutableSharedFlow<Int>(extraBufferCapacity = 1)
    val songsAddedToQueue = _songsAddedToQueue.asSharedFlow()

    /** Avisa cuando se intenta añadir a la cola sin que suene nada (p. ej. justo tras abrir la app
     *  en frío, antes de tocar una canción): no hay "cola" a la que añadir. */
    private val _cannotAddToEmptyQueue = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val cannotAddToEmptyQueue = _cannotAddToEmptyQueue.asSharedFlow()

    /** La espera a que cargue la biblioteca para seguir con una canción al azar (ver
     *  [continueWithRandomSong]). Se guarda para poder cancelarla si llega otra orden antes. */
    private var randomContinuationJob: Job? = null

    val hasNext: Boolean
        get() = list.hasNext || _isLooseQueue.value || _canGrow.value ||
            (RepeatModeStore.mode.value != RepeatMode.OFF && queue.value.isNotEmpty())

    val hasPrevious: Boolean get() = list.hasPrevious

    init {
        scope.launch {
            librarySongs.collect { librarySongsPool.value = it }
        }
        // Lo que hay en la cola cambia qué puede elegir la cola que crece (no elige nada que ya
        // esté en ella, ver Growing.next), así que [canGrow] se recalcula con cada cambio.
        scope.launch { queue.collect { refreshCanGrow() } }
        // Aleatorio de cada tipo de ficha (ver CollectionShuffleStore): si cambia el del tipo que
        // suena, lo que queda por sonar se recoloca ya.
        for (kind in CollectionKind.entries) {
            scope.launch {
                CollectionShuffleStore.flow(kind).drop(1).collect { onShuffleChanged(kind) }
            }
        }
    }

    // --- Guardar y volver ---

    /** Todo lo que hace falta para dejar la cola igual la próxima vez que se abra la app. */
    class State(
        val songs: List<Song>,
        val index: Int,
        val isLoose: Boolean,
        val playlistName: String?,
        val kind: CollectionKind?,
        val growing: Growing?,
        val collectionBase: List<Song>?
    )

    fun state() = State(
        queue.value, currentIndex.value, _isLooseQueue.value, _currentPlaylistName.value,
        _currentCollectionKind.value, growing, collectionBase
    )

    /** No pide cargar nada: quien la llama sabe además por dónde iba la canción. */
    fun restore(state: State) {
        list.set(state.songs, state.index)
        _isLooseQueue.value = state.isLoose
        _currentPlaylistName.value = state.playlistName
        _currentCollectionKind.value = state.kind
        setGrowing(state.growing)
        collectionBase = state.collectionBase
    }

    /** Cambia una canción por su versión más reciente. */
    fun replace(fresh: Song) = list.replace(fresh)

    /**
     * Apunta que la actual ha pasado a sonar: es la "posición actual"/REANUDAR de una Lista (ver
     * PlaylistResumeStore) y entra en su historial "sin repeticiones" (ver [buildListaQueue]). Solo
     * mientras la cola suena en el contexto de una lista, nunca para géneros, etiquetas ni una cola suelta.
     */
    fun recordPlayed() {
        val name = _currentPlaylistName.value ?: return
        val song = current ?: return
        if (_currentCollectionKind.value != CollectionKind.LISTA) return
        PlaylistResumeStore.setLastSong(name, song.id)
        PlaylistHistoryStore.recordPlayed(name, song.id, queue.value.size)
    }

    // --- Reproducir y editar la cola ---

    fun play(song: Song) {
        setGrowing(null)
        collectionBase = null
        list.set(listOf(song), 0)
        _isLooseQueue.value = true
        _currentPlaylistName.value = null
        _currentCollectionKind.value = null
        load(true)
    }

    /**
     * Reproduce una canción al azar de toda la biblioteca (nunca una de la lista gris, ver
     * [librarySongsPool]), como si el usuario la hubiera tocado directamente en Canciones: cola
     * suelta de una sola canción. La usan el botón de play del mini-reproductor y el del iPod
     * cuando no suena nada todavía (ver [MiniPlayerController]/[IPodDialogFragment]), que en ese
     * estado muestran el icono de aleatorio en vez del de play.
     */
    fun playRandomFromLibrary() {
        val pool = librarySongsPool.value
        if (pool.isNotEmpty()) {
            play(pool.random())
            return
        }
        // Mismo motivo que en [continueWithRandomSong]: el pozo puede no haber cargado todavía, y
        // un botón de play que no hace nada es peor que uno que tarda un instante.
        randomContinuationJob?.cancel()
        randomContinuationJob = scope.launch {
            play(librarySongsPool.first { it.isNotEmpty() }.random())
        }
    }

    fun addToQueue(song: Song) = addToQueue(listOf(song))

    fun addToQueue(songs: List<Song>) {
        if (songs.isEmpty()) return
        if (queue.value.isEmpty()) {
            scope.launch { _cannotAddToEmptyQueue.emit(Unit) }
            return
        }
        val currentId = current?.id
        val currentSongs = songs.filter { it.id == currentId }
        if (currentSongs.isNotEmpty()) {
            scope.launch {
                currentSongs.forEach { _currentSongAddedToQueue.emit(it) }
            }
        }

        val toAppend = songs.filter { it.id != currentId }
        if (toAppend.isEmpty()) return

        // La que suena se queda en su sitio aunque venga entre las añadidas.
        list.append(toAppend)
        scope.launch { _songsAddedToQueue.emit(toAppend.size) }
    }

    /**
     * Aplica el nuevo orden de [newOrder] a la cola tal cual está sonando (arrastrar y soltar una
     * fila en [com.untar.ultimusic.ui.player.IPodQueueAdapter], modo normal del iPod). Mismas
     * canciones que ya había, solo reordenadas: no toca al reproductor en sí (`player` sigue cargado
     * con la misma canción, solo cambia su posición dentro de la lista), pero si el arrastre movió
     * justo la fila que suena, [currentIndex] tiene que seguirla a su nueva posición para no
     * desincronizarse (mismo criterio que [addToQueue] al quitar de en medio una canción repetida).
     */
    fun reorderQueue(newOrder: List<Song>) = list.rearrange(newOrder)

    /**
     * Quita de la cola las canciones marcadas (selección múltiple por pulsación larga en
     * [com.untar.ultimusic.ui.player.IPodQueueAdapter]): nunca la que suena AHORA, aunque esté
     * marcada -no tiene sentido "quitar de la cola" lo que se está reproduciendo en este mismo
     * instante, y hacerlo obligaría además a decidir qué pasa con la reproducción en curso-, así que
     * si [ids] solo contenía esa, la llamada no hace nada. El resto del reindexado es igual que
     * [reorderQueue]: la canción actual siempre se vuelve a encontrar (nunca se quita), solo cambia
     * de posición si alguna de las quitadas iba antes que ella.
     */
    fun removeFromQueue(ids: Set<Long>) {
        val currentId = current?.id
        val newQueue = queue.value.filter { it.id !in ids || it.id == currentId }
        if (newQueue.size != queue.value.size) list.rearrange(newQueue)
    }

    /**
     * Reproduce [collection] empezando por la de [startIndex]. Según de dónde venga:
     * - **Artista, género o etiqueta**: la cola crece de una en una (ver [startGrowing]).
     * - **Lista** (con [playlistName]): la cola entera con el sistema "sin repeticiones" (ver
     *   [buildListaQueue]), barajada si el aleatorio de las listas está puesto.
     * - **Álbum**: la cola entera; con el aleatorio de los álbumes, la tocada primero y el resto
     *   barajado detrás (ver [albumQueue]).
     * - **Sin tipo** (p. ej. resultados del buscador): [collection] tal cual, en [startIndex].
     */
    fun playCollection(
        collection: List<Song>,
        startIndex: Int,
        playlistName: String? = null,
        collectionKind: CollectionKind? = null,
        shouldPlay: Boolean? = true
    ) {
        if (collection.isEmpty() || startIndex !in collection.indices) return
        if (collectionKind != null && collectionKind.grows) {
            startGrowing(collection, startIndex, playlistName, collectionKind, shouldPlay)
            return
        }
        setGrowing(null)
        // También sin tipo: es lo que vuelve a sonar con "repetir todo" (ver [repeatContext]).
        collectionBase = collection
        when {
            collectionKind == CollectionKind.LISTA && playlistName != null ->
                setQueue(buildListaQueue(collection, playlistName, collection[startIndex]))
            collectionKind == CollectionKind.ALBUM -> setQueue(albumQueue(collection, collection[startIndex]))
            else -> list.set(collection, startIndex)
        }
        _isLooseQueue.value = false
        _currentPlaylistName.value = playlistName
        _currentCollectionKind.value = collectionKind
        load(shouldPlay)
    }

    private fun setQueue(queueAndIndex: Pair<List<Song>, Int>) = list.set(queueAndIndex.first, queueAndIndex.second)

    /**
     * Empieza a reproducir la canción [startIndex] de [pool] (las canciones de un artista, un género
     * o una etiqueta, en el orden del ojo de su ficha) con una cola que se va alargando sola de una
     * en una (ver [growAndAdvance]): sin repetir ninguna y parando al acabarse.
     */
    private fun startGrowing(
        pool: List<Song>,
        startIndex: Int,
        key: String?,
        kind: CollectionKind,
        shouldPlay: Boolean?
    ) {
        val start = pool[startIndex]
        collectionBase = null
        setGrowing(Growing(kind = kind, pool = pool, used = setOf(start.id), cursor = startIndex))
        list.set(listOf(start), 0)
        _isLooseQueue.value = false
        _currentPlaylistName.value = key
        _currentCollectionKind.value = kind
        load(shouldPlay)
    }

    /** Fija [growing] y recalcula [canGrow] a la vez, para que nunca se desincronicen. */
    private fun setGrowing(g: Growing?) {
        growing = g
        refreshCanGrow()
    }

    private fun refreshCanGrow() {
        _canGrow.value = growing?.next(queue.value, peek = true) != null
    }

    /**
     * Al acabarse la cola de un artista/género/etiqueta: elige la siguiente (ver [Growing.next]),
     * la añade al final y la pone a sonar. Se elige justo en ese momento y no antes, a propósito: si
     * hubiera ya una elegida esperando al final de la cola, lo que el usuario añadiera con "Añadir a
     * cola" quedaría detrás de ella en vez de justo después de la actual. Devuelve false si ya no
     * quedan canciones sin sonar (la cola se acaba ahí).
     */
    private fun growAndAdvance(): Boolean {
        val g = growing ?: return false
        val (index, song) = g.next(queue.value) ?: return false
        setGrowing(g.copy(used = g.used + song.id, cursor = index))
        list.appendAndMoveTo(freshCopy(song))
        load(null)
        return true
    }

    /**
     * La versión más reciente de [song] que haya en la biblioteca: [Growing.pool] es una foto de
     * cuando se tocó la ficha, y si la canción se ha editado desde entonces, lo editado es lo que
     * tiene que salir al entrar en la cola.
     */
    private fun freshCopy(song: Song): Song =
        librarySongsPool.value.firstOrNull { it.id == song.id } ?: song

    /**
     * Ha cambiado el aleatorio de [kind] (ver [CollectionShuffleStore]). Si lo que suena no es de
     * ese tipo, no se toca nada: se notará la próxima vez que se reproduzca desde una ficha de ese
     * tipo. Si lo es, se recoloca lo que queda por sonar sin cortar la canción actual:
     * - Artista/género/etiqueta: nada que recolocar (la siguiente aún no está elegida, ver
     *   [growAndAdvance]); solo puede cambiar si quedan canciones por sonar, ver [canGrow].
     * - Lista: se reconstruye con [buildListaQueue], igual que al tocar una canción.
     * - Álbum: lo que ya ha sonado se queda; lo que falta se baraja, o vuelve al orden del álbum.
     */
    private fun onShuffleChanged(kind: CollectionKind) {
        if (_currentCollectionKind.value != kind) return
        val current = current ?: return
        when (kind) {
            CollectionKind.ARTIST, CollectionKind.GENRE, CollectionKind.TAG, CollectionKind.SONGS -> refreshCanGrow()
            CollectionKind.LISTA -> {
                val name = _currentPlaylistName.value ?: return
                reorderActiveListaQueue(name, collectionBase ?: return)
            }
            CollectionKind.ALBUM -> {
                val base = collectionBase ?: return
                if (base.none { it.id == current.id }) return
                if (CollectionShuffleStore.isOn(kind)) {
                    val played = queue.value.take(currentIndex.value + 1)
                    val playedIds = played.mapTo(HashSet()) { it.id }
                    list.rearrange(played + base.filter { it.id !in playedIds }.shuffled())
                } else {
                    list.rearrange(base)
                }
            }
        }
    }

    /**
     * Vacía del todo el historial "sin repeticiones" de [playlistName] (botón de reinicio de la
     * ficha, ver [PlaylistHistoryStore.clear]). Si esa Lista es la que está sonando ahora mismo, las
     * canciones que acaban de dejar de estar "ya sonadas" vuelven a estar disponibles de inmediato
     * -se reordena lo que queda por sonar sin cortar la canción actual, mismo criterio que
     * [onShuffleChanged]-, en vez de esperar a que se toque una canción nueva para que se note.
     */
    fun resetListaHistory(playlistName: String, songs: List<Song>) {
        PlaylistHistoryStore.clear(playlistName)
        reorderActiveListaQueue(playlistName, songs)
    }

    /**
     * Si [playlistName] es la Lista que está sonando ahora mismo, reconstruye la cola con
     * [buildListaQueue] sin interrumpir la canción actual -la usan [onShuffleChanged] y
     * [resetListaHistory], que tocan justo lo que [buildListaQueue] lee (el modo de barajado y el
     * historial) y necesitan que se note al instante si esa Lista ya está sonando-. Si no es la que
     * suena, no hace nada: el cambio se aplicará solo por su cuenta la próxima vez que se toque una
     * canción de [playlistName] (ver [playCollection]).
     */
    private fun reorderActiveListaQueue(playlistName: String, songs: List<Song>) {
        if (_currentCollectionKind.value != CollectionKind.LISTA || _currentPlaylistName.value != playlistName) return
        val current = current ?: return
        if (songs.none { it.id == current.id }) return
        setQueue(buildListaQueue(songs, playlistName, current))
    }

    fun next() {
        if (list.hasNext) {
            list.moveTo(currentIndex.value + 1)
            load(null)
        } else if (_isLooseQueue.value) {
            continueWithRandomSong()
        } else if (!growAndAdvance()) {
            // Artista/género/etiqueta/Canciones elige la siguiente ahora; si ya no queda ninguna (o
            // la cola es fija, como la de un álbum), se acaba: se para, o vuelve a empezar.
            repeatContext()
        }
    }

    /**
     * "Repetir todo" (ver [RepeatModeStore]) al acabarse la cola: se borra y vuelve a empezar desde
     * la PRIMERA canción de lo que sonaba (no desde la que se tocó), igual que Spotify. Con el
     * aleatorio de ese tipo puesto, empieza por una al azar y se vuelve a barajar. En una lista se
     * vacía también su historial "sin repeticiones", para que la vuelta empiece de cero. Lo añadido
     * a mano con "Añadir a cola" se pierde con la cola. Sin "repetir todo" no hace nada (se para).
     */
    private fun repeatContext() {
        if (RepeatModeStore.mode.value != RepeatMode.ALL) return
        val kind = _currentCollectionKind.value
        val name = _currentPlaylistName.value
        val shuffle = kind != null && CollectionShuffleStore.isOn(kind)
        val g = growing
        val base = (g?.pool ?: collectionBase ?: queue.value).map(::freshCopy)
        if (base.isEmpty()) return
        val start = if (shuffle) base.indices.random() else 0
        if (g != null) {
            startGrowing(base, start, name, g.kind, shouldPlay = null)
            return
        }
        if (kind == CollectionKind.LISTA && name != null) PlaylistHistoryStore.clear(name)
        playCollection(base, start, name, kind, shouldPlay = null)
    }

    /**
     * Alarga la cola suelta (la de tocar una canción en la pestaña Canciones) con una canción al
     * azar de toda la biblioteca y la reproduce. Los géneros ya no pasan por aquí: crecen con su
     * propio sistema (ver [startGrowing]).
     *
     * [librarySongsPool] lo rellena un `Flow` de Room que se empieza a recoger al crear esta clase, así
     * que en un Service **recién creado** —el que revive `MainActivity.onResume` al volver de
     * segundo plano— puede estar todavía vacío. Antes eso era un `return` a secas: la cola se
     * acababa, el "siguiente" no hacía nada y no había forma de enterarse. Ahora se espera a la
     * primera lista de verdad y se sigue donde se había quedado.
     */
    private fun continueWithRandomSong() {
        val pool = librarySongsPool.value
        if (pool.isNotEmpty()) {
            appendRandomSong(pool)
            return
        }
        randomContinuationJob?.cancel()
        randomContinuationJob = scope.launch {
            appendRandomSong(librarySongsPool.first { it.isNotEmpty() })
        }
    }

    private fun appendRandomSong(pool: List<Song>) {
        val previousId = current?.id
        val candidates = pool.filter { it.id != previousId }.ifEmpty { pool }
        // Si ya había sonado, se mueve al final en vez de repetirse (como en [addToQueue]): todo lo que
        // recoloca la cola encuentra las canciones por su id, así que no puede haber dos iguales.
        list.appendAndMoveTo(candidates.random())
        load(null)
    }

    fun jumpTo(d: Int, shouldPlay: Boolean? = null) {
        if (d !in queue.value.indices || d == currentIndex.value) return
        list.moveTo(d)
        load(shouldPlay)
    }

    /**
     * Tocar directamente una fila de [com.untar.ultimusic.ui.player.IPodQueueAdapter] (a diferencia
     * de [jumpTo], que también usan "anterior" para moverse una posición cada vez
     * -esas nunca deben reordenar nada, solo seguir la cola tal cual está-, aquí el usuario puede
     * elegir CUALQUIER fila a mano).
     *
     * Para una Lista, si la fila tocada en [position] ya sonó esta vuelta (está en el historial de
     * [PlaylistHistoryStore]), se respeta la elección reconstruyendo la cola con [buildListaQueue] en
     * vez de solo mover el índice: la canción elegida pasa a sonar y la que sonaba justo antes queda
     * pegada detrás (posición -1), sin duplicarse en el historial al volver a sonar (ver
     * [PlaylistHistoryStore.recordPlayed], que se dispara desde [recordPlayed]). Si la fila tocada NO
     * había sonado (próxima normal, incluida una que el usuario haya arrastrado a mano dentro de la
     * cola) o el contexto no es una Lista, se comporta exactamente como [jumpTo]: no se toca el orden
     * del resto de la cola, para no destruir un reordenado manual.
     */
    fun selectFromQueue(position: Int) {
        val queue = queue.value
        if (position !in queue.indices) return
        val playlistName = _currentPlaylistName.value
        if (_currentCollectionKind.value == CollectionKind.LISTA && playlistName != null) {
            val tapped = queue[position]
            if (tapped.id in PlaylistHistoryStore.getHistory(playlistName)) {
                setQueue(buildListaQueue(queue, playlistName, tapped))
                load(true)
                return
            }
        }
        jumpTo(position, shouldPlay = true)
    }
}
