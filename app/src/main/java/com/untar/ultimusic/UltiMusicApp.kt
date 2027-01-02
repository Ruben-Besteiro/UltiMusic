package com.untar.ultimusic

import android.app.Application
import com.untar.ultimusic.data.ArtistGroupingPreferences
import com.untar.ultimusic.data.CollectionShuffleStore
import com.untar.ultimusic.data.HermeticModePreferences
import com.untar.ultimusic.data.libraryrepository.LibraryRepository
import com.untar.ultimusic.data.PlaylistHistoryStore
import com.untar.ultimusic.data.PlaylistResumeStore
import com.untar.ultimusic.data.SettingsPreferences
import com.untar.ultimusic.data.SortPreferences
import com.untar.ultimusic.data.playlist.PlaylistRepository
import com.untar.ultimusic.helpers.network.ApiCache
import com.untar.ultimusic.services.genius.GeniusTokenStore
import com.untar.ultimusic.services.youtube.YouTubeApiKeyStore
import com.untar.ultimusic.services.youtube.YouTubeStatsRefresh
import com.untar.ultimusic.recount.RecountReminder
import com.untar.ultimusic.recount.RecountReminderWorker
import com.untar.ultimusic.appearance.AppLocale
import com.untar.ultimusic.services.android.CrashLogger
import com.untar.ultimusic.services.mlkit.LanguageDetector
import com.untar.ultimusic.helpers.network.NetworkImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch

/**
 * Existe solo para darles un `Context` a [ApiCache], [GeniusTokenStore], [YouTubeApiKeyStore],
 * [YouTubeStatsRefresh], [SortPreferences], [ArtistGroupingPreferences], [PlaylistResumeStore],
 * [PlaylistHistoryStore], [CollectionShuffleStore], [PlaylistRepository] y [RecountReminder] antes de
 * que exista ninguna pantalla, y para dejar
 * encolado el aviso anual de UltiMusic Recount ([RecountReminderWorker]).
 *
 * Podría hacerse desde `MainActivity.onCreate`, pero entonces dependerían de acordarse de llamarlas
 * desde todos los sitios que puedan acabar pidiendo algo por red; el día que se olvidara uno, la
 * caché se desactivaría **en silencio** y el token de Genius parecería no estar configurado. Aquí no
 * hay nada que olvidar: Android llama a esto antes que a cualquier `Activity` o `Service` del
 * proceso.
 */
class UltiMusicApp : Application() {

    /** Para la poda de arranque. No es `lifecycleScope` de nadie a propósito: la poda no debe
     *  cancelarse porque el usuario cierre una pantalla. */
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        // Lo primero de todo, para cubrir también los cierres durante el resto del arranque.
        CrashLogger.install(this)
        // Antes que cualquier otra cosa: si es la primera vez que arranca la aplicación, fija el
        // idioma según el del sistema (ver la cabecera de AppLocale.applyDefaultIfUnset).
        // Primero el país del usuario (decide la variante del serbocroata), luego el idioma.
        AppLocale.init(this)
        AppLocale.applyDefaultIfUnset()
        ApiCache.init(this)
        GeniusTokenStore.init(this)
        YouTubeApiKeyStore.init(this)
        YouTubeStatsRefresh.init(this)
        SortPreferences.init(this)
        ArtistGroupingPreferences.init(this)
        // Aplica también el tema claro/oscuro guardado (ver ThemePreferences) antes de la primera Activity.
        SettingsPreferences.init(this)
        LanguageDetector.init(this)
        PlaylistResumeStore.init(this)
        PlaylistHistoryStore.init(this)
        CollectionShuffleStore.init(this)
        com.untar.ultimusic.data.RepeatModeStore.init(this)
        PlaylistRepository.init(this)
        RecountReminder.init(this)
        // Deja encolado el trabajo diario que ofrece el Recount durante todo diciembre. Es
        // idempotente (ExistingPeriodicWorkPolicy.KEEP), así que llamarlo en cada arranque no
        // reinicia nada.
        RecountReminderWorker.schedule(this)
        // Poda por tiempo, una vez por arranque y fuera del hilo principal: abrir la base de datos y
        // borrar filas no puede retrasar el primer frame de la aplicación.
        appScope.launch { ApiCache.pruneExpired() }
        // Ídem para los temporales que deja NetworkImage.download en cacheDir: ver
        // NetworkImage.pruneOldTempFiles.
        appScope.launch { NetworkImage.pruneOldTempFiles(this@UltiMusicApp) }
        // Ídem para el historial del Recount: borra los años que ya no se enseñan (ver
        // RecountRepository.pruneOldPlayEvents).
        appScope.launch { com.untar.ultimusic.data.RecountRepository.get(this@UltiMusicApp).pruneOldPlayEvents() }
        // Etiqueta de idioma de canciones que se quedaron con letra pero sin ella (ver
        // LibraryRepository.backfillMissingLanguageTags).
        appScope.launch { LibraryRepository.get(this@UltiMusicApp).backfillMissingLanguageTags() }
        // Datos en almacenamiento interno (ver AppStorage): copia los de la antigua carpeta
        // UltiMusic de quien actualiza, quita carpetas sin permiso y repara imágenes que falten
        // tras restaurar una copia (ver LibraryRepository.prepareStorage).
        appScope.launch { LibraryRepository.get(this@UltiMusicApp).prepareStorage() }
        // País de los artistas para su bandera: se queda observando la tabla de artistas mientras
        // viva el proceso (ver ArtistCountryFetcher).
        com.untar.ultimusic.data.ArtistCountryFetcher.start(this, appScope)
        followHermeticMode()
    }

    /** Corta las métricas de ML Kit con el modo hermético y, al desactivarlo, retoma lo que se quedó sin
     *  hacer. El país de los artistas se retoma solo, y las letras, al reproducir cada canción. */
    private fun followHermeticMode() {
        appScope.launch {
            HermeticModePreferences.enabled.collect { LanguageDetector.allowReports(this@UltiMusicApp, allowed = !it) }
        }
        appScope.launch {
            // Sin el valor de arranque: lo de cada arranque ya se lanza por su cuenta.
            HermeticModePreferences.enabled.drop(1).filter { !it }.collect {
                val repository = LibraryRepository.get(this@UltiMusicApp)
                repository.refreshYouTubeStatsIfDue(force = true)
                repository.backfillMissingLanguageTags()
            }
        }
    }
}
