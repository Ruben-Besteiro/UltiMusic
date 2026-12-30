package com.untar.ultimusic.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/** El menú de la selección múltiple tiene que ser idéntico al de una canción (ver CLAUDE.md). */
class SongMenusTest {

    private fun actions(menu: String): List<String> =
        Regex("""@\+id/(\w+)""").findAll(File("src/main/res/menu/$menu.xml").readText()).map { it.groupValues[1] }.toList()

    private val oneSong = actions("menu_song_item") - setOf("action_go_to_album", "action_go_to_artist")

    @Test
    fun `varias canciones tienen las mismas opciones que una y en el mismo orden`() {
        assertEquals(oneSong, actions("menu_song_selection"))
    }

    @Test
    fun `en la cola solo cambia anadir por quitar`() {
        assertEquals(oneSong - "action_add_to_queue", actions("menu_queue_selection") - "action_remove_from_queue")
    }
}
