package com.untar.ultimusic.data.libraryrepository

import android.content.Context
import androidx.room.withTransaction
import com.untar.ultimusic.data.db.UltiMusicDatabase
import com.untar.ultimusic.data.db.entities.AlbumEntity
import com.untar.ultimusic.data.db.entities.ArtistEntity
import com.untar.ultimusic.data.db.entities.ProducerEntity
import com.untar.ultimusic.data.db.entities.SongEntity
import com.untar.ultimusic.data.db.librarydao.AlbumEdit
import com.untar.ultimusic.data.db.librarydao.LibraryDao
import com.untar.ultimusic.data.playlist.PlaylistRepository
import com.untar.ultimusic.helpers.text.YouTubeUrl
import com.untar.ultimusic.model.Song
import com.untar.ultimusic.covers.CoverArt
import com.untar.ultimusic.services.mlkit.LanguageDetector
import com.untar.ultimusic.lyrics.LyricsCache
import com.untar.ultimusic.services.storage.SafStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Lo que el usuario cambia o borra. Se escribe en Room, así que [LibraryFlows.songs] y todo lo que sale
 * de ella se repintan solos.
 */
internal class LibraryEdits(
    private val dao: LibraryDao,
    private val appContext: Context,
    private val scope: CoroutineScope,
    private val folders: LibraryFolders,
    private val images: LibraryImages,
    private val tags: LibraryTags,
    private val youTube: YouTubeStats
) {
    // --- Ediciones (se reflejan al instante en el Flow [LibraryFlows.songs]) ---

    suspend fun updateSong(song: SongEntity) = dao.updateSong(song)

    suspend fun updateArtist(artist: ArtistEntity) = dao.updateArtist(artist)

    suspend fun updateAlbum(album: AlbumEntity) = dao.updateAlbum(album)

    /** Renombra el artista [id] para TODA la app de golpe; devuelve el id que sobrevive (ver
     *  [LibraryDao.renameArtist] sobre la fusión si el nombre nuevo ya lo tenía otro artista). */
    suspend fun renameArtist(id: Long, newName: String): Long = dao.renameArtist(id, newName)

    /** Renombra el género [oldName] para TODA la app de golpe (ver [LibraryDao.renameGenre]). */
    suspend fun renameGenre(oldName: String, newName: String) = dao.renameGenre(oldName, newName)

    /** Guardado completo desde el editor de metadatos de ÁLBUM (fila + reenlazado de artistas). */
    suspend fun saveAlbumEdits(album: AlbumEntity, artistNames: List<String>) =
        dao.saveAlbumEdits(album, artistNames)

    suspend fun updateProducer(producer: ProducerEntity) = dao.updateProducer(producer)

    /**
     * Guarda el enlace del videoclip elegido en el buscador del iPod. Al escribir en Room, el flujo
     * [LibraryFlows.songs] reemite solo y la canción que suena vuelve a llegar al reproductor ya con su `videoUrl`.
     *
     * Gestiona también la miniatura de reserva (best-effort), igual que el editor de metadatos: si
     * el enlace cambia de verdad, borra la miniatura anterior (si tenía) y descarga la del vídeo
     * nuevo. Así da igual por cuál de los dos caminos llegue el enlace: los dos dejan la miniatura
     * lista para cuando haga falta como carátula de reserva.
     *
     * También pide, como [YouTubeStats.refreshYouTubeStatsForSong], las visitas del vídeo nuevo al instante: sin
     * esto se quedarían en null (o en las del vídeo viejo) hasta el refresco diario, igual que le
     * pasaría al editor de metadatos si no hiciera lo mismo tras guardar.
     */
    suspend fun setVideoUrl(song: Song, videoUrl: String?): String? = withContext(Dispatchers.IO) {
        if (videoUrl == song.videoUrl) return@withContext song.videoThumbnailName
        song.videoThumbnailName?.let { images.deleteVideoThumbnail(it) }
        val thumbnailName = videoUrl?.let { url ->
            YouTubeUrl.videoId(url)?.let {
                images.downloadVideoThumbnail(it, CoverArt.imageBaseName(song.artists.map { a -> a.name }, song.title))
            }
        }
        dao.setVideoUrl(songId = song.id, videoUrl = videoUrl, videoThumbnailName = thumbnailName)
        if (videoUrl != null) {
            youTube.refreshYouTubeStatsForSong(song.id, videoUrl)
        }
        thumbnailName
    }

    /**
     * Guarda la letra elegida en el buscador de lrclib.net que abre el lápiz del recuadro de letra
     * del iPod (ver [IPodDialogFragment][com.untar.ultimusic.ui.ipod.IPodDialogFragment]) y la que
     * encuentra sola [LyricsAutoFetcher] al reproducir una canción sin letra.
     * Al escribir en Room, el flujo [LibraryFlows.songs] reemite solo y la canción que suena vuelve a llegar al
     * reproductor ya con su `lyrics`, igual que [setVideoUrl] con el enlace del videoclip.
     *
     * A diferencia del editor de metadatos -donde el idioma se deduce en pantalla mientras se escribe
     * la letra y solo se guarda al pulsar "Guardar", ver
     * [com.untar.ultimusic.ui.editor.metadataeditor.LyricsEditor]-, aquí no
     * hay ningún formulario de por medio: sin esto, una letra añadida desde el iPod o por la búsqueda
     * automática se quedaría sin su etiqueta de idioma hasta que alguien abriera el editor y
     * volviera a guardar esa canción a mano. [LanguageDetector.detectSuspend] deduce el idioma de la
     * letra nueva (o lo deja en null si se ha vaciado, igual que `updateLanguageFromLyrics`) y
     * [LibraryTags.syncLanguageTag] se encarga de mover la etiqueta como en [saveSongEdits]. Con el modo
     * hermético no se puede deducir, así que se conserva el que tuviera.
     */
    suspend fun setLyrics(song: Song, lyrics: String?) = withContext(Dispatchers.IO) {
        if (lyrics == song.lyrics) return@withContext
        dao.setLyrics(songId = song.id, lyrics = lyrics)
        val newLanguage = lyrics?.trim()?.takeIf { it.isNotEmpty() }?.let {
            if (LanguageDetector.isAvailable) LanguageDetector.detectSuspend(it) else song.language
        }
        dao.setLanguage(songId = song.id, language = newLanguage)
        tags.syncLanguageTag(song.id, song.language, newLanguage)
    }

    /** Ver [com.untar.ultimusic.data.db.entities.SongEntity.lyricsSearchedAt]. */
    suspend fun setLyricsSearchedAt(songId: Long, searchedAt: Long?) = withContext(Dispatchers.IO) {
        dao.setLyricsSearchedAt(songId = songId, searchedAt = searchedAt)
    }

    /**
     * Guarda el desplazamiento vídeo/audio elegido con la regla del modo vídeo del iPod (ver
     * `IPodDialogFragment`, `ValueRuler.onReleased`). Al escribir en Room, el flujo [LibraryFlows.songs] reemite
     * solo y la canción que suena vuelve a llegar ya con su `videoOffsetMs` nuevo, igual que
     * [setVideoUrl] y [setLyrics].
     */
    suspend fun setVideoOffsetMs(song: Song, offsetMs: Long) = withContext(Dispatchers.IO) {
        if (offsetMs == song.videoOffsetMs) return@withContext
        dao.setVideoOffsetMs(songId = song.id, offsetMs = offsetMs)
    }

    /**
     * Guardado completo desde el editor de metadatos (fila + reenlazado de artistas y álbum(es)).
     *
     * [LibraryFlows.albums] REEMPLAZA por completo los álbumes de la canción, en el orden en que llega (ver
     * [LibraryDao.saveSongEdits]): una canción puede estar en más de uno a la vez (N:M, ver
     * [com.untar.ultimusic.data.db.entities.SongAlbumCrossRef]).
     *
     * [previousLanguage] es el [Song.language] que tenía la canción ANTES de este guardado (lo trae
     * ya en la mano [com.untar.ultimusic.ui.editor.MetadataEditorViewModel.writeSong], que parte del
     * `Song` cargado del flujo): hace falta para saber si hay que mover la etiqueta de idioma de una a
     * otra, no solo para crear/asignar la nueva (ver [LibraryTags.syncLanguageTag]).
     */
    suspend fun saveSongEdits(
        song: SongEntity,
        artistNames: List<String>,
        albums: List<AlbumEdit>,
        producerNames: List<String>,
        previousLanguage: String?
    ) {
        // Todo en UNA transacción: Room avisa a sus observadores al cerrar cada transacción, así que
        // por separado eran cuatro oleadas de relecturas de la biblioteca por cada "Guardar" (la
        // edición en sí y luego cada una de las tres etiquetas sincronizadas); juntas, una sola.
        UltiMusicDatabase.get(appContext).withTransaction {
            dao.saveSongEdits(
                song.copy(language = LanguageDetector.canonicalName(song.language)),
                artistNames, albums, producerNames
            )
            tags.syncRemixCoverTag(song.id, song.ogTitle)
            tags.syncLanguageTag(song.id, previousLanguage, song.language)
        }
    }

    /**
     * Borra una canción de verdad: su archivo en disco, su fila en la base de datos (con los
     * artistas/álbumes/productores que se queden huérfanos), su sitio en las listas, su carátula
     * importada y su miniatura de YouTube cacheada, si tenía.
     *
     * Si el archivo no se puede borrar no se toca nada, se avisa por [deleteFailed] y se devuelve
     * false: antes la fila se borraba igual, y el siguiente escaneo volvía a encontrar el archivo y
     * lo daba de alta como canción nueva, sin sus ediciones, etiquetas ni carátula. Si el archivo ya
     * no estaba (y su carpeta sí se puede leer, así que se sabe de verdad), cuenta como borrado.
     */
    private suspend fun deleteSong(song: Song): Boolean = withContext(Dispatchers.IO) {
        val readable = folders.readable()
        val fileGone = SafStorage.deleteRecursively(appContext, song.filePath) ||
            (song.filePath in readable && !SafStorage.exists(appContext, song.filePath))
        if (!fileGone) {
            _deleteFailed.tryEmit(song)
            return@withContext false
        }
        song.imageName?.let { images.deleteCoverImage(it) }
        song.videoThumbnailName?.let { images.deleteVideoThumbnail(it) }
        LyricsCache.delete(appContext, CoverArt.imageBaseName(song.artists.map { it.name }, song.title))
        dao.deleteSong(song.id).forEach { PlaylistRepository.forgetPlaybackOf(it) }
        true
    }

    /**
     * Borra canciones de verdad, una a una (ver [deleteSong]). Es la única entrada para borrar desde
     * cualquier pantalla. Va en el ámbito del repositorio y no en el de quien llama: cerrar la
     * pantalla a mitad dejaba el borrado incompleto.
     */
    fun deleteSongs(songs: List<Song>) {
        scope.launch { songs.forEach { deleteSong(it) } }
    }

    private val _deleteFailed = MutableSharedFlow<Song>(extraBufferCapacity = 16)

    /** Canciones cuyo archivo no se ha podido borrar (ver [deleteSong]). Lo enseña `MainActivity`,
     *  que está debajo de cualquier ficha desde la que se pueda borrar. */
    val deleteFailed: SharedFlow<Song> = _deleteFailed.asSharedFlow()

    /** Renombra las letras traducidas/romanizadas guardadas de una canción (ver [LyricsCache.rename]). */
    suspend fun renameLyricsCache(oldBase: String, newBase: String) = LyricsCache.rename(appContext, oldBase, newBase)
}
