package com.untar.ultimusic.ui.mainactivity

import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import androidx.test.core.app.ApplicationProvider
import com.untar.ultimusic.testing.waitUntil
import java.io.File
import kotlinx.coroutines.job
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowMediaMetadataRetriever
import org.robolectric.shadows.util.DataSource

/** "Abrir con UltiMusic" desde un gestor de archivos. */
@RunWith(RobolectricTestRunner::class)
class OpenedFileTest {

    /** La parte de MainActivity que atiende el archivo; en vez de sonar, se apunta en [played]. */
    class Screen : ComponentActivity() {
        private val openedFile = OpenedFileHandler(this) { played += it.title }

        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            openedFile.onCreate(intent)
        }

        override fun onNewIntent(intent: Intent) {
            super.onNewIntent(intent)
            setIntent(intent)
            openedFile.onNewIntent(intent)
        }

        fun finishWork() = waitUntil { lifecycleScope.coroutineContext.job.children.none() }
    }

    @Before
    fun setUp() = played.clear()

    /** Un archivo suelto, de fuera de la fonoteca. */
    private fun open(title: String): Intent {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val uri = Uri.fromFile(File(context.cacheDir, "$title.mp3"))
        ShadowMediaMetadataRetriever.addMetadata(
            DataSource.toDataSource(context, uri), MediaMetadataRetriever.METADATA_KEY_TITLE, title
        )
        return Intent(Intent.ACTION_VIEW, uri)
    }

    @Test
    fun `el archivo suena al abrirlo y al llegar otro con la app abierta`() {
        val screen = Robolectric.buildActivity(Screen::class.java, open("a")).setup()
        screen.get().finishWork()
        assertEquals(listOf("a"), played)
        screen.newIntent(open("b"))
        screen.get().finishWork()
        assertEquals(listOf("a", "b"), played)
    }

    @Test
    fun `girar el movil no vuelve a empezar la cancion`() {
        val screen = Robolectric.buildActivity(Screen::class.java, open("a")).setup()
        screen.get().finishWork()
        screen.recreate()
        screen.get().finishWork()
        assertEquals(listOf("a"), played)
        // Otro archivo sí suena, y tampoco se repite al girar.
        screen.newIntent(open("b"))
        screen.get().finishWork()
        screen.recreate()
        screen.get().finishWork()
        assertEquals(listOf("a", "b"), played)
    }

    @Test
    fun `girar antes de que empiece a sonar no pierde el archivo`() {
        val screen = Robolectric.buildActivity(Screen::class.java, open("a")).create()
        screen.recreate()
        screen.get().finishWork()
        assertEquals(listOf("a"), played)
    }

    @Test
    fun `volver a la app desde recientes no repite el archivo`() {
        val intent = open("a").addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
        Robolectric.buildActivity(Screen::class.java, intent).setup().get().finishWork()
        assertEquals(emptyList<String>(), played)
    }

    @Test
    fun `abrir la app sin mas no pone nada`() {
        Robolectric.buildActivity(Screen::class.java, Intent(Intent.ACTION_MAIN)).setup().get().finishWork()
        assertEquals(emptyList<String>(), played)
    }

    private companion object {
        val played = mutableListOf<String>()
    }
}
