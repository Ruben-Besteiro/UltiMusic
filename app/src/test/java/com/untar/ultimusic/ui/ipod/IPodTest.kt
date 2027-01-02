package com.untar.ultimusic.ui.ipod

import android.os.Looper
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.RecyclerView
import com.google.mlkit.common.sdkinternal.MlKitContext
import com.untar.ultimusic.data.RepeatMode
import com.untar.ultimusic.data.RepeatModeStore
import com.untar.ultimusic.R
import com.untar.ultimusic.data.HermeticModePreferences
import com.untar.ultimusic.data.LyricsAutoFetcher
import com.untar.ultimusic.helpers.text.TimeFormat
import com.untar.ultimusic.model.Song
import com.untar.ultimusic.testing.FakeInternet
import com.untar.ultimusic.testing.TestApp
import com.untar.ultimusic.testing.TestPlayer
import com.untar.ultimusic.testing.ThemedScreen
import com.untar.ultimusic.testing.dbTest
import com.untar.ultimusic.testing.waitUntil
import com.untar.ultimusic.ui.CollectionKind
import com.untar.ultimusic.ui.PlayerViewModel
import com.untar.ultimusic.ui.editor.metadataeditor.MetadataEditorDialogFragment
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.shadows.ShadowToast

/**
 * La ventana del iPod de verdad, con el servicio de verdad debajo: la letra (traducir, romanizar y lo que
 * llega tarde) y lo que dice de la cola. El vídeo en sí no se puede probar aquí: es una página de YouTube.
 */
@RunWith(RobolectricTestRunner::class)
class IPodTest {

    @get:Rule val app = TestApp()
    @get:Rule val internet = FakeInternet()

    private lateinit var player: TestPlayer
    private lateinit var songs: List<Song>
    private lateinit var screen: ActivityController<ThemedScreen>
    private lateinit var ipod: IPodDialogFragment

    @Before
    fun setUp() = dbTest {
        MlKitContext.initializeIfNeeded(app.context)
        val names = listOf("a", "b", "c")
        names.forEach { app.storage.put("Music/$it.mp3", title = it, content = TestPlayer.LONG_SONG) }
        app.scan()
        names.forEach { app.repository.setLyricsSearchedAt(app.song("Music/$it.mp3").id, LyricsAutoFetcher.SEARCH_DISABLED) }
        songs = names.map { app.song("Music/$it.mp3").copy(lyrics = "你好 $it", language = "Chino") }
        player = TestPlayer(app.context).apply { start() }
        screen = Robolectric.buildActivity(ThemedScreen::class.java).setup()
        ipod = IPodDialogFragment().also { it.show(screen.get().supportFragmentManager, "ipod") }
        player.settle()
    }

    @After
    fun tearDown() {
        screen.pause().stop().destroy()
        player.stop()
    }

    /** En pausa: las animaciones de la ventana hacen correr el reloj, y se pasaría sola a la siguiente. */
    private fun play(index: Int = 0, kind: CollectionKind? = CollectionKind.ALBUM) {
        // Repitiendo una hasta la pausa: el audio simulado a veces llega de golpe al final.
        val repeat = RepeatModeStore.mode.value
        RepeatModeStore.set(RepeatMode.ONE)
        player.does { playCollection(songs, index, null, kind) }
        player.pause()
        RepeatModeStore.set(repeat)
        player.settle()
    }

    /** El PlayerViewModel de la pantalla, que no es el que maneja el test. */
    private val screenPlayer get() = ViewModelProvider(screen.get())[PlayerViewModel::class.java]

    private fun <T : View> find(id: Int): T = ipod.requireView().findViewById(id)
    private fun click(id: Int) { find<View>(id).performClick(); player.settle() }
    private fun textOf(id: Int) = find<TextView>(id).text.toString()

