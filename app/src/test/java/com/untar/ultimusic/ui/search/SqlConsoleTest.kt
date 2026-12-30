package com.untar.ultimusic.ui.search

import com.untar.ultimusic.R
import org.junit.Assert.assertEquals
import org.junit.Test

class SqlConsoleTest {

    private val schema = SqlSchema(mapOf("songs" to listOf("id", "title"), "albums" to listOf("id", "name")))

    private fun options(text: String) = SqlConsole.suggest(text, schema).options.map { it.text }

    // --- Qué pide confirmación ---

    @Test
    fun `lo que solo lee se ejecuta sin preguntar`() {
        for (sql in listOf("SELECT * FROM songs;", " select 1", "EXPLAIN SELECT 1", "PRAGMA table_info(songs)",
            "WITH t AS (SELECT 1) SELECT * FROM t", "WITH t AS (SELECT 'delete') SELECT * FROM t")) {
            assertEquals(sql, SqlPlan.ReadOnly, SqlConsole.plan(sql))
        }
    }

    @Test
    fun `lo que cambia la base de datos pide confirmacion`() {
        val explanations = mapOf(
            "INSERT INTO songs VALUES (1)" to R.string.sql_confirm_insert,
            "replace into songs values (1)" to R.string.sql_confirm_insert,
            "UPDATE songs SET title = 'a'" to R.string.sql_confirm_update,
            "Delete from songs" to R.string.sql_confirm_delete,
            "CREATE TABLE a(b)" to R.string.sql_confirm_create,
            "ALTER TABLE songs RENAME TO a" to R.string.sql_confirm_alter,
            "DROP TABLE songs" to R.string.sql_confirm_drop,
            "WITH t AS (SELECT 1) DELETE FROM songs" to R.string.sql_confirm_other,
            "PRAGMA user_version = 3" to R.string.sql_confirm_other,
            "VACUUM" to R.string.sql_confirm_other,
        )
        for ((sql, explanation) in explanations) assertEquals(sql, SqlPlan.Write(explanation), SqlConsole.plan(sql))
    }

    @Test
    fun `un PRAGMA que cambia algo pide confirmacion aunque no lleve un igual`() {
        val ask = SqlPlan.Write(R.string.sql_confirm_other)
        for (sql in listOf("PRAGMA user_version(5)", "pragma main.user_version (5)", "PRAGMA foreign_keys(0)")) {
            assertEquals(sql, ask, SqlConsole.plan(sql))
        }
        for (sql in listOf("PRAGMA user_version", "PRAGMA main.table_info(songs)", "PRAGMA index_list (songs)",
            "PRAGMA foreign_key_list(songs)", "PRAGMA integrity_check", "PRAGMA integrity_check(10)")) {
            assertEquals(sql, SqlPlan.ReadOnly, SqlConsole.plan(sql))
        }
    }

    @Test
    fun `no vale vacio, dos comandos a la vez ni algo que no es SQL`() {
        assertEquals(SqlPlan.Invalid(R.string.sql_error_empty), SqlConsole.plan(" ; "))
        assertEquals(SqlPlan.Invalid(R.string.sql_error_multi), SqlConsole.plan("SELECT 1; DROP TABLE songs"))
        assertEquals(SqlPlan.Invalid(R.string.sql_error_unknown, "hola"), SqlConsole.plan("Hola songs"))
        // Un punto y coma dentro de un texto no separa comandos.
        assertEquals(SqlPlan.ReadOnly, SqlConsole.plan("SELECT ';' FROM songs"))
    }

    // --- Sugerencias ---

    @Test
    fun `las sugerencias siguen el comando`() {
        assertEquals("SELECT", options("").first())
        assertEquals(listOf("albums", "songs"), options("SELECT * FROM "))
        assertEquals(listOf("id", "title"), options("SELECT * FROM songs WHERE "))
        assertEquals(listOf("SET"), options("UPDATE songs "))
    }

    @Test
    fun `lo escrito a medias filtra y se sustituye al elegir`() {
        val suggestions = SqlConsole.suggest("SELECT * FROM so", schema)
        assertEquals(listOf("songs"), suggestions.options.map { it.text })
        assertEquals("SELECT * FROM ".length, suggestions.replaceStart)
    }

    @Test
    fun `no se sugiere nada con la palabra completa ni dentro de un texto`() {
        assertEquals(emptyList<String>(), options("SELECT * FROM songs"))
        assertEquals(emptyList<String>(), options("SELECT * FROM songs WHERE title = 'so"))
    }
}
