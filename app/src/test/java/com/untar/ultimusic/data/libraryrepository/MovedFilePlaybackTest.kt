package com.untar.ultimusic.data.libraryrepository

import com.untar.ultimusic.testing.TestApp
import com.untar.ultimusic.testing.dbTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Reproducir una canción cuyo archivo se ha movido y todavía no se ha vuelto a escanear. */
@RunWith(RobolectricTestRunner::class)
class MovedFilePlaybackTest {

    @get:Rule val app = TestApp()

    /** Reproduce y devuelve qué archivo sonaría. */
    private suspend fun play(path: String) = app.repository.resolvePlayablePath(app.song(path))

    @Before
    fun library() = dbTest {
        app.storage.put("Music/Uno/01.mp3", title = "Primera")
        app.storage.put("Music/Dos/01.mp3", title = "Segunda")
        app.scan()
    }

    @Test
    fun `si el archivo sigue en su sitio suena ese`() = dbTest {
        assertEquals("Music/Dos/01.mp3", play("Music/Dos/01.mp3"))
    }

    @Test
    fun `una cancion borrada no hace sonar otra con el mismo nombre de archivo`() = dbTest {
        app.storage.remove("Music/Dos/01.mp3")

        assertNull(play("Music/Dos/01.mp3"))
        assertEquals("Segunda", app.song("Music/Dos/01.mp3").title)
    }

    @Test
    fun `con las dos carpetas movidas cada cancion encuentra su archivo`() = dbTest {
        app.storage.move("Music/Uno/01.mp3", "Music/Nueva/A/01.mp3")
        app.storage.move("Music/Dos/01.mp3", "Music/Nueva/B/01.mp3")

        assertEquals("Music/Nueva/B/01.mp3", play("Music/Dos/01.mp3"))
        assertEquals("Music/Nueva/A/01.mp3", play("Music/Uno/01.mp3"))
        assertEquals("Segunda", app.song("Music/Nueva/B/01.mp3").title)
        assertEquals("Primera", app.song("Music/Nueva/A/01.mp3").title)
    }

    @Test
    fun `movida y reetiquetada con otra app se reconoce por la duracion`() = dbTest {
        app.storage.remove("Music/Dos/01.mp3")
        app.storage.put("Music/Otra/01.mp3", durationMs = 999_000)
        app.storage.put("Music/Nueva/01.mp3", durationMs = app.song("Music/Dos/01.mp3").duration, size = 1)

        assertEquals("Music/Nueva/01.mp3", play("Music/Dos/01.mp3"))
    }

    @Test
    fun `movida y renombrada se reconoce por el tamano`() = dbTest {
        app.storage.move("Music/Dos/01.mp3", "Music/Nueva/segunda.mp3")

        assertEquals("Music/Nueva/segunda.mp3", play("Music/Dos/01.mp3"))
    }

    @Test
    fun `un archivo nuevo con el mismo nombre pero distinto no es la cancion perdida`() = dbTest {
        app.storage.remove("Music/Dos/01.mp3")
        app.storage.put("Music/Tres/01.mp3", title = "Tercera")

        assertNull(play("Music/Dos/01.mp3"))
    }

    @Test
    fun `una cola con la ruta vieja encuentra la cancion que el escaneo ya ha movido`() = dbTest {
        val queued = app.song("Music/Dos/01.mp3")
        app.storage.move("Music/Dos/01.mp3", "Music/Nueva/01.mp3")
        app.scan()

        assertEquals("Music/Nueva/01.mp3", app.repository.resolvePlayablePath(queued))
    }
}
