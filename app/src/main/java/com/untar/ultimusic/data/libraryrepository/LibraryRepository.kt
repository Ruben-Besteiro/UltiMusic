package com.untar.ultimusic.data.libraryrepository

import android.content.Context
import android.net.Uri
import androidx.annotation.VisibleForTesting
import com.untar.ultimusic.data.db.UltiMusicDatabase
import com.untar.ultimusic.data.db.entities.AlbumEntity
import com.untar.ultimusic.data.db.entities.ArtistEntity
import com.untar.ultimusic.data.db.entities.ProducerEntity
import com.untar.ultimusic.data.db.entities.SongEntity
import com.untar.ultimusic.data.db.librarydao.AlbumEdit
import com.untar.ultimusic.data.db.librarydao.LibraryDao
import com.untar.ultimusic.model.AlbumSummary
import com.untar.ultimusic.model.CountrySummary
import com.untar.ultimusic.model.GenreSummary
import com.untar.ultimusic.model.GreylistFolder
import com.untar.ultimusic.model.LibraryRoot
import com.untar.ultimusic.model.PersonSummary
import com.untar.ultimusic.model.Song
import com.untar.ultimusic.model.TagSummary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.job

/**
 * Fachada de la biblioteca: la ÚNICA fuente de verdad de los modelos y la única puerta de entrada para
 * el resto de la app. Solo reparte: cada cosa se hace, y está explicada, en la pieza que la lleva.
 */
