package com.untar.ultimusic.testing

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLConnection
import java.net.URLStreamHandler
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.rules.ExternalResource

/**
 * Internet para los tests: cada petición `https` la contesta [answer] (null = el servidor falla) y
 * ninguna sale de verdad. [requests] son las direcciones pedidas, en orden, y [sent] lo que se mandó en
 * cada una. Para contestar con otro código, [answer] llama a [fail]; para no tener conexión, lanza una
 * `IOException`.
 *
 * El test tiene que usar `RobolectricTestRunner`: sin él se carga otra copia de esta clase, y Java no deja
 * instalarla dos veces en el mismo proceso.
 */
class FakeInternet : ExternalResource() {

    var answer: (url: String) -> String?
        get() = current
        set(value) { current = value }

    val requests: List<String> get() = asked
    val sent: List<String> get() = bodies

    fun fail(code: Int, vararg headers: Pair<String, String>): Nothing = throw Refusal(code, headers.toMap())

    private class Refusal(val code: Int, val headers: Map<String, String>) : RuntimeException()

    override fun before() {
        install
        asked.clear()
        bodies.clear()
        forgetApiLimits()
        current = { null }
    }

    override fun after() { current = { null } }

    private class Connection(url: URL) : HttpURLConnection(url) {
        private val output = ByteArrayOutputStream()
        private var refusal: Refusal? = null
        private val body by lazy {
            asked += url.toString()
            bodies += output.toString("UTF-8")
            try { current(url.toString()) } catch (e: Refusal) { refusal = e; null }
        }
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
        override fun getResponseCode() = if (body != null) HTTP_OK else refusal?.code ?: HTTP_INTERNAL_ERROR
        override fun getHeaderField(name: String) = refusal?.headers?.get(name)
        override fun getOutputStream() = output
        override fun getInputStream() = ByteArrayInputStream(body.orEmpty().toByteArray())
    }

    private companion object {
        @Volatile var current: (String) -> String? = { null }
        val asked = CopyOnWriteArrayList<String>()
        val bodies = CopyOnWriteArrayList<String>()

        // Java solo deja ponerlo una vez por proceso.
        val install by lazy {
            URL.setURLStreamHandlerFactory { protocol ->
                if (protocol != "https") null
                else object : URLStreamHandler() {
                    override fun openConnection(url: URL): URLConnection = Connection(url)
                }
            }
        }
    }
}
