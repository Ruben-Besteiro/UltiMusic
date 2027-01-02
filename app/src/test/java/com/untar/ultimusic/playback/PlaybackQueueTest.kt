package com.untar.ultimusic.playback

import com.untar.ultimusic.data.CollectionShuffleStore
import com.untar.ultimusic.data.LyricsAutoFetcher
import com.untar.ultimusic.data.PlaylistHistoryStore
import com.untar.ultimusic.data.PlaylistResumeStore
import com.untar.ultimusic.data.RepeatMode
import com.untar.ultimusic.data.RepeatModeStore
import com.untar.ultimusic.model.Song
import com.untar.ultimusic.testing.FakeInternet
import com.untar.ultimusic.testing.TestApp
import com.untar.ultimusic.testing.TestPlayer
import com.untar.ultimusic.testing.dbTest
import com.untar.ultimusic.testing.waitUntil
import com.untar.ultimusic.ui.CollectionKind
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Qué canción toca después de cada orden, con el servicio de verdad y a través de lo mismo que usan las
 * pantallas ([com.untar.ultimusic.ui.PlayerViewModel]). Las canciones se llaman a, b, c, d y e.
 */
@RunWith(RobolectricTestRunner::class)
class PlaybackQueueTest {

    @get:Rule val app = TestApp()
    @get:Rule val internet = FakeInternet()

    private lateinit var player: TestPlayer
    private lateinit var songs: List<Song>

    @Before
    fun setUp() = dbTest {
        val names = listOf("a", "b", "c", "d", "e")
        names.forEach { app.storage.put("Music/$it.mp3", title = it, content = TestPlayer.LONG_SONG) }
        app.scan()
        // Con la búsqueda de letra hecha, para que no salga a buscarla al sonar.
        names.forEach { app.repository.setLyricsSearchedAt(app.song("Music/$it.mp3").id, LyricsAutoFetcher.SEARCH_DISABLED) }
        songs = names.map { app.song("Music/$it.mp3") }
        PlaylistHistoryStore.clear("Mi lista") // las preferencias duran de un test a otro
        player = TestPlayer(app.context).apply { start() }
    }

    @After
    fun tearDown() = player.stop()

    private fun song(title: String) = songs.first { it.title == title }
    private fun songs(titles: String) = titles.map { song(it.toString()) }

    private fun play(titles: String, start: String, kind: CollectionKind? = null, name: String? = null) {
        val list = songs(titles)
        player.does { playCollection(list, list.indexOf(song(start)), name, kind) }
    }

    /** La cola con la que suena entre corchetes: `ab[c]d`. */
    private fun assertQueue(expected: String) = assertEquals(expected, player.queue())

    private fun next() = player.does { skipToNext() }
    private fun shuffle(kind: CollectionKind, on: Boolean) {
        CollectionShuffleStore.set(kind, on)
        player.settle()
    }

    private fun previous() = player.does { skipToPrevious() }

    // --- Avanzar y retroceder ---

    @Test
    fun `siguiente y anterior recorren la cola y se paran en los extremos`() {
        play("abc", "b")
        assertQueue("a[b]c")
        next()
        assertQueue("ab[c]")
        next()
        assertQueue("ab[c]")
        repeat(3) { previous() }
        assertQueue("[a]bc")
    }

    @Test
    fun `pasados unos segundos, anterior vuelve a empezar la cancion`() {
        play("abc", "b")
        player.seek(0.5f)
        previous()
        assertQueue("a[b]c")
        assertEquals(0L, player.view.currentPositionMs())
        previous()
        assertQueue("[a]bc")
    }

    @Test
    fun `al acabarse una cancion suena la siguiente`() {
        play("abc", "a")
        player.finishSong()
        assertQueue("a[b]c")
        player.waitForSound()
    }

    @Test
    fun `en pausa, pasar de cancion no la pone a sonar`() {
        play("abc", "a")
        player.waitForSound()
        player.does { togglePlayPause() }
        next()
        assertQueue("a[b]c")
        assertFalse(player.view.isPlaying.value)
        player.does { selectFromQueue(2) }
        player.waitForSound()
    }

    // --- Repetir ---

    @Test
    fun `repetir todo vuelve a la primera aunque se empezara por otra`() {
        RepeatModeStore.set(RepeatMode.ALL)
        play("abc", "c", CollectionKind.ALBUM)
        next()
        assertQueue("[a]bc")
    }

    @Test
    fun `repetir una la repite al acabarse y pasar a mano sale de ella`() {
        RepeatModeStore.set(RepeatMode.ONE)
        play("abc", "a")
        player.finishSong()
        assertQueue("[a]bc")
        next()
        assertQueue("a[b]c")
        assertEquals(RepeatMode.ALL, RepeatModeStore.mode.value)
    }