    /** Las filas de la letra, tal como las pinta su adaptador. */
    @Suppress("UNCHECKED_CAST")
    private fun lyrics(): String {
        val adapter = find<RecyclerView>(R.id.lyricsBox).adapter as RecyclerView.Adapter<RecyclerView.ViewHolder>
        return (0 until adapter.itemCount).joinToString("/") { row ->
            val holder = adapter.createViewHolder(FrameLayout(ipod.requireContext()), 0)
            adapter.onBindViewHolder(holder, row)
            (holder.itemView as TextView).text
        }
    }

    private fun assertLyrics(expected: String) {
        runCatching { waitUntil { lyrics() == expected } }
        assertEquals(expected, lyrics())
    }

    private fun translation(text: String) = """[[["$text","original"]]]"""
    private fun romanization(text: String) = """[[[null,null,null,"$text"]]]"""

    /** Google contesta la petición número n con `answers[n]`, y solo cuando se abre su puerta. */
    private inner class SlowGoogle(private vararg val answers: String) {
        private val gates = answers.map { CountDownLatch(1) }
        private val asked = AtomicInteger()

        init {
            internet.answer = {
                val n = asked.getAndIncrement()
                gates[n].await(20, TimeUnit.SECONDS)
                answers[n]
            }
        }

        fun waitForRequests(count: Int) = waitUntil { asked.get() >= count }
        fun answer(n: Int) { gates[n].countDown(); Thread.sleep(100); player.settle() }
    }

    // --- Letra ---

    @Test
    fun `se ve la letra de la cancion que suena`() {
        play()
        assertLyrics("你好 a")
        player.does { skipToNext() }
        assertLyrics("你好 b")
    }

    @Test
    fun `traducir pone la traduccion y otro toque devuelve la letra`() {
        internet.answer = { translation("Hello a") }
        play()
        click(R.id.btnTranslateLyrics)
        assertLyrics("Hello a")
        click(R.id.btnTranslateLyrics)
        assertLyrics("你好 a")
        assertEquals(1, internet.requests.size)
    }

    // --- Modo hermético ---

    /** Como si se hubiera abierto con el modo ya activado: no se puede cambiar con el iPod delante. */
    private fun playHermetic() {
        HermeticModePreferences.set(true)
        play()
    }

    @Test
    fun `con el modo hermetico, sin letra se dice como ponerla y el lapiz abre el editor`() {
        songs = songs.map { it.copy(lyrics = null) }
        playHermetic()
        assertLyrics(ipod.getString(R.string.ipod_lyrics_hermetic_hint))
        click(R.id.btnEditLyrics)
        val opened = ipod.childFragmentManager.apply { executePendingTransactions() }.fragments
        assertTrue(opened.toString(), opened.any { it is MetadataEditorDialogFragment })
        assertEquals(emptyList<String>(), internet.requests)
    }

    @Test
    fun `con el modo hermetico no se traduce, y el boton depende del idioma guardado`() {
        playHermetic()
        waitUntil { find<View>(R.id.btnTranslateLyrics).visibility == View.VISIBLE }
        click(R.id.btnTranslateLyrics)
        waitUntil { find<View>(R.id.btnTranslateLyrics).isEnabled }
        assertLyrics("你好 a")
        assertEquals(ipod.getString(R.string.hermetic_mode_blocked), ShadowToast.getTextOfLatestToast())
        assertEquals(emptyList<String>(), internet.requests)

        songs = songs.map { it.copy(language = null) }
        play()
        waitUntil { find<View>(R.id.btnTranslateLyrics).visibility == View.GONE }
    }

