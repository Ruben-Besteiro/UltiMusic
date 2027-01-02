package com.untar.ultimusic.data

import com.untar.ultimusic.data.libraryrepository.LibraryRepository
import android.content.Context
import com.untar.ultimusic.data.db.librarydao.LibraryDao
import com.untar.ultimusic.data.db.UltiMusicDatabase
import com.untar.ultimusic.data.db.entities.PlayEventEntity
import com.untar.ultimusic.data.db.relations.SongPlayTotalsRow
import com.untar.ultimusic.model.GenreSlice
import com.untar.ultimusic.model.HistogramBar
import com.untar.ultimusic.model.HistogramData
import com.untar.ultimusic.model.MusicalAge
import com.untar.ultimusic.model.MusicalAgeDecade
import com.untar.ultimusic.model.RecountData
import com.untar.ultimusic.model.RecountEntry
import com.untar.ultimusic.model.Song
import com.untar.ultimusic.covers.CoverRef
import com.untar.ultimusic.covers.GroupCoverSource
import com.untar.ultimusic.covers.GroupKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.util.Calendar

/**
 * Fachada de UltiMusic Recount. Hace dos cosas, y conviene verlas como dos mitades independientes:
 *
 * 1. **Anotar** ([record]): mete una fila en `play_events` por cada escucha que haya llegado al 70%.
 *    Es lo ÚNICO que se guarda. Quien decide cuándo llamar es
 *    [com.untar.ultimusic.playback.PlayTracker].
 * 2. **Derivar** ([recount], [histogram]): recalcula todo lo que se pinta cruzando
 *    esas filas con la fonoteca **tal y como está ahora mismo**.
 *
 * La segunda mitad no tiene ninguna caché, y es a propósito: los flujos cuelgan directamente de Room
 * ([LibraryDao.observePlayTotals], [LibraryRepository.songs]), así que una edición de metadatos
 * reemite sola y el Recount se repinta al instante, sin nada que invalidar a mano. La consecuencia
 * buena es justo la regla del feature: si el usuario le cambia el género a una canción, el top de
 * géneros de 2024 cambia con ella, porque no había ningún "top de 2024" guardado en ningún sitio —
 * se acaba de calcular.
 *
 * Una escucha cuyo id ya no está en la fonoteca visible (borrada de verdad, u oculta por la lista
 * gris) se descarta ENTERA: ni suma tiempo, ni sale en ningún top, ni pinta en la tarta. Las filas
 * de `play_events` no se tocan, así que si una canción oculta vuelve a la fonoteca, vuelve con todas
 * sus escuchas.
 */
