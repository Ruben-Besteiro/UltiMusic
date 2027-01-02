package com.untar.ultimusic.services.android

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.ActivityNotFoundException
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class OpenLinkTest {

    @Test
    fun `abre la direccion fuera de la app`() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()

        activity.openLink("https://example.com/pagina.html")

        val opened = shadowOf(activity).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, opened.action)
        assertEquals("https://example.com/pagina.html", opened.dataString)
    }

    @Test
    fun `sin navegador no se cierra la app`() {
        val noBrowser = object : ContextWrapper(ApplicationProvider.getApplicationContext<Context>()) {
            override fun startActivity(intent: Intent) = throw ActivityNotFoundException()
        }

        noBrowser.openLink("https://example.com")
    }
}