    // --- Colas que crecen: artista, género, etiqueta y Canciones ---

    @Test
    fun `la cola de un artista crece de una en una en su orden y se para al final`() {
        play("abcd", "b", CollectionKind.ARTIST, "x")
        assertQueue("[b]")
        assertTrue(player.view.canGrow.value)
        next()
        next()
        assertQueue("bc[d]")
        assertFalse(player.view.canGrow.value)
        next()
        assertQueue("bc[d]")
    }

    @Test
    fun `con aleatorio, la cola que crece suena entera sin repetir`() {
        CollectionShuffleStore.set(CollectionKind.GENRE, true)
        play("abcde", "c", CollectionKind.GENRE, "x")
        repeat(4) { next() }
        assertEquals("abcde", player.titles().toList().sorted().joinToString(""))
        assertTrue(player.titles().startsWith("c"))
        assertFalse(player.view.canGrow.value)
    }

    @Test
    fun `lo añadido a mano suena antes que lo que crece y no se repite`() {
        play("abcd", "a", CollectionKind.SONGS)
        player.does { addToQueue(song("c")) }
        next()
        assertQueue("a[c]")
        next()
        next()
        assertQueue("acb[d]")
    }

    @Test
    fun `una cancion editada entra en la cola que crece ya editada`() = dbTest {
        play("abc", "a", CollectionKind.ARTIST, "x")
        app.repository.setVideoOffsetMs(song("b"), 700)
        // El aviso de la biblioteca llega en segundo plano.
        waitUntil { kotlinx.coroutines.runBlocking { app.song("Music/b.mp3").videoOffsetMs == 700L } }
        player.settle()
        next()
        assertQueue("a[b]")
        assertEquals(700L, player.view.currentSong.value?.videoOffsetMs)
    }

    @Test
    fun `repetir todo vacia la cola que ha crecido y empieza de nuevo`() {
        RepeatModeStore.set(RepeatMode.ALL)
        play("abc", "b", CollectionKind.TAG, "x")
        next()
        next()
        assertQueue("[a]")
    }

    // --- Álbumes ---

    @Test
    fun `el aleatorio de un album deja la tocada primero`() {
        CollectionShuffleStore.set(CollectionKind.ALBUM, true)
        play("abcde", "c", CollectionKind.ALBUM)
        assertTrue(player.queue().startsWith("[c]"))
        assertEquals("abcde", player.titles().toList().sorted().joinToString(""))
    }

    @Test
    fun `cambiar el aleatorio de un album a mitad solo recoloca lo que falta`() {
        play("abcde", "b", CollectionKind.ALBUM)
        next()
        CollectionShuffleStore.set(CollectionKind.ALBUM, true)
        player.settle()
        assertTrue(player.queue().startsWith("ab[c]"))
        assertEquals("abcde", player.titles().toList().sorted().joinToString(""))
        CollectionShuffleStore.set(CollectionKind.ALBUM, false)
        player.settle()
        assertQueue("ab[c]de")
    }

    @Test
    fun `el aleatorio de otro tipo no toca lo que suena`() {
        play("abcde", "b", CollectionKind.ALBUM)
        CollectionShuffleStore.set(CollectionKind.LISTA, true)
        player.settle()
        assertQueue("a[b]cde")
    }

    @Test
    fun `cambiar el aleatorio de un album no quita lo anadido a mano`() {
        play("abc", "a", CollectionKind.ALBUM)
        player.does { addToQueue(song("e")) }
        assertQueue("[a]bce")
        shuffle(CollectionKind.ALBUM, true)
        assertTrue(player.queue().startsWith("[a]"))
        assertTrue(player.queue().endsWith("e"))
        assertEquals("abce", player.titles().toList().sorted().joinToString(""))
        shuffle(CollectionKind.ALBUM, false)
        assertQueue("[a]bce")
    }

    @Test
    fun `lo anadido que iba a sonar justo despues sigue siendo lo siguiente`() {
        play("abc", "a", CollectionKind.ALBUM)
        player.does { addToQueue(songs("de")) }
        player.does { reorderQueue(songs("adbce")) }
        shuffle(CollectionKind.ALBUM, true)
        assertTrue(player.queue().startsWith("[a]d"))
        assertTrue(player.queue().endsWith("e"))
        shuffle(CollectionKind.ALBUM, false)
        assertQueue("[a]dbce")
    }

