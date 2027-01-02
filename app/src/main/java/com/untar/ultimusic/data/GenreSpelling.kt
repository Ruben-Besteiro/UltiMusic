package com.untar.ultimusic.data

import com.untar.ultimusic.helpers.text.nameKey
import com.untar.ultimusic.model.Song

/**
 * Las mismas canciones con cada género escrito de una sola forma: si unas dicen "Rock" y otras "rock",
 * todas pasan a la más usada. Un género no tiene fila propia en la BD, solo el texto de cada canción, así
 * que se junta al contarlos y no se toca lo que hay guardado (el editor sigue enseñando lo que se escribió).
 */
internal fun List<Song>.withUnifiedGenres(): List<Song> {
    val uses = flatMap { it.genres }.groupingBy { it }.eachCount()
    val spellings = uses.entries.groupBy { nameKey(it.key) }.mapValues { (_, variants) ->
        // A igualdad, siempre la misma, para que el nombre no baile.
        variants.minWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key }).key
    }
    return map { song ->
        val genres = song.genres.map { spellings.getValue(nameKey(it)) }.distinct()
        if (genres == song.genres) song else song.copy(genres = genres)
    }
}
