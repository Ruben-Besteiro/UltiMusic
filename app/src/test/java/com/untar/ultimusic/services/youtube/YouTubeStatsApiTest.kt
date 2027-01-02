package com.untar.ultimusic.services.youtube

import androidx.test.core.app.ApplicationProvider
import com.untar.ultimusic.services.youtube.YouTubeStatsApi.VideoStats
import com.untar.ultimusic.testing.FakeInternet
import com.untar.ultimusic.testing.dbTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Lectura de las respuestas; qué se hace con ellas, en `YouTubeStatsTest`. */
@RunWith(RobolectricTestRunner::class)
class YouTubeStatsApiTest {

    @get:Rule val internet = FakeInternet()

    @Before
    fun key() {
        YouTubeApiKeyStore.init(ApplicationProvider.getApplicationContext())
        YouTubeApiKeyStore.save("AIza" + "x".repeat(35))
    }

    @Test
    fun `visitas y canal, saltando lo que venga incompleto`() = dbTest {
        internet.answer = {
            """{"items":[
                {"id":"a","snippet":{"channelId":"canal"},"statistics":{"viewCount":"12345678901"}},
                {"id":"b","statistics":{"viewCount":"7"}},
                {"id":"sin visitas","snippet":{"channelId":"canal"},"statistics":{}},
                {"statistics":{"viewCount":"1"}}]}"""
        }
        assertEquals(
            mapOf("a" to VideoStats(12_345_678_901, "canal"), "b" to VideoStats(7, null)),
            YouTubeStatsApi.videoStats(listOf("a", "b", "sin visitas", "borrado"))
        )
    }

    @Test
    fun `suscriptores, sin los canales que los ocultan`() = dbTest {
        internet.answer = {
            """{"items":[{"id":"a","statistics":{"subscriberCount":"500"}},{"id":"b","statistics":{"hiddenSubscriberCount":true}}]}"""
        }
        assertEquals(mapOf("a" to 500L), YouTubeStatsApi.channelStats(listOf("a", "b")))
    }

    @Test
    fun `no saber los suscriptores no es lo mismo que no tener`() = dbTest {
        internet.answer = { null }
        assertNull(YouTubeStatsApi.channelStats(listOf("a")))
        assertEquals(emptyMap<Any, Any>(), YouTubeStatsApi.videoStats(listOf("a")))
        internet.answer = { """{"items":[]}""" }
        assertEquals(emptyMap<Any, Any>(), YouTubeStatsApi.channelStats(listOf("a")))
    }

    @Test
    fun `sin nada que preguntar no se gasta cuota, y como mucho 50 por peticion`() {
        dbTest { YouTubeStatsApi.videoStats(emptyList()); YouTubeStatsApi.channelStats(emptyList()) }
        assertEquals(0, internet.requests.size)
        assertThrows(IllegalArgumentException::class.java) { dbTest { YouTubeStatsApi.videoStats(List(51) { "$it" }) } }
    }
}
