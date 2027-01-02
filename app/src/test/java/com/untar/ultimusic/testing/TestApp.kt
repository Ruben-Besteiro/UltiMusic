package com.untar.ultimusic.testing

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.untar.ultimusic.data.ArtistGroupingPreferences
import com.untar.ultimusic.data.libraryrepository.LibraryRepository
import com.untar.ultimusic.data.HermeticModePreferences
import com.untar.ultimusic.data.MinDurationPreferences
import com.untar.ultimusic.data.SettingsPreferences
import com.untar.ultimusic.data.db.UltiMusicDatabase
import com.untar.ultimusic.data.db.librarydao.LibraryDao
import com.untar.ultimusic.data.playlist.PlaylistRepository
import com.untar.ultimusic.model.Song
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.rules.ExternalResource

/**
 * La app sin pantallas: [LibraryRepository] de verdad sobre la base de datos de verdad y un
 * almacenamiento simulado. Empieza con la carpeta `Music` concedida y vacía.
 */
class TestApp : ExternalResource() {

    val context: Context get() = ApplicationProvider.getApplicationContext()
    val dao: LibraryDao get() = UltiMusicDatabase.get(context).libraryDao()
    lateinit var storage: FakeStorage
        private set
    lateinit var repository: LibraryRepository
        private set

    override fun before() {
        UltiMusicDatabase.closeForTests()
        SettingsPreferences.init(context)
        HermeticModePreferences.set(false)
        MinDurationPreferences.set(0)
        ArtistGroupingPreferences.set(0)
        PlaylistRepository.closeForTests()
        PlaylistRepository.init(context)
        storage = FakeStorage(context)
        repository = LibraryRepository(dao, context)
        LibraryRepository.useForTests(repository)
        dbTest { repository.addLibraryRoot(storage.grant("Music")) }
    }

    override fun after() {
        HermeticModePreferences.set(false)
        dbTest { repository.closeForTests() }
        LibraryRepository.useForTests(null)
        UltiMusicDatabase.closeForTests()
    }

    suspend fun scan() = repository.reconcile()

    /** La canción de [path] tal como la ve el resto de la app. */
    suspend fun song(path: String): Song = repository.songByPath(path) ?: error("$path no está en la fonoteca")
}

/**
 * Comprueba que lo que enseña la app acaba siendo [expected]. Hay que esperar porque se repinta sola,
 * en segundo plano, después de cada cambio.
 */
suspend fun <T, R> Flow<T>.assertBecomes(expected: R, view: (T) -> R) {
    var last: Any? = "(nada)"
    try {
        withTimeout(10_000) { first { value -> view(value).also { last = it } == expected } }
    } catch (e: TimeoutCancellationException) {
        assertEquals(expected, last)
    }
}
