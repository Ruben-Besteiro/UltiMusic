package com.untar.ultimusic.model

import com.untar.ultimusic.helpers.text.containsName
import com.untar.ultimusic.covers.CoverRef

/**
 * Modelos de DOMINIO para las pestañas de Álbumes y Artistas y para sus fichas de detalle. Son
 * "resúmenes" y no las entidades completas ([Album], [Artist]) porque lo que se pinta en esas
 * pantallas son datos AGREGADOS —cuántas canciones, cuánto dura todo— que la entidad por sí sola
 * no conoce; los calcula la base de datos.
 */

data class AlbumSummary(
    val id: Long,
    val title: String,
    val artistName: String?,
    val year: Int?,
    /** Géneros propios del álbum (los del editor de álbum, no los de sus canciones): deciden en qué
     *  fichas de género sale su tarjeta, ver [com.untar.ultimusic.data.libraryrepository.LibraryRepository.genreAlbums]. */
    val genres: List<String>,
    val songCount: Int,
    val totalDuration: Long,
    val cover: CoverRef
) : SortableLibraryItem {
    /** True si [artistName] (lista separada por comas, como en el resto de la app) incluye a
     *  [name] como uno de sus artistas, no como trozo de otro nombre. */
    fun hasArtist(name: String): Boolean =
        artistName.orEmpty().split(',').containsName(name)

    override val sortName: String get() = title
    override val sortDuration: Long get() = totalDuration
    override val sortYear: Int? get() = year
    override val sortPopularity: Long? get() = null
    override val sortSongCount: Int get() = songCount
}

/** Resumen de un artista, para su pestaña y su ficha de detalle. */
data class PersonSummary(
    val id: Long,
    val name: String,
    val songCount: Int,
    val albumCount: Int,
    val totalDuration: Long,
    val cover: CoverRef,
    /** Suscriptores del canal de YouTube que más se repite entre las canciones donde este artista es
     *  el PRINCIPAL (excluye colaboraciones donde solo aparece como invitado), o null si no hay
     *  ningún canal así (sin vídeos, sin datos todavía, o ninguno con datos válidos). Ver
     *  [com.untar.ultimusic.data.db.librarydao.LibraryDao.observeArtistSummaries]. */
    val popularity: Long?,
    /** País según MusicBrainz (ISO 3166-1 alfa-2), o null si no se sabe; su bandera la decide
     *  [com.untar.ultimusic.appearance.CountryFlags]. */
    val country: String? = null
) : SortableLibraryItem {
    override val sortName: String get() = name
    override val sortDuration: Long get() = totalDuration
    override val sortYear: Int? get() = null
    override val sortPopularity: Long? get() = popularity
    override val sortSongCount: Int get() = songCount

    companion object {
        /**
         * Id del perfil "Otros" (ver [com.untar.ultimusic.data.ArtistGroupingPreferences] y
         * [com.untar.ultimusic.data.libraryrepository.LibraryRepository.artists]): no es la fila de ningún artista
         * real -Room nunca genera un id negativo con `INTEGER PRIMARY KEY AUTOINCREMENT`-, así que
         * no puede chocar con uno de verdad.
         */
        const val OTHERS_ARTIST_ID = -1L
    }
}

/**
 * Resumen de un país para la pestaña de Artistas con "Ver países" marcado (ver
 * [com.untar.ultimusic.data.libraryrepository.LibraryRepository.countries]): el "perfil de artista" de un país,
 * derivado del país de sus artistas ([Artist.country], de MusicBrainz). No es una entidad de la BD.
 *
 * [code] es el código de MusicBrainz (ISO 3166-1 alfa-2 o uno histórico, ver
 * [com.untar.ultimusic.appearance.CountryFlags]); [name] su nombre en el idioma de la app al calcularlo,
 * solo para ordenar. Los recuentos siguen las mismas reglas que los de un artista: una canción
 * cuenta en cada país de sus artistas (una vez por país), y un álbum en el de cada artista de su
 * propio string de artistas.
 */
data class CountrySummary(
    val code: String,
    val name: String,
    val songCount: Int,
    val albumCount: Int,
    val artistCount: Int,
    val totalDuration: Long
) : SortableLibraryItem {
    override val sortName: String get() = name
    override val sortDuration: Long get() = totalDuration
    override val sortYear: Int? get() = null
    override val sortPopularity: Long? get() = null
    override val sortSongCount: Int get() = songCount
}

/**
 * Resumen de un género para su pestaña: su nombre, cuántas canciones lo llevan y cuánto duran entre
 * todas. A diferencia de álbumes/artistas, un género no es una entidad propia de la base
 * de datos —no tiene ficha, id ni portada—: es solo el texto que trae cada canción en su lista de
 * géneros (ver [Song.genres]), agrupado aquí nada más que para pintar la pestaña (ver
 * [com.untar.ultimusic.data.libraryrepository.LibraryRepository.genres]).
 */
data class GenreSummary(
    val name: String,
    val songCount: Int,
    val totalDuration: Long
) : SortableLibraryItem {
    override val sortName: String get() = name
    override val sortDuration: Long get() = totalDuration
    override val sortYear: Int? get() = null
    override val sortPopularity: Long? get() = null
    override val sortSongCount: Int get() = songCount
}

/**
 * Resumen de una etiqueta para su pestaña: nombre, color de borde/"salchicha" (ver
 * [com.untar.ultimusic.appearance.DynamicColor.dark] para el relleno), cuántas canciones tiene y cuánto
 * duran entre todas. A diferencia de [GenreSummary], una etiqueta SÍ es una entidad propia de la
 * base de datos ([com.untar.ultimusic.data.db.entities.TagEntity]) — de ahí el [id] —, pero su
 * recuento de canciones se sigue calculando aquí en Kotlin (ver
 * [com.untar.ultimusic.data.libraryrepository.LibraryRepository.resolveSongsOfTag]) porque 3 de las 4 predefinidas no
 * tienen membresía guardada en ninguna tabla, se derivan al vuelo de la biblioteca.
 *
 * [systemKey] (ver [com.untar.ultimusic.model.SystemTagKey]) va aquí, no solo en [Tag]/[TagEntity],
 * porque la UI necesita saberlo sin resolver nada aparte: para decidir si la X de "quitar etiqueta"
 * se muestra (solo si tiene membresía real: `null` o `REMIX_COVER`) y
 * para filtrarlas del buscador de "+ Añadir" (las 3 calculadas nunca aparecen ahí, ver
 * `TagsViewModel.assignableTags`).
 *
 * [isAutoAssigned] (ver [com.untar.ultimusic.data.db.entities.TagEntity.isAutoAssigned]) viaja igual
 * que [systemKey] por el mismo motivo: una etiqueta de idioma tiene [systemKey] a null (no cuelga de
 * un valor fijo de [com.untar.ultimusic.model.SystemTagKey]) pero necesita las mismas restricciones
 * que una predefinida, así que la UI la reconoce por este campo en vez de por `systemKey`.
 */
data class TagSummary(
    val id: Long,
    val name: String,
    val colorArgb: Int,
    val songCount: Int,
    val totalDuration: Long,
    val systemKey: String?,
    val isAutoAssigned: Boolean = false
) : SortableLibraryItem {
    override val sortName: String get() = name
    override val sortDuration: Long get() = totalDuration
    override val sortYear: Int? get() = null
    override val sortPopularity: Long? get() = null
    override val sortSongCount: Int get() = songCount
}
