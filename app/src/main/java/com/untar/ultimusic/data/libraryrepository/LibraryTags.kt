package com.untar.ultimusic.data.libraryrepository

import android.content.Context
import androidx.core.content.ContextCompat
import com.untar.ultimusic.R
import com.untar.ultimusic.data.db.entities.SongTagCrossRef
import com.untar.ultimusic.data.db.entities.TagEntity
import com.untar.ultimusic.data.db.librarydao.LibraryDao
import com.untar.ultimusic.data.playlist.PlaylistRepository
import com.untar.ultimusic.model.Song
import com.untar.ultimusic.model.SystemTagKey
import com.untar.ultimusic.model.TagSummary
import com.untar.ultimusic.services.mlkit.LanguageDetector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * Las etiquetas: qué canciones tiene cada una, sus cambios, y las que se ponen solas (idioma y
 * Remix / Cover).
 */
internal class LibraryTags(
    private val dao: LibraryDao,
    private val appContext: Context,
    private val songs: Flow<List<Song>>,
    private val scope: CoroutineScope
) {
    // --- Pestaña de Etiquetas ---
    //
    // Las 4 etiquetas predefinidas (ver Migrations.kt.seedDefaultTags) están sembradas en la tabla
    // `tags` desde la instalación/migración, así que [tagEntities] siempre las trae; lo único que se
    // calcula aquí es CUÁNTAS canciones tiene cada una y CUÁLES. Remix / Cover usa membresía real
    // ([tagCrossRefs], escrita desde SongTagsDialogFragment/TagPickerDialogFragment, o sincronizada
    // sola por syncRemixCoverTag); las otras 3 se derivan al vuelo de [songs] en [resolveSongsOfTag]. "En
    // ninguna lista" sale de [songIdsInPlaylists].

    private val songIdsInPlaylists: Flow<Set<Long>> =
        dao.observeSongIdsInPlaylists().map { it.toSet() }.distinctUntilChanged()
            .shareInLibrary(scope)

    private val tagEntities: Flow<List<TagEntity>> =
        dao.observeTags().distinctUntilChanged().shareInLibrary(scope)

    private val tagCrossRefs: Flow<List<SongTagCrossRef>> =
        dao.observeSongTagCrossRefs().distinctUntilChanged().shareInLibrary(scope)

    /** Una etiqueta ya resuelta contra la biblioteca: su resumen para pintar, y el conjunto de ids de
     *  canción que la tienen (real o calculada, ver [resolveSongsOfTag]) — este último es lo que
     *  necesita [tagsOfSong] para saber si UNA canción concreta la tiene, sin repetir la resolución. */
    private data class ResolvedTag(val summary: TagSummary, val matchedSongIds: Set<Long>)

    /** Las predefinidas se siembran con el nombre del idioma de ese momento (ver `seedDefaultTags`), así
     *  que el nombre guardado en BD queda congelado; se resuelve al vuelo desde `strings.xml` según
     *  [TagEntity.systemKey] para que siga el idioma actual. Las personalizadas conservan su nombre. */
    private fun localizedTagName(tag: TagEntity): String {
        // Etiqueta de idioma: su nombre es el idioma en español (ver LanguageDetector.detect).
        if (tag.isAutoAssigned) return LanguageDetector.localizedName(tag.name) ?: tag.name
        val res = when (tag.systemKey?.let { runCatching { SystemTagKey.valueOf(it) }.getOrNull() }) {
            SystemTagKey.RECENTLY_ADDED -> R.string.tag_recently_added_name
            SystemTagKey.NOT_IN_PLAYLIST -> R.string.tag_not_in_playlist_name
            SystemTagKey.NO_CUSTOM_TAGS -> R.string.tag_no_custom_tags_name
            SystemTagKey.REMIX_COVER -> R.string.tag_remix_cover_name
            null -> return tag.name
        }
        return appContext.getString(res)
    }

    private fun resolveAllTags(
        tags: List<TagEntity>,
        crossRefs: List<SongTagCrossRef>,
        allSongs: List<Song>,
        inPlaylist: Set<Long>
    ): List<ResolvedTag> {
        val members = crossRefs.groupBy({ it.tagId }, { it.songId }).mapValues { it.value.toSet() }
        val songsWithCustomTag = songsWithCustomTag(tags, crossRefs)
        return tags.map { tag ->
            val resolved = resolveSongsOfTag(tag, allSongs, members[tag.id].orEmpty(), inPlaylist, songsWithCustomTag)
            val summary = TagSummary(
                tag.id, localizedTagName(tag), tag.colorArgb, resolved.size, resolved.sumOf { it.duration }, tag.systemKey,
                tag.isAutoAssigned
            )
            ResolvedTag(summary, resolved.mapTo(mutableSetOf()) { it.id })
        }
    }

    /** Canciones con AL MENOS una etiqueta personalizada de verdad (`systemKey == null` y no
     *  [TagEntity.isAutoAssigned]), para resolver "Sin etiquetas personalizadas" (ver
     *  [resolveSongsOfTag]). Una etiqueta de idioma no cuenta: la pone la app sola, no el usuario, así
     *  que una canción con solo idioma detectado sigue contando como "sin etiquetas personalizadas"
     *  hasta que el usuario le ponga una de verdad. Se calcula una sola vez por resolución en vez de
     *  dentro de cada `tag.map`, porque no depende de qué etiqueta se esté resolviendo. */
    private fun songsWithCustomTag(tags: List<TagEntity>, crossRefs: List<SongTagCrossRef>): Set<Long> {
        val customTagIds = tags.filter { it.systemKey == null && !it.isAutoAssigned }.mapTo(mutableSetOf()) { it.id }
        return crossRefs.filter { it.tagId in customTagIds }.mapTo(mutableSetOf()) { it.songId }
    }

    /** Resúmenes de las 4 etiquetas predefinidas (más las personalizadas que haya en el futuro), para
     *  la pestaña de Etiquetas. */
    fun tagSummaries(): Flow<List<TagSummary>> =
        combine(tagEntities, tagCrossRefs, songs, songIdsInPlaylists) { tags, crossRefs, allSongs, inPlaylist ->
            resolveAllTags(tags, crossRefs, allSongs, inPlaylist).map { it.summary }
        }.flowOn(Dispatchers.Default)

    /** Canciones de UNA etiqueta, por [id] (no por nombre: ver la decisión de diseño de usar el id
     *  como clave de una etiqueta en la ficha de detalle). */
    fun songsOfTag(id: Long): Flow<List<Song>> =
        combine(tagEntities, tagCrossRefs, songs, songIdsInPlaylists) { tags, crossRefs, allSongs, inPlaylist ->
            val tag = tags.firstOrNull { it.id == id } ?: return@combine emptyList()
            val memberIds = crossRefs.filter { it.tagId == tag.id }.map { it.songId }.toSet()
            resolveSongsOfTag(tag, allSongs, memberIds, inPlaylist, songsWithCustomTag(tags, crossRefs))
        }.flowOn(Dispatchers.Default)

    /**
     * Etiquetas de UNA canción (ver [SongTagsDialogFragment][com.untar.ultimusic.ui.library.SongTagsDialogFragment]):
     * tanto las de membresía real como las calculadas que la canción cumpla ahora mismo (p. ej. si es
     * una de las 20 más recientes, "Descargadas recientemente" sale en su lista, aunque no tenga
     * ninguna fila en `song_tag`).
     */
    fun tagsOfSong(songId: Long): Flow<List<TagSummary>> =
        combine(tagEntities, tagCrossRefs, songs, songIdsInPlaylists) { tags, crossRefs, allSongs, inPlaylist ->
            resolveAllTags(tags, crossRefs, allSongs, inPlaylist)
                .filter { songId in it.matchedSongIds }
                .map { it.summary }
                .sortedBy { it.name }
        }.flowOn(Dispatchers.Default)

    /**
     * Igual que [tagsOfSong] pero para TODAS las canciones a la vez, indexadas por id (reales +
     * calculadas). La usa la pestaña Canciones para pintar la tercera línea de cada fila (ver
     * [com.untar.ultimusic.ui.songs.SongsAdapter]): resuelve [resolveAllTags] UNA sola vez para toda
     * la biblioteca en vez de una vez por fila visible, que sería tan caro como abrir la pestaña
     * Etiquetas una vez por canción.
     */
    fun songTagsById(): Flow<Map<Long, List<TagSummary>>> =
        combine(tagEntities, tagCrossRefs, songs, songIdsInPlaylists) { tags, crossRefs, allSongs, inPlaylist ->
            val bySong = HashMap<Long, MutableList<TagSummary>>()
            for (resolved in resolveAllTags(tags, crossRefs, allSongs, inPlaylist)) {
                for (songId in resolved.matchedSongIds) {
                    bySong.getOrPut(songId) { mutableListOf() }.add(resolved.summary)
                }
            }
            bySong.mapValues { (_, list) -> list.sortedBy { it.name } }
        }.flowOn(Dispatchers.Default)

    /** Añade/quita la membresía real de una canción en una etiqueta (ver
     *  [SongTagsDialogFragment][com.untar.ultimusic.ui.library.SongTagsDialogFragment]/
     *  [TagPickerDialogFragment][com.untar.ultimusic.ui.library.TagPickerDialogFragment]). Solo tiene
     *  sentido para etiquetas SIN calcular (Remix / Cover o una personalizada): las 3 calculadas no
     *  tienen fila que insertar/borrar, y la UI ya no deja llegar hasta aquí para ellas (sin X que
     *  quitar, sin sitio en el buscador de añadir). No hace falta refrescar nada a mano:
     *  [dao.observeSongTagCrossRefs] reemite sola al escribir. */
    suspend fun addSongToTag(songId: Long, tagId: Long) = dao.insertSongTag(SongTagCrossRef(songId, tagId))

    suspend fun removeSongFromTag(songId: Long, tagId: Long) = dao.deleteSongTag(songId, tagId)

    /**
     * Igual que [addSongToTag]/[removeSongFromTag] pero para VARIAS canciones a la vez (edición
     * múltiple de etiquetas, ver
     * [SongTagsDialogFragment][com.untar.ultimusic.ui.library.SongTagsDialogFragment] con más de un
     * id): [addTagIds] se añaden a TODAS las [songIds], [removeTagIds] se quitan de TODAS, sin
     * importar si cada canción concreta ya las tenía o no -insertar una que ya tenía es un no-op
     * (`insertSongTag` usa `OnConflictStrategy.IGNORE`), quitar una que no tenía es un `DELETE` que
     * no encuentra fila-. Mismo patrón de bucle secuencial que
     * [MetadataEditorViewModel.saveMulti][com.untar.ultimusic.ui.editor.MetadataEditorViewModel.saveMulti]
     * para su propia edición múltiple: cada escritura es ya atómica de por sí, no hace falta envolver
     * el bucle entero en una transacción aparte.
     */
    suspend fun applyTagsToSongs(songIds: List<Long>, addTagIds: Set<Long>, removeTagIds: Set<Long>) {
        for (songId in songIds) {
            for (tagId in addTagIds) dao.insertSongTag(SongTagCrossRef(songId, tagId))
            for (tagId in removeTagIds) dao.deleteSongTag(songId, tagId)
        }
    }

    /** Crea una etiqueta personalizada nueva, al final del orden actual (ver [LibraryDao.maxTagSortOrder]).
     *  [name] se recorta y no puede quedar vacío tras el trim: la UI (TagEditorDialogFragment) ya
     *  deshabilita el botón de aceptar en ese caso, esto es un cinturón de seguridad, igual que hace
     *  PlaylistRepository con el nombre de una lista. No hace falta refrescar nada a mano:
     *  [dao.observeTags] reemite sola al escribir.
     *
     *  Se la pone además a [songIds], y devuelve su id (`null` si no se ha creado). */
    suspend fun createTag(name: String, colorArgb: Int, songIds: List<Long> = emptyList()): Long? {
        val trimmed = name.trim()
        if (trimmed.isBlank()) return null
        val sortOrder = dao.maxTagSortOrder() + 1
        val id = dao.insertTag(TagEntity(name = trimmed, colorArgb = colorArgb, systemKey = null, sortOrder = sortOrder))
        applyTagsToSongs(songIds, addTagIds = setOf(id), removeTagIds = emptySet())
        return id
    }

    /** Renombra/recolorea una etiqueta personalizada existente. No tiene efecto sobre una predefinida
     *  (ver [LibraryDao.updateTag], `WHERE systemKey IS NULL`); la UI no deja llegar hasta aquí para esas. */
    suspend fun updateTag(id: Long, name: String, colorArgb: Int) {
        val trimmed = name.trim()
        if (trimmed.isBlank()) return
        dao.updateTag(id, trimmed, colorArgb)
    }

    /** Borra una etiqueta personalizada (y, en cascada, su membresía en `song_tag`, ver el
     *  `ON DELETE CASCADE` de `SongTagCrossRef.tagId`). No tiene efecto sobre una predefinida. */
    suspend fun deleteTag(id: Long) = dao.deleteTag(id)

    /**
     * Resuelve qué canciones tiene [tag], según su tipo (ver [SystemTagKey]):
     * - Descargadas recientemente: las de [Song.dateAdded] (fecha del archivo al detectarlo por primera vez; no cambia al editarlo) de hace menos de un
     *   mes, pero nunca menos de [RECENTLY_ADDED_MIN] (si no llegan, las más recientes). 100% calculada.
     * - En ninguna lista: las que no están en [inPlaylist] (unión de todas las Listas).
     * - Sin etiquetas personalizadas: todas las canciones EXCEPTO las que ya tengan alguna etiqueta
     *   personalizada ([songsWithCustomTag]).
     * - Remix / Cover: membresía real, [memberIds] -aquí solo se LEE; quien la mantiene
     *   sincronizada con [Song.ogTitle] es [syncRemixCoverTag]-.
     * - Una etiqueta personalizada (`systemKey == null`): pura membresía real, igual que la
     *   anterior.
     */
    private fun resolveSongsOfTag(
        tag: TagEntity,
        allSongs: List<Song>,
        memberIds: Set<Long>,
        inPlaylist: Set<Long>,
        songsWithCustomTag: Set<Long>
    ): List<Song> =
        when (tag.systemKey?.let { runCatching { SystemTagKey.valueOf(it) }.getOrNull() }) {
            SystemTagKey.RECENTLY_ADDED -> {
                val sorted = allSongs.sortedByDescending { it.dateAdded }
                val cutoff = java.time.ZonedDateTime.now().minusMonths(1).toInstant().toEpochMilli()
                val lastMonth = sorted.takeWhile { it.dateAdded >= cutoff }
                if (lastMonth.size >= RECENTLY_ADDED_MIN) lastMonth else sorted.take(RECENTLY_ADDED_MIN)
            }
            SystemTagKey.NOT_IN_PLAYLIST -> allSongs.filter { it.id !in inPlaylist }
            SystemTagKey.NO_CUSTOM_TAGS -> allSongs.filter { it.id !in songsWithCustomTag }
            SystemTagKey.REMIX_COVER -> allSongs.filter { it.id in memberIds }
            null -> allSongs.filter { it.id in memberIds }
        }

    /**
     * Mantiene la etiqueta predefinida "Remix / Cover" (ver [SystemTagKey.REMIX_COVER]) en línea con
     * [ogTitle] ("Título original" del editor de metadatos): la añade en cuanto deja de estar vacío,
     * la quita en cuanto vuelve a estarlo. Membresía real, fila en `song_tag`; el usuario también puede
     * añadirla/quitarla a mano desde la ficha de la etiqueta. Solo hay UN sitio que puede cambiar
     * `ogTitle` ([LibraryEdits.saveSongEdits], el editor de metadatos).
     *
     * `findTagBySystemKey` puede devolver null en teoría (una instalación que nunca haya pasado por
     * `migration25To26` ni por el `Callback` de instalación nueva), aunque en la práctica siempre hay
     * fila: se ignora sin más en vez de reventar, por si acaso.
     */
    suspend fun syncRemixCoverTag(songId: Long, ogTitle: String?) {
        val tag = dao.findTagBySystemKey(SystemTagKey.REMIX_COVER.name) ?: return
        if (!ogTitle.isNullOrBlank()) {
            dao.insertSongTag(SongTagCrossRef(songId, tag.id))
        } else {
            dao.deleteSongTag(songId, tag.id)
        }
    }

    /**
     * Mantiene la etiqueta de IDIOMA de [songId] en línea con [newLanguage] ([Song.language], que
     * [com.untar.ultimusic.services.mlkit.LanguageDetector] deduce sola a partir de la letra, ver
     * [com.untar.ultimusic.ui.editor.metadataeditor.LyricsEditor]): si el
     * idioma ha cambiado de verdad, quita la canción de la etiqueta ANTERIOR ([previousLanguage]) y la
     * mete en la NUEVA, creándola primero si no existe ya una etiqueta con ese nombre exacto.
     *
     * A diferencia de [syncRemixCoverTag] (un booleano: la etiqueta está o no está) aquí hay que
     * saber de dónde viene la canción, no solo a dónde va -si el idioma pasa de "Inglés" a "Español" no
     * basta con añadir "Español", hay que soltar "Inglés" también-, así que hace falta [previousLanguage]
     * (ver el javadoc de [LibraryEdits.saveSongEdits]). Si no ha cambiado (incluido "seguir sin letra"), no toca nada.
     *
     * Reutiliza una etiqueta existente con ese nombre tal cual esté -color, [TagEntity.isAutoAssigned]-
     * en vez de sobrescribirla: si el usuario ya se había creado a mano una etiqueta "Inglés" con su
     * propio color, esta función solo la usa para la membresía, no la convierte en una etiqueta de
     * idioma ni le toca el color. Blanco fijo ([R.color.um_tag_language], la excepción de color dinámico
     * documentada en `TagsAdapter`) y [TagEntity.isAutoAssigned] a `true` son solo para una etiqueta que
     * esta función CREA de cero.
     */
    suspend fun syncLanguageTag(songId: Long, previousLanguage: String?, newLanguage: String?) {
        val previous = LanguageDetector.canonicalName(previousLanguage?.trim()).orEmpty()
        val current = LanguageDetector.canonicalName(newLanguage?.trim()).orEmpty()
        if (previous == current) return
        if (previous.isNotEmpty()) {
            dao.findTagByName(previous)?.let { dao.deleteSongTag(songId, it.id) }
        }
        if (current.isNotEmpty()) {
            val tag = dao.findTagByName(current) ?: run {
                val sortOrder = dao.maxTagSortOrder() + 1
                val colorArgb = ContextCompat.getColor(appContext, R.color.um_tag_language)
                val id = dao.insertTag(
                    TagEntity(name = current, colorArgb = colorArgb, systemKey = null, sortOrder = sortOrder, isAutoAssigned = true)
                )
                dao.findTagByName(current) ?: TagEntity(id, current, colorArgb, null, sortOrder, true)
            }
            dao.insertSongTag(SongTagCrossRef(songId, tag.id))
        }
    }

    /**
     * Arreglo de arranque, llamado una vez desde [com.untar.ultimusic.UltiMusicApp.onCreate]: hasta
     * que [LibraryEdits.setLyrics] empezó a deducir el idioma solo (ver su doc), una letra añadida desde el iPod o
     * desde "Añadir todas las letras" se quedaba con `language` vacío para siempre, sin etiqueta de
     * idioma ninguna. Recorre las canciones con letra pero sin idioma guardado y, para cada una,
     * intenta deducirlo y sincronizar su etiqueta -mismo camino que [LibraryEdits.setLyrics], `previousLanguage`
     * siempre vacío aquí porque es justo lo que estamos comprobando-, dejándola tal cual si ML Kit no
     * consigue decidirse (se reintentará en el próximo arranque, es barato).
     *
     * Igual que [migration22To23][com.untar.ultimusic.data.db.migration22To23] con el backfill por
     * `language` ya guardado, pero disparado en cada arranque en vez de una sola vez en una migración:
     * hace falta porque esto no es un cambio de esquema, así que no hay ningún momento fijo de
     * instalación/actualización al que enganchar un backfill único.
     */
    suspend fun backfillMissingLanguageTags() = withContext(Dispatchers.IO) {
        val candidates = songs.first().filter { !it.lyrics.isNullOrBlank() && it.language.isNullOrBlank() }
        for (song in candidates) {
            val detected = LanguageDetector.detectSuspend(song.lyrics!!.trim()) ?: continue
            dao.setLanguage(songId = song.id, language = detected)
            syncLanguageTag(song.id, song.language, detected)
        }
    }

    private companion object {
        /** Mínimo de canciones de "Descargada recientemente", aunque sean de hace más de un mes. */
        private const val RECENTLY_ADDED_MIN = 20
    }
}
