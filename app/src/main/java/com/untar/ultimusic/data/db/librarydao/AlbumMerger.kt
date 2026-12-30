package com.untar.ultimusic.data.db.librarydao

import com.untar.ultimusic.data.db.entities.AlbumEntity

/**
 * Fusiona álbumes duplicados: misma [tagTitle][AlbumEntity.tagTitle] y mismo PRIMER artista
 * enlazado (posición 0 en `album_artist`). Puede haber más de una fila para lo que en realidad
 * es un solo álbum si distintas pistas traían una etiqueta de artista distinta (una
 * colaboración: "Ado" en una pista, "Ado, XYZ" en otra) — [LibraryDao.reconcile] ya evita crear duplicados
 * nuevos por este motivo, pero esto limpia los que hubiera de antes.
 *
 * Sobrevive el de menor id (el más antiguo); el resto se funde en él: sus canciones y artistas
 * se repuntan, su año/portada rellenan los huecos del que sobrevive si este no los tenía, y la
 * fila duplicada se borra.
 */
internal suspend fun LibraryDao.mergeDuplicateAlbums() {
    val groups = albumGroupKeys()
        .filter { it.firstArtistId != null }
        .groupBy { it.tagTitle to it.firstArtistId }
    for (rows in groups.values) {
        if (rows.size < 2) continue
        val ids = rows.map { it.id }.sorted()
        val keepId = ids.first()
        for (dupId in ids.drop(1)) {
            fillAlbumGaps(keepId, dupId)
            moveSongAlbumLinks(keepId, dupId)
            moveAlbumArtistLinks(keepId, dupId)
            deleteAlbumById(dupId)
        }
    }
}

/** `UPDATE OR IGNORE` + limpieza: si un artista ya estaba enlazado a [keepId] Y a [dupId] a la
 * vez (no debería pasar, pero por si acaso), el repunte se ignora para no romper la clave
 * primaria, y el resto se descarta al borrar lo que quede en [dupId]. */
private suspend fun LibraryDao.moveAlbumArtistLinks(keepId: Long, dupId: Long) {
    moveAlbumArtistLinksTo(keepId, dupId)
    deleteAlbumArtistLinksOf(dupId)
}

/** Gemela de [moveAlbumArtistLinks] pero para `song_album`: mismo patrón `UPDATE OR IGNORE` +
 * limpieza de lo que no se haya podido reapuntar. */
private suspend fun LibraryDao.moveSongAlbumLinks(keepId: Long, dupId: Long) {
    moveSongAlbumLinksTo(keepId, dupId)
    deleteSongAlbumLinksOf(dupId)
}