class RecountRepository internal constructor(
    private val dao: LibraryDao,
    private val libraryRepository: LibraryRepository
) {

    // --- Anotar ---

    /**
     * Guarda una escucha. [startedAt] es epoch ms del instante en que la canción empezó a sonar y
     * [playedMs] los milisegundos que sonó de verdad (ver [PlayEventEntity]).
     *
     * El año se decide AQUÍ, una sola vez, con el calendario local del dispositivo, y ya no se
     * vuelve a tocar: ver la cabecera de [PlayEventEntity] sobre por qué no se calcula al consultar.
     */
    suspend fun record(songId: Long, startedAt: Long, playedMs: Long): Long = withContext(Dispatchers.IO) {
        dao.insertPlayEvent(
            PlayEventEntity(
                songId = songId,
                startedAt = startedAt,
                playedMs = playedMs,
                year = yearOf(startedAt)
            )
        )
    }

    /** Actualiza el tiempo escuchado de la escucha [eventId], ya anotada con [record]. */
    suspend fun updatePlayed(eventId: Long, playedMs: Long) = withContext(Dispatchers.IO) {
        dao.updatePlayEventPlayedMs(eventId, playedMs)
    }

    /**
     * Recorta el historial para que `play_events` no crezca sin fin: borra todo lo de años de
     * Recount anteriores al año natural actual. Solo se enseña el Recount de ese año (ver
     * RecountViewModel.year), así que lo anterior ya no lo lee nadie.
     *
     * El corte va el 1 de ENERO y no el 1 de diciembre a propósito: durante diciembre de 2026 se
     * sigue enseñando el Recount de 2026, y las escuchas de ese diciembre ya se anotan con año 2027
     * (ver [yearOf]), así que no hay que tocar ninguno de los dos. El 1 de enero de 2027 se borra el
     * 2026 y el diciembre de 2026 sigue dentro, contando para el Recount de 2027.
     */
    suspend fun pruneOldPlayEvents(): Int = withContext(Dispatchers.IO) {
        dao.deletePlayEventsBefore(Calendar.getInstance().get(Calendar.YEAR))
    }

    // --- Derivar ---

    /**
     * Todo lo que se pinta de [year]. Ver la cabecera de la clase sobre por qué se recalcula entero
     * cada vez en vez de guardarse.
     *
     * Los dos flujos que se combinan son los dos ingredientes del cruce: lo que sonó y lo que sigue
     * en la fonoteca visible.
     */
    fun recount(year: Int): Flow<RecountData> = combine(
        dao.observePlayTotals(year),
        libraryRepository.songs
    ) { totals, songs ->
        build(year, totals, songs)
    }.flowOn(Dispatchers.Default)

    /**
     * El histograma de la fonoteca por año de publicación. NO depende del año de [recount]: es un
     * retrato de la biblioteca entera, no de lo que se escuchó ese año.
     */
    val histogram: Flow<HistogramData> = libraryRepository.songs
        .map { songs -> buildHistogram(songs) }
        .flowOn(Dispatchers.Default)

    // --- Cálculo ---

    private fun build(
        year: Int,
        totals: List<SongPlayTotalsRow>,
        songs: List<Song>
    ): RecountData {
        // `songs` ya viene sin ocultas ni borradas (observeSongs filtra hiddenByGreylist), así que
        // "no está en este mapa" es una escucha que no cuenta (ver la cabecera de la clase).
        // Con los géneros unificados, para que "Rock" y "rock" sumen juntos.
        val byId = songs.withUnifiedGenres().associateBy { it.id }

        val songEntries = mutableListOf<RecountEntry>()
        val artistTotals = LinkedHashMap<String, Accumulator>()
        val genreTotals = LinkedHashMap<String, Accumulator>()
        val countryTotals = LinkedHashMap<String, Accumulator>()
        val countryArtists = HashMap<String, MutableSet<String>>()

        for (row in totals) {
            val song = byId[row.songId] ?: continue
            songEntries += RecountEntry(
                label = song.title,
                plays = row.plays,
                playedMs = row.playedMs,
                songId = song.id,
                cover = CoverRef(
                    ownImage = song.imageName,
                    songPath = song.filePath,
                    videoThumbnail = song.videoThumbnailName
                )
            )
            // Una canción con 3 artistas suma su reproducción ENTERA a los 3, no un tercio a cada
            // uno: es la misma regla que ya usan la pestaña de Artistas y la de Géneros para contar
            // canciones (ver LibraryDao.observeArtistSummaries y LibraryRepository.genres).
            for (artist in song.artists) {
                artistTotals.getOrPut(artist.name) { Accumulator() }.add(row.plays, row.playedMs)
            }
            // Países: la reproducción entera a cada país de la canción, pero UNA vez por país (una
            // colaboración de dos japoneses es una escucha japonesa, no dos). Los artistas sin país
            // conocido no suman a ninguno. Los artistas se cuentan distintos por país.
            for (artist in song.artists) {
                val country = artist.country ?: continue
                countryArtists.getOrPut(country) { HashSet() } += artist.name
            }
            for (country in song.artists.mapNotNull { it.country }.distinct()) {
                countryTotals.getOrPut(country) { Accumulator() }.add(row.plays, row.playedMs)
            }
            for (genre in song.genres) {
                genreTotals.getOrPut(genre) { Accumulator() }.add(row.plays, row.playedMs)
            }
        }

        val artistCovers = artistCoversByName(songs)
        val artistCountries = HashMap<String, String>()
        for (song in songs) for (artist in song.artists) {
            artist.country?.let { artistCountries.putIfAbsent(artist.name, it) }
        }
        // El total del año se calcula antes que los tops porque es el denominador del porcentaje de
        // cada fila (ver RecountEntry.share): los tres tops se reparten sobre el MISMO total, el de
        // canciones, y no cada uno sobre la suma de su propia lista.
        val totalPlays = songEntries.sumOf { it.plays }
        return RecountData(
            year = year,
            totalPlays = totalPlays,
            totalMs = songEntries.sumOf { it.playedMs },
            topSongs = songEntries.topTen(totalPlays),
            topArtists = artistTotals.toEntries { name -> artistCovers[name] }
                .map { it.copy(artistCountry = artistCountries[it.label]) }
                .topTen(totalPlays),
            topCountries = countryTotals.map { (code, value) ->
                RecountEntry(
                    label = code,
                    plays = value.plays,
                    playedMs = value.ms,
                    country = code,
                    artistCount = countryArtists[code]?.size ?: 0
                )
            }.topTen(totalPlays),
            topGenres = genreTotals.toEntries { null }.topTen(totalPlays),
            genreSlices = slices(genreTotals),
            musicalAge = musicalAge(year, totals, byId, songs)
        )
    }

    /**
     * La edad musical de [year] (ver [MusicalAge]). Paso a paso:
     *
     * 1. Lo esperado: el ratio medio de la fonoteca, reproducciones del año / canciones, ambos
     *    contando solo canciones con un año válido ([MIN_MUSICAL_YEAR]..[year]). Un año de 1725
     *    (música clásica con el año de composición) o una etiqueta rota no estiran la edad a 300.
     * 2. Para cada año Y, una ventana de 5 años centrada en él (Y-2..Y+2; en los bordes se queda
     *    recortada sola) y su saldo neto: reproducciones − canciones × ratio medio.
     * 3. Las ventanas en negativo pesan 0, no restan: una época con muchas canciones que no se
     *    escuchan no cuenta, pero tampoco quita edad. Tampoco cuentan las ventanas con menos de
     *    [MIN_SONGS_PER_WINDOW] canciones distintas escuchadas: una sola canción vieja escuchada
     *    en bucle no es una época.
     * 4. El saldo de cada ventana que cuenta se reparte entre sus años en positivo, en proporción a
     *    su saldo propio, y la edad es la media ponderada por ese peso de
     *    (year − año + [FORMATIVE_AGE]): quien solo escucha música de este año tiene 16.
     *
     * Usar ventanas y no años sueltos evita que un año aislado que salga en positivo por azar,
     * rodeado de vecinos que no se escuchan, cuente como una época.
     */
    private fun musicalAge(
        year: Int,
        totals: List<SongPlayTotalsRow>,
        byId: Map<Long, Song>,
        songs: List<Song>
    ): MusicalAge? {
        val validYears = MIN_MUSICAL_YEAR..year
        val library = HashMap<Int, Int>()
        for (song in songs) {
            val y = song.year ?: continue
            if (y in validYears) library[y] = (library[y] ?: 0) + 1
        }
        val plays = HashMap<Int, Int>()
        val playedSongs = HashMap<Int, Int>()
        var playsWithoutYear = 0
        for (row in totals) {
            val song = byId[row.songId] ?: continue
            val y = song.year
            if (y == null || y !in validYears) {
                playsWithoutYear += row.plays
                continue
            }
            plays[y] = (plays[y] ?: 0) + row.plays
            playedSongs[y] = (playedSongs[y] ?: 0) + 1
        }
        val totalPlays = plays.values.sum()
        val totalSongs = library.values.sum()
        if (totalPlays < MIN_MUSICAL_AGE_PLAYS || totalSongs == 0) return null
        val ratio = totalPlays.toDouble() / totalSongs

        // Peso de cada año. La ventana decide CUÁNTO peso hay, pero ese peso no se apunta a su año
        // central sino a los años de la ventana que están en positivo, en proporción a su saldo:
        // si no, la ventana 1996-2000 le daría a 1998 (y a los 90 en la tabla) lo que en realidad
        // es un pico de 2000. Así un año en negativo nunca recibe peso.
        fun surplus(y: Int) = (plays[y] ?: 0) - ratio * (library[y] ?: 0)
        val weights = HashMap<Int, Double>()
        for (center in library.keys.min()..year) {
            val window = center - 2..center + 2
            val net = window.sumOf { surplus(it) }
            val distinct = window.sumOf { playedSongs[it] ?: 0 }
            if (net <= 0 || distinct < MIN_SONGS_PER_WINDOW) continue
            val positive = window.filter { surplus(it) > 0 }
            val positiveTotal = positive.sumOf { surplus(it) }
            for (y in positive) {
                weights[y] = (weights[y] ?: 0.0) + net * surplus(y) / positiveTotal
            }
        }
        val totalWeight = weights.values.sum()
        if (totalWeight <= 0) return null
        fun ageOf(y: Int) = (year - y + FORMATIVE_AGE).toDouble()
        val exact = weights.entries.sumOf { (y, w) -> ageOf(y) * w } / totalWeight

        val decades = library.keys.map { it / 10 * 10 }.distinct().sorted().map { decade ->
            val range = decade until decade + 10
            val decadeSongs = range.sumOf { library[it] ?: 0 }
            val decadeWeight = range.sumOf { weights[it] ?: 0.0 }
            MusicalAgeDecade(
                decade = decade,
                songs = decadeSongs,
                plays = range.sumOf { plays[it] ?: 0 },
                expected = decadeSongs * ratio,
                weight = decadeWeight / totalWeight,
                yearsContributed = range.sumOf { y -> ageOf(y) * (weights[y] ?: 0.0) } / totalWeight
            )
        }
        return MusicalAge(
            age = Math.round(exact).toInt(),
            exactAge = exact,
            averageRatio = ratio,
            playsWithoutYear = playsWithoutYear,
            decades = decades
        )
    }

    /**
     * La carátula de cada artista, indexada por nombre. Los tops se agregan por NOMBRE y no por id
     * (ver [RecountEntry]), así que hace falta este puente para poder pintar la imagen; el id sale de
     * la primera canción donde aparezca ese artista, lo cual basta porque el nombre de artista es
     * único en la base de datos (`Index(["tagName"], unique = true)` en `ArtistEntity`).
     */
    private fun artistCoversByName(songs: List<Song>): Map<String, CoverRef> {
        val covers = HashMap<String, CoverRef>()
        for (song in songs) {
            for (artist in song.artists) {
                covers.getOrPut(artist.name) {
                    CoverRef(
                        ownImage = artist.imageName,
                        group = GroupCoverSource(GroupKind.ARTIST, artist.id)
                    )
                }
            }
        }
        return covers
    }

    /**
     * Reparte la tarta. Los géneros por debajo de [MIN_SLICE_FRACTION] se funden en un único sector
     * "Otros": con 30 o 40 géneros, cada uno con dos o tres reproducciones, la tarta sale un abanico
     * de rayas indistinguibles. La leyenda de la pantalla sí los lista todos, así que no se pierde
     * información; solo deja de dibujarse por separado lo que no se vería.
     *
     * El sector "Otros" va siempre el último, aunque su suma lo pusiera más arriba: es un cajón de
     * sastre, no un género que compita con los demás.
     */
    private fun slices(genreTotals: Map<String, Accumulator>): List<GenreSlice> {
        val total = genreTotals.values.sumOf { it.plays }
        if (total == 0) return emptyList()

        val sorted = genreTotals.entries.sortedWith(
            compareByDescending<Map.Entry<String, Accumulator>> { it.value.plays }
                .thenByDescending { it.value.ms }
                .thenBy { it.key.lowercase() }
        )
        val result = mutableListOf<GenreSlice>()
        var otherPlays = 0
        var otherMs = 0L
        for ((name, value) in sorted) {
            val fraction = value.plays.toFloat() / total
            if (fraction >= MIN_SLICE_FRACTION) {
                result += GenreSlice(name, value.plays, value.ms, fraction)
            } else {
                otherPlays += value.plays
                otherMs += value.ms
            }
        }
        if (otherPlays > 0) {
            result += GenreSlice("", otherPlays, otherMs, otherPlays.toFloat() / total, isOther = true)
        }
        return result
    }

    /**
     * Agrupa las canciones por año de publicación y aplica la regla del hueco: una cadena de
     * [MIN_GAP_LENGTH] o más años seguidos sin ninguna canción se queda solo en sus dos extremos
     * (marcados con `isGapEdge`), y la pantalla dibuja una raya vertical entre ellos.
     *
     * Sin esto, una fonoteca con un disco de 1968 y el resto a partir de 2015 se pintaría como 45
     * columnas vacías y un puñado de barras aplastadas contra el borde derecho.
     */
    private fun buildHistogram(songs: List<Song>): HistogramData {
        val counts = HashMap<Int, Int>()
        var unknown = 0
        for (song in songs) {
            val year = song.year
            // Las canciones sin año no caben en ningún punto del eje X, así que se cuentan aparte
            // (nota bajo el gráfico) en vez de inventarles una columna. Un año absurdo salido de una
            // etiqueta rota tampoco entra: una sola estiraría el eje un siglo hacia atrás.
            if (year == null || year <= 0) {
                unknown++
                continue
            }
            counts[year] = (counts[year] ?: 0) + 1
        }
        if (counts.isEmpty()) return HistogramData(emptyList(), unknown)

        val first = counts.keys.min()
        val last = counts.keys.max()
        val bars = mutableListOf<HistogramBar>()
        var year = first
        while (year <= last) {
            val count = counts[year] ?: 0
            if (count > 0) {
                bars += HistogramBar(year, count)
                year++
                continue
            }
            // Cadena de años vacíos: se mide entera y luego se decide si se resume o se dibuja tal cual.
            var gapEnd = year
            while (gapEnd + 1 <= last && (counts[gapEnd + 1] ?: 0) == 0) gapEnd++
            if (gapEnd - year + 1 >= MIN_GAP_LENGTH) {
                bars += HistogramBar(year, 0, isGapEdge = true)
                bars += HistogramBar(gapEnd, 0, isGapEdge = true)
            } else {
                for (empty in year..gapEnd) bars += HistogramBar(empty, 0)
            }
            year = gapEnd + 1
        }
        return HistogramData(bars, unknown)
    }

    // --- Utilidades ---

    /** Acumulador mutable de (reproducciones, milisegundos) mientras se recorren los totales. Un
     *  `data class` inmutable obligaría a recrear la entrada del mapa en cada suma. */
    private class Accumulator(var plays: Int = 0, var ms: Long = 0L) {
        fun add(plays: Int, ms: Long) {
            this.plays += plays
            this.ms += ms
        }
    }

    private fun Map<String, Accumulator>.toEntries(cover: (String) -> CoverRef?): List<RecountEntry> =
        map { (name, value) -> RecountEntry(name, value.plays, value.ms, cover = cover(name)) }

    /**
     * Orden canónico de los tres tops: más reproducciones primero, desempate por tiempo escuchado y
     * luego por nombre, para que dos elementos empatados no bailen de posición entre repintados.
     *
     * Aprovecha para rellenar [RecountEntry.share] con [totalPlays] de denominador. Se hace al final,
     * y no mientras se acumulan los totales, porque hasta que no está la lista entera no se sabe cuál
     * es el total del año.
     */
    private fun List<RecountEntry>.topTen(totalPlays: Int): List<RecountEntry> = sortedWith(
        compareByDescending<RecountEntry> { it.plays }
            .thenByDescending { it.playedMs }
            .thenBy { it.label.lowercase() }
    ).take(TOP_SIZE).map { entry ->
        entry.copy(share = if (totalPlays > 0) entry.plays.toFloat() / totalPlays else 0f)
    }

    /**
     * El año de Recount al que pertenece una escucha, que NO es el año natural: el Recount de un año
     * sale el 1 de diciembre (ver [com.untar.ultimusic.recount.RecountReminder]) y abarca del 1 de
     * diciembre del año anterior al 30 de noviembre. Así lo que suena en diciembre, cuando el Recount
     * ya está publicado, no se pierde: pasa al del año siguiente. MIGRATION_34_35 aplica la misma
     * regla a las filas que ya existían.
     */
    private fun yearOf(epochMs: Long): Int {
        val calendar = Calendar.getInstance().apply { timeInMillis = epochMs }
        val year = calendar.get(Calendar.YEAR)
        return if (calendar.get(Calendar.MONTH) == Calendar.DECEMBER) year + 1 else year
    }

    companion object {
        private const val TOP_SIZE = 10

        /** Por debajo de esta fracción del total, un género no se dibuja como sector propio y entra
         *  en "Otros" (sigue apareciendo entero en la leyenda). */
        private const val MIN_SLICE_FRACTION = 0.02f

        /** "Más de 2 años seguidos sin nada" — a partir de 3, el hueco se resume con una raya. */
        private const val MIN_GAP_LENGTH = 3

        // --- Edad musical (ver musicalAge) ---

        /** Años de publicación anteriores no cuentan: suelen ser fechas de composición (1725). */
        private const val MIN_MUSICAL_YEAR = 1950

        /** Edad que se supone al salir una canción: el principio del rango 16-21 de Spotify. */
        private const val FORMATIVE_AGE = 16

        /** Canciones distintas escuchadas que necesita una ventana de 5 años para contar. */
        private const val MIN_SONGS_PER_WINDOW = 3

        /** Reproducciones con año por debajo de las cuales la edad no significaría nada. */
        private const val MIN_MUSICAL_AGE_PLAYS = 20

        @Volatile
        private var instance: RecountRepository? = null

        fun get(context: Context): RecountRepository =
            instance ?: synchronized(this) {
                instance ?: RecountRepository(
                    dao = UltiMusicDatabase.get(context).libraryDao(),
                    libraryRepository = LibraryRepository.get(context)
                ).also { instance = it }
            }
    }
}
