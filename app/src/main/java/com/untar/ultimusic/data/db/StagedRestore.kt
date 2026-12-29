package com.untar.ultimusic.data.db

import java.io.File

/**
 * Cambia la BD por la copia preparada al importar un `.zip` (ver
 * [UltiMusicDatabase.STAGED_RESTORE_NAME]), con Room todavía sin abrir. Separado de
 * [UltiMusicDatabase] y solo con [File] para poder probarlo sin un móvil.
 *
 * La BD actual NUNCA se borra antes de tener la nueva en su sitio: se aparta con [ASIDE_SUFFIX], y si
 * el cambio falla vuelve. Se aparta con su `-wal` y su `-shm`: los de la vieja no pueden quedarse al
 * lado de la nueva (SQLite podría aplicárselos), y sin ellos la vieja perdería lo último escrito.
 *
 * Aguanta que el proceso muera en cualquier punto. Mientras la copia preparada exista, el cambio no
 * ha terminado y el siguiente arranque lo repite; en cuanto deja de existir, la nueva ya está puesta
 * y lo apartado sobra.
 */
internal object StagedRestore {

    const val ASIDE_SUFFIX = ".old"

    /** Los archivos que forman una BD de SQLite: sus dos auxiliares y ella misma. */
    private val SUFFIXES = listOf("-wal", "-shm", "")

    fun apply(dbFile: File, staged: File) {
        if (staged.exists()) {
            for (suffix in SUFFIXES) {
                val live = File(dbFile.path + suffix)
                if (live.exists()) move(live, aside(dbFile, suffix))
            }
            // Si algo no se ha podido apartar, no se pisa: se vuelve atrás.
            val clear = SUFFIXES.none { File(dbFile.path + it).exists() }
            if (!clear || !staged.renameTo(dbFile)) {
                for (suffix in SUFFIXES) {
                    val old = aside(dbFile, suffix)
                    if (old.exists()) move(old, File(dbFile.path + suffix))
                }
                // Se descarta la copia para no volver a intentarlo dentro de semanas, encima de
                // datos nuevos (el usuario conserva su .zip). Salvo que no haya otra BD.
                if (dbFile.exists()) staged.delete()
                return
            }
        }
        if (dbFile.exists()) for (suffix in SUFFIXES) aside(dbFile, suffix).delete()
    }

    private fun aside(dbFile: File, suffix: String) = File(dbFile.path + suffix + ASIDE_SUFFIX)

    private fun move(from: File, to: File) {
        to.delete()
        from.renameTo(to)
    }
}
