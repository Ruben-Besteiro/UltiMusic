package com.untar.ultimusic.helpers.network

import com.untar.ultimusic.testing.FakeInternet
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class HttpClientTest {

    @get:Rule val internet = FakeInternet()

    @Test
    fun `una clave vale si el servidor responde bien`() = runBlocking {
        internet.answer = { "{}" }
        assertTrue(HttpClient.accepts("https://ejemplo.test/clave"))
        assertEquals(listOf("https://ejemplo.test/clave"), internet.requests)
    }

    @Test
    fun `no vale si responde un error o no hay conexion`() = runBlocking {
        internet.answer = { null }
        assertFalse(HttpClient.accepts("https://ejemplo.test/clave"))
        internet.answer = { throw IOException("sin conexión") }
        assertFalse(HttpClient.accepts("https://ejemplo.test/clave"))
        assertFalse(HttpClient.accepts("esto no es una dirección"))
    }
}
