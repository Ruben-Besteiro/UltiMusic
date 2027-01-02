package com.untar.ultimusic.data.libraryrepository

import android.content.Context
import com.untar.ultimusic.R
import com.untar.ultimusic.data.ArtistGroupingPreferences
import com.untar.ultimusic.data.MinDurationPreferences
import com.untar.ultimusic.data.db.entities.AlbumEntity
import com.untar.ultimusic.data.db.librarydao.LibraryDao
import com.untar.ultimusic.data.db.toDomain
import com.untar.ultimusic.model.AlbumSummary
import com.untar.ultimusic.data.withUnifiedGenres
import com.untar.ultimusic.helpers.text.containsName
import com.untar.ultimusic.helpers.text.nameKey
import com.untar.ultimusic.model.GenreSummary
import com.untar.ultimusic.model.PersonSummary
import com.untar.ultimusic.model.Song
import com.untar.ultimusic.covers.CoverRef
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * Las listas que observa la UI: canciones, álbumes, artistas (con su "Otros"), géneros y sus fichas. Todo
 * sale de [songs], que solo trae lo que se puede reproducir.
 */
internal class LibraryFlows(
    private val dao: LibraryDao,
    private val appContext: Context,
    private val scope: CoroutineScope,
    private val folders: LibraryFolders
) {
    /** Canciones persistidas, reactivas: cualquier edición reemite la lista. `distinctUntilChanged`
     *  porque Room reemite ante CUALQUIER escritura en las tablas que lee (aunque el resultado sea el
     *  mismo, p. ej. al registrar una reproducción): así nadie aguas abajo recalcula ni repinta nada
     *  si la lista no ha cambiado de verdad. */
    val songs: Flow<List<Song>> =
        // Solo se listan las canciones que SE PUEDEN REPRODUCIR: las que cuelgan de una carpeta
        // concedida y legible ahora mismo. Tras restaurar la copia automática de Android o el .zip
        // (la BD vuelve con filas de carpetas que en esta instalación aún no se han concedido) o con
        // una fila antigua de ruta absoluta aún sin re-enlazar, la fila existe pero no hay forma de
        // abrir su archivo: mostrarla sería prometer algo que luego falla en silencio. Se repinta
        // sola al cambiar las raíces ([LibraryFolders.changes]).
        // También se ocultan (sin borrarlas de la BD) las más cortas que la duración mínima de
        // Ajustes (ver [MinDurationPreferences]); como todo lo demás sale de aquí, álbumes,
        // artistas y fichas las dejan de contar solas.
        combine(dao.observeSongs(), folders.changes, MinDurationPreferences.seconds) { list, _, minSeconds ->
            val readable = folders.readableForList()
            list.filter { it.song.filePath in readable && isLongEnough(it.song.duration, minSeconds) }
                .map { it.toDomain() }
        }
            .distinctUntilChanged()
            .shareInLibrary(scope)

    /** Filtra [songs] a las que se pueden reproducir ahora mismo (ver [songs]). La usa el servicio
     *  al restaurar la cola guardada: una canción que ya no se lista no debe reaparecer ahí. */
    suspend fun playableOnly(songs: List<Song>): List<Song> {
        val readable = folders.readable()
        val minSeconds = MinDurationPreferences.seconds.value
        return songs.filter { it.filePath in readable && isLongEnough(it.duration, minSeconds) }
    }

    /** Duración (ms) desconocida (0) cuenta como suficiente: mejor listarla que perderla. */
    private fun isLongEnough(durationMs: Long, minSeconds: Int): Boolean =
        durationMs <= 0L || durationMs >= minSeconds * 1000L

    /** Nombres ya existentes, para el autocompletado del editor de metadatos. */
    val artistNames: Flow<List<String>> = dao.observeArtistNames()

    val albumTitles: Flow<List<String>> = dao.observeAlbumTitles()

    val producerNames: Flow<List<String>> = dao.observeProducerNames()

    // --- Pestañas de Álbumes / Artistas ---
    //
    // El `null` de estas llamadas significa "sin filtrar por id": devuelve la lista entera. Con un
    // id concreto, la misma consulta sirve para la ficha de detalle (ver los métodos de abajo).

    // Álbumes, artistas y sus fichas SOLO cuentan canciones que se pueden reproducir (las de [songs]:
    // bajo una carpeta concedida y legible, ni ocultas por la lista gris ni perdidas). Las consultas
    // de Room no saben de permisos, así que aquí se descarta lo que no tiene ninguna canción
    // accesible y se recalculan sus cifras con las que sí.

    val albums: Flow<List<AlbumSummary>> =
        combine(dao.observeAlbumSummaries(null), songs) { rows, playable ->
            rows.map { it.toDomain() }.restrictToPlayable(playable)
        }
            .distinctUntilChanged()
            .shareInLibrary(scope)

    /** Deja solo los álbumes con alguna canción de [playable], con su nº de canciones y duración
     *  recalculados sobre esas. */
    private fun List<AlbumSummary>.restrictToPlayable(playable: List<Song>): List<AlbumSummary> {
        val count = HashMap<Long, Int>()
        val duration = HashMap<Long, Long>()
        for (song in playable) {
            for (albumId in song.albums.map { it.album.id }.distinct()) {
                count[albumId] = (count[albumId] ?: 0) + 1
                duration[albumId] = (duration[albumId] ?: 0L) + song.duration
            }
        }
        return mapNotNull { album ->
            val n = count[album.id] ?: return@mapNotNull null
            album.copy(songCount = n, totalDuration = duration[album.id] ?: 0L)
        }
    }

    /** Gemela de [restrictToPlayable] para artistas (`albumCount` se recalcula aparte, con
     *  [withAlbumCount], sobre los álbumes ya restringidos). */
    private fun List<PersonSummary>.restrictArtistsToPlayable(playable: List<Song>): List<PersonSummary> {
        val count = HashMap<Long, Int>()
        val duration = HashMap<Long, Long>()
        for (song in playable) {
            for (artistId in song.artists.map { it.id }.distinct()) {
                count[artistId] = (count[artistId] ?: 0) + 1
                duration[artistId] = (duration[artistId] ?: 0L) + song.duration
            }
        }
        return mapNotNull { artist ->
            val n = count[artist.id] ?: return@mapNotNull null
            artist.copy(songCount = n, totalDuration = duration[artist.id] ?: 0L)
        }
    }

    /** Sin agrupar por "Otros" (ver [artistGrouping]): la lista cruda tal cual la guarda Room, una
     *  fila por artista real. El nº de álbumes se recalcula aquí con el string de artistas de cada
     *  álbum (ver [albumCountsByArtist]), el mismo criterio que el carrusel de su ficha. */
    val rawArtists: Flow<List<PersonSummary>> =
        combine(dao.observeArtistSummaries(null), albums, songs) { rows, all, playable ->
            val counts = albumCountsByArtist(all)
            rows.map { it.toDomain() }.restrictArtistsToPlayable(playable).map { it.withAlbumCount(counts) }
        }

    /**
     * Agrupa bajo un perfil "Otros" (ver [ArtistGroupingPreferences]) los artistas con el umbral
     * guardado de canciones O MENOS (p. ej. con el umbral en 1, los artistas con una sola canción
     * pasan a "Otros"): sus canciones se cuentan juntas y dejan de listarse sueltos en la pestaña
     * Artistas. Es puramente una vista calculada aquí, en Kotlin -no hay ninguna fila
     * "Otros" en Room, ni se reasigna el artista de ninguna canción-, así que no hace falta ninguna
     * migración de base de datos para esto.
     *
     * Reacciona tanto a cambios en la fonoteca ([rawArtists]) como al propio umbral
     * ([ArtistGroupingPreferences.threshold]), que es un `StateFlow` justo para que cambiarlo en
     * Ajustes se note al instante en la pestaña, sin tener que volver a entrar en ella.
     *
     * Guarda las tres cosas que salen de esta cuenta -la lista ya agrupada para la pestaña, el
     * conjunto de ids "pequeños" (para redirigir a quien navegue directo a uno de ellos, ver
     * [DetailViewModel][com.untar.ultimusic.ui.library.DetailViewModel]) y el propio perfil "Otros"
     * (para su ficha de detalle)- en un solo cálculo, para que las tres sean siempre consistentes
     * entre sí.
     */
    private data class ArtistGrouping(
        val visible: List<PersonSummary>,
        val others: PersonSummary?,
        val smallIds: Set<Long>
    )

    private val artistGrouping: Flow<ArtistGrouping> =
        combine(rawArtists, songs, ArtistGroupingPreferences.threshold) { list, allSongs, threshold ->
            val small = if (threshold > 0) list.filter { it.songCount <= threshold } else emptyList()
            if (small.isEmpty()) return@combine ArtistGrouping(list, null, emptySet())
            val smallIds = small.mapTo(mutableSetOf()) { it.id }
            // Las cifras de la cabecera de "Otros" salen de las MISMAS canciones que lista su ficha
            // (ver [artistSongs]), no de sumar el songCount/albumCount/totalDuration de cada artista
            // pequeño por separado: sumarlos así contaría dos veces una colaboración entre dos
            // artistas pequeños, y de paso seguiría contando una canción que en realidad NO sale en
            // "Otros" por tener también un artista grande (ver [artistSongs]).
            val othersSongs = allSongs.filter { it.artists.isNotEmpty() && it.artists.all { a -> a.id in smallIds } }
            val others = PersonSummary(
                id = PersonSummary.OTHERS_ARTIST_ID,
                name = appContext.getString(R.string.artist_others),
                songCount = othersSongs.size,
                albumCount = othersSongs.flatMap { it.albums }.map { it.album.id }.distinct().size,
                totalDuration = othersSongs.sumOf { it.duration },
                // Sin imagen propia: agrupa a varios artistas reales a la vez, así que no hay un
                // collage único que resolver (ver CoverRef.group, pensado para UN solo artista).
                // Cae en el recuadro de reserva de cada ImageView, igual que un artista sin ninguna
                // canción con carátula.
                cover = CoverRef(ownImage = null),
                popularity = null
            )
            ArtistGrouping(list.filterNot { it.id in smallIds } + others, others, smallIds)
        }
            .distinctUntilChanged()
            .shareInLibrary(scope)

    val artists: Flow<List<PersonSummary>> = artistGrouping.map { it.visible }

    /** Ids de los artistas agrupados dentro de "Otros" ahora mismo. La usa
     *  [DetailViewModel][com.untar.ultimusic.ui.library.DetailViewModel] para redirigir a "Otros"
     *  cualquier navegación directa a uno de ellos (menú de una canción, cabecera de un álbum,
     *  búsqueda...), no solo la propia pestaña Artistas. */
    val smallArtistIds: Flow<Set<Long>> = artistGrouping.map { it.smallIds }

    private val othersArtist: Flow<PersonSummary?> = artistGrouping.map { it.others }

    /**
     * Pestaña de Géneros. A diferencia de las tres de arriba, no sale de una consulta SQL: el
     * género no vive en su propia tabla (ver [com.untar.ultimusic.data.db.Converters]), solo como
     * lista de texto dentro de cada canción, así que se deriva aquí, en Kotlin, a partir de
     * [songs]. Se agrupa sin distinguir mayúsculas (ver [withUnifiedGenres]), como el resto de nombres
     * de la aplicación, y se ordena igual que las demás pestañas.
     *
     * [GenreSummary.totalDuration] suma la duración de cada canción que lleve ese género: una
     * canción con varios géneros cuenta entera en cada uno de ellos, igual que [songCount].
     */
    val genres: Flow<List<GenreSummary>> = songs.map { list ->
        // name -> (canciones, duración total). LinkedHashMap solo por determinismo al recorrerlo;
        // el orden real lo pone el sortedBy de abajo.
        val byGenre = LinkedHashMap<String, Pair<Int, Long>>()
        for (song in list.withUnifiedGenres()) {
            for (genre in song.genres) {
                if (genre.isBlank()) continue
                val (count, duration) = byGenre[genre] ?: (0 to 0L)
                byGenre[genre] = (count + 1) to (duration + song.duration)
            }
        }
        byGenre.map { (name, countAndDuration) -> GenreSummary(name, countAndDuration.first, countAndDuration.second) }
            .sortedBy { it.name.lowercase() }
    }
        .distinctUntilChanged()
        .shareInLibrary(scope)

    /** Canciones que llevan el género [genre] (sin distinguir mayúsculas, como [genres]). */
    fun songsOfGenre(genre: String): Flow<List<Song>> =
        songs.map { list -> list.filter { it.genres.containsName(genre) } }.flowOn(Dispatchers.Default)

    // --- Fichas de detalle ---

    fun album(id: Long): Flow<AlbumSummary?> =
        combine(dao.observeAlbumSummaries(id), songs) { rows, playable ->
            rows.map { it.toDomain() }.restrictToPlayable(playable).firstOrNull()
        }

    /**
     * Nombres de TODOS los artistas enlazados al álbum, en el orden en que se enlazaron: a
     * diferencia de [AlbumSummary.artistName] —que junta esos mismos nombres en un solo string ya
     * listo para pintar, con sus fallbacks si el álbum no tiene ninguno enlazado— esta lista viene
     * cruda, sin fallback, porque la necesita el editor de metadatos para rellenar sus campos
     * editables (ver [DetailViewModel] y [com.untar.ultimusic.ui.editor.AlbumEditorViewModel]).
     */
    fun albumArtistNames(id: Long): Flow<List<String>> = dao.observeAlbumArtistNames(id)

    /**
     * El álbum tal cual está guardado (fila cruda + sus artistas), para el editor de metadatos de
     * álbum. A diferencia de [album] —que trae cifras agregadas de sus canciones, calculadas para la
     * ficha— aquí hace falta justo lo que el editor puede tocar: título editable, año, géneros,
     * portada propia y la lista completa de artistas enlazados.
     */
    fun albumEntityForEdit(id: Long): Flow<Pair<AlbumEntity, List<String>>?> =
        combine(dao.observeAlbumEntity(id), dao.observeAlbumArtistNames(id)) { entity, names ->
            entity?.let { it to names }
        }

    fun artist(id: Long): Flow<PersonSummary?> =
        if (id == PersonSummary.OTHERS_ARTIST_ID) othersArtist
        else combine(dao.observeArtistSummaries(id), albums, songs) { rows, all, playable ->
            val counts = albumCountsByArtist(all)
            rows.map { it.toDomain() }.restrictArtistsToPlayable(playable).firstOrNull()?.withAlbumCount(counts)
        }

    /** Canciones de un álbum, ya ordenadas por número de pista (y de disco) DENTRO de ese álbum: ver
     * [com.untar.ultimusic.data.db.entities.SongAlbumCrossRef]. Solo las que se pueden reproducir
     * (ver [songs]). */
    fun albumTracks(albumId: Long): Flow<List<Song>> =
        combine(dao.observeSongsOfAlbum(albumId), songs) { list, playable ->
            val ids = playable.mapTo(HashSet(playable.size)) { it.id }
            list.map { it.toDomain() }.filter { it.id in ids }
        }

    /**
     * Canciones de un artista. Para "Otros" ([PersonSummary.OTHERS_ARTIST_ID]) no hay ninguna
     * consulta propia en Room -esa fila no existe ahí-: se filtran directamente [songs] (que ya
     * excluye la lista gris) por si TODOS sus artistas están en [smallArtistIds]. Si una
     * colaboración tiene al menos un artista "grande" (con ficha propia), la canción ya sale ahí y
     * NO se repite en "Otros": duplicarla en los dos sitios sería confuso, y "Otros" es para las
     * canciones que de otro modo no tendrían ninguna ficha donde aparecer, no para todas las que
     * tengan de paso algún colaborador pequeño. Una canción sin ningún artista tampoco entra aquí
     * (`all` sobre una lista vacía daría `true` por vacuidad): "Otros" agrupa artistas pequeños, no
     * canciones sin artista.
     */
    fun artistSongs(id: Long): Flow<List<Song>> =
        if (id == PersonSummary.OTHERS_ARTIST_ID) {
            combine(songs, smallArtistIds) { all, smallIds ->
                if (smallIds.isEmpty()) emptyList()
                else all.filter { song -> song.artists.isNotEmpty() && song.artists.all { it.id in smallIds } }
                    .sortedBy { it.title.lowercase() }
            }.flowOn(Dispatchers.Default)
        } else {
            combine(dao.observeSongsOfArtist(id), songs) { list, playable ->
                val ids = playable.mapTo(HashSet(playable.size)) { it.id }
                list.map { it.toDomain() }.filter { it.id in ids }
            }
        }

    /**
     * Álbumes de un artista, para el carrusel horizontal de su ficha: solo los que lo llevan en SU
     * PROPIO string de artistas ([AlbumSummary.artistName], separado por comas como en el resto de
     * la app; ver [AlbumSummary.hasArtist]), no todos en los que aparece alguna canción suya. Así una
     * colaboración suelta en el álbum de otro no mete ese álbum en su carrusel. Vacío para "Otros":
     * agrupa varios artistas reales a la vez, y ese carrusel es el de la discografía de uno solo.
     */
    fun artistAlbums(id: Long): Flow<List<AlbumSummary>> =
        if (id == PersonSummary.OTHERS_ARTIST_ID) flowOf(emptyList())
        else combine(dao.observeArtistSummaries(id), albums) { rows, all ->
            val name = rows.firstOrNull()?.name ?: return@combine emptyList()
            all.filter { it.hasArtist(name) }.sortedForCarousel()
        }.flowOn(Dispatchers.Default)

    /** Álbumes cuyos géneros PROPIOS (los del editor de álbum, ver [AlbumSummary.genres]) incluyen
     *  [genre], para el carrusel de la ficha de género. Sin distinguir mayúsculas, como [songsOfGenre]. */
    fun genreAlbums(genre: String): Flow<List<AlbumSummary>> =
        albums.map { all -> all.filter { it.genres.containsName(genre) }.sortedForCarousel() }.flowOn(Dispatchers.Default)

    /** Cuántos álbumes tiene cada artista con el mismo criterio que [artistAlbums] (su string de
     *  artistas), por nombre en minúsculas: así la cifra de la pestaña/cabecera cuadra con lo que
     *  enseña el carrusel. */
    private fun albumCountsByArtist(all: List<AlbumSummary>): Map<String, Int> {
        val counts = HashMap<String, Int>()
        for (album in all) {
            album.artistName.orEmpty().split(',')
                .map(::nameKey)
                .filter { it.isNotEmpty() }
                .distinct()
                .forEach { counts[it] = (counts[it] ?: 0) + 1 }
        }
        return counts
    }

    private fun PersonSummary.withAlbumCount(counts: Map<String, Int>): PersonSummary =
        copy(albumCount = counts[nameKey(name)] ?: 0)

    /**
     * Canciones sueltas por id, en el mismo orden que [ids] (la consulta no lo garantiza). Las
     * canciones que ya no existan se omiten. La usa [PlayerViewModel] al restaurar las colas de
     * reproducción tras un reinicio del proceso, cuando solo se guardaron los ids.
     */
    suspend fun songsByIds(ids: List<Long>): List<Song> {
        if (ids.isEmpty()) return emptyList()
        // Por tandas: hasta Android 11, SQLite no admite más de 999 valores por consulta, y al reabrir la
        // app se piden de golpe todas las canciones de la cola guardada.
        val byId = ids.distinct().chunked(500).flatMap { dao.findSongsByIds(it) }.associateBy { it.song.id }
        return ids.mapNotNull { byId[it]?.toDomain() }
    }

    /** Canción de la fonoteca con esa ruta exacta, o null si no está catalogada. Ver [LibraryDao.findSongByPath]. */
    suspend fun songByPath(path: String): Song? = withContext(Dispatchers.IO) {
        dao.findSongByPath(path)?.toDomain()
    }
}

/** Orden de los carruseles de álbumes: por año ascendente, los que no tienen año al final, y a
 *  igualdad por título. */
internal fun List<AlbumSummary>.sortedForCarousel(): List<AlbumSummary> =
    sortedWith(compareBy<AlbumSummary> { it.year == null }.thenBy { it.year }.thenBy { it.title.lowercase() })
