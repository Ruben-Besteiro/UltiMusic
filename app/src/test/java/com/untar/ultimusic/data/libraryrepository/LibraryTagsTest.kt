package com.untar.ultimusic.data.libraryrepository

import com.untar.ultimusic.data.HermeticModePreferences
import com.untar.ultimusic.model.SystemTagKey
import com.untar.ultimusic.testing.TestApp
import com.untar.ultimusic.testing.assertBecomes
import com.untar.ultimusic.testing.dbTest
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Etiquetas del usuario, las predefinidas y las de idioma. */
@RunWith(RobolectricTestRunner::class)
class LibraryTagsTest {

    @get:Rule val app = TestApp()
    private val repository get() = app.repository

    @Before
    fun library() = dbTest {
        app.storage.put("Music/a.mp3")
        app.storage.put("Music/b.mp3")
        app.scan()
    }

    private suspend fun id(title: String) = app.song("Music/$title.mp3").id
    private suspend fun systemTag(key: SystemTagKey) = app.dao.findTagBySystemKey(key.name)!!.id
    private suspend fun assertSongs(tagId: Long, vararg titles: String) =
        repository.songsOfTag(tagId).assertBecomes(titles.toList()) { list -> list.map { it.title } }

    private suspend fun save(title: String, language: String? = null, ogTitle: String? = null) {
        val song = app.dao.findSongByPath("Music/$title.mp3")!!.song
        repository.saveSongEdits(song.copy(language = language, ogTitle = ogTitle), listOf("X"), emptyList(), emptyList(), song.language)
    }

    @Test
    fun `una etiqueta nueva va al final y sus canciones se ponen y se quitan`() = dbTest {
        repository.createTag("  Fiesta ", 7)
        repository.createTag("   ", 7)

        val tag = repository.tagSummaries().first().last()
        assertEquals("Fiesta" to 7, tag.name to tag.colorArgb)
        assertSongs(tag.id)

        repository.addSongToTag(id("a"), tag.id)
        repository.addSongToTag(id("a"), tag.id)
        assertSongs(tag.id, "a")
        repository.tagSummaries().assertBecomes(1) { list -> list.single { it.id == tag.id }.songCount }

        repository.applyTagsToSongs(listOf(id("a"), id("b")), addTagIds = setOf(tag.id), removeTagIds = emptySet())
        assertSongs(tag.id, "a", "b")
        repository.removeSongFromTag(id("a"), tag.id)
        assertSongs(tag.id, "b")

        repository.updateTag(tag.id, " ", 1)
        repository.updateTag(tag.id, " Boda ", 9)
        repository.tagSummaries().assertBecomes("Boda" to 9) { list -> list.single { it.id == tag.id }.let { it.name to it.colorArgb } }

        repository.deleteTag(tag.id)
        assertSongs(tag.id)
    }

    @Test
    fun `crear una etiqueta desde una cancion se la pone solo a ella`() = dbTest {
        val tagId = repository.createTag(" Fiesta ", 7, listOf(id("a")))!!

        assertEquals(tagId, app.dao.findTagByName("Fiesta")!!.id)
        assertSongs(tagId, "a")
    }

    @Test
    fun `una etiqueta sin nombre ni se crea ni se pone`() = dbTest {
        val before = repository.tagSummaries().first().size

        assertEquals(null, repository.createTag("  ", 7, listOf(id("a"))))

        assertEquals(before, repository.tagSummaries().first().size)
    }

    @Test
    fun `En ninguna lista cambia al anadir a una lista`() = dbTest {
        val tag = systemTag(SystemTagKey.NOT_IN_PLAYLIST)
        assertSongs(tag, "a", "b")

        app.dao.addToPlaylist("Lista", listOf(id("a")))

        assertSongs(tag, "b")
    }

    @Test
    fun `una etiqueta de idioma no quita de Sin etiquetas personalizadas`() = dbTest {
        val tag = systemTag(SystemTagKey.NO_CUSTOM_TAGS)
        repository.createTag("Fiesta", 7)
        repository.addSongToTag(id("a"), app.dao.findTagByName("Fiesta")!!.id)

        save("b", language = "Inglés")

        assertSongs(tag, "b")
    }

    @Test
    fun `Descargadas recientemente tiene siempre al menos veinte, de nueva a vieja`() = dbTest {
        val tag = systemTag(SystemTagKey.RECENTLY_ADDED)
        val now = System.currentTimeMillis()
        for (i in 1..25) app.storage.put("Music/v$i.mp3", modified = i * 1000L)
        app.storage.put("Music/hoy.mp3", modified = now)
        app.scan()

        repository.songsOfTag(tag).assertBecomes(listOf("hoy", "v25", "v24") to 20) { list -> list.take(3).map { it.title } to list.size }

        for (i in 1..21) app.storage.put("Music/n$i.mp3", modified = now - i * 1000L)
        app.scan()
        repository.songsOfTag(tag).assertBecomes(22) { it.size }
    }

    @Test
    fun `Remix se pone y se quita sola con el titulo original`() = dbTest {
        val tag = systemTag(SystemTagKey.REMIX_COVER)

        save("a", ogTitle = "Original")
        assertSongs(tag, "a")

        save("a", ogTitle = " ")
        assertSongs(tag)
    }

    @Test
    fun `la etiqueta de idioma sigue al idioma, se escriba como se escriba, y no se duplica`() = dbTest {
        save("a", language = "English")
        save("b", language = "inglés")
        assertEquals("Inglés", app.song("Music/a.mp3").language)
        val english = app.dao.findTagByName("Inglés")!!
        assertEquals(true, english.isAutoAssigned)
        assertSongs(english.id, "a", "b")

        save("a", language = "Japonés")
        assertSongs(english.id, "b")
        assertSongs(app.dao.findTagByName("Japonés")!!.id, "a")

        repository.setLyrics(app.song("Music/a.mp3").copy(lyrics = "vieja"), null)
        assertSongs(app.dao.findTagByName("Japonés")!!.id)
        assertEquals(null, app.song("Music/a.mp3").language)
    }

    @Test
    fun `con el modo hermetico una letra nueva conserva el idioma, y sin letra se quita`() = dbTest {
        save("a", language = "Japonés")
        HermeticModePreferences.set(true)

        repository.setLyrics(app.song("Music/a.mp3"), "otra letra")
        assertEquals("otra letra" to "Japonés", app.song("Music/a.mp3").let { it.lyrics to it.language })

        repository.setLyrics(app.song("Music/a.mp3"), null)
        assertEquals(null, app.song("Music/a.mp3").language)
    }

    @Test
    fun `las etiquetas de cada cancion salen por nombre`() = dbTest {
        repository.createTag("Zeta", 1)
        repository.createTag("Alfa", 1)
        repository.addSongToTag(id("a"), app.dao.findTagByName("Zeta")!!.id)
        repository.addSongToTag(id("a"), app.dao.findTagByName("Alfa")!!.id)

        repository.tagsOfSong(id("a")).assertBecomes(listOf("Alfa", "Zeta")) { list -> list.filter { it.systemKey == null }.map { it.name } }
        val a = id("a")
        repository.songTagsById().assertBecomes(listOf("Alfa", "Zeta")) { map -> map[a].orEmpty().filter { it.systemKey == null }.map { it.name } }
    }
}
