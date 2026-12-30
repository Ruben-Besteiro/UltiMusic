package com.untar.ultimusic.data

import com.untar.ultimusic.data.db.StagedRestore
import com.untar.ultimusic.data.db.entities.PlaylistEntryEntity
import com.untar.ultimusic.data.playlist.entriesToImport
import com.untar.ultimusic.data.playlist.mergeVisibleOrder
import com.untar.ultimusic.services.storage.AppStorage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Operaciones que reescriben datos del usuario: ninguna puede dejarle con menos de lo que tenía. */
class DataLossTest {

    @get:Rule
    val tmp = TemporaryFolder()

    // --- Reordenar una lista ---

    @Test
    fun `reordenar conserva en su sitio las canciones que no se ven`() {
        assertEquals(
            listOf("c", "oculta", "a", "b", "perdida"),
            mergeVisibleOrder(listOf("a", "oculta", "b", "c", "perdida"), listOf("c", "a", "b"))
        )
    }

    @Test
    fun `reordenar con todas visibles deja el orden pedido`() {
        assertEquals(listOf("c", "a", "b"), mergeVisibleOrder(listOf("a", "b", "c"), listOf("c", "a", "b")))
    }

    @Test
    fun `reordenar no resucita lo que ya no esta ni pierde nada por repetidas`() {
        assertEquals(listOf("b", "a"), mergeVisibleOrder(listOf("a", "b"), listOf("b", "quitada", "a")))
        assertEquals(setOf("a", "b"), mergeVisibleOrder(listOf("a", "b"), listOf("a", "a", "b")).toSet())
        assertEquals(listOf("a", "b"), mergeVisibleOrder(listOf("a", "b"), emptyList()))
    }

    // --- Importar las listas `.txt` a la BD ---

    private fun entry(songId: Long?, filename: String, position: Int) =
        PlaylistEntryEntity(playlistId = 7, songId = songId, filename = filename, position = position)

    @Test
    fun `importar conserva el orden y deja pendientes las que no casan`() {
        assertEquals(
            listOf(entry(2, "b.mp3", 0), entry(null, "perdida.mp3", 1), entry(1, "a.mp3", 2)),
            entriesToImport(
                7, emptyList(), listOf("b.mp3", "perdida.mp3", "a.mp3", "b.mp3", "perdida.mp3"),
                mapOf("a.mp3" to 1L, "b.mp3" to 2L)
            )
        )
    }

    @Test
    fun `repetir la importacion no duplica nada`() {
        val files = listOf("a.mp3", "perdida.mp3")
        val index = mapOf("a.mp3" to 1L)
        val first = entriesToImport(7, emptyList(), files, index)
        assertEquals(emptyList<PlaylistEntryEntity>(), entriesToImport(7, first, files, index))
        assertEquals(listOf(entry(3, "c.mp3", 2)), entriesToImport(7, first, files + "c.mp3", index + ("c.mp3" to 3L)))
    }

    // --- Escritura atómica ---

    @Test
    fun `escribir sustituye el contenido y no deja temporales`() {
        val target = tmp.newFile("lista.txt").apply { writeText("vieja") }
        assertTrue(AppStorage.writeTextAtomically(target, "canción.mp3"))
        assertEquals("canción.mp3", target.readText())
        assertEquals(listOf("lista.txt"), tmp.root.list()!!.toList())
    }

    @Test
    fun `si no se puede escribir se avisa`() {
        assertFalse(AppStorage.writeTextAtomically(File(tmp.root, "no-existe/lista.txt"), "x"))
    }

    // --- Cambio de BD al restaurar una copia ---

    private val db get() = File(tmp.root, "ultimusic.db")
    private val staged get() = File(tmp.root, "ultimusic.restore.db")
    private fun with(suffix: String) = File(db.path + suffix)
    private fun names() = tmp.root.list()!!.toSet()

    @Test
    fun `restaurar pone la copia y no deja rastro de la vieja`() {
        db.writeText("vieja"); with("-wal").writeText("wal viejo"); with("-shm").writeText("shm")
        staged.writeText("nueva")
        StagedRestore.apply(db, staged)
        assertEquals("nueva", db.readText())
        assertEquals(setOf("ultimusic.db"), names())
    }

    @Test
    fun `sin copia preparada no se toca nada`() {
        db.writeText("vieja"); with("-wal").writeText("wal")
        StagedRestore.apply(db, staged)
        assertEquals("vieja", db.readText())
        assertEquals("wal", with("-wal").readText())
    }

    @Test
    fun `si la copia no se puede poner vuelve la vieja con su wal`() {
        db.writeText("vieja"); with("-wal").writeText("wal")
        // Existe, pero el renombrado falla siempre.
        val broken = object : File(staged.path) {
            override fun renameTo(dest: File) = false
        }
        broken.writeText("nueva")
        StagedRestore.apply(db, broken)
        assertEquals("vieja", db.readText())
        assertEquals("wal", with("-wal").readText())
        assertEquals(setOf("ultimusic.db", "ultimusic.db-wal"), names())
    }

    @Test
    fun `si el proceso murio con la vieja ya apartada el siguiente arranque termina`() {
        with("-wal.old").writeText("wal"); with(".old").writeText("vieja"); staged.writeText("nueva")
        StagedRestore.apply(db, staged)
        assertEquals("nueva", db.readText())
        assertEquals(setOf("ultimusic.db"), names())
    }

    @Test
    fun `si el proceso murio sin limpiar lo apartado se limpia despues`() {
        db.writeText("nueva"); with(".old").writeText("vieja"); with("-wal.old").writeText("wal")
        StagedRestore.apply(db, staged)
        assertEquals("nueva", db.readText())
        assertEquals(setOf("ultimusic.db"), names())
    }
}
