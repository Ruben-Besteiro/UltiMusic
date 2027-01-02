package com.untar.ultimusic.services.lrclib

import com.untar.ultimusic.testing.FakeInternet
import com.untar.ultimusic.testing.dbTest
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LrcLibApiTest {

    @get:Rule val internet = FakeInternet()

    private fun item(
        name: String, synced: String? = null, plain: String? = null, duration: String = "200.0", instrumental: Boolean = false
    ) = """{"id":1,"trackName":"$name","artistName":"Ado","albumName":null,"duration":$duration,"instrumental":$instrumental,
        "syncedLyrics":${synced?.let { "\"$it\"" }},"plainLyrics":${plain?.let { "\"$it\"" }}}"""

    private fun answer(vararg items: String) { internet.answer = { "[${items.joinToString(",")}]" } }

    @Test
    fun `primero las sincronizadas y, entre iguales, las que duran lo mismo`() = dbTest {
        answer(
            item("plana", plain = "x"), item("plana y dura igual", plain = "x", duration = "100.4"),
            item("sincronizada", synced = "[00:01]x"), item("la buena", synced = "[00:01]x", duration = "101"),
            item("otra sincronizada", synced = "[00:01]x", duration = "102")
        )
        val found = LrcLibApi.search("t", "a", songDurationMs = 100_000)
        assertEquals(
            listOf("la buena", "sincronizada", "otra sincronizada", "plana y dura igual", "plana"), found.map { it.trackName }
        )
        assertEquals(listOf(true, false, false, true, false), found.map { it.durationMatches })
    }

    @Test
    fun `no ofrece instrumentales ni resultados sin letra`() = dbTest {
        answer(
            item("instrumental", plain = "x", instrumental = true), item("sin letra"), item("vacía", synced = "", plain = " "),
            item("texto null", plain = "null"), item("con letra", plain = "x")
        )
        val found = LrcLibApi.search("algo", songDurationMs = 0)
        assertEquals(listOf("con letra"), found.map { it.trackName })
        assertEquals(null, found.single().albumName)
        assertEquals(null, found.single().syncedLyrics)
    }

    @Test
    fun `sin duracion por algun lado no se dice que dure igual`() = dbTest {
        answer(item("a", plain = "x", duration = "null"))
        assertEquals(null, LrcLibApi.search("t", "a", 100_000).single().durationMs)
        assertEquals(false, LrcLibApi.search("t", "a", 100_000).single().durationMatches)
        answer(item("a", plain = "x", duration = "0"))
        assertEquals(false, LrcLibApi.search("t", "a", 0).single().durationMatches)
    }

    @Test
    fun `la busqueda automatica si ve los instrumentales`() = dbTest {
        answer(item("a", instrumental = true))
        assertEquals(true, LrcLibApi.searchCandidates("a", "", null).single().instrumental)
    }

    @Test
    fun `pregunta por lo que hay, bien codificado`() = dbTest {
        answer()
        LrcLibApi.search("Tú & yo", "Ñu", 0)
        LrcLibApi.search("libre", 0)
        LrcLibApi.searchCandidates("t", "", " ")
        LrcLibApi.searchCandidates("t", "a", "b")
        assertEquals(
            listOf(
                "track_name=T%C3%BA+%26+yo&artist_name=%C3%91u", "q=libre", "track_name=t",
                "track_name=t&artist_name=a&album_name=b"
            ),
            internet.requests.map { it.removePrefix("https://lrclib.net/api/search?") }
        )
    }

    @Test
    fun `un fallo no se confunde con no encontrar nada`() {
        assertThrows(IOException::class.java) { dbTest { LrcLibApi.search("t", "a", 0) } }
        answer()
        dbTest { assertEquals(emptyList<Any>(), LrcLibApi.search("t", "a", 0)) }
    }
}