class LibraryRepository @VisibleForTesting internal constructor(
    dao: LibraryDao,
    appContext: Context
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val folders = LibraryFolders(dao, appContext, scope)
    private val flows = LibraryFlows(dao, appContext, scope, folders)
    private val countryLists = LibraryCountries(appContext, flows.songs, flows.albums, flows.rawArtists, scope)
    private val tags = LibraryTags(dao, appContext, flows.songs, scope)
    private val images = LibraryImages(dao, appContext)
    private val youTube = YouTubeStats(dao, scope)
    private val edits = LibraryEdits(dao, appContext, scope, folders, images, tags, youTube)
    private val storage = LibraryStorage(dao, appContext, folders, images)

    // --- Listas y fichas ([LibraryFlows]) ---

    val songs: Flow<List<Song>> get() = flows.songs
    suspend fun playableOnly(songs: List<Song>): List<Song> = flows.playableOnly(songs)
    val artistNames: Flow<List<String>> get() = flows.artistNames
    val albumTitles: Flow<List<String>> get() = flows.albumTitles
    val producerNames: Flow<List<String>> get() = flows.producerNames
    val albums: Flow<List<AlbumSummary>> get() = flows.albums
    val artists: Flow<List<PersonSummary>> get() = flows.artists
    val smallArtistIds: Flow<Set<Long>> get() = flows.smallArtistIds
    val genres: Flow<List<GenreSummary>> get() = flows.genres
    fun songsOfGenre(genre: String): Flow<List<Song>> = flows.songsOfGenre(genre)
    fun album(id: Long): Flow<AlbumSummary?> = flows.album(id)
    fun albumArtistNames(id: Long): Flow<List<String>> = flows.albumArtistNames(id)
    fun albumEntityForEdit(id: Long): Flow<Pair<AlbumEntity, List<String>>?> = flows.albumEntityForEdit(id)
    fun artist(id: Long): Flow<PersonSummary?> = flows.artist(id)
    fun albumTracks(albumId: Long): Flow<List<Song>> = flows.albumTracks(albumId)
    fun artistSongs(id: Long): Flow<List<Song>> = flows.artistSongs(id)
    fun artistAlbums(id: Long): Flow<List<AlbumSummary>> = flows.artistAlbums(id)
    fun genreAlbums(genre: String): Flow<List<AlbumSummary>> = flows.genreAlbums(genre)
    suspend fun songsByIds(ids: List<Long>): List<Song> = flows.songsByIds(ids)
    suspend fun songByPath(path: String): Song? = flows.songByPath(path)

    // --- Países ([LibraryCountries]) ---

    val countries: Flow<List<CountrySummary>> get() = countryLists.countries
    fun country(code: String): Flow<CountrySummary?> = countryLists.country(code)
    fun countrySongs(code: String): Flow<List<Song>> = countryLists.countrySongs(code)
    fun countryArtists(code: String): Flow<List<PersonSummary>> = countryLists.countryArtists(code)
    fun countryAlbums(code: String): Flow<List<AlbumSummary>> = countryLists.countryAlbums(code)

    // --- Etiquetas ([LibraryTags]) ---

    fun tagSummaries(): Flow<List<TagSummary>> = tags.tagSummaries()
    fun songsOfTag(id: Long): Flow<List<Song>> = tags.songsOfTag(id)
    fun tagsOfSong(songId: Long): Flow<List<TagSummary>> = tags.tagsOfSong(songId)
    fun songTagsById(): Flow<Map<Long, List<TagSummary>>> = tags.songTagsById()
    suspend fun addSongToTag(songId: Long, tagId: Long) = tags.addSongToTag(songId, tagId)
    suspend fun removeSongFromTag(songId: Long, tagId: Long) = tags.removeSongFromTag(songId, tagId)
    suspend fun applyTagsToSongs(songIds: List<Long>, addTagIds: Set<Long>, removeTagIds: Set<Long>) =
        tags.applyTagsToSongs(songIds, addTagIds, removeTagIds)
    suspend fun createTag(name: String, colorArgb: Int, songIds: List<Long> = emptyList()): Long? =
        tags.createTag(name, colorArgb, songIds)
    suspend fun updateTag(id: Long, name: String, colorArgb: Int) = tags.updateTag(id, name, colorArgb)
    suspend fun deleteTag(id: Long) = tags.deleteTag(id)
    suspend fun backfillMissingLanguageTags() = tags.backfillMissingLanguageTags()

    // --- Carpetas y escaneo ([LibraryFolders]) ---

    suspend fun recheckRootPermissions() = folders.recheckRootPermissions()
    val greylistFolders: Flow<List<GreylistFolder>> get() = folders.greylistFolders
    val libraryRoots: Flow<List<LibraryRoot>> get() = folders.libraryRoots
    val reconciling: Flow<Boolean> get() = folders.reconciling
    val reconcileProgress: Flow<Int> get() = folders.reconcileProgress
    suspend fun reconcile(onProgress: (current: Int, total: Int) -> Unit = { _, _ -> }) = folders.reconcile(onProgress)
    suspend fun addGreylistFolder(path: String) = folders.addGreylistFolder(path)
    suspend fun removeGreylistFolder(path: String) = folders.removeGreylistFolder(path)
    suspend fun setGreylistFolderExcluded(path: String, excluded: Boolean) =
        folders.setGreylistFolderExcluded(path, excluded)
    suspend fun addLibraryRoot(treeUri: Uri) = folders.addLibraryRoot(treeUri)
    suspend fun removeLibraryRoot(treeUri: Uri) = folders.removeLibraryRoot(treeUri)
    suspend fun resolvePlayablePath(song: Song): String? = folders.resolvePlayablePath(song)
    suspend fun libraryFolderReadable(): Boolean = folders.libraryFolderReadable()
    suspend fun hasUnlinkedLegacySongs(): Boolean = folders.hasUnlinkedLegacySongs()

    // --- Almacenamiento ([LibraryStorage]) ---

    suspend fun prepareStorage() = storage.prepareStorage()
    suspend fun checkpointDatabase() = storage.checkpointDatabase()

    // --- Imágenes ([LibraryImages]) ---

    suspend fun relinkOrphanImages(): Int = images.relinkOrphanImages()
    suspend fun importCoverImage(uri: Uri, baseName: String): String = images.importCoverImage(uri, baseName)
    suspend fun renameImage(oldName: String, baseName: String, suffix: String, ext: String): String =
        images.renameImage(oldName, baseName, suffix, ext)
    suspend fun downloadVideoThumbnail(videoId: String, baseName: String): String? =
        images.downloadVideoThumbnail(videoId, baseName)
    suspend fun deleteCoverImage(imageName: String) = images.deleteCoverImage(imageName)
    suspend fun deleteVideoThumbnail(name: String) = images.deleteVideoThumbnail(name)

    // --- Ediciones y borrado ([LibraryEdits]) ---

    suspend fun updateSong(song: SongEntity) = edits.updateSong(song)
    suspend fun updateArtist(artist: ArtistEntity) = edits.updateArtist(artist)
    suspend fun updateAlbum(album: AlbumEntity) = edits.updateAlbum(album)
    suspend fun renameArtist(id: Long, newName: String): Long = edits.renameArtist(id, newName)
    suspend fun renameGenre(oldName: String, newName: String) = edits.renameGenre(oldName, newName)
    suspend fun saveAlbumEdits(album: AlbumEntity, artistNames: List<String>) = edits.saveAlbumEdits(album, artistNames)
    suspend fun updateProducer(producer: ProducerEntity) = edits.updateProducer(producer)
    suspend fun setVideoUrl(song: Song, videoUrl: String?): String? = edits.setVideoUrl(song, videoUrl)
    suspend fun setLyrics(song: Song, lyrics: String?) = edits.setLyrics(song, lyrics)
    suspend fun setLyricsSearchedAt(songId: Long, searchedAt: Long?) = edits.setLyricsSearchedAt(songId, searchedAt)
    suspend fun setVideoOffsetMs(song: Song, offsetMs: Long) = edits.setVideoOffsetMs(song, offsetMs)
    suspend fun saveSongEdits(
        song: SongEntity, artistNames: List<String>, albums: List<AlbumEdit>, producerNames: List<String>,
        previousLanguage: String?
    ) = edits.saveSongEdits(song, artistNames, albums, producerNames, previousLanguage)
    fun deleteSongs(songs: List<Song>) = edits.deleteSongs(songs)
    val deleteFailed: SharedFlow<Song> get() = edits.deleteFailed
    suspend fun renameLyricsCache(oldBase: String, newBase: String) = edits.renameLyricsCache(oldBase, newBase)

    // --- YouTube ([YouTubeStats]) ---

    fun refreshYouTubeStatsIfDue(force: Boolean = false) = youTube.refreshYouTubeStatsIfDue(force)
    fun refreshYouTubeStatsForSong(songId: Long, videoUrl: String) =
        youTube.refreshYouTubeStatsForSong(songId, videoUrl)

    /** Para que lo que quede en marcha no toque la base de datos del test siguiente. */
    @VisibleForTesting
    internal suspend fun closeForTests() = scope.coroutineContext.job.cancelAndJoin()

    companion object {
        @Volatile
        private var instance: LibraryRepository? = null

        fun get(context: Context): LibraryRepository =
            instance ?: synchronized(this) {
                instance ?: LibraryRepository(
                    dao = UltiMusicDatabase.get(context).libraryDao(),
                    appContext = context.applicationContext
                ).also { instance = it }
            }

        /** El que reciben las pantallas al pedirlo con [get]; null = se crea uno nuevo la próxima vez. */
        @VisibleForTesting
        internal fun useForTests(repository: LibraryRepository?) { instance = repository }
    }
}
