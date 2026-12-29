package com.untar.ultimusic.data.db.library

import com.untar.ultimusic.data.db.entities.GreylistFolderEntity
import com.untar.ultimusic.data.db.entities.SongEntity
import com.untar.ultimusic.data.db.relations.SongPathDurationRow
import com.untar.ultimusic.data.scan.ScannedSong

/**
 * La lógica de [LibraryDao.reconcile], que es quien abre la transacción y explica los parámetros. Cada
 * objeto vale para un solo escaneo.
 *
 * Se hace en fases, y el orden importa:
 *
 *  1. Se separan las rutas que han DESAPARECIDO del disco de las que han APARECIDO.
 *  2. Se emparejan por nombre de archivo: una ruta que desaparece y otra que aparece con el
 *     mismo nombre es, casi con total seguridad, el mismo archivo MOVIDO de carpeta. Si el
 *     nombre se repite en varias carpetas, deciden el tamaño y la duración.
 *  3. Lo que sigue sin emparejar se prueba por TAMAÑO exacto en bytes: si el archivo se ha movido
 *     Y renombrado a la vez, ni la ruta ni el nombre sirven de ancla, pero su tamaño no cambia
 *     por eso. Es la mejor pista (casi única, y sale gratis del listado de carpetas). Solo se
 *     empareja si es único a ambos lados (una baja y un alta, ni más ni menos) y conocido
 *     (`size > 0`): con ambigüedad no se adivina, se deja caer al paso siguiente.
 *  4. Lo que sigue sin emparejar se prueba por DURACIÓN exacta (ms), con la misma exigencia de
 *     unicidad a ambos lados. Cubre lo catalogado antes de v32 (tamaño aún desconocido) y los
 *     archivos cuyo tamaño cambió porque otra app los reetiquetó. La duración no cambia por
 *     mover o renombrar (a diferencia del título, que el editor puede haber sobrescrito).
 *  5. Lo que queda sin emparejar por ninguna vía sí son altas y bajas de verdad: se insertan y
 *     se borran.
 *
 * Aparte, antes de nada, se rellena/actualiza `songs.size` de lo ya catalogado con el tamaño que
 * dio el listado de carpetas (`currentSizes`): sin releer ningún archivo.
 *
 * En cualquiera de los emparejamientos (2, 3 o 4) solo se reapunta el `filePath` de la fila
 * ([LibraryDao.updateSongPath]), y así la canción conserva su id, sus ediciones del editor de metadatos, su
 * carátula importada y sus enlaces con artistas, álbumes y productores. Si en vez de esto se
 * borrara y se volviera a insertar, mover o renombrar un archivo equivaldría a perder todo lo
 * que el usuario hubiera puesto.
 *
 * El emparejamiento por nombre (fase 2) da por bueno el nombre aunque no coincidan ni tamaño ni
 * duración: si en el mismo escaneo desaparece un "01.mp3" y aparece otro que es otra canción, los
 * confunde. El de tamaño y el de duración (fases 3 y 4) exigen unicidad para no reapuntar dos
 * canciones distintas entre sí por casualidad.
 */
