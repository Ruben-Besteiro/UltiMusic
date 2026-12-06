package com.untar.ultimusic.ui.library

import android.app.Application
import androidx.annotation.DrawableRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.untar.ultimusic.R
import com.untar.ultimusic.data.LibraryRepository
import com.untar.ultimusic.data.playlist.PlaylistRepository
import com.untar.ultimusic.model.AlbumSummary
import com.untar.ultimusic.model.CountrySummary
import com.untar.ultimusic.util.CountryFlags
import com.untar.ultimusic.model.PersonSummary
import com.untar.ultimusic.model.Song
import com.untar.ultimusic.ui.common.SongSelection
import com.untar.ultimusic.util.CoverRef
import com.untar.ultimusic.util.FichaSort
import com.untar.ultimusic.util.LibraryTab
import com.untar.ultimusic.util.SortOption
import com.untar.ultimusic.util.TimeFormat
import com.untar.ultimusic.util.formatCompactCount
import com.untar.ultimusic.util.sortedByOption
import com.untar.ultimusic.util.unknownArtist
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn

/** Qué se está mirando en la ficha de detalle. */
/** Qué se está mirando en la ficha de detalle. COUNTRY es el "perfil de artista" de un país (ver
 *  [com.untar.ultimusic.model.CountrySummary]); su código va codificado en el id (ver [countryId]). */
enum class DetailKind { ALBUM, ARTIST, COUNTRY }

/** El código de país (2-3 letras) como el `Long` que lleva la ficha por argumento. */
fun countryId(code: String): Long = code.uppercase().fold(0L) { acc, c -> acc * 65536 + c.code }

/** Inverso de [countryId]. */
fun countryCode(id: Long): String {
    val chars = StringBuilder()
    var rest = id
    while (rest > 0) {
        chars.append((rest % 65536).toInt().toChar())
        rest /= 65536
    }
    return chars.reverse().toString()
}

/** Una línea de datos de la cabecera: un icono a la izquierda y un texto a la derecha. */
data class InfoLine(@DrawableRes val icon: Int, val text: String)

/** Todo lo que pinta la cabecera de la ficha. */
data class DetailHeader(
    val title: String,
    val cover: CoverRef,
    val lines: List<InfoLine>,
    /** País del artista para la bandera junto al título (ver CountryFlags); null en álbumes. */
    val country: String? = null,
    /** Solo en la ficha de un país: su bandera, que va en el hueco de la carátula ([cover] se
     *  ignora entonces). */
    @DrawableRes val flag: Int? = null
)

