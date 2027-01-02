package com.untar.ultimusic.data

import android.content.Context
import android.util.Log
import androidx.room.withTransaction
import com.untar.ultimusic.data.db.UltiMusicDatabase
import com.untar.ultimusic.helpers.network.HermeticModeException
import com.untar.ultimusic.services.musicbrainz.MusicBrainzApi
import com.untar.ultimusic.helpers.songs.unknownArtist
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch

/**
 * Rellena solo, en segundo plano, el país de cada artista
 * ([com.untar.ultimusic.data.db.entities.ArtistEntity.country]) preguntando a MusicBrainz (ver
 * [MusicBrainzApi.artistCountry]). Le toca a un artista cuando:
 *
 * - se acaba de crear su perfil (escaneo, editor de metadatos): `countryLookupName` nace null;
 * - viene de una BD de antes de la v36 (quien acaba de instalar o de actualizar): también null;
 * - se ha renombrado: `countryLookupName` ya no coincide con el nombre. Un renombrado que solo
 *   cambia mayúsculas o signos ("Deco27" → "DECO*27") no vuelve a preguntar: el resultado sería el
 *   mismo.
 *
 * En vez de engancharse a cada sitio donde se crea o renombra un artista, observa la tabla entera
 * ([com.untar.ultimusic.data.db.librarydao.LibraryDao.observeArtistCountryStates]): así no se escapa ninguna
 * ruta nueva que alguien añada mañana. `conflate` hace que, si llegan muchos cambios mientras se
 * pregunta (un escaneo), solo se mire el último.
 *
 * Va a una petición por segundo (el freno de MusicBrainz), así que una fonoteca de 300 artistas
 * tarda unos 5 minutos la primera vez. Un fallo de red no marca nada: ese artista se salta hasta el
 * próximo arranque de la app ([failedThisRun]), para no machacar a MusicBrainz sin conexión.
 */
object ArtistCountryFetcher {

    private const val TAG = "ArtistCountry"

    /**
     * Versión de la regla de [MusicBrainzApi.artistCountry]. Súbela cada vez que cambie cómo se
     * decide el país: al arrancar, todos los artistas se vuelven a buscar con la regla nueva.
     * 2: no se pone país a homónimos sin un favorito claro.
     * 3: los homónimos se desempatan por los títulos de las canciones del usuario.
     */
    private const val RULE_VERSION = 3
    private const val PREFS = "artist_country"
    private const val KEY_RULE_VERSION = "rule_version"

    /** Artistas cuya búsqueda ha fallado (red, servicio caído) en este proceso: se reintentan en el
     *  siguiente arranque, no cada vez que cambie la tabla. */
    private val failedThisRun = HashSet<Long>()

    /** Se llama una vez por arranque desde [com.untar.ultimusic.UltiMusicApp] con su ámbito propio. */
    fun start(context: Context, scope: CoroutineScope) {
        val appContext = context.applicationContext
        val db = UltiMusicDatabase.get(appContext)
        val dao = db.libraryDao()

        // Resultados pendientes de guardar. Cada escritura en `artists` hace que Room vuelva a leer
        // la fonoteca ENTERA (observeSongs lleva los artistas como relación) y que se recalculen
        // álbumes, artistas, géneros, países y el diff de cada pestaña. Guardando de uno en uno eran
        // N recargas completas seguidas justo al arrancar; en lote, una por tanda.
        val pending = ArrayList<Triple<Long, String, String?>>()
        var lastFlush = System.currentTimeMillis()
        suspend fun flush() {
            lastFlush = System.currentTimeMillis()
            if (pending.isEmpty()) return
            val batch = pending.toList()
            pending.clear()
            db.withTransaction { for ((id, name, country) in batch) dao.setArtistCountry(id, name, country) }
        }
        suspend fun save(id: Long, name: String, country: String?) {
            pending += Triple(id, name, country)
            if (pending.size >= FLUSH_EVERY || System.currentTimeMillis() - lastFlush >= FLUSH_MS) flush()
        }

        scope.launch {
            // Si la regla de coincidencia ha cambiado desde la última vez, todo lo buscado con la
            // regla vieja vuelve a buscarse (una sola vez por cambio de regla).
            val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (prefs.getInt(KEY_RULE_VERSION, 0) < RULE_VERSION) {
                dao.resetArtistCountryLookups()
                prefs.edit().putInt(KEY_RULE_VERSION, RULE_VERSION).apply()
            }
            // Con el modo hermético no hay nada que recorrer; al desactivarlo llega la lista otra vez.
            combine(dao.observeArtistCountryStates(), HermeticModePreferences.enabled) { rows, hermetic ->
                if (hermetic) emptyList() else rows
            }.conflate().collect { rows ->
                val unknown = unknownArtist(appContext)
                for (row in rows) {
                    if (row.id in failedThisRun) continue
                    val lookup = row.countryLookupName
                    if (lookup != null && sameName(lookup, row.name)) continue
                    if (row.name.isBlank() || row.name == unknown) {
                        save(row.id, row.name, null)
                        continue
                    }
                    val result = lookupWithRetries(row.name, dao.songTitlesOfArtist(row.id, 5))
                    if (result.isSuccess) {
                        save(row.id, row.name, result.getOrNull())
                    } else if (result.exceptionOrNull() is HermeticModeException) {
                        // Se ha activado a mitad: no es un fallo de este artista.
                        break
                    } else {
                        Log.w(TAG, "No se pudo buscar el país de ${row.name}: ${result.exceptionOrNull()?.message}")
                        failedThisRun += row.id
                    }
                }
                // Lo que quede de la tanda, al acabar de recorrerla (si no, los últimos artistas no
                // tendrían bandera hasta el siguiente cambio de la tabla).
                flush()
            }
        }
    }

    /**
     * MusicBrainz contesta 503 "currently busy" a menudo aunque se respete su petición por segundo
     * (comprobado en el móvil: cerca de la mitad de las peticiones de una tanda larga), así que un
     * fallo se reintenta con esperas crecientes antes de dejar al artista para el próximo arranque.
     */
    private suspend fun lookupWithRetries(name: String, titles: List<String>): Result<String?> {
        var last: Exception? = null
        for (wait in RETRY_WAITS_MS) {
            if (wait > 0) delay(wait)
            try {
                return Result.success(MusicBrainzApi.artistCountry(name, titles))
            } catch (e: CancellationException) {
                throw e
            } catch (e: HermeticModeException) {
                return Result.failure(e)
            } catch (e: Exception) {
                last = e
            }
        }
        return Result.failure(last ?: IllegalStateException())
    }

    private val RETRY_WAITS_MS = longArrayOf(0L, 3_000L, 10_000L)

    /** Tamaño máximo de tanda y tiempo máximo que una bandera ya encontrada espera a guardarse. A
     *  ~1 artista por segundo (freno de MusicBrainz), 30 s son unas 20-30 búsquedas por recarga. */
    private const val FLUSH_EVERY = 50
    private const val FLUSH_MS = 30_000L

    /** Mismo nombre salvo mayúsculas y signos: no hace falta volver a preguntar. */
    private fun sameName(a: String, b: String): Boolean =
        a.lowercase().filter { it.isLetterOrDigit() } == b.lowercase().filter { it.isLetterOrDigit() }
}