internal class LibraryReconciler(
    private val dao: LibraryDao,
    private val newSongs: List<ScannedSong>,
    private val currentPaths: Set<String>,
    private val currentSizes: Map<String, Long>,
    private val unreadablePrefixes: List<String>
) {
    // Carpetas actualmente fuera de la lista gris: lo que caiga bajo alguna de ellas entra o se
    // reapunta ya oculto, para no colarse visible hasta que se desactive el switch.
    // Se releen en [relinkMoved]: [migrateMovedGreylistFolders] puede cambiarlas si una carpeta gris se ha movido.
    private var excludedPrefixes = emptyList<String>()

    // Sin distinguir mayúsculas: la carpeta real puede llamarse "music" y la lista gris haberla
    // guardado como "Music" (el sistema de archivos de Android no las distingue en la práctica).
    private fun isHidden(path: String) = excludedPrefixes.any { path.startsWith(it, ignoreCase = true) }

    private suspend fun readExcludedPrefixes() {
        excludedPrefixes = dao.excludedGreylistFolderPaths().map { "$it/" }
    }

    suspend fun run() {
        val existing = dao.allSongPathsAndDurations()
        val existingPaths = existing.mapTo(HashSet(existing.size)) { it.filePath }
        updateSizes(existing)
        readExcludedPrefixes()

        // Fase 1: bajas y altas candidatas. El filtro `!in existing` sobre newSongs es la misma
        // comprobación que ya hizo el escaneo contra sus rutas conocidas: se repite aquí, barata
        // (sin releer ningún archivo), por si la BD cambió entre que el escaneo cogió su foto de
        // rutas conocidas y esta reconciliación —así esta función sigue siendo correcta por sí sola
        // pase lo que pase entre medias.
        //
        // Una fila con ruta ABSOLUTA (empieza por "/") es una canción catalogada ANTES de la
        // migración a Storage Access Framework y todavía sin re-enlazar (ver `MIGRATION_29_30` y
        // `LibraryRepository.hasUnlinkedLegacySongs`): su ruta nunca puede coincidir con un docPath
        // de [currentPaths] aunque el archivo siga ahí mismo, sin más motivo que no vivir bajo una
        // carpeta concedida TODAVÍA (el usuario puede conceder `UltiMusic` primero y Download/Music
        // más tarde, o directamente saltarse ese paso). SIGUE entrando en `gone`, a propósito: así
        // las fases 2-4 de más abajo (emparejar por nombre/tamaño/duración) pueden reemparejarla con el
        // archivo real en cuanto el escaneo lo encuentre con su docPath nuevo, conservando su id,
        // ediciones y carátula -justo lo que las evita duplicarse-. Lo único que no puede pasarle es
        // acabar borrada si no encuentra pareja (ver la fase 5 bis, más abajo): tratarla como una
        // baja de verdad en ESE punto sí la borraría de la fonoteca sin que el archivo haya
        // desaparecido, así que ahí se excluye explícitamente y sigue "perdida" hasta que algo la
        // re-enlace (relinkAfterGrant, o esta misma función la próxima vez que su carpeta esté
        // concedida), pero nunca se borra por esto.
        val gone = existing.filter { it.filePath !in currentPaths }
        val appeared = newSongs.filter { it.filePath !in existingPaths }

        // Fases 2 a 4.
        val match = matchMovedSongs(gone, appeared)
        relinkMoved(match.moved, existing)

        // Fase 5: altas reales.
        val inserter = ScannedSongInserter(dao)
        for (s in match.added) inserter.insert(s, hidden = isHidden(s.filePath))

        // Entradas de listas que esperaban a que apareciera un archivo con su nombre.
        dao.relinkPendingEntries(match.moved.map { it.second.filePath } + match.added.map { it.filePath })

        val movedPaths = match.moved.mapTo(HashSet()) { it.first.filePath }
        markMissing(gone.map { it.filePath }.filter { it !in movedPaths })

        // Fase 6: fusiona álbumes duplicados. Se ejecuta siempre, no solo cuando ha habido altas o
        // bajas, porque también limpia duplicados que ya existieran de antes de este cambio.
        dao.mergeDuplicateAlbums()

        // Fase 7: reaplica la lista gris a TODO lo catalogado, no solo a lo que entra o se mueve en
        // este escaneo. Sin esto, una BD restaurada cuyas filas ya estaban visibles (o cuya carpeta
        // gris se guardó con otra capitalización: "Music" vs "music") nunca se corregía sola.
        for (folder in dao.excludedGreylistFolderPaths()) dao.setSongsHiddenUnderFolder(folder, hidden = true)
    }

    /** Relleno del tamaño de lo ya catalogado (todo lo anterior a v32 lo tiene a 0) y puesta al día si el
     *  archivo cambió de tamaño (otra app lo reetiquetó). Solo UPDATE de las filas que difieren, así que
     *  tras la primera vez no cuesta nada. */
    private suspend fun updateSizes(existing: List<SongPathDurationRow>) {
        for (row in existing) {
            val actual = currentSizes[row.filePath] ?: continue
            if (actual != row.size) dao.updateSongSize(row.filePath, actual)
        }
    }

    /** Reapunta cada fila de [moved] al archivo recién encontrado. */
    private suspend fun relinkMoved(
        moved: List<Pair<SongPathDurationRow, ScannedSong>>,
        existing: List<SongPathDurationRow>
    ) {
        if (moved.isEmpty()) return
        for ((row, s) in moved) {
            dao.updateSongPath(row.filePath, s.filePath)
            // Si estaba marcada como perdida, vuelve a estar en su sitio con todo lo que tenía.
            dao.clearSongMissing(s.filePath)
            // El tamaño del archivo nuevo es el vigente (puede ser 0 = desconocido: se deja el que había).
            if (s.size > 0L) dao.updateSongSize(s.filePath, s.size)
        }

        // Visibilidad de lo reenlazado, con la lista gris ya puesta al día: si la carpeta gris se
        // movió entera, sus canciones siguen ocultas en la ruta nueva; si un archivo se movió suelto
        // fuera de una carpeta gris (o dentro de una), su visibilidad cambia con él.
        val paths = moved.map { (row, s) -> row.filePath to s.filePath }
        if (migrateMovedGreylistFolders(paths, existing.map { it.filePath }, currentPaths)) readExcludedPrefixes()
        for ((_, newPath) in paths) dao.setSongHidden(newPath, isHidden(newPath))
    }

    /**
     * Fase 5 (bis): bajas reales, es decir, las que han desaparecido sin reaparecer con otro
     * nombre, otra carpeta, o ambos. Una fila legacy sin reemparejar (ver el comentario de
     * `gone` en [run]) NUNCA se borra aquí: solo significa que su carpeta todavía no está
     * concedida, no que el archivo haya desaparecido de verdad.
     *
     * NUNCA se borra en el acto (ya no): una canción que desaparece, p. ej. porque se movió a
     * una carpeta que todavía no se ha concedido, se MARCA como perdida y se oculta, con su
     * imagen, etiquetas y ediciones intactas. Si el archivo reaparece (con su ruta, o con otro
     * nombre/carpeta: las fases 2-4 también consideran las ya perdidas), recupera todo.
     * Solo se borra de verdad pasado [SongEntity.MISSING_GRACE_MS].
     */
    private suspend fun markMissing(gone: List<String>) {
        val now = System.currentTimeMillis()
        // Las filas antiguas sin reenlazar (ruta absoluta) tampoco se marcan.
        val removed = gone.filter { !it.startsWith("/") && !isUnderUnreadable(it) }
        for (chunk in removed.chunked(500)) dao.markSongsMissing(now, chunk)

        // El archivo ha vuelto a su ruta de siempre: deja de estar perdida.
        for (path in dao.missingSongPaths()) if (path in currentPaths) dao.clearSongMissing(path)

        val expired = dao.expiredMissingSongPaths(now - SongEntity.MISSING_GRACE_MS)
            .filterNot { isUnderUnreadable(it) }
        if (expired.isNotEmpty()) {
            // Sus entradas en las listas quedan pendientes (la clave foránea pone songId a null): se
            // apunta antes el nombre actual del archivo, por si se renombró desde que se añadieron.
            for (path in expired) dao.setEntryFilenameByPath(path, path.substringAfterLast('/'))
            for (chunk in expired.chunked(500)) dao.deleteSongsByPath(chunk)
            dao.pruneOrphanArtists()
            dao.pruneOrphanAlbums()
            dao.pruneOrphanProducers()
        }
    }

    /**
     * Las filas que cuelgan de una raíz ILEGIBLE ahora mismo ([unreadablePrefixes]) ni se marcan ni se
     * borran: que su carpeta no se pueda leer no significa que el archivo no esté. Sí han podido
     * reenlazarse antes si apareció en una carpeta legible.
     */
    private fun isUnderUnreadable(path: String) = unreadablePrefixes.any {
        it.isEmpty() || path.equals(it, ignoreCase = true) || path.startsWith("$it/", ignoreCase = true)
    }

    /**
     * Si una carpeta de la lista gris se ha MOVIDO entera, hace que su fila siga a la carpeta nueva
     * (conservando el switch): sin esto, las canciones reenlazadas a la ruta nueva dejaban de colgar
     * de la carpeta gris y reaparecían, y la fila quedaba apuntando a una carpeta que ya no existe.
     *
     * Una carpeta gris F se considera movida a N solo si: al menos 2 canciones catalogadas colgaban
     * de ella, [moved] reenlazó al menos el 80% de ellas, TODAS a rutas que conservan su subruta
     * relativa bajo la misma N, y ninguna fila de F sigue existiendo en F. Así un archivo suelto
     * movido fuera de una carpeta gris NO arrastra a la carpeta (ese caso sí desoculta la canción).
     *
     * @param moved pares (ruta vieja, ruta nueva) de las filas reenlazadas por [relinkMoved].
     * @param existingPaths rutas de todas las filas catalogadas antes de este escaneo.
     * @param currentPaths archivos que hay ahora mismo en las carpetas legibles.
     * @return true si cambió alguna fila de la lista gris.
     */
    private suspend fun migrateMovedGreylistFolders(
        moved: List<Pair<String, String>>,
        existingPaths: List<String>,
        currentPaths: Set<String>
    ): Boolean {
        var changed = false
        val folders = dao.allGreylistFolders()
        for (folder in folders) {
            val prefix = "${folder.path}/"
            val rowsUnder = existingPaths.filter { it.startsWith(prefix, ignoreCase = true) }
            if (rowsUnder.size < 2 || rowsUnder.any { it in currentPaths }) continue
            val pairsUnder = moved.filter { (old, _) -> old.startsWith(prefix, ignoreCase = true) }
            if (pairsUnder.size * 5 < rowsUnder.size * 4) continue

            val newFolders = pairsUnder.map { (old, new) ->
                val rel = old.substring(prefix.length)
                if (new.endsWith("/$rel", ignoreCase = true)) new.dropLast(rel.length + 1) else null
            }.distinct()
            val target = newFolders.singleOrNull() ?: continue
            if (target.isEmpty() || target.equals(folder.path, ignoreCase = true)) continue

            val existing = folders.firstOrNull { it.path.equals(target, ignoreCase = true) }
            dao.deleteGreylistFolder(folder.path)
            dao.insertGreylistFolder(
                GreylistFolderEntity(
                    path = existing?.path ?: target,
                    excluded = folder.excluded || existing?.excluded == true
                )
            )
            changed = true
        }
        return changed
    }
}
