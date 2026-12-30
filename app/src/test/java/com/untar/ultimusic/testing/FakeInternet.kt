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
 * ninguna sale de verdad. [requests] son las direcciones pedidas, en orden.
 *
 * El test tiene que usar `RobolectricTestRunner`: sin él se carga otra copia de esta clase, y Java no deja
 * instalarla dos veces en el mismo proceso.
 */
class FakeInternet : ExternalResource() {

    var answer: (url: String) -> String?
        get() = current
        set(value) { current = value }

    val requests: List<String> get() = asked

    override fun before() {
        install
        asked.clear()
        current = { null }
    }

    override fun after() { current = { null } }

    private class Connection(url: URL) : HttpURLConnection(url) {
        private val body by lazy { asked += url.toString(); current(url.toString()) }
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
        override fun getResponseCode() = if (body != null) HTTP_OK else HTTP_INTERNAL_ERROR
        override fun getOutputStream() = ByteArrayOutputStream() // lo que se manda no se mira
        override fun getInputStream() = ByteArrayInputStream(body.orEmpty().toByteArray())
    }

    private companion object {
        @Volatile var current: (String) -> String? = { null }
        val asked = CopyOnWriteArrayList<String>()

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
