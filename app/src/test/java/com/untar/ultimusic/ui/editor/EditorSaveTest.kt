package com.untar.ultimusic.ui.editor

import android.os.Bundle
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.ViewModelProvider
import com.google.android.material.appbar.MaterialToolbar
import com.google.mlkit.common.sdkinternal.MlKitContext
import com.untar.ultimusic.ui.editor.metadataeditor.MetadataEditorDialogFragment
import com.untar.ultimusic.R
import com.untar.ultimusic.data.db.entities.SongEntity
import com.untar.ultimusic.data.db.librarydao.AlbumEdit
import com.untar.ultimusic.model.Song
import com.untar.ultimusic.services.genius.GeniusTokenStore
import com.untar.ultimusic.testing.FakeInternet
import com.untar.ultimusic.testing.TestApp
import com.untar.ultimusic.testing.dbTest
import com.untar.ultimusic.testing.waitUntil
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController

/**
 * Qué acaba en la base de datos al pulsar "Guardar" en el editor de canciones. Abre el editor de verdad
 * porque un error aquí estropea los datos del usuario, y en varias canciones a la vez.
 */
@RunWith(RobolectricTestRunner::class)
class EditorSaveTest {

    class Screen : AppCompatActivity() {
        override fun onCreate(savedInstanceState: Bundle?) {
            setTheme(R.style.Theme_UltiMusic)
            super.onCreate(savedInstanceState)
        }
    }

    @get:Rule val app = TestApp()
    @get:Rule val internet = FakeInternet()

    private var screen: ActivityController<Screen>? = null

    @Before
    fun setUp() = dbTest {
        GeniusTokenStore.init(app.context)
        MlKitContext.initializeIfNeeded(app.context) // deduce el idioma al cambiar la letra
        listOf("a", "b").forEach { app.storage.put("Music/$it.mp3") }
        app.scan()
        // Todo distinto entre las dos salvo el año, el comentario y el desplazamiento de la letra.
        store("a", listOf(AlbumEdit("Uno", 1, 2), AlbumEdit("Recopilatorio", 9, null)), videoOffset = 700)
        store("b", listOf(AlbumEdit("Dos", 5, null)), videoOffset = -1250)
    }

    @After
    fun tearDown() { screen?.pause()?.stop()?.destroy() }

    /** Rellena todos los campos de una canción, cada uno con un valor reconocible. */
    private suspend fun store(name: String, albums: List<AlbumEdit>, videoOffset: Long) {
        val song = song(name)
        app.repository.saveSongEdits(
            SongEntity(
                id = song.id, filePath = song.filePath, title = "Título $name", duration = song.duration,
                year = 1999, genres = listOf("Pop $name", "Rock"), lyrics = "Letra $name",
                language = if (name == "a") "Inglés" else "Francés", imageName = null, comment = "Nota",
                videoUrl = "https://www.youtube.com/watch?v=0123456789$name", videoThumbnailName = null,
                videoOffsetMs = videoOffset, lyricsOffsetMs = 300, ogTitle = "Original $name",
                ogArtist = "Autor $name", ogYear = if (name == "a") 1980 else 1981,
                youtubeViewCount = 5, youtubeChannelId = "canal $name", dateAdded = 123, size = 456,
                lyricsSearchedAt = 789
            ),
            artistNames = listOf("Artista $name", "Invitado"),
            albums = albums, producerNames = listOf("Productor $name"), previousLanguage = null
        )
    }

    private suspend fun song(name: String): Song = app.song("Music/$name.mp3")

    private val editor get() = screen!!.get().supportFragmentManager.findFragmentByTag("editor") as MetadataEditorDialogFragment
    private fun field(id: Int): EditText = editor.requireView().findViewById(id)

    private suspend fun open(vararg names: String) {
        val ids = names.map { song(it).id }
        screen = Robolectric.buildActivity(Screen::class.java).setup().also {
            MetadataEditorDialogFragment.newInstance(ids).show(it.get().supportFragmentManager, "editor")
        }
        waitUntil { field(R.id.inputTitle).text.isNotEmpty() }
    }

