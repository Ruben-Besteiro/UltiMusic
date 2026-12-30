package com.untar.ultimusic

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Ningún archivo pasa de [LIMIT] líneas de código (sin contar comentarios ni líneas en blanco), salvo
 * los de [EXCEPTIONS] y los de [PENDING], que no pueden crecer. Ver "Tamaño de los archivos" en CLAUDE.md.
 */
class FileSizeTest {

    @Test
    fun `ningun archivo pasa del limite`() {
        val sources = File("src/main/java/com/untar/ultimusic")
        val sizes = sources.walk().filter { it.extension == "kt" }
            .associate { it.relativeTo(sources).invariantSeparatorsPath to codeLines(it.readLines()) }
        check(sizes.isNotEmpty()) { "No se encuentra el código en ${sources.absolutePath}" }

        val allowed = EXCEPTIONS + PENDING
        val tooBig = sizes.filter { (path, lines) -> lines > (allowed[path] ?: LIMIT) }
            .map { (path, lines) -> "$path: $lines líneas de código, máximo ${allowed[path] ?: LIMIT}" }
        val unneeded = allowed.keys.filter { (sizes[it] ?: 0) <= LIMIT }
            .map { "$it: ya no pasa de $LIMIT (o no existe), quítalo de la lista" }

        assertEquals("", (tooBig + unneeded).joinToString("\n"))
    }

    @Test
    fun `los comentarios y las lineas en blanco no cuentan`() {
        val source = """
            /** Uno. */
            /*
             * Dos.
             */
            val mime = "audio/*" // cuenta

            // no cuenta
            val x = 1
        """.trimIndent()
        assertEquals(2, codeLines(source.lines()))
    }

    private fun codeLines(lines: List<String>): Int {
        var inComment = false
        return lines.map { it.trim() }.count { line ->
            when {
                inComment -> { inComment = "*/" !in line; false }
                line.startsWith("/*") -> { inComment = "*/" !in line; false }
                else -> line.isNotEmpty() && !line.startsWith("//")
            }
        }
    }

    private companion object {
        const val LIMIT = 300

        /** Se quedan así, cada una por su motivo. */
        val EXCEPTIONS = mapOf(
            // Historial de migraciones ya publicadas: no se toca. Se sube el número al añadir una.
            "data/db/Migrations.kt" to 458
        )

        /** Por dividir. El número solo puede bajar. */
        val PENDING = mapOf(
            "playback/PlaybackService.kt" to 1289,
            "ui/settings/SettingsDialogFragment.kt" to 1151,
            "ui/player/IPodDialogFragment.kt" to 946,
            "ui/editor/MetadataEditorDialogFragment.kt" to 601,
            "ui/MainActivity.kt" to 642,
            "util/LyricsRomanizer.kt" to 440,
            "util/CoverArt.kt" to 411,
            "ui/search/SearchBarController.kt" to 367
        )
    }
}
