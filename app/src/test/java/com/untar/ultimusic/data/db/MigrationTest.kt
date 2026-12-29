package com.untar.ultimusic.data.db

import android.database.sqlite.SQLiteDatabase
import com.untar.ultimusic.testing.OldDatabase
import com.untar.ultimusic.testing.TestLibrary
import com.untar.ultimusic.testing.dbTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Actualizar la app no pierde nada. Recorre todos los esquemas de `app/schemas`, así que una versión
 * nueva de la BD queda cubierta sin tocar este archivo. Abrir la BD ya comprueba por sí solo que el
 * esquema migrado es el que Room espera.
 */
@RunWith(RobolectricTestRunner::class)
class MigrationTest {

    @get:Rule
    val library = TestLibrary()

    @Test
    fun `migrar desde cualquier version conserva todas las columnas de todas las tablas`() {
        val current = OldDatabase.versions.last()
        assertTrue("Faltan esquemas en app/schemas", OldDatabase.versions.size > 1)
        for (version in OldDatabase.versions.dropLast(1)) {
            library.context.deleteDatabase(UltiMusicDatabase.DB_NAME)
            OldDatabase.createInstalled(library.context, UltiMusicDatabase.DB_NAME, version) { fillEveryTable(it, version) }

            val db = UltiMusicDatabase.get(library.context).openHelper.writableDatabase
            assertEquals("v$version", current, db.version)
            val after = OldDatabase.tables(current)
            for ((table, columns) in OldDatabase.tables(version)) {
                val kept = columns.filter { it in after[table].orEmpty() }
                assertEquals("v$version: columnas perdidas en $table", columns, kept)
                val where = kept.joinToString(" AND ") { (name, isText) -> "`$name` = " + valueOf(name, isText) }
                db.query("SELECT COUNT(*) FROM `$table` WHERE $where").use {
                    it.moveToFirst()
                    assertEquals("v$version: la fila de $table ha cambiado", 1, it.getInt(0))
                }
            }
            db.query("PRAGMA foreign_key_check").use { assertEquals("v$version", 0, it.count) }
            library.restartApp()
        }
    }

    /** Una fila en cada tabla, con TODAS las columnas rellenas y los ids cuadrando entre sí. */
    private fun fillEveryTable(db: SQLiteDatabase, version: Int) {
        for ((table, columns) in OldDatabase.tables(version)) {
            db.execSQL(
                "INSERT INTO `$table` (${columns.joinToString { "`${it.first}`" }}) " +
                    "VALUES (${columns.joinToString { (name, isText) -> valueOf(name, isText) }})"
            )
        }
    }

    private fun valueOf(column: String, isText: Boolean) = if (isText) "'valor de $column'" else "1"

    @Test
    fun `una BD migrada se puede leer y usar`() = dbTest {
        OldDatabase.createInstalled(library.context, UltiMusicDatabase.DB_NAME, 35) {
            OldDatabase.insertSong(it, 7, "Music/a.mp3", "Mi canción")
        }
        assertEquals("Mi canción", library.song("Music/a.mp3").title)
        library.addToPlaylist("Rock", "Music/a.mp3")
        assertEquals(listOf("Music/a.mp3"), library.playlist("Rock"))
    }

    @Test
    fun `una instalacion nueva trae las etiquetas predefinidas y solo una vez`() {
        fun tags() = UltiMusicDatabase.get(library.context).openHelper.writableDatabase
            .query("SELECT systemKey FROM tags").use { c -> List(c.count) { c.moveToPosition(it); c.getString(0) } }

        val first = tags()
        assertTrue(first.isNotEmpty())
        assertEquals(first.distinct(), first)
        library.restartApp()
        assertEquals(first, tags())
    }
}
