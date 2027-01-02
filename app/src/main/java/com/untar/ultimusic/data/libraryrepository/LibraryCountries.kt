package com.untar.ultimusic.data.libraryrepository

import android.content.Context
import com.untar.ultimusic.data.db.entities.ArtistEntity
import com.untar.ultimusic.helpers.text.nameKey
import com.untar.ultimusic.model.AlbumSummary
import com.untar.ultimusic.model.CountrySummary
import com.untar.ultimusic.model.PersonSummary
import com.untar.ultimusic.model.Song
import com.untar.ultimusic.appearance.CountryFlags
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/** Los países de los artistas: la pestaña y la ficha de cada uno. */
internal class LibraryCountries(
    private val appContext: Context,
    private val songs: Flow<List<Song>>,
    private val albums: Flow<List<AlbumSummary>>,
    private val rawArtists: Flow<List<PersonSummary>>,
    scope: CoroutineScope
) {
    // --- Países (pestaña de Artistas con "Ver países", ver CountrySummary) ---
    //
    // Como los géneros, no hay tabla de países: se derivan en Kotlin del país de cada artista
    // (ArtistEntity.country, que rellena ArtistCountryFetcher) a partir de [songs] y [albums], así
    // que una canción oculta o un país recién encontrado se reflejan solos.

    /** Todos los países con al menos un artista con canciones, ordenados por nombre. */
    val countries: Flow<List<CountrySummary>> = combine(songs, albums) { songList, albumList ->
        buildCountries(songList, albumList)
    }
        .flowOn(Dispatchers.Default)
        .distinctUntilChanged()
        .shareInLibrary(scope)

    /** El resumen de un país, para la cabecera de su ficha; null si ya no le queda ningún artista. */
    fun country(code: String): Flow<CountrySummary?> =
        countries.map { list -> list.firstOrNull { it.code == code } }

    /** Canciones con al menos un artista de [code]. */
    fun countrySongs(code: String): Flow<List<Song>> =
        songs.map { list -> list.filter { song -> song.artists.any { it.countryCode() == code } } }
            .flowOn(Dispatchers.Default)

    /** Artistas de [code], para el carrusel de la ficha del país: de más a menos canciones. Sale de
     *  la lista SIN agrupar en "Otros" (ver [LibraryFlows.artistGrouping]): el carrusel enseña a todos los que
     *  cuenta la cabecera, aunque la ficha de uno pequeño acabe abriendo la de "Otros". */
    fun countryArtists(code: String): Flow<List<PersonSummary>> =
        rawArtists.map { list ->
            list.filter { it.country?.uppercase() == code }
                .sortedWith(compareByDescending<PersonSummary> { it.songCount }.thenBy { it.name.lowercase() })
        }.flowOn(Dispatchers.Default)

    /** Álbumes de algún artista de [code] (mismo criterio que [LibraryFlows.artistAlbums]: el string de artistas
     *  del propio álbum), para el carrusel de la ficha del país. */
    fun countryAlbums(code: String): Flow<List<AlbumSummary>> =
        combine(songs, albums) { songList, albumList ->
            val byName = countryByArtistName(songList)
            albumList.filter { code in albumCountries(it, byName) }.sortedForCarousel()
        }.flowOn(Dispatchers.Default)

    private fun buildCountries(songList: List<Song>, albumList: List<AlbumSummary>): List<CountrySummary> {
        class Acc {
            var songs = 0
            var duration = 0L
            var albums = 0
            val artists = HashSet<Long>()
        }
        val byCode = HashMap<String, Acc>()
        for (song in songList) {
            for (artist in song.artists) {
                val code = artist.countryCode() ?: continue
                byCode.getOrPut(code) { Acc() }.artists += artist.id
            }
            // Una vez por país: una colaboración de dos japoneses es UNA canción japonesa.
            for (code in song.artists.mapNotNullTo(HashSet()) { it.countryCode() }) {
                val acc = byCode.getValue(code)
                acc.songs++
                acc.duration += song.duration
            }
        }
        val byName = countryByArtistName(songList)
        for (album in albumList) {
            for (code in albumCountries(album, byName)) byCode[code]?.let { it.albums++ }
        }
        return byCode.map { (code, acc) ->
            CountrySummary(
                code = code,
                name = CountryFlags.displayName(appContext, code),
                songCount = acc.songs,
                albumCount = acc.albums,
                artistCount = acc.artists.size,
                totalDuration = acc.duration
            )
        }.sortedBy { it.name.lowercase() }
    }

    private fun com.untar.ultimusic.model.Artist.countryCode(): String? =
        country?.takeIf { it.isNotBlank() }?.uppercase()

    /** Nombre de artista en minúsculas -> su país, sacado de los artistas de [songList]. */
    private fun countryByArtistName(songList: List<Song>): Map<String, String> {
        val map = HashMap<String, String>()
        for (song in songList) for (artist in song.artists) {
            val code = artist.countryCode() ?: continue
            map.putIfAbsent(nameKey(artist.name), code)
        }
        return map
    }

    /** Países de los artistas del string de artistas de [LibraryFlows.album] (ver [AlbumSummary.hasArtist]). */
    private fun albumCountries(album: AlbumSummary, byName: Map<String, String>): Set<String> =
        album.artistName.orEmpty().split(',')
            .mapNotNullTo(HashSet()) { byName[nameKey(it)] }
}