    private fun save() {
        editor.requireView().findViewById<MaterialToolbar>(R.id.editorToolbar).menu
            .performIdentifierAction(R.id.action_save, 0)
        val viewModel = ViewModelProvider(editor)[MetadataEditorViewModel::class.java]
        waitUntil { !viewModel.isSaving.value }
    }

    private fun focus(id: Int) = field(id).onFocusChangeListener.onFocusChange(field(id), true)
    private fun leave(id: Int) = field(id).onFocusChangeListener.onFocusChange(field(id), false)

    private fun albums(song: Song) = song.albums.map { Triple(it.album.title, it.trackNumber, it.discNumber) }

    // --- Una canción ---

    @Test
    fun `guardar sin tocar nada deja la cancion como estaba`() = dbTest {
        val before = song("a")
        open("a")
        save()
        assertEquals(before, song("a"))
    }

    @Test
    fun `se guarda cada campo en su sitio`() = dbTest {
        open("a")
        val typed = mapOf(
            R.id.inputTitle to "  Nuevo  ", R.id.inputArtists to "Uno, Dos", R.id.inputProducers to "Tres, Cuatro",
            R.id.inputYear to "2001", R.id.inputGenres to "Jazz, Blues", R.id.inputAlbum to "Disco",
            R.id.inputTrackNumber to "7", R.id.inputDiscNumber to "3", R.id.inputLanguage to "Alemán",
            R.id.inputComment to "Otra", R.id.offsetValue to "-1500", R.id.lyricsOffsetValue to "2250",
            R.id.inputOgTitle to "Vieja", R.id.inputOgArtist to "Quien", R.id.inputOgYear to "1970"
        )
        typed.forEach { (id, text) -> field(id).setText(text) }
        save()
        val saved = song("a")
        assertEquals("Nuevo", saved.title)
        assertEquals(listOf("Uno", "Dos"), saved.artists.map { it.name })
        assertEquals(listOf("Tres", "Cuatro"), saved.producers.map { it.name })
        assertEquals(2001, saved.year)
        assertEquals(listOf("Jazz", "Blues"), saved.genres)
        assertEquals(listOf(Triple("Disco", 7, 3), Triple("Recopilatorio", 9, null)), albums(saved))
        assertEquals("Alemán", saved.language)
        assertEquals("Otra", saved.comment)
        assertEquals(-1500L, saved.videoOffsetMs)
        assertEquals(2250L, saved.lyricsOffsetMs)
        assertEquals(Triple("Vieja", "Quien", 1970), Triple(saved.ogTitle, saved.ogArtist, saved.ogYear))
    }

    @Test
    fun `vaciar un campo lo borra`() = dbTest {
        open("a")
        listOf(R.id.inputYear, R.id.inputComment, R.id.inputOgTitle, R.id.offsetValue).forEach { field(it).setText("") }
        save()
        val saved = song("a")
        assertEquals(listOf(null, null, null, 0L), listOf(saved.year, saved.comment, saved.ogTitle, saved.videoOffsetMs))
    }

    @Test
    fun `los desplazamientos no pasan del tope`() = dbTest {
        open("a")
        field(R.id.offsetValue).setText("999999")
        field(R.id.lyricsOffsetValue).setText("-999999")
        save()
        assertEquals(30_000L to -30_000L, song("a").let { it.videoOffsetMs to it.lyricsOffsetMs })
    }

    @Test
    fun `sin titulo no se guarda`() = dbTest {
        val before = song("a")
        open("a")
        field(R.id.inputTitle).setText("   ")
        field(R.id.inputYear).setText("2001")
        save()
        assertEquals(before, song("a"))
    }

    @Test
    fun `se añaden y se quitan albumes`() = dbTest {
        open("a")
        val groups = editor.requireView().findViewById<LinearLayout>(R.id.albumGroupsContainer)
        val before = groups.childCount
        val add = editor.requireView().findViewById<TextView>(R.id.linkAddAlbum)
        add.performClick()
        add.performClick() // este se queda vacío y no cuenta
        groups.getChildAt(before).apply {
            findViewById<EditText>(R.id.groupInputAlbum).setText("Directo")
            findViewById<EditText>(R.id.groupInputTrackNumber).setText("4")
        }
        groups.getChildAt(before - 1).findViewById<ImageButton>(R.id.btnRemoveAlbumGroup).performClick()
        save()
        assertEquals(listOf(Triple("Uno", 1, 2), Triple("Directo", 4, null)), albums(song("a")))
    }

