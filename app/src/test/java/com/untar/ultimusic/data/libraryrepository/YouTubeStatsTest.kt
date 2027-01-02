package com.untar.ultimusic.data.libraryrepository

import com.untar.ultimusic.data.HermeticModePreferences
import com.untar.ultimusic.services.youtube.YouTubeApiKeyStore
import com.untar.ultimusic.services.youtube.YouTubeStatsRefresh
import com.untar.ultimusic.testing.FakeInternet
import com.untar.ultimusic.testing.TestApp
import com.untar.ultimusic.testing.assertBecomes
import com.untar.ultimusic.testing.dbTest
import kotlinx.coroutines.delay
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Visitas de los vídeos y suscriptores de los artistas. */
@RunWith(RobolectricTestRunner::class)
class YouTubeStatsTest {

    @get:Rule val internet = FakeInternet()
    @get:Rule val app = TestApp()
    private val repository get() = app.repository

    /** Id de vídeo -> (visitas, canal), y canal -> suscriptores (null = la petición falla). */
    private val videos = HashMap<String, Pair<Long, String>>()
    private var channels: Map<String, Long>? = emptyMap()

    @Before
    fun library() = dbTest {
        YouTubeApiKeyStore.init(app.context)
        YouTubeApiKeyStore.save("AIza" + "x".repeat(35))
        YouTubeStatsRefresh.init(app.context)
        internet.answer = { url ->
            val ids = url.substringAfter("&id=").substringBefore('&').replace("%2C", ",").split(',')
            if ("/videos?" in url) {
                items(ids.filter { it in videos }.map { id ->
                    val (views, channel) = videos.getValue(id)
                    """{"id":"$id","snippet":{"channelId":"$channel"},"statistics":{"viewCount":"$views"}}"""
                })
            } else {
                channels?.let { all ->
                    items(ids.filter { it in all }.map { """{"id":"$it","statistics":{"subscriberCount":"${all[it]}"}}""" })
                }
            }
        }
        for (name in listOf("a", "b", "c")) app.storage.put("Music/$name.mp3", artist = "Queen")
        app.scan()
        setVideo("a", VIDEO_1)
        setVideo("b", VIDEO_1)
        setVideo("c", VIDEO_2)
        videos[VIDEO_1] = 100L to "oficial"
        videos[VIDEO_2] = 7L to "otro"
        channels = mapOf("oficial" to 5000L, "otro" to 1L)
    }

    private fun items(list: List<String>) = """{"items":[${list.joinToString(",")}]}"""

    private suspend fun setVideo(title: String, videoId: String) {
        val song = app.dao.findSongByPath("Music/$title.mp3")!!.song
        app.dao.updateSong(song.copy(videoUrl = "https://www.youtube.com/watch?v=$videoId"))
    }

    private suspend fun assertViews(vararg views: Long?) =
        repository.songs.assertBecomes(views.toList()) { list -> list.map { it.youtubeViewCount } }

    private suspend fun assertSubscribers(expected: Long?) =
        repository.artists.assertBecomes(listOf(expected)) { list -> list.map { it.popularity } }

    @Test
    fun `cada cancion recibe sus visitas y el artista los suscriptores de su canal mas repetido`() = dbTest {
        repository.refreshYouTubeStatsIfDue(force = true)

        assertViews(100, 100, 7)
        assertSubscribers(5000)
        assertEquals("El vídeo repetido se pide una vez", 1, internet.requests.first().split(VIDEO_1).size - 1)
    }

    @Test
    fun `como mucho una vez al dia, salvo que se fuerce`() = dbTest {
        repository.refreshYouTubeStatsIfDue(force = true)
        assertSubscribers(5000)
        delay(300)
        val asked = internet.requests.size

        repository.refreshYouTubeStatsIfDue()
        delay(300)

        assertEquals(asked, internet.requests.size)
    }

    @Test
    fun `si falla la peticion no se pierden los suscriptores, y si el canal ya no existe si`() = dbTest {
        repository.refreshYouTubeStatsIfDue(force = true)
        assertSubscribers(5000)

        channels = null
        videos[VIDEO_1] = 200L to "oficial"
        repository.refreshYouTubeStatsIfDue(force = true)
        assertViews(200, 200, 7)
        delay(300)
        assertSubscribers(5000)

        channels = emptyMap()
        repository.refreshYouTubeStatsIfDue(force = true)
        assertSubscribers(null)
    }

    @Test
    fun `al cambiar el video de una cancion solo se pide ese`() = dbTest {
        repository.refreshYouTubeStatsForSong(app.song("Music/c.mp3").id, "https://youtu.be/$VIDEO_2")

        assertViews(null, null, 7)
        assertSubscribers(1)
        assertEquals(2, internet.requests.size)
    }

    @Test
    fun `con el modo hermetico se queda lo que habia, sin contar como el refresco del dia`() = dbTest {
        repository.refreshYouTubeStatsIfDue(force = true)
        assertSubscribers(5000)
        delay(300)
        val asked = internet.requests.size
        videos[VIDEO_1] = 200L to "oficial"

        HermeticModePreferences.set(true)
        repository.refreshYouTubeStatsIfDue(force = true)
        delay(300)
        assertEquals(asked, internet.requests.size)
        assertViews(100, 100, 7)

        HermeticModePreferences.set(false)
        repository.refreshYouTubeStatsIfDue(force = true)
        assertViews(200, 200, 7)
    }

    private companion object {
        const val VIDEO_1 = "aaaaaaaaaaa"
        const val VIDEO_2 = "bbbbbbbbbbb"
    }
}