    @Test
    fun `cambiar el aleatorio con una anadida sonando recoloca lo que falta del album`() {
        play("abcd", "a", CollectionKind.ALBUM)
        player.does { addToQueue(song("e")) }
        player.does { reorderQueue(songs("aedcb")) }
        next()
        shuffle(CollectionKind.ALBUM, true)
        assertTrue(player.queue().startsWith("a[e]"))
        shuffle(CollectionKind.ALBUM, false)
        assertQueue("a[e]bcd")
        // La añadida ya ha sonado: no vuelve a lo que falta.
        next()
        shuffle(CollectionKind.ALBUM, true)
        shuffle(CollectionKind.ALBUM, false)
        assertQueue("ea[b]cd")
    }

    @Test
    fun `cambiar el aleatorio no devuelve lo que se ha quitado de la cola`() {
        for (kind in listOf(CollectionKind.ALBUM, CollectionKind.LISTA)) {
            play("abcd", "a", kind, "Mi lista".takeIf { kind == CollectionKind.LISTA })
            player.does { removeFromQueue(setOf(song("c").id)) }
            shuffle(kind, true)
            shuffle(kind, false)
            assertQueue("[a]bd")
        }
    }

    @Test
    fun `cambiar el aleatorio no devuelve la version antigua de una cancion editada`() {
        for (kind in listOf(CollectionKind.ALBUM, CollectionKind.LISTA)) {
            play("abc", "a", kind, "Mi lista".takeIf { kind == CollectionKind.LISTA })
            player.does { refreshSong(song("a").copy(title = "Z")) }
            assertQueue("[Z]bc")
            shuffle(kind, true)
            shuffle(kind, false)
            assertQueue("[Z]bc")
        }
    }

    // --- Listas ---

    @Test
    fun `cambiar el aleatorio de una lista o reiniciarla no quita lo anadido a mano`() {
        play("abc", "a", CollectionKind.LISTA, "Mi lista")
        player.does { addToQueue(song("e")) }
        shuffle(CollectionKind.LISTA, true)
        assertTrue(player.queue().startsWith("[a]"))
        assertTrue(player.queue().endsWith("e"))
        shuffle(CollectionKind.LISTA, false)
        assertQueue("[a]bce")
        next()
        player.does { resetListaHistory("Mi lista", songs("abc")) }
        assertQueue("[b]ace")
    }

    @Test
    fun `una anadida que ya ha sonado en una lista se queda delante`() {
        play("abc", "a", CollectionKind.LISTA, "Mi lista")
        player.does { addToQueue(song("e")) }
        player.does { reorderQueue(songs("aebc")) }
        next()
        shuffle(CollectionKind.LISTA, true)
        assertTrue(player.queue().startsWith("a[e]"))
        next()
        shuffle(CollectionKind.LISTA, false)
        assertTrue(player.queue().startsWith("ae["))
        assertEquals("abce", player.titles().toList().sorted().joinToString(""))
    }

    @Test
    fun `en una lista lo ya sonado queda delante y no vuelve a sonar`() {
        play("abcd", "c", CollectionKind.LISTA, "Mi lista")
        assertQueue("[c]abd")
        next()
        assertQueue("c[a]bd")
        assertEquals(song("a").id, PlaylistResumeStore.getLastSongId("Mi lista"))
        play("abcd", "d", CollectionKind.LISTA, "Mi lista")
        assertQueue("ca[d]b")
        assertEquals(songs("cad").map { it.id }, PlaylistHistoryStore.getHistory("Mi lista"))
    }

    @Test
    fun `elegir en la cola una que ya sono la pone detras de la actual`() {
        play("abcd", "a", CollectionKind.LISTA, "Mi lista")
        next()
        next()
        assertQueue("ab[c]d")
        player.does { selectFromQueue(0) }
        assertQueue("bc[a]d")
        // Una que aún no ha sonado no reordena nada.
        player.does { selectFromQueue(3) }
        assertQueue("bca[d]")
    }

    @Test
    fun `reiniciar el historial devuelve lo sonado a lo que falta`() {
        play("abcd", "a", CollectionKind.LISTA, "Mi lista")
        next()
        player.does { resetListaHistory("Mi lista", songs("abcd")) }
        assertQueue("[b]acd")
        player.does { resetListaHistory("Otra", songs("abcd")) }
        assertQueue("[b]acd")
    }

    @Test
    fun `repetir todo en una lista empieza la vuelta de cero`() {
        RepeatModeStore.set(RepeatMode.ALL)
        play("abc", "b", CollectionKind.LISTA, "Mi lista")
        repeat(3) { next() }
        assertQueue("[a]bc")
        assertEquals(songs("a").map { it.id }, PlaylistHistoryStore.getHistory("Mi lista"))
    }