/**
 * Estado de la ficha de un álbum o un artista.
 *
 * Los dos casos comparten ViewModel porque la pantalla es la misma: una cabecera con imagen y
 * datos, y debajo la lista de canciones. Lo único que cambia es de qué consulta salen los datos y
 * qué líneas tiene la cabecera, y de eso se encargan los `when (kind)` de aquí.
 *
 * Vive en el ámbito del propio diálogo, así que se destruye al cerrarlo.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DetailViewModel(app: Application) : AndroidViewModel(app) {

    private val repository = LibraryRepository.get(app)

    /** Qué ficha se PIDIÓ ver. Lo fija el fragmento nada más crearse; ver [resolvedTarget] para lo
     *  que de verdad se enseña. */
    private val target = MutableStateFlow<Pair<DetailKind, Long>?>(null)

    /**
     * Lo mismo que [target], salvo que un artista agrupado dentro de "Otros" (ver
     * [PersonSummary.OTHERS_ARTIST_ID] y [LibraryRepository.smallArtistIds]) se sustituye por el
     * propio "Otros": así da igual por dónde se llegue a un artista con pocas canciones -su propia
     * fila en la pestaña Artistas (que ya lista "Otros" directamente, nunca llega aquí con su id
     * real), el menú de una canción, la cabecera de un álbum, la búsqueda...-, siempre se acaba
     * viendo la misma ficha de "Otros", nunca la suya propia.
     *
     * [header]/[tracks]/[albums] cuelgan de ESTE flujo y no de [target] directamente por eso mismo.
     */
    private val resolvedTarget: StateFlow<Pair<DetailKind, Long>?> = target
        .flatMapLatest { t ->
            if (t == null || t.first != DetailKind.ARTIST || t.second == PersonSummary.OTHERS_ARTIST_ID) {
                flowOf(t)
            } else {
                repository.smallArtistIds.map { small ->
                    if (t.second in small) DetailKind.ARTIST to PersonSummary.OTHERS_ARTIST_ID else t
                }
            }
        }
        // Eagerly, no WhileSubscribed: `currentKind`/`currentAlbumId`/`currentArtistId` (más abajo)
        // se leen de [resolvedTarget.value] SÍNCRONAMENTE en cuanto `DetailDialogFragment.onViewCreated`
        // construye el adaptador de canciones, ANTES de que nada suscriba `header`/`tracks`/`albums`
        // (eso no pasa hasta el `repeatOnLifecycle(STARTED)` de más abajo, ya fuera de esta misma
        // llamada). Con `WhileSubscribed` este flujo no arranca a recoger `target` hasta que alguien
        // lo suscriba, así que [resolvedTarget.value] se quedaba en `null` para siempre en ese punto
        // -de ahí que abrir CUALQUIER álbum o artista petara con un NullPointerException en el `!!`
        // de `currentKind`, ver [DetailDialogFragment]-. `Eagerly` lo arranca en cuanto se construye
        // este ViewModel, antes de que [setTarget] fije el primer valor de verdad.
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /**
     * El orden de las canciones de las fichas de artista: el de su propio ojo (ver
     * [com.untar.ultimusic.ui.library.DetailDialogFragment]), común a todos los artistas pero
     * independiente del de la pestaña Canciones (ver [FichaSort]).
     */
    private val songsSort: Flow<SortOption> = FichaSort.flow(LibraryTab.ARTIST_SONGS)

    /**
     * Cabecera. `flatMapLatest` es lo que permite que un flujo cambie de fuente: cuando
     * [resolvedTarget] emite, este flujo se suscribe al de ESE álbum/persona y se desengancha del
     * anterior. Sin él tendríamos un "flujo de flujos" (`Flow<Flow<...>>`), que no se puede observar
     * directamente.
     */
    val header: StateFlow<DetailHeader?> = resolvedTarget
        .flatMapLatest { t ->
            when (t?.first) {
                null -> flowOf(null)
                DetailKind.ALBUM -> combine(
                    repository.album(t.second),
                    repository.albumArtistNames(t.second)
                ) { summary, artistNames -> summary?.toHeader(artistNames) }
                DetailKind.ARTIST -> repository.artist(t.second).map { it?.toHeader() }
                DetailKind.COUNTRY -> repository.country(countryCode(t.second)).map { it?.toHeader() }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /**
     * Canciones que se listan debajo. Para un álbum van ordenadas por su número de pista (que ya
     * trae cada [Song], ver [Song.trackNumber]); para un artista ese número no se enseña
     * ([DetailSongsAdapter] solo lo pinta en la ficha de álbum), aunque la canción lo lleve
     * consigo igualmente (es del álbum al que pertenece, no de esta ficha): en su lugar se ordenan
     * con [songsSort], el del ojo de la ficha de artista (ver
     * [com.untar.ultimusic.ui.library.DetailDialogFragment]).
     */
    val tracks: StateFlow<List<Song>> = resolvedTarget
        .flatMapLatest { t ->
            when (t?.first) {
                null -> flowOf(emptyList())
                DetailKind.ALBUM -> repository.albumTracks(t.second)
                DetailKind.ARTIST -> combine(repository.artistSongs(t.second), songsSort) { list, sort ->
                    list.sortedByOption(sort)
                }.flowOn(Dispatchers.Default)
                // Un país usa el mismo ojo que las fichas de artista.
                DetailKind.COUNTRY -> combine(repository.countrySongs(countryCode(t.second)), songsSort) { list, sort ->
                    list.sortedByOption(sort)
                }.flowOn(Dispatchers.Default)
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Las canciones sueltas, para pasárselas al reproductor al pulsar una. */
    val songs: List<Song> get() = tracks.value

    /**
     * Álbumes del carrusel horizontal, solo para artista (en un álbum va vacío: no tiene sentido
     * enseñar el propio álbum dentro de su ficha).
     */
    val albums: StateFlow<List<AlbumSummary>> = resolvedTarget
        .flatMapLatest { t ->
            when (t?.first) {
                DetailKind.ARTIST -> repository.artistAlbums(t.second)
                DetailKind.COUNTRY -> repository.countryAlbums(countryCode(t.second))
                DetailKind.ALBUM, null -> flowOf(emptyList())
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Carrusel de artistas, encima del de álbumes: solo en la ficha de un país (ver
     *  [LibraryRepository.countryArtists]), de más a menos canciones. */
    val artists: StateFlow<List<PersonSummary>> = resolvedTarget
        .flatMapLatest { t ->
            if (t?.first == DetailKind.COUNTRY) repository.countryArtists(countryCode(t.second))
            else flowOf(emptyList())
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Qué tipo de ficha es esta. Lo necesita el fragmento para saber si el menú de 3 puntos (acciones
     * de álbum: añadir todo a una lista, editar el álbum...) tiene sentido aquí, porque solo existe
     * para álbumes. Lee [target], no [resolvedTarget]: la redirección a "Otros" solo cambia el ID de
     * un artista (ver su comentario), nunca el TIPO de ficha, así que no hace falta esperar a que se
     * resuelva -y [target] es un `MutableStateFlow` normal, siempre al día en cuanto [setTarget] lo
     * fija, a diferencia de [resolvedTarget] (compartido con `stateIn`, que tarda al menos un ciclo
     * de corrutina en reflejar el primer valor)-. */
    val currentKind: DetailKind? get() = target.value?.first

    /** Si esta ficha ordena sus canciones con el ojo de las de artista (artista o país). */
    fun sortsLikeArtist(): Boolean = currentKind == DetailKind.ARTIST || currentKind == DetailKind.COUNTRY

    /** El id del álbum en edición; solo tiene valor cuando [currentKind] es [DetailKind.ALBUM]. Lee
     *  [target] por el mismo motivo que [currentKind]: un álbum nunca se redirige. */
    val currentAlbumId: Long? get() = target.value?.takeIf { it.first == DetailKind.ALBUM }?.second

    /** El id del artista de esta ficha; solo tiene valor cuando [currentKind] es [DetailKind.ARTIST]
     *  (ver el botón de discografía de [DetailDialogFragment]). Puede ser
     *  [PersonSummary.OTHERS_ARTIST_ID] si se redirigió a "Otros" (ver [resolvedTarget]): quien lo
     *  use para algo que solo tiene sentido con UN artista real (discografía, renombrar) debe
     *  comprobarlo aparte. */
    val currentArtistId: Long? get() = resolvedTarget.value?.takeIf { it.first == DetailKind.ARTIST }?.second

    /** Selección múltiple por pulsación larga (ver [SongSelection]): mismo mecanismo que
     *  [com.untar.ultimusic.ui.SongsViewModel.selectedIds], aplicado a la lista de canciones de
     *  ESTA ficha (ver [DetailSongsAdapter]/[DetailDialogFragment]). */
    private val selection = SongSelection()
    val selectedIds: StateFlow<Set<Long>> = selection.selectedIds
    fun startSelection(songId: Long) = selection.start(songId)
    fun toggleSelection(songId: Long) = selection.toggle(songId)
    fun clearSelection() = selection.clear()

    /** Borra una canción de verdad (archivo y fila de la base de datos). */
    fun deleteSong(song: Song) {
        viewModelScope.launch { repository.deleteSong(song) }
    }

    /**
     * Borra TODAS las canciones del álbum, una a una, y las saca de cualquier lista en la que
     * estuvieran — exactamente lo mismo que si se borraran sueltas desde la pestaña de Canciones (ver
     * [com.untar.ultimusic.ui.songs.SongsFragment.showDeleteDialog]).
     *
     * Es una función SUSPENDIDA, a diferencia de [deleteSong] (que lanza su propia corrutina y no
     * espera), porque aquí quien llama SÍ necesita saber cuándo termina: la ficha debe cerrarse justo
     * después, y cerrarla antes de tiempo cancelaría el borrado a medias (este ViewModel vive en el
     * ámbito del propio diálogo).
     */
    suspend fun deleteAllSongs() {
        val playlists = PlaylistRepository.get()
        for (song in songs) {
            repository.deleteSong(song)
            playlists.removeSongFromAll(File(song.filePath).name)
        }
    }

    fun setTarget(kind: DetailKind, id: Long) {
        if (target.value != null) return
        target.value = kind to id
    }

    /**
     * Renombra el artista de esta ficha (ver [DetailDialogFragment.showRenameArtistDialog]): cambia
     * [com.untar.ultimusic.data.db.entities.ArtistEntity.name] directamente, no el de cada canción
     * suelta, así que [header]/[tracks] -que observan por id, no por nombre- se enteran solos con el
     * próximo valor que emita Room. La única vez que hay que tocar [target] a mano es si el nombre
     * nuevo ya lo tenía OTRO artista: [LibraryDao.renameArtist] los funde en uno y este `id` deja de
     * existir, así que hay que reapuntar al que sobrevive o la ficha se quedaría mirando a la nada.
     */
    fun renameArtist(newName: String) {
        // "Otros" no es un artista de verdad (ver currentArtistId): no hay ninguna fila que
        // renombrar, y el menú que llama a esto ya se esconde para él (ver DetailDialogFragment).
        val id = currentArtistId?.takeIf { it != PersonSummary.OTHERS_ARTIST_ID } ?: return
        viewModelScope.launch {
            val survivingId = repository.renameArtist(id, newName)
            if (survivingId != id) target.value = DetailKind.ARTIST to survivingId
        }
    }

    // --- Construcción de la cabecera ---

    private fun AlbumSummary.toHeader(artistNames: List<String>) = DetailHeader(
        title = title,
        cover = cover,
        lines = listOfNotNull(
            // [artistNames] es la lista cruda (sin fallback) de LibraryRepository.albumArtistNames.
            // Si el álbum tiene artistas propios enlazados, [artistName] ya trae esos mismos nombres
            // juntos en un string (ver LibraryDao.observeAlbumSummaries), pero se prefiere la lista
            // cruda aquí porque no depende de ese join hecho en SQL. Si viniera vacía —álbum sin
            // ningún artista propio enlazado— se cae a [artistName], que sí trae el resto de
            // fallbacks (etiqueta original o el más repetido entre sus canciones).
            InfoLine(
                R.drawable.ic_person,
                artistNames.takeIf { it.isNotEmpty() }?.joinToString(", ")
                    ?: artistName
                    ?: unknownArtist(getApplication())
            ),
            InfoLine(R.drawable.ic_music_note, songsText(songCount)),
            InfoLine(R.drawable.ic_timer, TimeFormat.hhmmss(totalDuration)),
            // El año solo aparece si se conoce; una línea con un hueco quedaría peor que ninguna.
            year?.let { InfoLine(R.drawable.ic_calendar, it.toString()) }
        )
    )

    private fun PersonSummary.toHeader() = DetailHeader(
        title = name,
        cover = cover,
        country = country,
        lines = listOfNotNull(
            InfoLine(R.drawable.ic_album, albumsText(albumCount)),
            InfoLine(R.drawable.ic_music_note, songsText(songCount)),
            InfoLine(R.drawable.ic_timer, TimeFormat.hhmmss(totalDuration)),
            // Última línea, solo si se conoce: los suscriptores del canal de YouTube más repetido
            // entre las canciones donde esta persona es la artista principal (ver
            // PersonSummary.popularity).
            popularity?.let { InfoLine(R.drawable.ic_youtube, subscribersText(it)) }
        )
    )

    private fun CountrySummary.toHeader() = DetailHeader(
        title = CountryFlags.displayName(getApplication(), code),
        cover = CoverRef(ownImage = null),
        flag = CountryFlags.flagFor(code),
        lines = listOf(
            InfoLine(R.drawable.ic_person, getApplication<Application>().resources
                .getQuantityString(R.plurals.recount_artist_count, artistCount, artistCount)),
            InfoLine(R.drawable.ic_album, albumsText(albumCount)),
            InfoLine(R.drawable.ic_music_note, songsText(songCount)),
            InfoLine(R.drawable.ic_timer, TimeFormat.hhmmss(totalDuration))
        )
    )

    private fun songsText(count: Int): String = getApplication<Application>().resources
        .getQuantityString(R.plurals.song_count, count, count)

    private fun albumsText(count: Int): String = getApplication<Application>().resources
        .getQuantityString(R.plurals.album_count, count, count)

    private fun subscribersText(count: Long): String = getApplication<Application>()
        .getString(R.string.youtube_subscribers_format, formatCompactCount(count))
}
