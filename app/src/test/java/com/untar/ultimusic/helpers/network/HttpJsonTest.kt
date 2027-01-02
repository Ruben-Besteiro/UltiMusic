package com.untar.ultimusic.helpers.network

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.untar.ultimusic.data.db.cache.ApiCacheDao
import com.untar.ultimusic.data.db.cache.ApiCacheDatabase
import com.untar.ultimusic.data.db.cache.ApiCacheEntity
import com.untar.ultimusic.testing.FakeInternet
import java.io.IOException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Caché, límite de peticiones y reintentos, comunes a todas las APIs. */
@RunWith(RobolectricTestRunner::class)
class HttpJsonTest {

    @get:Rule val internet = FakeInternet()

    private val database = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(), ApiCacheDatabase::class.java
    ).allowMainThreadQueries().build()
    private val guard = RateLimitGuard("Prueba")

    // La caché es un `object`: se le presta una base de datos solo mientras dura el test.
    private fun useCache(dao: ApiCacheDao?) =
        ApiCache.javaClass.getDeclaredField("dao").apply { isAccessible = true }.set(ApiCache, dao)

    @Before fun open() = useCache(database.apiCacheDao())

    @After
    fun close() {
        useCache(null)
        database.close()
    }

    private fun get(url: String = URL, useCache: Boolean = true) =
        HttpJson.get(url, "Prueba", guard, useCache = useCache)

    @Test
    fun `lo ya pedido sale de la cache`() {
        internet.answer = { "año ñ 日本" }
        assertEquals("año ñ 日本", get())
        internet.answer = { null }
        assertEquals("año ñ 日本", get())
        assertEquals(1, internet.requests.size)
    }

    @Test
    fun `sin cache se pide cada vez y no se guarda`() {
        internet.answer = { "a" }
        get(useCache = false)
        get(useCache = false)
        assertEquals(2, internet.requests.size)
        assertEquals(0, database.apiCacheDao().count())
    }

    @Test
    fun `a la semana caduca`() {
        val week = ApiCache.DEFAULT_TTL_MS
        database.apiCacheDao().put(ApiCacheEntity(URL, "vieja", System.currentTimeMillis() - week - 60_000))
        database.apiCacheDao().put(ApiCacheEntity("$URL/2", "aún vale", System.currentTimeMillis() - week + 60_000))
        internet.answer = { "nueva" }
        assertEquals("nueva", get())
        assertEquals("aún vale", get("$URL/2"))
    }

    @Test
    fun `al pasar de 500 se tiran las 100 mas viejas`() {
        val now = System.currentTimeMillis()
        repeat(500) { database.apiCacheDao().put(ApiCacheEntity("$URL/$it", "x", now - 1_000 + it)) }
        internet.answer = { "nueva" }
        get("$URL/nueva")
        assertEquals(401, database.apiCacheDao().count())
        assertEquals(null, ApiCache.get("$URL/99"))
        assertEquals("x", ApiCache.get("$URL/100"))
        assertEquals("nueva", ApiCache.get("$URL/nueva"))
    }

    @Test
    fun `un error no se guarda ni se reintenta`() {
        internet.answer = { internet.fail(404) }
        assertThrows(IOException::class.java) { get() }
        assertEquals(1, internet.requests.size)
        internet.answer = { "ya va" }
        assertEquals("ya va", get())
    }

    @Test
    fun `un corte de conexion se reintenta solo`() {
        internet.answer = { if (internet.requests.size < 3) throw IOException("sin conexión") else "a la tercera" }
        assertEquals("a la tercera", get())
    }

    @Test
    fun `un servicio saturado se reintenta solo`() {
        for (code in listOf(502, 503, 504)) {
            val before = internet.requests.size
            internet.answer = { if (internet.requests.size < before + 3) internet.fail(code) else "a la tercera" }
            assertEquals("a la tercera", get("$URL/$code"))
        }
    }

    @Test
    fun `si sigue saturado, sube el codigo`() {
        internet.answer = { internet.fail(503) }
        assertEquals(503, assertThrows(HttpStatusException::class.java) { get() }.code)
        assertEquals(3, internet.requests.size)
    }

    @Test
    fun `si no vuelve, sube el fallo original`() {
        internet.answer = { throw IOException("sin conexión") }
        assertEquals("sin conexión", assertThrows(IOException::class.java) { get() }.message)
        assertEquals(3, internet.requests.size)
    }

    @Test
    fun `tras un limite de peticiones no se pide nada mas, pero la cache sigue`() {
        internet.answer = { "guardada" }
        get()
        for (code in listOf(429, 403)) {
            guard.onSuccess()
            internet.answer = { internet.fail(code) }
            assertThrows(ApiRateLimitException::class.java) { get("$URL/$code") }
            val asked = internet.requests.size
            assertThrows(ApiRateLimitException::class.java) { get("$URL/otra") }
            assertEquals(asked, internet.requests.size)
            assertEquals("guardada", get())
        }
    }

    @Test
    fun `se espera lo que diga el servidor, entre 15 minutos y una hora`() {
        fun wait(header: String?) = assertThrows(ApiRateLimitException::class.java) { guard.rateLimited(header) }.totalCooldownMs / 60_000
        assertEquals(15, wait(null))
        assertEquals(15, wait("5"))
        assertEquals(30, wait("1800"))
        assertEquals(60, wait("999999"))
        assertEquals(15, wait("Wed, 21 Oct 2026 07:28:00 GMT"))
    }

    @Test
    fun `un 401 dice si lo que falla es la clave`() {
        fun invalid(vararg headers: Pair<String, String>): Boolean {
            internet.answer = { internet.fail(401, *headers) }
            return assertThrows(ApiUnauthorizedException::class.java) { get() }.invalidToken
        }
        assertTrue(invalid("WWW-Authenticate" to """Bearer realm="x", error="invalid_token""""))
        assertTrue("Sin más detalle se supone que sí", invalid())
        assertFalse(invalid("WWW-Authenticate" to """Bearer error=invalid_request"""))
    }

    private companion object { const val URL = "https://ejemplo.test/datos" }
}