    // --- Varias a la vez ---

    @Test
    fun `en varias, guardar sin tocar nada las deja como estaban`() = dbTest {
        val before = listOf(song("a"), song("b"))
        open("a", "b")
        save()
        assertEquals(before, listOf(song("a"), song("b")))
    }

    @Test
    fun `en varias solo cambia lo que se ha tocado`() = dbTest {
        val a = song("a")
        val b = song("b")
        open("a", "b")
        focus(R.id.inputGenres)
        field(R.id.inputGenres).setText("Jazz")
        leave(R.id.inputGenres)
        field(R.id.inputComment).setText("")
        save()
        assertEquals(a.copy(genres = listOf("Jazz"), comment = null), song("a"))
        assertEquals(b.copy(genres = listOf("Jazz"), comment = null), song("b"))
    }

    @Test
    fun `en varias, el album nuevo no toca los demas albumes ni las pistas`() = dbTest {
        open("a", "b")
        field(R.id.inputAlbum).setText("Junto")
        save()
        assertEquals(listOf(Triple("Junto", 1, 2), Triple("Recopilatorio", 9, null)), albums(song("a")))
        assertEquals(listOf(Triple("Junto", 5, null)), albums(song("b")))
    }

    @Test
    fun `en varias, el desplazamiento escrito se aplica a todas`() = dbTest {
        open("a", "b")
        field(R.id.offsetValue).setText("0")
        save()
        assertEquals(listOf(0L, 0L), listOf(song("a"), song("b")).map { it.videoOffsetMs })
    }

    @Test
    fun `en varias, entrar y salir de los campos sin escribir no cambia nada`() = dbTest {
        val before = listOf(song("a"), song("b"))
        open("a", "b")
        listOf(
            R.id.inputTitle, R.id.inputArtists, R.id.inputProducers, R.id.inputYear, R.id.inputGenres, R.id.inputAlbum,
            R.id.inputTrackNumber, R.id.inputDiscNumber, R.id.inputLanguage, R.id.inputComment, R.id.offsetValue,
            R.id.lyricsOffsetValue, R.id.inputOgTitle, R.id.inputOgArtist, R.id.inputOgYear
        ).forEach { focus(it); leave(it) }
        save()
        assertEquals(before, listOf(song("a"), song("b")))
    }

    @Test
    fun `en varias, girar el movil y guardar no cambia nada`() = dbTest {
        val before = listOf(song("a"), song("b"))
        open("a", "b")
        screen!!.recreate()
        waitUntil { field(R.id.inputTitle).text.isNotEmpty() && field(R.id.inputYear).text.toString() == "1999" }
        save()
        assertEquals(before, listOf(song("a"), song("b")))
    }

    @Test
    fun `en varias, el idioma puesto al cambiar la letra no se pierde al pasar por el campo`() = dbTest {
        open("a", "b")
        field(R.id.inputLyrics).setText("") // deduce el idioma: ninguno
        waitUntil { field(R.id.inputLanguage).text.isEmpty() }
        field(R.id.inputLanguage).setText("Alemán")
        focus(R.id.inputLanguage)
        leave(R.id.inputLanguage)
        save()
        assertEquals(listOf("Alemán", "Alemán"), listOf(song("a"), song("b")).map { it.language })
        assertEquals(listOf(null, null), listOf(song("a"), song("b")).map { it.lyrics })
    }

    @Test
    fun `en varias no se puede dejar el titulo vacio`() = dbTest {
        val before = listOf(song("a"), song("b"))
        open("a", "b")
        field(R.id.inputTitle).setText("x")
        field(R.id.inputTitle).setText("")
        save()
        assertEquals(before, listOf(song("a"), song("b")))
    }
}
