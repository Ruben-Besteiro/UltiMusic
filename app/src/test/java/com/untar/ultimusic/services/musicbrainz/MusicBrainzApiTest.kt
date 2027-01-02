package com.untar.ultimusic.services.musicbrainz

import com.untar.ultimusic.model.StoreLink
import com.untar.ultimusic.testing.FakeInternet
import com.untar.ultimusic.testing.dbTest
import com.untar.ultimusic.testing.skipMusicBrainzPause
import java.io.IOException
import java.lang.management.ManagementFactory
import java.net.URLDecoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MusicBrainzApiTest {

    @get:Rule val internet = FakeInternet()

    @Before fun noPause() = skipMusicBrainzPause()

    /** [reply] recibe la dirección ya descodificada. */
    private fun answer(reply: (String) -> String?) {
        internet.answer = { url -> skipMusicBrainzPause(); reply(URLDecoder.decode(url, "UTF-8").removePrefix("https://musicbrainz.org/ws/2/")) }
    }

    // --- País ---

    private fun artist(id: String, name: String, country: String?, vararg aliases: String) =
        """{"id":"$id","name":"$name","sort-name":"$name","score":100,"country":${country?.let { "\"$it\"" }},
            "aliases":[${aliases.joinToString(",") { """{"name":"$it"}""" }}]}"""

    /** [recordings]: cuántas grabaciones con esos títulos tiene cada artista. */
    private fun artists(vararg found: String, recordings: Map<String, Int> = emptyMap()) = answer { url ->
        if (url.startsWith("artist/")) """{"artists":[${found.joinToString(",")}]}"""
        else """{"count":${recordings[url.substringAfter("arid:").substringBefore(' ')] ?: 0}}"""
    }

    @Test
    fun `encuentra al artista por nombre o por alias, sin fijarse en signos ni tildes`() = dbTest {
        artists(artist("1", "Deco Otro", "US"), artist("2", "DECO*27", "JP"))
        assertEquals("JP", MusicBrainzApi.artistCountry("Deco27", emptyList()))
        artists(artist("1", "周杰倫", "TW", "Jay Chou"))
        assertEquals("TW", MusicBrainzApi.artistCountry("Jay Chou", emptyList()))
        artists(artist("1", "Beyoncé", "US"))
        assertEquals("US", MusicBrainzApi.artistCountry("Beyonce", emptyList()))
    }

    @Test
    fun `solo parecido no vale, ni sin pais`() = dbTest {
        artists(artist("1", "Queens", "GB"))
        assertNull(MusicBrainzApi.artistCountry("Queen", emptyList()))
        artists(artist("1", "Queen", null))
        assertNull(MusicBrainzApi.artistCountry("Queen", emptyList()))
        artists()
        assertNull(MusicBrainzApi.artistCountry("Queen", emptyList()))
        val asked = internet.requests.size
        assertNull(MusicBrainzApi.artistCountry("???", emptyList()))
        assertEquals(asked, internet.requests.size)
    }

    @Test
    fun `entre homonimos decide quien tiene las canciones del usuario`() = dbTest {
        val both = arrayOf(artist("malaui", "XI", "MW"), artist("japon", "xi", "JP"))
        artists(*both, recordings = mapOf("japon" to 3))
        assertEquals("JP", MusicBrainzApi.artistCountry("xi", listOf("Freedom Dive")))
        assertTrue(URLDecoder.decode(internet.requests.last(), "UTF-8").contains("recording:\"Freedom Dive\""))

        artists(*both, recordings = mapOf("japon" to 1, "malaui" to 1))
        assertNull("Empate", MusicBrainzApi.artistCountry("xi", listOf("Freedom Dive")))
        artists(*both)
        assertNull("Ninguno las tiene", MusicBrainzApi.artistCountry("xi", listOf("Freedom Dive")))
        assertNull("Sin títulos no se adivina", MusicBrainzApi.artistCountry("xi", emptyList()))
    }

    @Test
    fun `homonimos del mismo pais no hacen dudar`() = dbTest {
        artists(artist("1", "Queen", "GB"), artist("2", "Queen", "GB"))
        assertEquals("GB", MusicBrainzApi.artistCountry("Queen", listOf("a")))
        assertEquals(1, internet.requests.size)
    }

    @Test
    fun `si el servicio esta ocupado se reintenta`() = dbTest {
        answer { if (internet.requests.size == 1) internet.fail(503) else """{"artists":[${artist("1", "Queen", "GB")}]}""" }
        assertEquals("GB", MusicBrainzApi.artistCountry("Queen", emptyList()))
    }

    @Test
    fun `como mucho una peticion por segundo`() = dbTest {
        internet.answer = { """{"artists":[]}""" }
        fun now() = ManagementFactory.getRuntimeMXBean().uptime
        MusicBrainzApi.discography("a")
        val first = now()
        MusicBrainzApi.discography("b")
        assertTrue(now() - first >= 1_000)
    }

    // --- Discografía ---

    private fun release(date: String?, vararg discs: List<String>) = """{"date":${date?.let { "\"$it\"" }},"media":[${
        discs.joinToString(",") { tracks ->
            """{"tracks":[${tracks.mapIndexed { i, t -> """{"title":"$t","position":${i + 1},"length":${(i + 1) * 1000}}""" }.joinToString(",")}]}"""
        }
    }]}"""

    /** Queen con un solo álbum "A", que tiene estas ediciones. */
    private fun album(vararg releases: String) = discography("A" to releases.toList())

    private fun discography(vararg albums: Pair<String, List<String>?>, artists: String = artist("q", "Queen", "GB")) = answer { url ->
        when {
            url.startsWith("artist/") -> """{"artists":[$artists]}"""
            url.startsWith("release-group/") -> """{"release-groups":[${
                albums.mapIndexed { i, (title, _) -> """{"id":"$title","title":"$title","first-release-date":"${1990 - i}-01-01"}""" }.joinToString(",")
            }]}"""
            else -> albums.toMap().getValue(url.substringAfter("release-group=").substringBefore('&'))
                ?.let { """{"releases":[${it.joinToString(",")}]}""" }
        }
    }

    private suspend fun tracks() = MusicBrainzApi.discography("Queen").single().tracks.map { it.title }

    @Test
    fun `albumes por fecha, con sus pistas`() = dbTest {
        discography("Nuevo" to listOf(release("1990", listOf("n1"))), "Viejo" to listOf(release("1989", listOf("v1", "v2"))))
        val albums = MusicBrainzApi.discography("Queen")
        assertEquals(listOf("Viejo" to 1989, "Nuevo" to 1990), albums.map { it.title to it.year })
        assertEquals("https://coverartarchive.org/release-group/Viejo/front-250", albums[0].coverUrl)
        assertEquals(listOf(Triple("v1", 1, 1_000L), Triple("v2", 2, 2_000L)), albums[0].tracks.map { Triple(it.title, it.trackNumber, it.durationMs) })
    }

    @Test
    fun `de cada album, la edicion con el numero de pistas mas repetido y mas antigua`() = dbTest {
        album(
            release("1970", listOf("promo")), release("2011", listOf("a", "b", "extra")),
            release("1994", listOf("a2", "b2")), release("1975", listOf("a", "b")), release(null, listOf("a3", "b3"))
        )
        assertEquals(listOf("a", "b"), tracks())
    }

    @Test
    fun `un vinilo partido en caras no manda sobre la edicion normal`() = dbTest {
        album(
            release("1975", listOf("a"), listOf("b", "c")), release("1975", listOf("a"), listOf("b", "c")),
            release("1980", listOf("a", "b", "c", "d"))
        )
        assertEquals(listOf("a", "b", "c", "d"), tracks())
        album(release("1975", listOf("a"), listOf("b", "c")))
        assertEquals(listOf(1, 2, 2), MusicBrainzApi.discography("Queen").single().tracks.map { it.discNumber })
    }

    @Test
    fun `un album que falla no tira los demas, y se reintenta una vez`() = dbTest {
        discography("Roto" to null, "Vacío" to emptyList(), "Bien" to listOf(release("1980", listOf("a"))))
        assertEquals(listOf("Bien"), MusicBrainzApi.discography("Queen").map { it.title })
        assertEquals(2, internet.requests.count { "release-group=Roto" in it })
    }

    @Test
    fun `de un solo album no se piden los demas`() = dbTest {
        discography("Jazz" to listOf(release("1978", listOf("j"))), "Innuendo" to listOf(release("1991", listOf("i"))))
        assertEquals(listOf("Innuendo"), MusicBrainzApi.discography("Queen", "innuendo").map { it.title })
        assertEquals("Artista, lista de álbumes y pistas", 3, internet.requests.size)
        assertTrue(internet.requests.none { "release-group=Jazz" in it })
    }

    @Test
    fun `el titulo exacto gana a los parecidos, que solo valen si no lo hay`() = dbTest {
        discography("Queen" to listOf(release("1973", listOf("a"))), "Queen II" to listOf(release("1974", listOf("b"))))
        assertEquals(listOf("Queen"), MusicBrainzApi.discography("Queen", "Queen").map { it.title })
        assertEquals(listOf("Queen II"), MusicBrainzApi.discography("Queen", "Queen II").map { it.title })
        discography("Jazz" to listOf(release("1978", listOf("j"))), "Innuendo" to listOf(release("1991", listOf("i"))))
        assertEquals(listOf("Jazz"), MusicBrainzApi.discography("Queen", "Jazz (Deluxe)").map { it.title })
    }

    @Test
    fun `si el album no esta en el catalogo no se piden pistas`() = dbTest {
        discography("Jazz" to listOf(release("1978", listOf("j"))))
        assertEquals(0, MusicBrainzApi.discography("Queen", "Innuendo").size)
        assertEquals(2, internet.requests.size)
    }

    @Test
    fun `si falla el unico album, es un fallo y no un catalogo vacio`() {
        discography("Jazz" to null, "Innuendo" to listOf(release("1991", listOf("i"))))
        assertThrows(IOException::class.java) { dbTest { MusicBrainzApi.discography("Queen", "Jazz") } }
    }

    /** Cada dirección contesta 503 las [times] primeras veces, como hace MusicBrainz cuando está saturado. */
    private fun busyFirst(times: Int) {
        val reply = internet.answer
        val refused = HashMap<String, Int>()
        internet.answer = { url ->
            skipMusicBrainzPause()
            if (refused.merge(url, 1, Int::plus)!! <= times) internet.fail(503, "Retry-After" to "1")
            reply(url)
        }
    }

    @Test
    fun `con el servicio saturado la discografia sale entera`() = dbTest {
        discography("B" to listOf(release("1990", listOf("b"))), "A" to listOf(release("1989", listOf("a"))))
        busyFirst(5)
        assertEquals(listOf("A", "B"), MusicBrainzApi.discography("Queen").map { it.title })
    }

    @Test
    fun `con el servicio saturado las tiendas salen igual`() = dbTest {
        stores(relations(BUY to "https://tienda.test"))
        busyFirst(5)
        assertEquals(listOf("tienda.test"), stores().map { it.name })
        assertTrue("Saturado no es lo mismo que no conocer el ISRC", internet.requests.none { "recording/?" in it })
    }

    @Test
    fun `si sigue saturado acaba rindiendose`() {
        answer { internet.fail(503) }
        assertThrows(IOException::class.java) { dbTest { MusicBrainzApi.discography("Queen") } }
        assertEquals(12, internet.requests.size)
    }

    @Test
    fun `entre reintentos tambien se respeta una peticion por segundo`() = dbTest {
        internet.answer = { if (internet.requests.size < 2) internet.fail(503) else """{"artists":[]}""" }
        val start = ManagementFactory.getRuntimeMXBean().uptime
        MusicBrainzApi.discography("Queen")
        assertEquals(2, internet.requests.size)
        assertTrue(ManagementFactory.getRuntimeMXBean().uptime - start >= 1_000)
    }

    @Test
    fun `el artista tiene que ser ese, o casi seguro`() = dbTest {
        val albums = arrayOf<Pair<String, List<String>?>>("A" to listOf(release("1980", listOf("a"))))
        discography(*albums, artists = """{"id":"q","name":"Quen","score":95}""")
        assertEquals(1, MusicBrainzApi.discography("Queen").size)
        discography(*albums, artists = """{"id":"q","name":"Quen","score":94}""")
        assertEquals(0, MusicBrainzApi.discography("Queen").size)
    }

    @Test
    fun `un fallo no se confunde con no encontrar al artista`() {
        answer { null }
        assertThrows(IOException::class.java) { dbTest { MusicBrainzApi.discography("Queen") } }
        assertThrows(IOException::class.java) { dbTest { MusicBrainzApi.downloadStores("a", "b", null) } }
    }

    // --- Tiendas ---

    private fun relations(vararg links: Pair<String, String>) = links.joinToString(",", "[", "]") { (type, url) ->
        """{"type":"$type","url":{"resource":"$url"}}"""
    }

    /** Una grabación con estos enlaces y estos lanzamientos (estado -> enlaces). */
    private fun stores(recording: String = "[]", vararg releases: Pair<String, String>) = answer { url ->
        when {
            url.startsWith("isrc/") -> """{"recordings":[{"id":"r"}]}"""
            url.startsWith("release?") ->
                """{"releases":[${releases.joinToString(",") { (status, links) -> """{"status":"$status","relations":$links}""" }}]}"""
            else -> """{"relations":$recording}"""
        }
    }

    private suspend fun stores() = MusicBrainzApi.downloadStores("a", "b", "GBUM71029604")

    @Test
    fun `una fila por tienda, sin Apple ni enlaces que no son de descarga`() = dbTest {
        stores(
            relations(BUY to "https://queen.bandcamp.com/track/a", "streaming" to "https://ejemplo.test"),
            "Official" to relations(
                BUY to "https://queen.bandcamp.com/album/b", BUY to "https://www.qobuz.com/x", BUY to "https://music.apple.com/x",
                BUY to "https://www.amazon.co.uk/x", BUY to "https://www.tienda.test/x"
            )
        )
        assertEquals(
            listOf(
                StoreLink("Bandcamp", "https://queen.bandcamp.com/track/a", free = false), StoreLink("Qobuz", "https://www.qobuz.com/x", false),
                StoreLink("Amazon", "https://www.amazon.co.uk/x", false), StoreLink("tienda.test", "https://www.tienda.test/x", false)
            ),
            stores()
        )
    }

    @Test
    fun `las gratis solo si no se vende en ningun sitio`() = dbTest {
        stores(relations(FREE to "https://a.bandcamp.com/x", FREE to "https://gratis.test/x"))
        assertEquals(listOf("Bandcamp", "gratis.test"), stores().map { it.name })
        stores(
            relations(FREE to "https://a.bandcamp.com/gratis", FREE to "https://gratis.test/x"),
            "Official" to relations(BUY to "https://a.bandcamp.com/pago")
        )
        assertEquals(listOf(StoreLink("Bandcamp", "https://a.bandcamp.com/pago", free = false)), stores())
    }

    @Test
    fun `nada de lanzamientos piratas`() = dbTest {
        stores(relations(BUY to "https://buena.test"), "Bootleg" to relations(BUY to "https://pirata.test"), "Official" to "[]")
        assertEquals(listOf("buena.test"), stores().map { it.name })
        stores(relations(BUY to "https://buena.test"), "Bootleg" to relations(BUY to "https://pirata.test"))
        assertEquals("Si solo existe en piratas, tampoco los suyos", emptyList<StoreLink>(), stores())
    }

    @Test
    fun `si no conoce el isrc busca por titulo, sin directos ni parecidos`() = dbTest {
        answer { url ->
            when {
                url.startsWith("isrc/") -> internet.fail(404)
                url.startsWith("recording/?") -> """{"recordings":[
                    {"id":"directo","title":"Hello","score":100,"disambiguation":"live at BBC"},
                    {"id":"otra","title":"Skyfall","score":100},{"id":"dudosa","title":"Hello","score":80},
                    {"id":"buena","title":"Hello","score":100}]}"""
                url.startsWith("release?") -> """{"releases":[]}"""
                "/buena?" in url -> """{"relations":${relations(BUY to "https://tienda.test")}}"""
                else -> null
            }
        }
        assertEquals(listOf("tienda.test"), MusicBrainzApi.downloadStores("Hello", "Adele", "GBUM71029604").map { it.name })
    }

    private companion object {
        const val BUY = "purchase for download"
        const val FREE = "download for free"
    }
}
