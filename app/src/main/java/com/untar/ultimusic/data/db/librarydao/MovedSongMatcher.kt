package com.untar.ultimusic.data.db.librarydao

import com.untar.ultimusic.data.db.relations.SongPathDurationRow
import com.untar.ultimusic.data.scan.ScannedSong

/** [moved]: cada fila que ya había con el archivo en el que se ha convertido. [added]: lo que de verdad es nuevo. */
internal class MatchResult(val moved: List<Pair<SongPathDurationRow, ScannedSong>>, val added: List<ScannedSong>)

/**
 * Decide qué archivos de [appeared] son en realidad canciones de [gone] movidas o renombradas. Son las
 * fases 2 a 4 de [LibraryReconciler], donde se explica el porqué de cada una. No toca la base de datos.
 */
internal fun matchMovedSongs(gone: List<SongPathDurationRow>, appeared: List<ScannedSong>): MatchResult {
    val pairs = ArrayList<Pair<SongPathDurationRow, ScannedSong>>()
    val taken = HashSet<String>(gone.size)

    /** Empareja lo que [find] reconozca y devuelve lo que sigue sin pareja. */
    fun pass(songs: List<ScannedSong>, find: (ScannedSong) -> SongPathDurationRow?) = songs.filter { s ->
        val match = find(s)
        if (match != null) {
            pairs.add(match to s)
            taken.add(match.filePath)
        }
        match == null
    }

    // Por nombre de archivo. El valor del índice es una lista porque puede haber nombres repetidos en
    // varias carpetas.
    val goneByName = gone.groupBy { it.filePath.substringAfterLast('/') }
    // Con nombres repetidos (un "01.mp3" por álbum), primero las parejas que además coinciden en
    // tamaño, luego en duración, y solo al final las que coinciden nada más que en el nombre. Cada
    // vuelta recorre TODO lo aparecido: si no, un archivo podría llevarse la pareja exacta de otro.
    val sameFile = listOf<(SongPathDurationRow, ScannedSong) -> Boolean>(
        { row, s -> s.size > 0L && row.size == s.size },
        { row, s -> row.duration == s.duration },
        { _, _ -> true }
    )
    var unmatched = appeared
    for (matches in sameFile) {
        unmatched = pass(unmatched) { s ->
            goneByName[s.filePath.substringAfterLast('/')].orEmpty()
                .firstOrNull { it.filePath !in taken && matches(it, s) }
        }
    }

    // Por TAMAÑO exacto, pero solo si es conocido (> 0) y único a ambos lados entre lo que sigue sin
    // emparejar.
    val goneBySize = gone.filter { it.filePath !in taken && it.size > 0L }.groupBy { it.size }
    val sizeCounts = unmatched.filter { it.size > 0L }.groupingBy { it.size }.eachCount()
    unmatched = pass(unmatched) { s ->
        if (sizeCounts[s.size] == 1) goneBySize[s.size]?.singleOrNull() else null
    }

    // Por duración exacta, con la misma exigencia de unicidad a ambos lados.
    val goneByDuration = gone.filter { it.filePath !in taken }.groupBy { it.duration }
    val durationCounts = unmatched.groupingBy { it.duration }.eachCount()
    unmatched = pass(unmatched) { s ->
        if (durationCounts[s.duration] == 1) goneByDuration[s.duration]?.singleOrNull() else null
    }

    return MatchResult(pairs, unmatched)
}
