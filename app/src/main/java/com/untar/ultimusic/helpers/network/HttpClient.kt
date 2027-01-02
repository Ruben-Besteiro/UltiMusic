package com.untar.ultimusic.helpers.network

import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Lo que comparten todas las conexiones que abre la app. */
object HttpClient {

    /** Con qué nombre y contacto se identifica la app. MusicBrainz lo exige; para las demás APIs es
     *  buena práctica y no cuesta nada. */
    const val USER_AGENT = "UltiMusic/1.0 ( rbesteiro@proton.me )"

    /** Más corto que el de las búsquedas: en [accepts] hay alguien mirando la pantalla y esperando un sí
     *  o un no, así que vale más contestar "no se ha podido comprobar" que tenerlo ocho segundos
     *  delante de un spinner. */
    private const val VALIDATION_TIMEOUT_MS = 5_000

    /**
     * El ÚNICO sitio de la app que abre una conexión (lo vigila `HermeticModeTest`): así el modo hermético
     * vale para todas las APIs, también las futuras. Lanza [HermeticModeException] si está activado.
     */
    fun open(url: String): HttpURLConnection {
        ensureNotHermetic()
        return URL(url).openConnection() as HttpURLConnection
    }

    /** Si [url] responde un 200: sirve para comprobar una clave. Cualquier fallo, también no tener
     *  conexión, es un `false`. */
    suspend fun accepts(url: String, headers: Map<String, String> = emptyMap()): Boolean =
        withContext(Dispatchers.IO) {
            runCatching {
                val connection = open(url).apply {
                    headers.forEach { (name, value) -> setRequestProperty(name, value) }
                    setRequestProperty("User-Agent", USER_AGENT)
                    setRequestProperty("Accept", "application/json")
                    connectTimeout = VALIDATION_TIMEOUT_MS
                    readTimeout = VALIDATION_TIMEOUT_MS
                }
                try {
                    connection.responseCode == HttpURLConnection.HTTP_OK
                } finally {
                    connection.disconnect()
                }
            }.getOrDefault(false)
        }
}
