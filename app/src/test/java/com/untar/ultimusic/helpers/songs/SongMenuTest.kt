package com.untar.ultimusic.helpers.songs

import android.view.Menu
import android.view.View
import android.widget.PopupMenu
import androidx.test.core.app.ApplicationProvider
import com.untar.ultimusic.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Los menús de una canción, de varias y de la cola ofrecen lo mismo (ver CLAUDE.md), y la selección. */
@RunWith(RobolectricTestRunner::class)
class SongMenuTest {

    private fun options(menuRes: Int): Map<Int, String> {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val menu: Menu = PopupMenu(context, View(context)).apply { menuInflater.inflate(menuRes, menu) }.menu
        return (0 until menu.size()).associate { menu.getItem(it).itemId to menu.getItem(it).title.toString() }
    }

    @Test
    fun `con varias canciones hay lo mismo que con una, salvo ir al album o artista`() {
        val goTo = setOf(R.id.action_go_to_album, R.id.action_go_to_artist)
        assertEquals(options(R.menu.menu_song_item) - goTo, options(R.menu.menu_song_selection))
    }

    @Test
    fun `en la cola se quita de ella en vez de anadir, y lo demas es igual`() {
        assertEquals(
            options(R.menu.menu_song_selection) - R.id.action_add_to_queue,
            options(R.menu.menu_queue_selection) - R.id.action_remove_from_queue
        )
        assertTrue(R.id.action_remove_from_queue in options(R.menu.menu_queue_selection))
    }

    @Test
    fun `la seleccion empieza al marcar la primera y termina al desmarcar la ultima`() {
        val selection = SongSelection()
        assertFalse(selection.isActive)

        selection.toggle(1)
        selection.toggle(2)
        assertEquals(setOf(1L, 2L), selection.selectedIds.value)
        selection.toggle(1)
        assertTrue(selection.isActive)
        selection.toggle(2)
        assertFalse(selection.isActive)

        selection.toggle(3)
        selection.clear()
        assertFalse(selection.isActive)
    }
}