    @Test
    fun `con el modo hermetico no se abre el video`() {
        playHermetic()
        click(R.id.btnVideo)
        assertEquals(ipod.getString(R.string.hermetic_mode_blocked), ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun `la letra sincronizada se traduce sin perder las filas`() {
        songs = songs.map { it.copy(lyrics = "[00:01.00]你\n[00:02.00]好") }
        internet.answer = { translation("One\\nTwo") }
        play()
        assertLyrics("你/好")
        click(R.id.btnTranslateLyrics)
        assertLyrics("One/Two")
    }

    @Test
    fun `si falla la traduccion se queda la letra y se puede reintentar`() {
        play()
        click(R.id.btnTranslateLyrics)
        waitUntil { find<View>(R.id.btnTranslateLyrics).isEnabled }
        assertLyrics("你好 a")
        internet.answer = { translation("Hello a") }
        click(R.id.btnTranslateLyrics)
        assertLyrics("Hello a")
    }

    @Test
    fun `romanizar recorre los pasos y vuelve a la letra`() {
        internet.answer = { romanization("nǐ hǎo a") }
        play()
        click(R.id.btnRomanizeLyrics)
        assertLyrics("nǐ hǎo a")
        assertEquals("A", textOf(R.id.btnRomanizeLyrics))
        click(R.id.btnRomanizeLyrics)
        waitUntil { textOf(R.id.btnRomanizeLyrics) == "拼" } // la guía fonética, el último paso
        assertTrue(lyrics() != "你好 a")
        click(R.id.btnRomanizeLyrics)
        assertLyrics("你好 a")
        assertEquals("拼", textOf(R.id.btnRomanizeLyrics))
    }

    @Test
    fun `traducir con la letra romanizada parte de la original`() {
        internet.answer = { if ("rm" in it) romanization("nǐ hǎo a") else translation("Hello a") }
        play()
        click(R.id.btnRomanizeLyrics)
        assertLyrics("nǐ hǎo a")
        click(R.id.btnTranslateLyrics)
        assertLyrics("Hello a")
        assertEquals("拼", textOf(R.id.btnRomanizeLyrics))
        click(R.id.btnRomanizeLyrics)
        assertLyrics("nǐ hǎo a")
    }

    @Test
    fun `una traduccion que llega con otra cancion sonando se descarta`() {
        val google = SlowGoogle(translation("Hello a"))
        play()
        click(R.id.btnTranslateLyrics)
        google.waitForRequests(1)
        player.does { skipToNext() }
        google.answer(0)
        assertLyrics("你好 b")
    }

    @Test
    fun `la traduccion de una letra que se ha cambiado mientras tanto se descarta`() =
        discardedAfterEditing(R.id.btnTranslateLyrics, translation("Hello a"))

    @Test
    fun `la romanizacion de una letra que se ha cambiado mientras tanto se descarta`() =
        discardedAfterEditing(R.id.btnRomanizeLyrics, romanization("nǐ hǎo a"))

    private fun discardedAfterEditing(button: Int, answer: String) {
        val google = SlowGoogle(answer)
        play()
        click(button)
        google.waitForRequests(1)
        player.does { refreshSong(songs[0].copy(lyrics = "再见")) }
        google.answer(0)
        assertLyrics("再见")
        assertTrue(find<View>(button).isEnabled)
    }

    @Test
    fun `el boton de traducir sigue bloqueado mientras se traduce la segunda cancion`() =
        lockedWhileSecondWorks(R.id.btnTranslateLyrics, translation("one"), translation("two"))

    @Test
    fun `el boton de romanizar sigue bloqueado mientras se romaniza la segunda cancion`() =
        lockedWhileSecondWorks(R.id.btnRomanizeLyrics, romanization("one"), romanization("two"))

    private fun lockedWhileSecondWorks(button: Int, first: String, second: String) {
        val google = SlowGoogle(first, second)
        play()
        click(button)
        google.waitForRequests(1)
        player.does { skipToNext() }
        waitUntil { find<View>(button).isEnabled }
        player.settle()
        click(button)
        google.waitForRequests(2)
        google.answer(0)
        assertFalse(find<View>(button).isEnabled)
        assertLyrics("你好 b")
        google.answer(1)
        assertLyrics("two")
        assertTrue(find<View>(button).isEnabled)
    }

    @Test
    fun `ajustar el desfase del video no quita la traduccion`() {
        internet.answer = { translation("Hello a") }
        play()
        click(R.id.btnTranslateLyrics)
        assertLyrics("Hello a")
        val offset = find<EditText>(R.id.ipodOffsetValue)
        offset.setText("1500")
        offset.onEditorAction(EditorInfo.IME_ACTION_DONE)
        waitUntil { player.view.currentSong.value?.videoOffsetMs == 1500L }
        player.settle()
        assertLyrics("Hello a")
        dbTest { assertEquals(1500L, app.song("Music/a.mp3").videoOffsetMs) }
    }

    /** Las filas que se ven resaltadas (con el color del acento, no con el gris del resto). */
    @Suppress("UNCHECKED_CAST")
    private fun highlighted(): String {
        val adapter = find<RecyclerView>(R.id.lyricsBox).adapter as RecyclerView.Adapter<RecyclerView.ViewHolder>
        val muted = screen.get().getColor(R.color.um_on_surface_muted)
        return (0 until adapter.itemCount).mapNotNull { row ->
            val holder = adapter.createViewHolder(FrameLayout(ipod.requireContext()), 0)
            adapter.onBindViewHolder(holder, row)
            (holder.itemView as TextView).takeIf { it.currentTextColor != muted }?.text
        }.joinToString("/")
    }

    /** La posición se mira cada medio segundo, y el reloj está parado. */
    private fun waitForLine(expected: String) = waitUntil {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        highlighted() == expected
    }

    @Test
    fun `en pausa, traducir, romanizar y volver dejan resaltada la misma linea`() {
        songs = songs.map { it.copy(lyrics = "[00:01.00]你\n[00:20.00]好\n[01:30.00]吗") }
        internet.answer = { if ("rm" in it) romanization("nǐ") else translation("One\\nTwo\\nThree") }
        play()
        player.does { seekToFraction(0.5f) }
        waitForLine("好")
        click(R.id.btnTranslateLyrics)
        assertLyrics("One/Two/Three")
        assertEquals("Two", highlighted())
        click(R.id.btnTranslateLyrics)
        assertEquals("好", highlighted())
        click(R.id.btnRomanizeLyrics)
        // Una petición por línea, y todas reciben lo mismo.
        assertLyrics("nǐ/nǐ/nǐ")
        assertEquals("nǐ", highlighted())
    }

    @Test
    fun `al pasar de cancion no se resalta la linea por la que iba la anterior`() {
        songs = songs.map { it.copy(lyrics = "[00:01.00]你\n[00:20.00]好 ${it.title}") }
        play()
        player.does { seekToFraction(0.5f) }
        waitForLine("好 a")
        player.does { skipToNext() }
        assertLyrics("你/好 b")
        assertEquals("", highlighted())
    }

    // --- Vídeo (lo que hace el audio al entrar y salir; el vídeo no llega a cargar) ---

    /** Repitiendo una: el audio simulado a veces llega de golpe al final, y se pasaría sola a la siguiente. */
    private fun playWithVideo(playing: Boolean) {
        RepeatModeStore.set(RepeatMode.ONE)
        songs = songs.map { it.copy(videoUrl = "https://youtu.be/aqz-KE-bpKQ") }
        player.does { playCollection(songs, 0, null, CollectionKind.ALBUM) }
        player.waitForSound()
        if (!playing) player.pause()
        // El PlayerViewModel de la pantalla se entera un instante después que el del test.
        else waitUntil { screenPlayer.isPlaying.value }
        click(R.id.btnVideo)
        assertTrue(isShown(R.id.videoOffsetBox))
        assertFalse(player.view.isPlaying.value)
    }

    @Test
    fun `con el video sonando, siguiente pone a sonar la cancion nueva`() {
        playWithVideo(playing = true)
        player.does { skipToNext() }
        assertFalse(isShown(R.id.videoOffsetBox))
        player.waitForSound()
        assertEquals("b", player.view.currentSong.value?.title)
    }

    @Test
    fun `con el video en pausa, siguiente deja la cancion nueva en pausa`() {
        playWithVideo(playing = false)
        player.does { skipToNext() }
        assertFalse(isShown(R.id.videoOffsetBox))
        assertEquals("b", player.view.currentSong.value?.title)
        assertFalse(player.view.isPlaying.value)
    }

    @Test
    fun `salir del video deja el audio como estaba`() {
        playWithVideo(playing = true)
        click(R.id.btnVideo)
        player.waitForSound()
        player.does { togglePlayPause() }
        click(R.id.btnVideo)
        click(R.id.btnVideo)
        assertFalse(player.view.isPlaying.value)
    }

    @Test
    fun `cambiar la letra en el editor quita la traduccion de la antigua`() {
        internet.answer = { translation("Hello a") }
        play()
        click(R.id.btnTranslateLyrics)
        assertLyrics("Hello a")
        player.does { refreshSong(songs[0].copy(lyrics = "再见")) }
        assertLyrics("再见")
    }

    // --- Caja de información y cola ---

    private fun songsLeft(count: Int) = app.context.resources.getQuantityString(R.plurals.queue_remaining, count, count)
    private fun string(id: Int) = app.context.getString(id)
    private fun isShown(id: Int) = find<View>(id).visibility == View.VISIBLE

    @Test
    fun `sin nada sonando lo dice, y con una cancion ensena su titulo`() {
        assertEquals(string(R.string.ipod_nothing_playing), textOf(R.id.tvMeta))
        assertFalse(isShown(R.id.tvTitle))
        play()
        assertEquals("a", textOf(R.id.tvTitle))
        assertTrue(textOf(R.id.tvMeta).startsWith("Artista"))
    }

    @Test
    fun `con la cola a la vista cuenta lo que queda`() {
        play()
        click(R.id.btnMenu)
        assertTrue(isShown(R.id.queueList))
        assertEquals(songsLeft(2), textOf(R.id.tvTitle))
        assertEquals(TimeFormat.hhmmss(songs[1].duration + songs[2].duration), textOf(R.id.tvMeta))
        player.does { skipToNext() }
        assertEquals(songsLeft(1), textOf(R.id.tvTitle))
        click(R.id.btnMenu)
        assertFalse(isShown(R.id.queueList))
        assertEquals("b", textOf(R.id.tvTitle))
    }

    @Test
    fun `en la ultima avisa del final, segun lo que suene y el boton de repetir`() {
        click(R.id.btnMenu)
        assertEquals(string(R.string.queue_empty), textOf(R.id.tvMeta))
        play(index = 2)
        assertFalse(isShown(R.id.tvTitle))
        assertEquals(string(R.string.queue_end), textOf(R.id.tvMeta))
        RepeatModeStore.set(RepeatMode.ALL)
        player.settle()
        assertEquals(string(R.string.queue_repeat_all_hint), textOf(R.id.tvMeta))
        RepeatModeStore.set(RepeatMode.ONE)
        player.settle()
        assertEquals(string(R.string.queue_repeat_one_hint), textOf(R.id.tvMeta))
    }

    @Test
    fun `en la ultima de una lista invita a anadir mas`() {
        click(R.id.btnMenu)
        play(index = 2, kind = CollectionKind.LISTA)
        assertEquals(string(R.string.queue_hint_playlist), textOf(R.id.tvMeta))
    }

    @Test
    fun `con canciones marcadas cuenta las marcadas, y cerrar solo quita la seleccion`() {
        play()
        click(R.id.btnMenu)
        val selection = screenPlayer.queueSelection
        listOf(songs[1], songs[2]).forEach { selection.toggle(it.id) }
        player.settle()
        assertEquals(app.context.resources.getQuantityString(R.plurals.song_selection_count, 2, 2), textOf(R.id.tvMeta))
        assertFalse(isShown(R.id.tvTitle))
        click(R.id.btnClose)
        assertFalse(selection.isActive)
        assertTrue(ipod.isAdded)
        assertEquals(songsLeft(2), textOf(R.id.tvTitle))
    }
}
