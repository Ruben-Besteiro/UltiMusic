package com.untar.ultimusic.helpers.preferences

import android.content.Context
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PreferencesFileTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `antes de abrirlo no hay nada y despues se lee lo guardado`() {
        context.getSharedPreferences("prueba", Context.MODE_PRIVATE).edit { putInt("n", 3) }
        val file = PreferencesFile("prueba")
        assertNull(file.prefs)
        file.open(context)
        assertEquals(3, file.prefs?.getInt("n", 0))
    }

    @Test
    fun `solo carga la primera vez`() {
        val file = PreferencesFile("prueba")
        var loads = 0
        repeat(3) { file.open(context) { loads++ } }
        assertEquals(1, loads)
    }
}
