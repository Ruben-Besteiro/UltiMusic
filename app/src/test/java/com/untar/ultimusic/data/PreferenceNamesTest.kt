package com.untar.ultimusic.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import org.robolectric.RobolectricTestRunner
import com.untar.ultimusic.services.genius.GeniusTokenStore
import com.untar.ultimusic.services.youtube.YouTubeApiKeyStore
import com.untar.ultimusic.services.youtube.YouTubeStatsRefresh
import com.untar.ultimusic.ui.CollectionKind
import com.untar.ultimusic.recount.RecountReminder
import com.untar.ultimusic.util.CollectionShuffleStore
import com.untar.ultimusic.model.LibraryTab
import com.untar.ultimusic.util.PlaylistHistoryStore
import com.untar.ultimusic.util.PlaylistResumeStore
import com.untar.ultimusic.util.RepeatMode
import com.untar.ultimusic.util.RepeatModeStore
import com.untar.ultimusic.model.SortDirection
import com.untar.ultimusic.model.SortField
import com.untar.ultimusic.model.SortOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Los nombres de los archivos de preferencias y de sus claves: son los que hay en los móviles de los
 * usuarios y en sus copias de seguridad, así que cambiar uno les borraría ese ajuste.
 *
 * Cada almacén es un `object` que se queda con el primer contexto que recibe. Por eso esta clase pide
 * su propio cargador de clases ([Config.instrumentedPackages]) y cada uno se usa en un solo test.
 */
@RunWith(RobolectricTestRunner::class)
@Config(instrumentedPackages = ["com.untar.ultimusic.preferencenames"])
class PreferenceNamesTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private fun file(name: String): SharedPreferences = context.getSharedPreferences(name, Context.MODE_PRIVATE)

    @Test
    fun `clave de Genius`() {
        val token = "a".repeat(64)
        assertFalse(GeniusTokenStore.hasUserToken) // sin iniciar no hay nada, pero no falla
        file("genius").edit { putString("access_token", token) }
        GeniusTokenStore.init(context)
        assertEquals(token, GeniusTokenStore.token)

        GeniusTokenStore.decline()
        assertTrue(file("genius").getBoolean("setup_declined", false))
        GeniusTokenStore.save("b".repeat(64))
        assertEquals("b".repeat(64), file("genius").getString("access_token", null))
        assertFalse(file("genius").getBoolean("setup_declined", true))
    }

    @Test
    fun `clave de YouTube`() {
        val key = "k".repeat(39)
        file("youtube_api_key").edit { putString("api_key", key) }
        YouTubeApiKeyStore.init(context)
        assertEquals(key, YouTubeApiKeyStore.key)

        YouTubeApiKeyStore.decline()
        assertTrue(file("youtube_api_key").getBoolean("setup_declined", false))
    }

    @Test
    fun `ultima actualizacion de YouTube`() {
        file("youtube_stats").edit { putLong("last_refresh_at", System.currentTimeMillis()) }
        YouTubeStatsRefresh.init(context)
        assertFalse(YouTubeStatsRefresh.isDue)
        file("youtube_stats").edit { putLong("last_refresh_at", 0) }
        assertTrue(YouTubeStatsRefresh.isDue)
    }

    @Test
    fun `orden de cada pestana`() {
        file("library_sort").edit {
            putString("ALBUMS_field", "YEAR").putString("ALBUMS_direction", "DESCENDING")
            putBoolean("ARTISTS_show_countries", true)
        }
        SortPreferences.init(context)
        assertEquals(SortOption(SortField.YEAR, SortDirection.DESCENDING), SortPreferences.get(LibraryTab.ALBUMS))
        assertTrue(SortPreferences.showCountries())
    }

    @Test
    fun `agrupar artistas`() {
        file("artist_grouping").edit { putInt("threshold", 3) }
        ArtistGroupingPreferences.init(context)
        assertEquals(3, ArtistGroupingPreferences.threshold.value)
        ArtistGroupingPreferences.set(5)
        assertEquals(5, file("artist_grouping").getInt("threshold", 0))
    }

    @Test
    fun `ajustes`() {
        file("settings").edit {
            putInt("sleep_timer_minutes", 20)
            putString("theme_mode", "DARK")
            putBoolean("dynamic_color", false)
            putInt("accent_theme_color", 0xFF31C456.toInt())
            putBoolean("keep_screen_on_pod", true)
            putInt("min_duration_seconds", 15)
            putString("background_image", "@bg_2")
            putString("artist_separators", ",\n;")
        }
        SettingsPreferences.init(context)
        assertEquals(20, SleepTimerPreferences.minutes.value)
        assertEquals(ThemePreferences.Mode.DARK, ThemePreferences.mode.value)
        assertFalse(DynamicColorPreferences.enabled.value)
        assertEquals(0xFF31C456.toInt(), AccentThemePreferences.color.value)
        assertTrue(KeepScreenOnPreferences.enabled.value)
        assertEquals(15, MinDurationPreferences.seconds.value)
        assertEquals("@bg_2", BackgroundPreferences.selected.value)
        assertEquals(listOf(",", ";"), ArtistSeparatorPreferences.separators.value)

        SleepTimerPreferences.set(30)
        assertEquals(30, file("settings").getInt("sleep_timer_minutes", 0))
    }

    @Test
    fun `donde se dejo cada lista`() {
        file("playlist_resume").edit { putLong("song_Rock", 7) }
        PlaylistResumeStore.init(context)
        assertEquals(7L, PlaylistResumeStore.getLastSongId("Rock"))
        PlaylistResumeStore.rename("Rock", "Pop")
        assertNull(PlaylistResumeStore.getLastSongId("Rock"))
        assertEquals(7L, file("playlist_resume").getLong("song_Pop", 0))
    }

    @Test
    fun `canciones ya oidas de cada lista`() {
        file("playlist_history").edit { putString("history_Rock", "3,1") }
        PlaylistHistoryStore.init(context)
        assertEquals(listOf(3L, 1L), PlaylistHistoryStore.getHistory("Rock"))
        PlaylistHistoryStore.recordPlayed("Rock", 2, totalSongs = 10)
        assertEquals("3,1,2", file("playlist_history").getString("history_Rock", null))
    }

    @Test
    fun `aleatorio de cada tipo de ficha`() {
        file("collection_shuffle").edit { putBoolean("ALBUM", true) }
        CollectionShuffleStore.init(context)
        assertTrue(CollectionShuffleStore.isOn(CollectionKind.ALBUM))
        assertFalse(CollectionShuffleStore.isOn(CollectionKind.TAG))
        CollectionShuffleStore.set(CollectionKind.TAG, true)
        assertTrue(file("collection_shuffle").getBoolean("TAG", false))
    }

    @Test
    fun `modo de repeticion`() {
        file("repeat_mode").edit { putString("mode", "ONE") }
        RepeatModeStore.init(context)
        assertEquals(RepeatMode.ONE, RepeatModeStore.mode.value)
        RepeatModeStore.set(RepeatMode.ALL)
        assertEquals("ALL", file("repeat_mode").getString("mode", null))
    }

    @Test
    fun `aviso del Recount`() {
        val december2030 = java.util.GregorianCalendar(2030, java.util.Calendar.DECEMBER, 5).timeInMillis
        RecountReminder.init(context)
        RecountReminder.markSeen(context, december2030)
        assertEquals(2030, file("recount_reminder").getInt("seen_year", 0))
    }
}