    // --- Cola suelta ---

    @Test
    fun `una cancion suelta sigue con otras al azar`() {
        player.does { play(song("a")) }
        assertTrue(player.view.isLooseQueue.value)
        next()
        assertEquals(2, player.titles().length)
        assertNotEquals("a", player.view.currentSong.value?.title)
    }

    @Test
    fun `por muchas que suenen al azar, la cola no repite ninguna y sigue en su sitio`() {
        player.does { play(song("a")) }
        repeat(12) {
            next()
            assertEquals(player.titles().toSet().size, player.titles().length)
            assertEquals(player.titles().last().toString(), player.view.currentSong.value?.title)
        }
        // Reordenar sin cambiar nada no mueve la que suena.
        val before = player.queue()
        player.does { reorderQueue(queue.value) }
        assertQueue(before)
    }

    @Test
    fun `la fonoteca de una sola cancion la repite`() {
        listOf("b", "c", "d", "e").forEach { app.storage.remove("Music/$it.mp3") }
        dbTest { app.scan() }
        player.settle()
        player.does { play(song("a")) }
        next()
        assertQueue("[a]")
        player.waitForSound()
    }

    // --- Editar la cola ---

    @Test
    fun `añadir una que ya esta la mueve al final sin perder la actual`() {
        play("abcd", "c")
        player.does { addToQueue(song("a")) }
        assertQueue("b[c]da")
        player.does { addToQueue(songs("bcd")) } // la que suena no se mueve
        assertQueue("[c]abd")
    }

    @Test
    fun `sin nada sonando no se puede añadir`() {
        player.does { addToQueue(song("a")) }
        player.does { addToQueue(songs("ab")) }
        assertQueue("")
    }

    @Test
    fun `reordenar y quitar siguen a la que suena`() {
        play("abcd", "b")
        player.does { reorderQueue(songs("dcba")) }
        assertQueue("dc[b]a")
        player.does { removeFromQueue(songs("db").map { it.id }.toSet()) } // la que suena se queda
        assertQueue("c[b]a")
    }

    @Test
    fun `una cancion editada se cambia en la cola y en lo que suena`() {
        play("abc", "b")
        player.does { refreshSong(song("b").copy(title = "z")) }
        assertQueue("a[z]c")
    }

    // --- Cerrar y volver a abrir ---

    private fun restart() {
        player.stop()
        player.start()
        waitUntil { player.view.queue.value.isNotEmpty() }
        player.settle()
    }

    @Test
    fun `al volver esta todo como estaba, en pausa`() {
        play("dbca", "c", CollectionKind.ALBUM, "x")
        player.seek(0.5f)
        val position = player.view.currentPositionMs()
        restart()
        assertQueue("db[c]a")
        assertFalse(player.view.isPlaying.value)
        assertTrue(position > 0)
        assertEquals(position, player.view.currentPositionMs())
        assertEquals("x" to CollectionKind.ALBUM, player.view.run { currentPlaylistName.value to currentCollectionKind.value })
    }

    @Test
    fun `al volver, la cola que crece sigue por donde iba`() {
        play("edcba", "d", CollectionKind.ARTIST, "x")
        next()
        restart()
        assertQueue("d[c]")
        next()
        next()
        next()
        assertQueue("dcb[a]")
    }

    @Test
    fun `al volver a una cola suelta sigue al azar`() {
        player.does { play(song("a")) }
        repeat(8) { next() }
        val before = player.queue()
        restart()
        assertQueue(before)
        next()
        assertNotEquals(before, player.queue())
    }

    @Test
    fun `siguiente recien abierta la app espera a que vuelva la cola`() {
        play("abc", "a")
        player.stop()
        player.start(settled = false)
        player.view.skipToNext()
        waitUntil { player.view.currentIndex.value == 1 }
        player.settle()
        assertQueue("a[b]c")
    }

    @Test
    fun `cerrar antes de que vuelva la cola no la pierde`() {
        play("abc", "b")
        player.stop()
        player.start(settled = false)
        player.stop()
        restart()
        assertQueue("a[b]c")
    }

    @Test
    fun `sin nada guardado no hay cola`() {
        player.stop()
        player.start()
        assertNull(player.view.currentSong.value)
    }

    @Test
    fun `lo que ya no existe no vuelve a la cola`() {
        play("abc", "b")
        player.stop()
        app.storage.remove("Music/a.mp3")
        dbTest { app.scan() }
        restart()
        assertQueue("[b]c")
    }
}
