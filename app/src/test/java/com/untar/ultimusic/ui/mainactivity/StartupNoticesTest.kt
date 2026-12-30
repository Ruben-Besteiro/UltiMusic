package com.untar.ultimusic.ui.mainactivity

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** Como mucho un aviso por arranque: Recount, si no actualización, si no valoración. */
class StartupNoticesTest {

    /** Los avisos que se llegan a mirar, en orden, según lo que contesten los dos primeros. */
    private fun asked(firstCreate: Boolean = true, recount: Boolean = false, update: Boolean = false): List<String> {
        val asked = mutableListOf<String>()
        runBlocking {
            StartupNotices.offerFirst(
                firstCreate,
                recount = { asked += "recount"; recount },
                update = { asked += "actualización"; update },
                review = { asked += "valoración" }
            )
        }
        return asked
    }

    @Test
    fun `si sale el Recount no sale nada mas`() =
        assertEquals(listOf("recount"), asked(recount = true, update = true))

    @Test
    fun `si hay actualizacion no se pide valoracion`() =
        assertEquals(listOf("recount", "actualización"), asked(update = true))

    @Test
    fun `sin Recount ni actualizacion se pide valoracion`() =
        assertEquals(listOf("recount", "actualización", "valoración"), asked())

    @Test
    fun `al girar la pantalla solo se mira el Recount`() {
        assertEquals(listOf("recount"), asked(firstCreate = false))
        assertEquals(listOf("recount"), asked(firstCreate = false, recount = true))
    }
}
