package com.untar.ultimusic.data.db.librarydao

import com.untar.ultimusic.helpers.text.nameKey

/**
 * Funde los artistas y productores cuyo nombre visible solo se diferencia en las mayúsculas. Los nuevos
 * ya no se duplican ([ScannedSongInserter], [LibraryEditor]): esto limpia los de antes, también los que
 * traiga una copia de seguridad.
 *
 * Sobrevive el que renombró el usuario; si no, el que más canciones tiene; si no, el más antiguo. Hereda
 * del otro lo que le falte (imagen, país, canal de YouTube). Va antes de [mergeDuplicateAlbums], que
 * agrupa los álbumes por su artista.
 */
internal suspend fun LibraryDao.mergeDuplicatePeople() {
    mergeSameName(
        allArtists(), { it.name }, { it.name != it.tagName }, { it.id }, { songCountOfArtist(it.id) }
    ) { keepId, dupId ->
        fillArtistGaps(keepId, dupId)
        moveArtistLinks(keepId, dupId)
        deleteArtistById(dupId)
    }
    mergeSameName(
        allProducers(), { it.name }, { it.name != it.tagName }, { it.id }, { songCountOfProducer(it.id) }
    ) { keepId, dupId ->
        fillProducerGaps(keepId, dupId)
        moveSongProducerLinksTo(keepId, dupId)
        deleteSongProducerLinksOf(dupId)
        deleteProducerById(dupId)
    }
}

/** Pasa las canciones y los álbumes de un artista a otro. El `UPDATE OR IGNORE` deja atrás los enlaces que
 *  [keepId] ya tenía, y por eso después se borran. */
internal suspend fun LibraryDao.moveArtistLinks(keepId: Long, dupId: Long) {
    moveSongArtistLinksTo(keepId, dupId)
    deleteSongArtistLinksOf(dupId)
    moveArtistAlbumLinksTo(keepId, dupId)
    deleteArtistAlbumLinksOf(dupId)
}

private suspend fun <T> mergeSameName(
    people: List<T>,
    name: (T) -> String,
    renamedByUser: (T) -> Boolean,
    id: (T) -> Long,
    songCount: suspend (T) -> Int,
    merge: suspend (keepId: Long, dupId: Long) -> Unit
) {
    for (same in people.groupBy { nameKey(name(it)) }.values) {
        if (same.size < 2) continue
        val ids = same.map { it to songCount(it) }
            .sortedWith(
                compareByDescending<Pair<T, Int>> { renamedByUser(it.first) }
                    .thenByDescending { it.second }
                    .thenBy { id(it.first) }
            )
            .map { id(it.first) }
        for (dupId in ids.drop(1)) merge(ids.first(), dupId)
    }
}
