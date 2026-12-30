package com.untar.ultimusic.data.libraryrepository

import com.untar.ultimusic.testing.TestApp
import com.untar.ultimusic.testing.dbTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ManySongsTest {

    @get:Rule val app = TestApp()

    /**
     * SQLite tiene un tope de valores por consulta: 999 hasta Android 11, 32.766 en el de estos tests. Las
     * colas guardadas piden toda la fonoteca a la vez.
     */
    @Test
    fun `se pueden pedir mas canciones de las que caben en una consulta, y en su orden`() = dbTest {
        listOf("a", "b").forEach { app.storage.put("Music/$it.mp3", title = it) }
        app.scan()
        val a = app.song("Music/a.mp3").id
        val b = app.song("Music/b.mp3").id
        val ids = listOf(b) + (1_000L..41_000L) + a + b
        assertEquals(listOf("b", "a", "b"), app.repository.songsByIds(ids).map { it.title })
    }
}
