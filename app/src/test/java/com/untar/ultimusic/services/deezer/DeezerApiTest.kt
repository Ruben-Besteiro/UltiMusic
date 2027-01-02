package com.untar.ultimusic.services.deezer

import com.untar.ultimusic.helpers.network.ApiRateLimitException
import com.untar.ultimusic.testing.FakeInternet
import com.untar.ultimusic.testing.dbTest
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DeezerApiTest {

    @get:Rule val internet = FakeInternet()

    private fun track(id: Int, preview: String = "\"https://ejemplo.test/$id.mp3\"") =
        """{"id":$id,"title":"T$id","preview":$preview,"artist":{"name":"A"},
            "album":{"title":"B","cover_medium":"https://ejemplo.test/c.jpg"}}"""

    @Test
    fun `lee las canciones y descarta las que no tienen fragmento`() = dbTest {
        internet.answer = { """{"data":[${track(1)},${track(2, "\"\"")},${track(3, "null")},{"title":"sin id","preview":"https://x"}]}""" }
        val page = DeezerApi.search("queen")
        assertEquals(
            listOf(DeezerApi.PreviewTrack(1, "T1", "A", "B", "https://ejemplo.test/c.jpg", "https://ejemplo.test/1.mp3")), page.tracks
        )
        assertEquals("Cuentan también las descartadas", 4, page.nextIndex)
        assertFalse(page.hasMore)
    }

    @Test
    fun `sin album ni caratula tambien sirve`() = dbTest {
        internet.answer = { """{"data":[{"id":1,"title":"T","preview":"https://x","album":{"title":"","cover_medium":null}}]}""" }
        val track = DeezerApi.search("q").tracks.single()
        assertEquals("", track.artist)
        assertNull(track.albumTitle)
        assertNull(track.coverUrl)
    }

    @Test
    fun `hay mas paginas si esta viene llena y Deezer lo dice`() = dbTest {
        val full = (1..25).joinToString(",") { track(it) }
        internet.answer = { """{"data":[$full],"next":"https://x"}""" }
        val page = DeezerApi.search("q", index = 25)
        assertTrue(page.hasMore)
        assertEquals(50, page.nextIndex)
        assertTrue("index=25" in internet.requests.single())
        internet.answer = { """{"data":[$full]}""" }
        assertFalse(DeezerApi.search("q").hasMore)
    }

    @Test
    fun `los fragmentos caducan, asi que se pide cada vez`() = dbTest {
        internet.answer = { track(7) }
        repeat(2) { assertEquals("https://ejemplo.test/7.mp3", DeezerApi.freshPreviewUrl(7)) }
        assertEquals(2, internet.requests.size)
        internet.answer = { track(7, "\"\"") }
        assertNull(DeezerApi.freshPreviewUrl(7))
    }

    @Test
    fun `isrc`() = dbTest {
        internet.answer = { """{"id":1,"isrc":"GBUM71029604"}""" }
        assertEquals("GBUM71029604", DeezerApi.isrcOf(1))
        for (none in listOf("""{"id":1,"isrc":null}""", """{"id":1,"isrc":""}""", """{"id":1}""")) {
            internet.answer = { none }
            assertNull(none, DeezerApi.isrcOf(1))
        }
    }

    @Test
    fun `los errores llegan con un 200`() {
        internet.answer = { """{"error":{"type":"DataException","message":"no data","code":800}}""" }
        assertThrows(IOException::class.java) { dbTest { DeezerApi.search("q") } }

        internet.answer = { """{"error":{"type":"Exception","message":"Quota limit exceeded","code":4}}""" }
        assertThrows(ApiRateLimitException::class.java) { dbTest { DeezerApi.search("q") } }
        val asked = internet.requests.size
        assertThrows(ApiRateLimitException::class.java) { dbTest { DeezerApi.search("q") } }
        assertEquals(asked, internet.requests.size)
    }
}
