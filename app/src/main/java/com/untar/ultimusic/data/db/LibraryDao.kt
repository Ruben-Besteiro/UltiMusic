package com.untar.ultimusic.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.untar.ultimusic.data.db.entities.AlbumArtistCrossRef
import com.untar.ultimusic.data.db.entities.AlbumEntity
import com.untar.ultimusic.data.db.entities.ArtistEntity
import com.untar.ultimusic.data.db.entities.GreylistFolderEntity
import com.untar.ultimusic.data.db.entities.LibraryRootEntity
import com.untar.ultimusic.data.db.entities.PlayEventEntity
import com.untar.ultimusic.data.db.entities.ProducerEntity
import com.untar.ultimusic.data.db.entities.SongAlbumCrossRef
import com.untar.ultimusic.data.db.entities.SongArtistCrossRef
import com.untar.ultimusic.data.db.entities.SongEntity
import com.untar.ultimusic.data.db.entities.SongProducerCrossRef
import com.untar.ultimusic.data.db.entities.SongTagCrossRef
import com.untar.ultimusic.data.db.entities.TagEntity
import com.untar.ultimusic.data.db.relations.OwnerNameRow
import com.untar.ultimusic.data.db.relations.TitledRow
import com.untar.ultimusic.data.db.relations.VideoThumbnailRow
import com.untar.ultimusic.data.db.relations.AlbumGroupRow
import com.untar.ultimusic.data.db.relations.AlbumSummaryRow
import com.untar.ultimusic.data.db.relations.ArtistChannelCandidateRow
import com.untar.ultimusic.data.db.relations.CollageCandidateRow
import com.untar.ultimusic.data.db.relations.ArtistCountryStateRow
import com.untar.ultimusic.data.db.relations.PersonSummaryRow
import com.untar.ultimusic.data.db.relations.SongPathDurationRow
import com.untar.ultimusic.data.db.relations.SongPlayTotalsRow
import com.untar.ultimusic.data.db.relations.SongVideoRow
import com.untar.ultimusic.data.db.relations.SongWithRelations
import com.untar.ultimusic.data.scan.ScannedSong
import kotlinx.coroutines.flow.Flow

/**
 * Único DAO de la biblioteca. Además de las operaciones sueltas, expone [reconcile], que en una
 * sola transacción concilia el resultado de un escaneo con lo ya guardado: inserta canciones
 * nuevas (creando/enlazando sus artistas y álbumes), reapunta las que se hayan movido de carpeta y
 * borra las que ya no existen en disco, SIN tocar nunca lo que el usuario haya editado.
 */
@Dao
abstract class LibraryDao {

    // --- Lectura reactiva (lo que observa la UI) ---

    @Transaction
    @Query("SELECT * FROM songs WHERE hiddenByGreylist = 0 AND missingSince = 0 ORDER BY LOWER(title)")
    abstract fun observeSongs(): Flow<List<SongWithRelations>>

    // --- Resúmenes de las pestañas Álbumes / Artistas ---
    //
    // Las cuentas y sumas se calculan EN SQLite con subconsultas, no en Kotlin: traerse todas las
    // canciones de cada álbum solo para contarlas sería mucho más lento y gastaría memoria de más.
    //
    // El parámetro `:id` sirve para dos cosas con una sola consulta: pasando null se obtiene la
    // lista entera (la rejilla), y pasando un id concreto, la ficha de detalle de ese elemento.
    // Se hace así para no duplicar estos SELECT tan largos.

    @Query(
        """
        SELECT
            a.id AS id,
            a.title AS title,
            a.imageName AS imageName,
            a.genres AS genres,
            -- Si el usuario no ha puesto año, cae al de su primera canción: un fallback SOLO para
            -- pintar (y ordenar), nunca se escribe en la fila del álbum.
            COALESCE(a.year, (SELECT s.year FROM songs s
                JOIN song_album sa ON sa.songId = s.id
                WHERE sa.albumId = a.id AND s.hiddenByGreylist = 0 AND s.missingSince = 0
                ORDER BY COALESCE(sa.discNumber, 1), sa.trackNumber IS NULL, sa.trackNumber, LOWER(s.title)
                LIMIT 1)) AS year,
            -- Si el álbum tiene artistas propios enlazados (filas en album_artist) se listan TODOS,
            -- en el orden en que se enlazaron, no solo el primero (GROUP_CONCAT sobre la subconsulta
            -- ya ordenada por posición; ver también [LibraryRepository.albumArtistNames], que trae
            -- la misma lista para la ficha de detalle). Si el álbum no tiene ninguno enlazado, el
            -- fallback es el artista de la etiqueta original ([AlbumEntity.tagAlbumArtist], que no se
            -- toca al reenlazar artistas y por eso sobrevive aunque el usuario vacíe el álbum); si
            -- tampoco hay eso, el artista que más se repite entre las canciones del álbum, no el
            -- primero que salga: GROUP BY + ORDER BY COUNT(*) DESC halla la moda. Empate a nombre más
            -- corto (si una canción es una colaboración "A, B" y otra es solo "A", gana "A", que es
            -- el artista real del álbum); si hasta la longitud empata, a menor id de artista, para
            -- que el resultado sea determinista.
            COALESCE(
                (SELECT GROUP_CONCAT(name, ', ') FROM (
                    SELECT ar.name AS name FROM album_artist aa
                        JOIN artists ar ON ar.id = aa.artistId
                        WHERE aa.albumId = a.id ORDER BY aa.position
                )),
                NULLIF(a.tagAlbumArtist, ''),
                (SELECT ar.name FROM song_artist x
                    JOIN songs s ON s.id = x.songId
                    JOIN song_album sa ON sa.songId = s.id
                    JOIN artists ar ON ar.id = x.artistId
                    WHERE sa.albumId = a.id AND s.hiddenByGreylist = 0 AND s.missingSince = 0
                    GROUP BY x.artistId
                    ORDER BY COUNT(*) DESC, LENGTH(ar.name), x.artistId
                    LIMIT 1)
            ) AS artistName,
            (SELECT COUNT(*) FROM songs s
                JOIN song_album sa ON sa.songId = s.id
                WHERE sa.albumId = a.id AND s.hiddenByGreylist = 0 AND s.missingSince = 0) AS songCount,
            (SELECT COALESCE(SUM(s.duration), 0) FROM songs s
                JOIN song_album sa ON sa.songId = s.id
                WHERE sa.albumId = a.id AND s.hiddenByGreylist = 0 AND s.missingSince = 0) AS totalDuration
        FROM albums a
        WHERE (:id IS NULL OR a.id = :id)
          AND EXISTS (
              SELECT 1 FROM songs s
              JOIN song_album sa ON sa.songId = s.id
              WHERE sa.albumId = a.id AND s.hiddenByGreylist = 0 AND s.missingSince = 0
          )
        ORDER BY LOWER(a.title)
        """
    )
    abstract fun observeAlbumSummaries(id: Long?): Flow<List<AlbumSummaryRow>>

    /**
     * La fila cruda del álbum (no el resumen calculado de [observeAlbumSummaries]): la usa el editor
     * de metadatos de álbum, que necesita el título editable, el año, los géneros y la portada tal
     * cual están guardados, no cifras agregadas de sus canciones.
     */
    @Query("SELECT * FROM albums WHERE id = :id")
    abstract fun observeAlbumEntity(id: Long): Flow<AlbumEntity?>

    /**
     * Nombres de los artistas enlazados a un álbum, para rellenar su editor de metadatos. Van en el
     * orden en que se enlazaron ([AlbumArtistCrossRef.position]), no alfabético: es el mismo orden
     * en el que el usuario los escribió.
     */
    @Query(
        """
        SELECT ar.name FROM album_artist aa JOIN artists ar ON ar.id = aa.artistId
        WHERE aa.albumId = :albumId ORDER BY aa.position
        """
    )
    abstract fun observeAlbumArtistNames(albumId: Long): Flow<List<String>>

    @Query(
        """
        SELECT
            ar.id AS id,
            ar.name AS name,
            ar.imageName AS imageName,
            (SELECT COUNT(*) FROM song_artist x
                JOIN songs s ON s.id = x.songId
                WHERE x.artistId = ar.id AND s.hiddenByGreylist = 0 AND s.missingSince = 0) AS songCount,
            (SELECT COUNT(DISTINCT sa.albumId) FROM song_artist x
                JOIN songs s ON s.id = x.songId
                JOIN song_album sa ON sa.songId = s.id
                WHERE x.artistId = ar.id AND s.hiddenByGreylist = 0 AND s.missingSince = 0) AS albumCount,
            (SELECT COALESCE(SUM(s.duration), 0) FROM song_artist x
                JOIN songs s ON s.id = x.songId
                WHERE x.artistId = ar.id AND s.hiddenByGreylist = 0 AND s.missingSince = 0) AS totalDuration,
            -- Popularidad: número de suscriptores del canal de YouTube que más se repite entre las
            -- canciones donde este artista es el PRINCIPAL, ya resueltos y guardados en la propia
            -- fila del artista (ver ArtistEntity.youtubeChannelSubscriberCount y
            -- LibraryRepository.refreshYouTubeStatsIfDue, que es quien calcula la moda de canal y
            -- descarta los que no responden). Null si todavía no se ha resuelto ninguno.
            ar.youtubeChannelSubscriberCount AS popularity,
            ar.country AS country
        FROM artists ar
        WHERE (:id IS NULL OR ar.id = :id)
          AND EXISTS (
              SELECT 1 FROM song_artist x JOIN songs s ON s.id = x.songId
              WHERE x.artistId = ar.id AND s.hiddenByGreylist = 0 AND s.missingSince = 0
          )
        ORDER BY LOWER(ar.name)
        """
    )
    abstract fun observeArtistSummaries(id: Long?): Flow<List<PersonSummaryRow>>

    // --- Canciones de una ficha de detalle ---
    //
    // El número de disco manda sobre el de pista (un CD2 pista 1 va después de todo el CD1, aunque
    // su número de pista sea menor). Sin disco asignado se trata como disco 1 con COALESCE, para que
    // esas canciones se mezclen con las del disco 1 en vez de irse al final.
    // `sa.trackNumber IS NULL` como criterio de orden aparte es el truco para mandar al final las
    // canciones sin número de pista: en SQLite un booleano vale 0 (falso) o 1 (verdadero), así que
    // las que sí lo tienen (0) van antes que las que no (1).

    /**
     * Canciones de un álbum concreto, en el orden de SU pista/disco dentro de ÉL (ver
     * [com.untar.ultimusic.data.db.entities.SongAlbumCrossRef]): una canción en varios álbumes puede
     * tener una posición distinta en cada uno, así que el `JOIN` fija cuál de todas se usa aquí.
     */
    @Transaction
    @Query(
        """
        SELECT s.* FROM songs s
        JOIN song_album sa ON sa.songId = s.id
        WHERE sa.albumId = :albumId AND s.hiddenByGreylist = 0 AND s.missingSince = 0
        ORDER BY COALESCE(sa.discNumber, 1), sa.trackNumber IS NULL, sa.trackNumber, LOWER(s.title)
        """
    )
    abstract fun observeSongsOfAlbum(albumId: Long): Flow<List<SongWithRelations>>

    /**
     * Canciones de un artista, por el título de la canción (a diferencia de
     * [observeSongsOfAlbum], que respeta el orden de pista/disco: aquí no hay un álbum único del
     * que tomar ese orden, así que se ordena alfabéticamente).
     */
    @Transaction
    @Query(
        """
        SELECT s.* FROM songs s
        JOIN song_artist x ON x.songId = s.id
        WHERE x.artistId = :artistId AND s.hiddenByGreylist = 0 AND s.missingSince = 0
        ORDER BY LOWER(s.title)
        """
    )
    abstract fun observeSongsOfArtist(artistId: Long): Flow<List<SongWithRelations>>

    // --- Candidatas al collage de carátulas (álbum/artista sin imagen propia) ---
    //
    // Lectura puntual (suspend, no Flow): las pide bajo demanda `GroupCoverFetcher` (ver
    // CoverArt.kt) al resolver la carátula, no la observa ninguna pantalla. Solo trae las tres
    // columnas de las que sale la carátula de cada canción (ver CoverArt.cover(context, song)),
    // en el mismo orden que vería el usuario al entrar en la ficha (mismo ORDER BY que
    // observeSongsOfAlbum/observeSongsOfArtist), para que el collage se forme con las primeras
    // canciones que se listan. Sin LIMIT a propósito: el collage no tiene tope de tamaño, así que
    // hace falta poder mirar todas las candidatas si hiciera falta.

    @Query(
        """
        SELECT s.imageName AS imageName, s.filePath AS filePath,
            s.videoThumbnailName AS videoThumbnailName
        FROM songs s
        JOIN song_album sa ON sa.songId = s.id
        WHERE sa.albumId = :albumId AND s.hiddenByGreylist = 0 AND s.missingSince = 0
        ORDER BY COALESCE(sa.discNumber, 1), sa.trackNumber IS NULL, sa.trackNumber, LOWER(s.title)
        """
    )
    abstract suspend fun collageCandidatesForAlbum(albumId: Long): List<CollageCandidateRow>

    @Query(
        """
        SELECT s.imageName AS imageName, s.filePath AS filePath,
            s.videoThumbnailName AS videoThumbnailName
        FROM songs s
        JOIN song_artist x ON x.songId = s.id
        WHERE x.artistId = :artistId AND s.hiddenByGreylist = 0 AND s.missingSince = 0
        -- Mismo orden que observeSongsOfArtist (ver su comentario): así el collage se forma con
        -- las mismas primeras canciones que ve el usuario en la ficha.
        ORDER BY LOWER(s.title)
        """
    )
    abstract suspend fun collageCandidatesForArtist(artistId: Long): List<CollageCandidateRow>

    /**
     * Canciones sueltas por id, sin orden garantizado (quien llame debe reordenarlas). La usa
     * [com.untar.ultimusic.ui.PlayerViewModel] para reconstruir las colas de reproducción
     * al restaurar el estado guardado, ya que solo se persisten los ids, no las canciones enteras.
     */
    @Transaction
    @Query("SELECT * FROM songs WHERE id IN (:ids) AND hiddenByGreylist = 0 AND missingSince = 0")
    abstract suspend fun findSongsByIds(ids: List<Long>): List<SongWithRelations>

    /**
     * Busca una canción por su ruta exacta. La usa `MainActivity` al recibir un archivo por
     * "Abrir con UltiMusic": si ya está en la fonoteca, se reproduce esa fila (con su portada,
     * artistas, letra…) en vez de tratarlo como un archivo suelto sin catalogar.
     */
    @Transaction
    @Query("SELECT * FROM songs WHERE filePath = :path LIMIT 1")
    abstract suspend fun findSongByPath(path: String): SongWithRelations?

    // --- Consultas de apoyo para la reconciliación ---

    @Query("SELECT filePath FROM songs")
    abstract suspend fun allSongPaths(): List<String>

    /** Como [allSongPaths] pero con la duración y el tamaño, para el emparejamiento por contenido de [reconcile]. */
    @Query("SELECT filePath, duration, size FROM songs")
    abstract suspend fun allSongPathsAndDurations(): List<SongPathDurationRow>

    /** Filas crudas (sin relaciones), para [renameGenre]: los géneros no tienen su propia consulta
     *  filtrada porque viven serializados dentro de la propia fila (ver [SongEntity.genres]). */
    @Query("SELECT * FROM songs")
    abstract suspend fun allSongEntities(): List<SongEntity>

    @Query("SELECT * FROM artists WHERE tagName = :tagName LIMIT 1")
    abstract suspend fun findArtistByTag(tagName: String): ArtistEntity?

    @Query("SELECT * FROM albums WHERE tagTitle = :tagTitle AND tagAlbumArtist = :tagAlbumArtist LIMIT 1")
    abstract suspend fun findAlbumByTag(tagTitle: String, tagAlbumArtist: String): AlbumEntity?

    @Query("SELECT * FROM producers WHERE tagName = :tagName LIMIT 1")
    abstract suspend fun findProducerByTag(tagName: String): ProducerEntity?

    /**
     * Búsquedas por el nombre VISIBLE (el editable), no por el de la etiqueta. Las usa el editor de
     * metadatos: si el usuario escribe un artista que ya existe pero fue renombrado, hay que
     * enlazarlo en vez de crear un duplicado (su `tagName` ya no coincide con lo que se ve).
     */
    @Query("SELECT * FROM artists WHERE name = :name LIMIT 1")
    abstract suspend fun findArtistByName(name: String): ArtistEntity?

    @Query("SELECT * FROM artists WHERE id = :id LIMIT 1")
    abstract suspend fun findArtistById(id: Long): ArtistEntity?

    /** Nombre actual y nombre con el que se buscó el país de cada artista, para que
     *  [com.untar.ultimusic.data.ArtistCountryFetcher] decida a quién le toca buscar. Se observa
     *  para enterarse sola de los artistas nuevos (escaneo, editor) y de los renombrados. */
    @Query("SELECT id, name, countryLookupName FROM artists")
    abstract fun observeArtistCountryStates(): Flow<List<ArtistCountryStateRow>>

    /**
     * Guarda el país encontrado para [lookupName]. El `AND name = :lookupName` es a propósito: si el
     * artista se renombró mientras se preguntaba a MusicBrainz, el resultado ya no vale y no se
     * guarda; la fila sigue pendiente y se busca otra vez con el nombre nuevo.
     */
    @Query("UPDATE artists SET country = :country, countryLookupName = :lookupName WHERE id = :id AND name = :lookupName")
    abstract suspend fun setArtistCountry(id: Long, lookupName: String, country: String?)

    /** Deja a todos los artistas pendientes de volver a buscar su país (sin borrar el que tienen,
     *  que se sigue viendo hasta que llegue el nuevo). Ver `ArtistCountryFetcher.RULE_VERSION`. */
    @Query("UPDATE artists SET countryLookupName = NULL")
    abstract suspend fun resetArtistCountryLookups()

    /** Títulos de canciones de un artista, para desempatar homónimos en MusicBrainz (ver
     *  `MusicBrainzApi.artistCountry`). Primero aquellas en las que es el artista principal. */
    @Query(
        """
        SELECT s.title FROM songs s JOIN song_artist x ON x.songId = s.id
        WHERE x.artistId = :artistId
        GROUP BY s.title ORDER BY MIN(x.position) LIMIT :limit
        """
    )
    abstract suspend fun songTitlesOfArtist(artistId: Long, limit: Int): List<String>

    @Query("SELECT * FROM albums WHERE title = :title LIMIT 1")
    abstract suspend fun findAlbumByTitle(title: String): AlbumEntity?

    @Query("SELECT * FROM producers WHERE name = :name LIMIT 1")
    abstract suspend fun findProducerByName(name: String): ProducerEntity?

    // --- Sugerencias para el autocompletado del editor ---

    @Query("SELECT name FROM artists ORDER BY LOWER(name)")
    abstract fun observeArtistNames(): Flow<List<String>>

    @Query("SELECT title FROM albums ORDER BY LOWER(title)")
    abstract fun observeAlbumTitles(): Flow<List<String>>

    @Query("SELECT name FROM producers ORDER BY LOWER(name)")
    abstract fun observeProducerNames(): Flow<List<String>>

    // --- Lista gris (ajustes > Lista gris) ---

    @Query("SELECT * FROM greylist_folders ORDER BY path")
    abstract fun observeGreylistFolders(): Flow<List<GreylistFolderEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun insertGreylistFolder(folder: GreylistFolderEntity)

    @Query("DELETE FROM greylist_folders WHERE path = :path")
    abstract suspend fun deleteGreylistFolder(path: String)

    @Query("UPDATE greylist_folders SET excluded = :excluded WHERE path = :path")
    abstract suspend fun updateGreylistFolderExcluded(path: String, excluded: Boolean)

    /** Carpetas actualmente fuera de la lista (switch encendido), para [reconcile]. */
    @Query("SELECT path FROM greylist_folders WHERE excluded = 1")
    abstract suspend fun excludedGreylistFolderPaths(): List<String>

    /** Todas las filas de la lista gris (con el switch encendido o apagado), para [reconcile]. */
    @Query("SELECT * FROM greylist_folders")
    abstract suspend fun allGreylistFolders(): List<GreylistFolderEntity>

    @Query("UPDATE songs SET hiddenByGreylist = :hidden WHERE filePath = :path")
    abstract suspend fun setSongHidden(path: String, hidden: Boolean)

    /**
     * Oculta o muestra en bloque todas las canciones que cuelgan de [folderPath], sin tocar
     * ninguna otra columna. La usan [setGreylistFolderExcluded] y [removeGreylistFolder]: activar o
     * desactivar una subcarpeta es instantáneo (un UPDATE), nunca un reescaneo.
     */
    @Transaction
    open suspend fun setSongsHiddenUnderFolder(folderPath: String, hidden: Boolean) {
        val prefix = "$folderPath/"
        for (path in allSongPaths()) {
            if (path.startsWith(prefix, ignoreCase = true)) setSongHidden(path, hidden)
        }
    }

    /**
     * Añade una subcarpeta a la lista gris ya excluida (switch encendido), ocultando de paso sus
     * canciones: quien la añade lo hace para dejarla fuera, no para tener que dar un segundo paso.
     */
    @Transaction
    open suspend fun addGreylistFolder(path: String) {
        insertGreylistFolder(GreylistFolderEntity(path = path, excluded = true))
        setSongsHiddenUnderFolder(path, hidden = true)
    }

    /** Switch de una subcarpeta: activarlo oculta sus canciones, desactivarlo las hace contar de nuevo. */
    @Transaction
    open suspend fun setGreylistFolderExcluded(path: String, excluded: Boolean) {
        updateGreylistFolderExcluded(path, excluded)
        setSongsHiddenUnderFolder(path, hidden = excluded)
    }

    /** Quita la papelera: la fila de la lista gris desaparece y sus canciones vuelven a verse. */
    @Transaction
    open suspend fun removeGreylistFolder(path: String) {
        deleteGreylistFolder(path)
        setSongsHiddenUnderFolder(path, hidden = false)
    }

    // --- Carpetas raíz de la fonoteca (ajustes > Carpetas de la fonoteca) ---
    //
    // A diferencia de la lista gris, estas SÍ cambian qué cuenta como parte de la biblioteca (no solo
    // su visibilidad), así que añadir/quitar una dispara un reescaneo (ver
    // LibraryRepository.addLibraryRoot/removeLibraryRoot). `UltiMusic` sigue siendo la raíz por
    // defecto y no tiene fila aquí: esta tabla solo guarda las raíces ADICIONALES.

    @Query("SELECT * FROM library_roots ORDER BY path")
    abstract fun observeLibraryRoots(): Flow<List<LibraryRootEntity>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertLibraryRoot(root: LibraryRootEntity)

    @Query("DELETE FROM library_roots WHERE path = :path")
    abstract suspend fun deleteLibraryRoot(path: String)

    /** Rutas guardadas, para pasárselas a [com.untar.ultimusic.data.scan.MusicScanner] en cada escaneo/búsqueda. */
    @Query("SELECT path FROM library_roots")
    abstract suspend fun libraryRootPaths(): List<String>

    // --- Etiquetas ---
    //
    // Crear/renombrar/recolorear/borrar la ETIQUETA en sí (la fila de `tags`) es esto de aquí abajo;
    // añadir/quitar una canción de una etiqueta YA existente es insertSongTag/deleteSongTag, más
    // abajo. Ver LibraryRepository.resolveSongsOfTag sobre cómo se combinan estas dos con la
    // biblioteca.

    @Query("SELECT * FROM tags ORDER BY sortOrder")
    abstract fun observeTags(): Flow<List<TagEntity>>

    /** Lectura puntual (no un [Flow]) de una etiqueta predefinida por su [SystemTagKey], para
     *  [com.untar.ultimusic.data.LibraryRepository.syncRemixCoverTag]: solo hace falta su id en el
     *  momento de guardar el título original, no seguirla en vivo. */
    @Query("SELECT * FROM tags WHERE systemKey = :key LIMIT 1")
    abstract suspend fun findTagBySystemKey(key: String): TagEntity?

    /** Lectura puntual por nombre EXACTO, para el "crea la etiqueta a no ser que ya exista" de
     *  [com.untar.ultimusic.data.LibraryRepository.syncLanguageTag]: no hay índice único sobre
     *  [com.untar.ultimusic.data.db.entities.TagEntity.name] (nunca lo hubo, ver el comentario de esa
     *  entidad), así que puede haber más de una fila con el mismo nombre si el usuario ya tenía una
     *  personalizada igual; `LIMIT 1` se queda con la primera y la reutiliza tal cual. */
    @Query("SELECT * FROM tags WHERE name = :name LIMIT 1")
    abstract suspend fun findTagByName(name: String): TagEntity?

    @Insert
    abstract suspend fun insertTag(tag: TagEntity): Long

    /** `WHERE systemKey IS NULL AND isAutoAssigned = 0` como cinturón de seguridad: la UI ya no deja
     *  llegar hasta aquí para una etiqueta predefinida (Vídeo sincronizado, Debug...) ni para una de
     *  idioma (ver [com.untar.ultimusic.data.db.entities.TagEntity.isAutoAssigned]), pero así un bug
     *  de la UI tampoco podría renombrarlas/recolorearlas por accidente. */
    @Query("UPDATE tags SET name = :name, colorArgb = :colorArgb WHERE id = :id AND systemKey IS NULL AND isAutoAssigned = 0")
    abstract suspend fun updateTag(id: Long, name: String, colorArgb: Int)

    /** Mismo cinturón de seguridad que [updateTag]. `song_tag` se limpia sola vía el
     *  `ON DELETE CASCADE` de `SongTagCrossRef.tagId`, no hace falta borrar sus filas a mano. */
    @Query("DELETE FROM tags WHERE id = :id AND systemKey IS NULL AND isAutoAssigned = 0")
    abstract suspend fun deleteTag(id: Long)

    /** Para insertar la próxima etiqueta personalizada al final de la lista (ver
     *  LibraryRepository.createTag). `COALESCE` porque el `MAX` de una tabla vacía da `NULL`. */
    @Query("SELECT COALESCE(MAX(sortOrder), -1) FROM tags")
    abstract suspend fun maxTagSortOrder(): Int

    @Query("SELECT * FROM song_tag")
    abstract fun observeSongTagCrossRefs(): Flow<List<SongTagCrossRef>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertSongTag(ref: SongTagCrossRef)

    /** Borra la pareja EXACTA, no "todas las etiquetas de esta canción" (a diferencia de
     *  `clearSongArtists`/`clearSongProducers`): aquí cada etiqueta se quita una a una, con su propia
     *  X, no se rehace la lista entera de golpe como en el editor de metadatos. */
    @Query("DELETE FROM song_tag WHERE songId = :songId AND tagId = :tagId")
    abstract suspend fun deleteSongTag(songId: Long, tagId: Long)

    // --- UltiMusic Recount (ver PlayEventEntity y RecountRepository) ---
    //
    // Aquí solo hay lo que SQLite hace mejor que Kotlin: agrupar por canción. El resto del Recount
    // (artistas, géneros, tarta) se deriva de estas filas en Kotlin, cruzándolas con la fonoteca del
    // momento, porque los géneros viven serializados dentro de `songs.genres` (ver Converters) y los
    // artistas cuelgan de una tabla de cruce con multiplicidad: en SQL saldría un engendro, y
    // encima habría que rehacerlo cada vez que cambiara la forma de guardar cualquiera de los dos.

    /** Devuelve el id de la fila nueva, para poder actualizar luego su [updatePlayEventPlayedMs]. */
    @Insert
    abstract suspend fun insertPlayEvent(event: PlayEventEntity): Long

    /** Pone al día el tiempo escuchado de una escucha ya anotada (ver `PlayTracker`): se anota en
     *  cuanto llega al umbral y lo que se siga oyendo después se suma aquí al cerrar la sesión. */
    @Query("UPDATE play_events SET playedMs = :playedMs WHERE id = :id")
    abstract suspend fun updatePlayEventPlayedMs(id: Long, playedMs: Long)

    /** Lo que sumó cada canción en [year]. Devuelve TODOS los ids, también los de canciones que ya
     *  no existen o están ocultas: separarlos es cosa de `RecountRepository`, que es quien sabe qué
     *  significa cada caso. */
    @Query(
        """
        SELECT songId AS songId, COUNT(*) AS plays, SUM(playedMs) AS playedMs
        FROM play_events
        WHERE year = :year
        GROUP BY songId
        """
    )
    abstract fun observePlayTotals(year: Int): Flow<List<SongPlayTotalsRow>>

    /** Si hay alguna escucha en [year] que el Recount vaya a contar: las de canciones ocultas por la
     *  lista gris no suman (ver [observeHiddenSongIds]), las de canciones borradas sí. Sin ninguna,
     *  el Recount de ese año se salta (ver RecountReminder). */
    @Query(
        """
        SELECT EXISTS(
            SELECT 1 FROM play_events
            WHERE year = :year
              AND songId NOT IN (SELECT id FROM songs WHERE hiddenByGreylist = 1)
        )
        """
    )
    abstract suspend fun hasPlayEvents(year: Int): Boolean

    /** Cuántas escuchas cuenta el Recount en total, de cualquier año: mismas reglas que
     *  [hasPlayEvents] (las de canciones ocultas por la lista gris no suman, las de borradas sí).
     *  Solo para saber si el usuario ha usado la app de verdad antes de pedirle una valoración (ver
     *  ReviewPrompt). */
    @Query(
        """
        SELECT COUNT(*) FROM play_events
        WHERE songId NOT IN (SELECT id FROM songs WHERE hiddenByGreylist = 1)
        """
    )
    abstract suspend fun countPlayEvents(): Int

    /**
     * Los ids de las canciones ocultas por la lista gris. Hace falta EXACTAMENTE para una cosa:
     * distinguir "oculta" de "borrada" en el Recount. Como [observeSongs] ya filtra las ocultas, sin
     * esta consulta las dos situaciones se verían igual desde fuera (un id que no está en la lista de
     * canciones), y una canción oculta acabaría contando como "Canción borrada" cuando la regla es
     * justo la contraria: lo que tapa la lista gris es como si no existiera, no suma ni aparece en
     * ningún sitio, pero sigue ahí para cuando el usuario saque su carpeta de la lista.
     */
    @Query("SELECT id FROM songs WHERE hiddenByGreylist = 1")
    abstract fun observeHiddenSongIds(): Flow<List<Long>>

    // --- Inserciones ---

    @Insert
    abstract suspend fun insertSong(song: SongEntity): Long

    @Insert
    abstract suspend fun insertArtist(artist: ArtistEntity): Long

    @Insert
    abstract suspend fun insertAlbum(album: AlbumEntity): Long

    @Insert
    abstract suspend fun insertProducer(producer: ProducerEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertSongArtist(ref: SongArtistCrossRef)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertSongAlbum(ref: SongAlbumCrossRef)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertSongProducer(ref: SongProducerCrossRef)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertAlbumArtist(ref: AlbumArtistCrossRef)

    // --- Ediciones del usuario ---

    @Update
    abstract suspend fun updateSong(song: SongEntity)

    @Update
    abstract suspend fun updateArtist(artist: ArtistEntity)

    @Update
    abstract suspend fun updateAlbum(album: AlbumEntity)

    @Update
    abstract suspend fun updateProducer(producer: ProducerEntity)

    // --- Desenlazado (el editor rehace los enlaces de una canción o de un álbum desde cero) ---

    @Query("DELETE FROM song_artist WHERE songId = :songId")
    abstract suspend fun clearSongArtists(songId: Long)

    @Query("DELETE FROM song_album WHERE songId = :songId")
    abstract suspend fun clearSongAlbums(songId: Long)

    @Query("DELETE FROM song_producer WHERE songId = :songId")
    abstract suspend fun clearSongProducers(songId: Long)

    @Query("DELETE FROM album_artist WHERE albumId = :albumId")
    abstract suspend fun clearAlbumArtists(albumId: Long)

    // --- Borrado y poda de huérfanos ---

    @Query("DELETE FROM songs WHERE filePath IN (:paths)")
    abstract suspend fun deleteSongsByPath(paths: List<String>)

    @Query("DELETE FROM songs WHERE id = :songId")
    abstract suspend fun deleteSongById(songId: Long)

    /**
     * Borra una canción por elección del usuario (menú de 3 puntos) y poda lo que se quede
     * huérfano, igual que hace la fase de bajas de [reconcile].
     */
    @Transaction
    open suspend fun deleteSong(songId: Long) {
        deleteSongById(songId)
        pruneOrphanArtists()
        pruneOrphanAlbums()
        pruneOrphanProducers()
    }

    /**
     * Guarda el enlace del videoclip de una canción. Es un UPDATE de una sola columna (en vez de
     * reescribir la fila entera con [updateSong]) porque lo llama el iPod justo después de que el
     * usuario elija un vídeo en el buscador: allí no hay formulario abierto, así que reescribir la
     * fila completa obligaría a leerla antes y arriesgaría pisar una edición hecha mientras tanto.
     */
    @Query(
        """
        UPDATE songs SET videoUrl = :videoUrl, videoThumbnailName = :videoThumbnailName
        WHERE id = :songId
        """
    )
    abstract suspend fun setVideoUrl(
        songId: Long,
        videoUrl: String?,
        videoThumbnailName: String?
    )

    /**
     * Guarda la letra elegida en el buscador de lrclib.net, mismo motivo que [setVideoUrl]: lo
     * llama el iPod cuando se toca el recuadro de letra vacío, sin ningún formulario abierto de
     * por medio.
     */
    @Query("UPDATE songs SET lyrics = :lyrics WHERE id = :songId")
    abstract suspend fun setLyrics(songId: Long, lyrics: String?)

    /** Ver [com.untar.ultimusic.data.db.entities.SongEntity.lyricsSearchedAt]. */
    @Query("UPDATE songs SET lyricsSearchedAt = :searchedAt WHERE id = :songId")
    abstract suspend fun setLyricsSearchedAt(songId: Long, searchedAt: Long?)

    /** Guarda el idioma deducido de una letra guardada fuera del editor de metadatos, ver
     *  [com.untar.ultimusic.data.LibraryRepository.setLyrics]. */
    @Query("UPDATE songs SET language = :language WHERE id = :songId")
    abstract suspend fun setLanguage(songId: Long, language: String?)

    /**
     * Guarda el desplazamiento vídeo/audio, mismo motivo que [setVideoUrl]: lo llama el iPod al
     * soltar la regla de desplazamiento del modo vídeo (ver `ValueRuler.onReleased`), sin ningún
     * formulario abierto de por medio.
     */
    @Query("UPDATE songs SET videoOffsetMs = :offsetMs WHERE id = :songId")
    abstract suspend fun setVideoOffsetMs(songId: Long, offsetMs: Long)

    /** Todas las canciones con vídeo asignado, visibles (no ocultas por la lista gris): de ahí sale
     *  la lista de ids de vídeo que pedir a [com.untar.ultimusic.data.remote.YouTubeStatsApi] en el
     *  refresco diario de visitas (ver `LibraryRepository.refreshYouTubeStatsIfDue`). Una canción
     *  oculta no se enseña en ningún sitio, así que pedir sus visitas sería cuota tirada. */
    @Query("SELECT id, videoUrl FROM songs WHERE videoUrl IS NOT NULL AND hiddenByGreylist = 0 AND missingSince = 0")
    abstract suspend fun songsWithVideoUrl(): List<SongVideoRow>

    /** Guarda las visitas y el canal ya consultados a YouTube, mismo motivo que [setVideoUrl] para
     *  ser un UPDATE de dos columnas nada más: es un refresco en segundo plano sin formulario abierto
     *  de por medio, y reescribir la fila entera arriesgaría pisar una edición hecha mientras tanto. */
    @Query("UPDATE songs SET youtubeViewCount = :viewCount, youtubeChannelId = :channelId WHERE id = :songId")
    abstract suspend fun setYoutubeViewCount(songId: Long, viewCount: Long, channelId: String?)

    /** [setYoutubeViewCount] fila a fila, pero las [stats] de todo el refresco en una sola
     *  transacción: así no hay ventana intermedia en la que solo la mitad de las canciones tengan
     *  su dato actualizado si el proceso se interrumpe a medias. */
    @Transaction
    open suspend fun setYoutubeViewCounts(stats: Map<Long, Pair<Long, String?>>) {
        for ((songId, stat) in stats) setYoutubeViewCount(songId, stat.first, stat.second)
    }

    /**
     * Un canal candidato por cada combinación (artista, canal) que aparezca entre las canciones
     * donde ese artista es el PRINCIPAL (`x.position = 0`), con cuántas veces se repite. La usa
     * [com.untar.ultimusic.data.LibraryRepository.refreshYouTubeStatsIfDue] para hallar, en Kotlin, la
     * moda de cada artista (agrupando por `artistId` y quedándose con el `cnt` más alto); la moda no
     * se calcula aquí en SQL porque `GROUP BY` no puede quedarse con "la fila del máximo" sin un
     * subquery más caro que resolverlo en Kotlin. Un candidato con menos repeticiones que la moda NO
     * se usa como reserva si esta falla: suele ser una sola canción resubida a otro canal, y sus
     * suscriptores no son los del artista.
     */
    @Query(
        """
        SELECT x.artistId AS artistId, s.youtubeChannelId AS channelId, COUNT(*) AS cnt
        FROM song_artist x
        JOIN songs s ON s.id = x.songId
        WHERE x.position = 0 AND s.hiddenByGreylist = 0 AND s.missingSince = 0 AND s.youtubeChannelId IS NOT NULL
        GROUP BY x.artistId, s.youtubeChannelId
        """
    )
    abstract suspend fun artistChannelCandidates(): List<ArtistChannelCandidateRow>

    /** El/los artista(s) PRINCIPAL(es) de una canción (`position = 0`); en la práctica como mucho
     *  uno, pero se deja como lista para no asumir que la posición 0 nunca se repite. La usa
     *  [com.untar.ultimusic.data.LibraryRepository.refreshYouTubeStatsForSong] para saber a qué
     *  artista(s) recalcular la popularidad tras cambiar el vídeo de una canción suelta, sin esperar
     *  al refresco diario completo. */
    @Query("SELECT artistId FROM song_artist WHERE songId = :songId AND position = 0")
    abstract suspend fun principalArtistIds(songId: Long): List<Long>

    /** Guarda el canal ya resuelto (y sus suscriptores) de UN artista; [channelId]/[subscriberCount]
     *  van null cuando ninguno de sus candidatos ha resultado válido, para no dejar un dato
     *  desactualizado. */
    @Query(
        "UPDATE artists SET youtubeChannelId = :channelId, youtubeChannelSubscriberCount = :subscriberCount WHERE id = :artistId"
    )
    abstract suspend fun setArtistYoutubeChannel(artistId: Long, channelId: String?, subscriberCount: Long?)

    /** [setArtistYoutubeChannel] artista a artista, pero todo el refresco en una sola transacción,
     *  mismo motivo que [setYoutubeViewCounts]. */
    @Transaction
    open suspend fun setArtistYoutubeChannels(resolved: Map<Long, Pair<String, Long>?>) {
        for ((artistId, channel) in resolved) {
            setArtistYoutubeChannel(artistId, channel?.first, channel?.second)
        }
    }

    /** Reapunta una canción a su nueva ruta cuando el usuario ha movido el archivo (ver [reconcile]). */
    @Query("UPDATE songs SET filePath = :newPath WHERE filePath = :oldPath")
    abstract suspend fun updateSongPath(oldPath: String, newPath: String)

    // --- Reenlazado de imágenes huérfanas (ver LibraryRepository.relinkOrphanImages) ---

    @Query("SELECT id, title FROM songs WHERE imageName IS NULL")
    abstract suspend fun songsWithoutImage(): List<TitledRow>

    @Query("SELECT sa.songId AS ownerId, a.name AS name FROM song_artist sa JOIN artists a ON a.id = sa.artistId ORDER BY sa.songId, sa.position")
    abstract suspend fun songArtistNames(): List<OwnerNameRow>

    @Query("SELECT id, title FROM albums WHERE imageName IS NULL")
    abstract suspend fun albumsWithoutImage(): List<TitledRow>

    @Query("SELECT aa.albumId AS ownerId, a.name AS name FROM album_artist aa JOIN artists a ON a.id = aa.artistId ORDER BY aa.albumId, aa.position")
    abstract suspend fun albumArtistNames(): List<OwnerNameRow>

    /** Todos los nombres de imagen que ya tiene algún dueño (canción, álbum, artista o productor). */
    @Query("SELECT imageName FROM songs WHERE imageName IS NOT NULL UNION SELECT imageName FROM albums WHERE imageName IS NOT NULL UNION SELECT imageName FROM artists WHERE imageName IS NOT NULL")
    abstract suspend fun allUsedImageNames(): List<String>

    @Query("UPDATE songs SET imageName = :imageName WHERE id = :id AND imageName IS NULL")
    abstract suspend fun setSongImageIfEmpty(id: Long, imageName: String)

    @Query("UPDATE albums SET imageName = :imageName WHERE id = :id AND imageName IS NULL")
    abstract suspend fun setAlbumImageIfEmpty(id: Long, imageName: String)

    // --- Imágenes cuyo archivo ya no existe (ver LibraryRepository.repairMissingImages) ---

    /** Quita la imagen propia que apunte a uno de [names] en canciones, álbumes, artistas y
     *  productores: así la cadena de carátulas pasa sola a la siguiente opción. */
    @Transaction
    open suspend fun clearImageNames(names: List<String>) {
        if (names.isEmpty()) return
        names.chunked(500).forEach { chunk ->
            clearSongImageNames(chunk)
            clearAlbumImageNames(chunk)
            clearArtistImageNames(chunk)
            clearProducerImageNames(chunk)
        }
    }

    @Query("UPDATE songs SET imageName = NULL WHERE imageName IN (:names)")
    abstract suspend fun clearSongImageNames(names: List<String>)

    @Query("UPDATE albums SET imageName = NULL WHERE imageName IN (:names)")
    abstract suspend fun clearAlbumImageNames(names: List<String>)

    @Query("UPDATE artists SET imageName = NULL WHERE imageName IN (:names)")
    abstract suspend fun clearArtistImageNames(names: List<String>)

    @Query("UPDATE producers SET imageName = NULL WHERE imageName IN (:names)")
    abstract suspend fun clearProducerImageNames(names: List<String>)

    /** Canciones con miniatura de YouTube guardada, para comprobar si su archivo sigue ahí. */
    @Query("SELECT id, title, videoUrl, videoThumbnailName FROM songs WHERE videoThumbnailName IS NOT NULL")
    abstract suspend fun songsWithVideoThumbnail(): List<VideoThumbnailRow>

    @Query("UPDATE songs SET videoThumbnailName = :name WHERE id = :songId")
    abstract suspend fun setVideoThumbnailName(songId: Long, name: String?)

    /** Igual que [allUsedImageNames] pero incluyendo productores (ver [clearImageNames]). */
    @Query("SELECT imageName FROM songs WHERE imageName IS NOT NULL UNION SELECT imageName FROM albums WHERE imageName IS NOT NULL UNION SELECT imageName FROM artists WHERE imageName IS NOT NULL UNION SELECT imageName FROM producers WHERE imageName IS NOT NULL")
    abstract suspend fun allOwnImageNames(): List<String>

    // --- Canciones perdidas (ver [com.untar.ultimusic.data.db.entities.SongEntity.missingSince]) ---

    @Query("SELECT filePath FROM songs WHERE missingSince > 0")
    abstract suspend fun missingSongPaths(): List<String>

    /** Marca como perdidas las que aún no lo estaban (las ya perdidas conservan su fecha original). */
    @Query("UPDATE songs SET missingSince = :now WHERE missingSince = 0 AND filePath IN (:paths)")
    abstract suspend fun markSongsMissing(now: Long, paths: List<String>)

    @Query("UPDATE songs SET missingSince = 0 WHERE filePath = :path")
    abstract suspend fun clearSongMissing(path: String)

    /** Perdidas desde antes de [before]: ya pasó el plazo de gracia y se borran de verdad. */
    @Query("SELECT filePath FROM songs WHERE missingSince > 0 AND missingSince < :before")
    abstract suspend fun expiredMissingSongPaths(before: Long): List<String>

    /** Ver [com.untar.ultimusic.data.db.entities.SongEntity.size]. */
    @Query("UPDATE songs SET size = :size WHERE filePath = :path")
    abstract suspend fun updateSongSize(path: String, size: Long)

    // Un artista puede quedarse sin ninguna canción propia (song_artist) y aun así seguir siendo
    // el artista de un álbum entero (album_artist) — el caso típico es precisamente el álbum
    // recién editado en AlbumEditorViewModel.save: se enlaza el artista al álbum y, si esta poda
    // solo mirara song_artist, lo borraría ahí mismo (misma transacción) llevándose por delante,
    // por el CASCADE de AlbumArtistCrossRef, el enlace álbum↔artista que se acababa de crear.
    @Query(
        """
        DELETE FROM artists
        WHERE id NOT IN (SELECT artistId FROM song_artist)
          AND id NOT IN (SELECT artistId FROM album_artist)
        """
    )
    abstract suspend fun pruneOrphanArtists()

    @Query("DELETE FROM albums WHERE id NOT IN (SELECT albumId FROM song_album)")
    abstract suspend fun pruneOrphanAlbums()

    @Query("DELETE FROM producers WHERE id NOT IN (SELECT producerId FROM song_producer)")
    abstract suspend fun pruneOrphanProducers()

    // --- Fusión de álbumes duplicados (ver mergeDuplicateAlbums) ---

    /** [AlbumGroupRow.firstArtistId] sale de `album_artist` en la posición 0, el mismo criterio con
     * el que [reconcile] enlaza el primer artista al crear el álbum. */
    @Query(
        """
        SELECT a.id AS id, a.title AS tagTitle,
            (SELECT aa.artistId FROM album_artist aa
                WHERE aa.albumId = a.id ORDER BY aa.position LIMIT 1) AS firstArtistId
        FROM albums a
        """
    )
    abstract suspend fun albumGroupKeys(): List<AlbumGroupRow>

    /** Antes de fundir, el álbum que sobrevive ([keepId]) hereda el año/portada del duplicado
     * ([dupId]) SOLO si no tenía ya uno propio: nunca se pisa un valor que el usuario haya puesto. */
    @Query(
        """
        UPDATE albums
        SET year = COALESCE(year, (SELECT year FROM albums WHERE id = :dupId)),
            imageName = COALESCE(imageName, (SELECT imageName FROM albums WHERE id = :dupId))
        WHERE id = :keepId
        """
    )
    abstract suspend fun fillAlbumGaps(keepId: Long, dupId: Long)

    /** Reapunta las filas de `song_album` del duplicado al álbum que sobrevive. `OR IGNORE` +
     * [deleteSongAlbumLinksOf] por el mismo motivo que [moveAlbumArtistLinksTo]: si una canción ya
     * estaba enlazada a los DOS álbumes a la vez (no debería, pero por si acaso), reapuntar su fila
     * de [dupId] chocaría con la clave primaria compuesta `(songId, albumId)` que ya tiene para
     * [keepId]. */
    @Query("UPDATE OR IGNORE song_album SET albumId = :keepId WHERE albumId = :dupId")
    abstract suspend fun moveSongAlbumLinksTo(keepId: Long, dupId: Long)

    @Query("DELETE FROM song_album WHERE albumId = :dupId")
    abstract suspend fun deleteSongAlbumLinksOf(dupId: Long)

    @Query("UPDATE OR IGNORE album_artist SET albumId = :keepId WHERE albumId = :dupId")
    abstract suspend fun moveAlbumArtistLinksTo(keepId: Long, dupId: Long)

    @Query("DELETE FROM album_artist WHERE albumId = :dupId")
    abstract suspend fun deleteAlbumArtistLinksOf(dupId: Long)

    /** Gemelas de las dos de arriba pero reapuntando por el lado del ARTISTA en vez del álbum -las
     *  usa [renameArtist] al fundir dos artistas en uno: aquí `keepId`/`dupId` son ids de ARTISTA, la
     *  columna que cambia es `artistId`, no `albumId`/`songId`. `OR IGNORE` + limpieza por el mismo
     *  motivo que las de álbum: ni una canción ni un álbum pueden llevar el mismo artista enlazado
     *  dos veces (claves primarias compuestas `(songId, artistId)`/`(albumId, artistId)`). */
    @Query("UPDATE OR IGNORE song_artist SET artistId = :keepId WHERE artistId = :dupId")
    abstract suspend fun moveSongArtistLinksTo(keepId: Long, dupId: Long)

    @Query("DELETE FROM song_artist WHERE artistId = :dupId")
    abstract suspend fun deleteSongArtistLinksOf(dupId: Long)

    @Query("UPDATE OR IGNORE album_artist SET artistId = :keepId WHERE artistId = :dupId")
    abstract suspend fun moveArtistAlbumLinksTo(keepId: Long, dupId: Long)

    @Query("DELETE FROM album_artist WHERE artistId = :dupId")
    abstract suspend fun deleteArtistAlbumLinksOf(dupId: Long)

    @Query("DELETE FROM albums WHERE id = :id")
    abstract suspend fun deleteAlbumById(id: Long)

    // --- Reconciliación ---

    /**
     * Concilia un escaneo con lo persistido. Debe recibir el resultado del escaneo ya hecho
     * (el escaneo es lento y va fuera de la transacción); aquí solo se toca la base de datos.
     *
     * Se hace en fases, y el orden importa:
     *
     *  1. Se separan las rutas que han DESAPARECIDO del disco de las que han APARECIDO.
     *  2. Se emparejan por nombre de archivo: una ruta que desaparece y otra que aparece con el
     *     mismo nombre es, casi con total seguridad, el mismo archivo MOVIDO de carpeta.
     *  3. Lo que sigue sin emparejar se prueba por TAMAÑO exacto en bytes: si el archivo se ha movido
     *     Y renombrado a la vez, ni la ruta ni el nombre sirven de ancla, pero su tamaño no cambia
     *     por eso. Es la mejor pista (casi única, y sale gratis del listado de carpetas). Solo se
     *     empareja si es único a ambos lados (una baja y un alta, ni más ni menos) y conocido
     *     (`size > 0`): con ambigüedad no se adivina, se deja caer al paso siguiente.
     *  4. Lo que sigue sin emparejar se prueba por DURACIÓN exacta (ms), con la misma exigencia de
     *     unicidad a ambos lados. Cubre lo catalogado antes de v32 (tamaño aún desconocido) y los
     *     archivos cuyo tamaño cambió porque otra app los reetiquetó. La duración no cambia por
     *     mover o renombrar (a diferencia del título, que el editor puede haber sobrescrito).
     *  5. Lo que queda sin emparejar por ninguna vía sí son altas y bajas de verdad: se insertan y
     *     se borran.
     *
     * Aparte, antes de nada, se rellena/actualiza `songs.size` de lo ya catalogado con el tamaño que
     * dio el listado de carpetas ([currentSizes]): sin releer ningún archivo.
     *
     * En cualquiera de los emparejamientos (2, 3 o 4) solo se reapunta el `filePath` de la fila
     * ([updateSongPath]), y así la canción conserva su id, sus ediciones del editor de metadatos, su
     * carátula importada y sus enlaces con artistas, álbumes y productores. Si en vez de esto se
     * borrara y se volviera a insertar, mover o renombrar un archivo equivaldría a perder todo lo
     * que el usuario hubiera puesto.
     *
     * El emparejamiento por nombre (fase 2) asume que no hay dos archivos con el mismo nombre en
     * carpetas distintas, que es la misma suposición que ya hacen las listas (ver
     * `PlaylistRepository`). El de tamaño y el de duración (fases 3 y 4) no dependen de esa
     * suposición, pero exigen unicidad para no reapuntar dos canciones distintas entre sí por casualidad.
     *
     * @param newSongs Etiquetas de los archivos que [com.untar.ultimusic.data.scan.MusicScanner.scan]
     * encontró SIN catalogar todavía (nuevos o movidos/renombrados). No incluye los ya conocidos:
     * para esos no hace falta releer nada, ver esa misma función.
     * @param currentPaths Rutas de TODOS los archivos de audio que hay ahora mismo en disco, estén
     * catalogados o no. Sin esto no se podría saber qué canciones ya catalogadas han desaparecido,
     * porque [newSongs] no incluye las que no han cambiado.
     * @param currentSizes Tamaño en bytes de esos mismos archivos (ver
     * [com.untar.ultimusic.data.scan.MusicScanner.ScanResult.currentSizes]).
     */
    @Transaction
    open suspend fun reconcile(
        newSongs: List<ScannedSong>,
        currentPaths: Set<String>,
        currentSizes: Map<String, Long> = emptyMap(),
        unreadablePrefixes: List<String> = emptyList()
    ) {
        val existingInfo = allSongPathsAndDurations()
        val existing = existingInfo.mapTo(HashSet(existingInfo.size)) { it.filePath }

        // Relleno del tamaño de lo ya catalogado (todo lo anterior a v32 lo tiene a 0) y puesta al
        // día si el archivo cambió de tamaño (otra app lo reetiquetó). Solo UPDATE de las filas que
        // difieren, así que tras la primera vez no cuesta nada.
        for (row in existingInfo) {
            val actual = currentSizes[row.filePath] ?: continue
            if (actual != row.size) updateSongSize(row.filePath, actual)
        }

        // Carpetas actualmente fuera de la lista gris: lo que caiga bajo alguna de ellas entra o se
        // reapunta ya oculto, para no colarse visible hasta que se desactive el switch.
        // `var`: [migrateMovedGreylistFolders] puede reescribirlas si una carpeta gris se ha movido.
        var excludedPrefixes = excludedGreylistFolderPaths().map { "$it/" }
        // Sin distinguir mayúsculas: la carpeta real puede llamarse "music" y la lista gris haberla
        // guardado como "Music" (el sistema de archivos de Android no las distingue en la práctica).
        fun isHidden(path: String) = excludedPrefixes.any { path.startsWith(it, ignoreCase = true) }

        // Fase 1: bajas y altas candidatas. El filtro `!in existing` sobre newSongs es la misma
        // comprobación que ya hizo el escaneo contra sus rutas conocidas: se repite aquí, barata
        // (sin releer ningún archivo), por si la BD cambió entre que el escaneo cogió su foto de
        // rutas conocidas y esta reconciliación —así esta función sigue siendo correcta por sí sola
        // pase lo que pase entre medias.
        //
        // Una fila con ruta ABSOLUTA (empieza por "/") es una canción catalogada ANTES de la
        // migración a Storage Access Framework y todavía sin re-enlazar (ver `MIGRATION_29_30` y
        // `LibraryRepository.hasUnlinkedLegacySongs`): su ruta nunca puede coincidir con un docPath
        // de [currentPaths] aunque el archivo siga ahí mismo, sin más motivo que no vivir bajo una
        // carpeta concedida TODAVÍA (el usuario puede conceder `UltiMusic` primero y Download/Music
        // más tarde, o directamente saltarse ese paso). SIGUE entrando en `gone`, a propósito: así
        // las fases 2-4 de más abajo (emparejar por nombre/tamaño/duración) pueden reemparejarla con el
        // archivo real en cuanto el escaneo lo encuentre con su docPath nuevo, conservando su id,
        // ediciones y carátula -justo lo que las evita duplicarse-. Lo único que no puede pasarle es
        // acabar borrada si no encuentra pareja (ver la fase 5 bis, más abajo): tratarla como una
        // baja de verdad en ESE punto sí la borraría de la fonoteca sin que el archivo haya
        // desaparecido, así que ahí se excluye explícitamente y sigue "perdida" hasta que algo la
        // re-enlace (relinkAfterGrant, o esta misma función la próxima vez que su carpeta esté
        // concedida), pero nunca se borra por esto.
        val gone = existingInfo.filter { it.filePath !in currentPaths }
        val appeared = newSongs.filter { it.filePath !in existing }

        // Fase 2: las que casan por nombre de archivo son movimientos, no altas/bajas.
        // El valor del índice es una lista porque, aunque no debería, puede haber nombres repetidos:
        // se van consumiendo de uno en uno para no reapuntar dos canciones a la misma ruta.
        val goneByName = gone.groupByTo(HashMap()) { it.filePath.substringAfterLast('/') }
        val moved = HashSet<String>(gone.size)
        val afterNamePass = ArrayList<ScannedSong>(appeared.size)

        // Reapunta la fila de [match] al archivo recién encontrado [s] (común a las tres fases de
        // emparejamiento).
        val relinkedPairs = ArrayList<Pair<String, String>>()   // (ruta vieja, ruta nueva)
        suspend fun relink(match: SongPathDurationRow, s: ScannedSong) {
            updateSongPath(match.filePath, s.filePath)
            relinkedPairs.add(match.filePath to s.filePath)
            // Si estaba marcada como perdida, vuelve a estar en su sitio con todo lo que tenía.
            clearSongMissing(s.filePath)
            // La visibilidad (lista gris) se recalcula DESPUÉS de las tres fases, cuando ya se sabe
            // si una carpeta gris entera se ha movido (ver [migrateMovedGreylistFolders]).
            // El tamaño del archivo nuevo es el vigente (puede ser 0 = desconocido: se deja el que había).
            if (s.size > 0L) updateSongSize(s.filePath, s.size)
            moved.add(match.filePath)
        }

        for (s in appeared) {
            val match = goneByName[s.filePath.substringAfterLast('/')]?.removeFirstOrNull()
            if (match != null) {
                relink(match, s)
            } else {
                afterNamePass.add(s)
            }
        }

        // Fase 3: lo que no casó por nombre se prueba por TAMAÑO exacto, pero solo si es conocido
        // (> 0) y único a ambos lados entre lo que sigue sin emparejar (no confundir con
        // "gone"/"appeared" enteros, que ya han perdido lo que la fase 2 haya casado).
        val goneAfterName = gone.filter { it.filePath !in moved }
        val goneBySize = goneAfterName.filter { it.size > 0L }.groupBy { it.size }
        val appearedSizeCounts = afterNamePass.filter { it.size > 0L }.groupingBy { it.size }.eachCount()
        val afterSizePass = ArrayList<ScannedSong>(afterNamePass.size)

        for (s in afterNamePass) {
            val match = if (s.size > 0L && appearedSizeCounts[s.size] == 1) {
                goneBySize[s.size]?.singleOrNull()
            } else {
                null
            }
            if (match != null) {
                relink(match, s)
            } else {
                afterSizePass.add(s)
            }
        }

        // Fase 4: lo que sigue sin casar se prueba por duración exacta, con la misma exigencia de
        // unicidad a ambos lados. Es la red de seguridad para lo catalogado antes de v32 (tamaño
        // aún a 0) y para archivos cuyo tamaño cambió porque otra app los reetiquetó.
        val goneRemaining = gone.filter { it.filePath !in moved }
        val goneDurationCounts = goneRemaining.groupingBy { it.duration }.eachCount()
        val appearedDurationCounts = afterSizePass.groupingBy { it.duration }.eachCount()
        val goneByDuration = goneRemaining.associateBy { it.duration }
        val inserted = ArrayList<ScannedSong>(afterSizePass.size)

        for (s in afterSizePass) {
            val isUnique = goneDurationCounts[s.duration] == 1 && appearedDurationCounts[s.duration] == 1
            val match = if (isUnique) goneByDuration[s.duration] else null
            if (match != null) {
                relink(match, s)
            } else {
                inserted.add(s)
            }
        }

        // Visibilidad de lo reenlazado, con la lista gris ya puesta al día: si la carpeta gris se
        // movió entera, sus canciones siguen ocultas en la ruta nueva; si un archivo se movió suelto
        // fuera de una carpeta gris (o dentro de una), su visibilidad cambia con él.
        if (relinkedPairs.isNotEmpty()) {
            if (migrateMovedGreylistFolders(relinkedPairs, existingInfo.map { it.filePath }, currentPaths)) {
                excludedPrefixes = excludedGreylistFolderPaths().map { "$it/" }
            }
            for ((_, newPath) in relinkedPairs) setSongHidden(newPath, isHidden(newPath))
        }

        // Fase 5: altas reales.
        // Cachés de la fase: un artista/álbum/productor aparece en muchas canciones (todas las de un
        // álbum comparten álbum y casi siempre artista), y sin esto cada alta repetía las mismas
        // consultas `findXByTag`. Las claves replican exactamente la comparación de esas consultas
        // (igualdad estricta de etiqueta), y es seguro cachear porque dentro de esta transacción
        // nada borra filas hasta la fase 5 (bis).
        val artistCache = HashMap<String, Long>()
        val producerCache = HashMap<String, Long>()
        val albumCache = HashMap<Pair<String, String>, Long>()
        for (s in inserted) {
            // El álbum se resuelve ANTES de insertar la canción: hace falta su id para enlazarlo en
            // `song_album` en cuanto se conozca el id de la canción, un par de líneas más abajo. Sin
            // etiqueta de álbum no hay fila de álbum, en vez de agrupar todo lo suelto bajo un "Álbum
            // desconocido" común.
            val albumTitle = s.album
            val albumId = if (albumTitle != null) {
                val albumArtistNames = splitTagNames(s.albumArtist ?: s.artist)
                // La clave de emparejamiento es el PRIMER artista, no la etiqueta completa: así una
                // colaboración ("Ado" en una pista, "Ado, XYZ" en otra del mismo álbum) cae en el
                // mismo álbum en vez de crear uno nuevo por cada combinación de colaboradores. Mismo
                // criterio que ya usaba resolveAlbum para los álbumes creados desde el editor.
                val albumArtistTag = albumArtistNames.firstOrNull() ?: ""
                val albumKey = albumTitle to albumArtistTag
                albumCache[albumKey] ?: run {
                    val albumArtistIds = albumArtistNames.map { getOrCreateArtist(it, artistCache) }
                    getOrCreateAlbum(albumTitle, albumArtistTag, s.year, s.genres, albumArtistIds)
                }.also { albumCache[albumKey] = it }
            } else {
                null
            }

            val songId = insertSong(s.toEntity(hidden = isHidden(s.filePath)))
            // El escaneo de una etiqueta solo puede dar UN álbum por canción (es lo que trae la
            // etiqueta ID3/similar): la posición 0 la deja como "álbum principal" (ver
            // [com.untar.ultimusic.model.Song.album]); álbumes adicionales solo se añaden a mano
            // desde el editor de metadatos (ver [saveSongEdits]).
            if (albumId != null) {
                insertSongAlbum(
                    SongAlbumCrossRef(
                        songId = songId, albumId = albumId,
                        trackNumber = s.trackNumber, discNumber = s.discNumber, position = 0
                    )
                )
            }

            // La etiqueta puede traer varios artistas separados por comas ("A, B"): se tratan como
            // varias personas, igual que hace el editor de metadatos manual (ver
            // EditText.splitValues en MetadataEditorDialogFragment), no como una sola con nombre
            // compuesto. Igual que el productor (ver más abajo), si la etiqueta no trae artista no
            // se inventa uno: la canción se queda sin artista.
            val artistIds = splitTagNames(s.artist).map { getOrCreateArtist(it, artistCache) }
            for ((position, artistId) in artistIds.withIndex()) {
                insertSongArtist(SongArtistCrossRef(songId = songId, artistId = artistId, position = position))
            }

            // El productor solo se enlaza si la etiqueta traía uno: no inventamos un "Productor
            // desconocido" que llenaría la pestaña de ruido. Mismo tratamiento de comas que el
            // artista.
            for ((position, producerName) in splitTagNames(s.producer).withIndex()) {
                val producerId = getOrCreateProducer(producerName, producerCache)
                insertSongProducer(SongProducerCrossRef(songId = songId, producerId = producerId, position = position))
            }
        }

        // Fase 5 (bis): bajas reales, es decir, las que han desaparecido sin reaparecer con otro
        // nombre, otra carpeta, o ambos. Una fila legacy sin reemparejar (ver el comentario de
        // `gone` más arriba) NUNCA se borra aquí: solo significa que su carpeta todavía no está
        // concedida, no que el archivo haya desaparecido de verdad.
        //
        // NUNCA se borra en el acto (ya no): una canción que desaparece, p. ej. porque se movió a
        // una carpeta que todavía no se ha concedido, se MARCA como perdida y se oculta, con su
        // imagen, etiquetas y ediciones intactas. Si el archivo reaparece (con su ruta, o con otro
        // nombre/carpeta: las fases 2-4 de arriba también consideran las ya perdidas), recupera todo.
        // Solo se borra de verdad pasado [SongEntity.MISSING_GRACE_MS].
        val now = System.currentTimeMillis()
        //
        // Las filas que cuelgan de una raíz ILEGIBLE ahora mismo ([unreadablePrefixes]) ni se marcan
        // ni se borran: que su carpeta no se pueda leer no significa que el archivo no esté. Sí han
        // podido reenlazarse arriba si apareció en una carpeta legible.
        fun isUnderUnreadable(path: String) = unreadablePrefixes.any {
            it.isEmpty() || path.equals(it, ignoreCase = true) || path.startsWith("$it/", ignoreCase = true)
        }
        val removed = gone.mapNotNull {
            it.filePath.takeIf { path -> path !in moved && !path.startsWith("/") && !isUnderUnreadable(path) }
        }
        for (chunk in removed.chunked(500)) markSongsMissing(now, chunk)

        // El archivo ha vuelto a su ruta de siempre: deja de estar perdida.
        for (path in missingSongPaths()) if (path in currentPaths) clearSongMissing(path)

        val expired = expiredMissingSongPaths(now - SongEntity.MISSING_GRACE_MS)
            .filterNot { isUnderUnreadable(it) }
        if (expired.isNotEmpty()) {
            for (chunk in expired.chunked(500)) deleteSongsByPath(chunk)
            pruneOrphanArtists()
            pruneOrphanAlbums()
            pruneOrphanProducers()
        }

        // Fase 6: fusiona álbumes duplicados. Se ejecuta siempre, no solo cuando ha habido altas o
        // bajas, porque también limpia duplicados que ya existieran de antes de este cambio.
        mergeDuplicateAlbums()

        // Fase 7: reaplica la lista gris a TODO lo catalogado, no solo a lo que entra o se mueve en
        // este escaneo. Sin esto, una BD restaurada cuyas filas ya estaban visibles (o cuya carpeta
        // gris se guardó con otra capitalización: "Music" vs "music") nunca se corregía sola.
        for (folder in excludedGreylistFolderPaths()) setSongsHiddenUnderFolder(folder, hidden = true)
    }

    /**
     * Si una carpeta de la lista gris se ha MOVIDO entera, hace que su fila siga a la carpeta nueva
     * (conservando el switch): sin esto, las canciones reenlazadas a la ruta nueva dejaban de colgar
     * de la carpeta gris y reaparecían, y la fila quedaba apuntando a una carpeta que ya no existe.
     *
     * Una carpeta gris F se considera movida a N solo si: al menos 2 canciones catalogadas colgaban
     * de ella, [moved] reenlazó al menos el 80% de ellas, TODAS a rutas que conservan su subruta
     * relativa bajo la misma N, y ninguna fila de F sigue existiendo en F. Así un archivo suelto
     * movido fuera de una carpeta gris NO arrastra a la carpeta (ese caso sí desoculta la canción).
     *
     * @param moved pares (ruta vieja, ruta nueva) de las filas reenlazadas por [reconcile].
     * @param existingPaths rutas de todas las filas catalogadas antes de este escaneo.
     * @param currentPaths archivos que hay ahora mismo en las carpetas legibles.
     * @return true si cambió alguna fila de la lista gris.
     */
    private suspend fun migrateMovedGreylistFolders(
        moved: List<Pair<String, String>>,
        existingPaths: List<String>,
        currentPaths: Set<String>
    ): Boolean {
        var changed = false
        val folders = allGreylistFolders()
        for (folder in folders) {
            val prefix = "${folder.path}/"
            val rowsUnder = existingPaths.filter { it.startsWith(prefix, ignoreCase = true) }
            if (rowsUnder.size < 2 || rowsUnder.any { it in currentPaths }) continue
            val pairsUnder = moved.filter { (old, _) -> old.startsWith(prefix, ignoreCase = true) }
            if (pairsUnder.size * 5 < rowsUnder.size * 4) continue

            val newFolders = pairsUnder.map { (old, new) ->
                val rel = old.substring(prefix.length)
                if (new.endsWith("/$rel", ignoreCase = true)) new.dropLast(rel.length + 1) else null
            }.distinct()
            val target = newFolders.singleOrNull() ?: continue
            if (target.isEmpty() || target.equals(folder.path, ignoreCase = true)) continue

            val existing = folders.firstOrNull { it.path.equals(target, ignoreCase = true) }
            deleteGreylistFolder(folder.path)
            insertGreylistFolder(
                GreylistFolderEntity(
                    path = existing?.path ?: target,
                    excluded = folder.excluded || existing?.excluded == true
                )
            )
            changed = true
        }
        return changed
    }

    /**
     * Fusiona álbumes duplicados: misma [tagTitle][AlbumEntity.tagTitle] y mismo PRIMER artista
     * enlazado (posición 0 en `album_artist`). Puede haber más de una fila para lo que en realidad
     * es un solo álbum si distintas pistas traían una etiqueta de artista distinta (una
     * colaboración: "Ado" en una pista, "Ado, XYZ" en otra) — [reconcile] ya evita crear duplicados
     * nuevos por este motivo, pero esto limpia los que hubiera de antes.
     *
     * Sobrevive el de menor id (el más antiguo); el resto se funde en él: sus canciones y artistas
     * se repuntan, su año/portada rellenan los huecos del que sobrevive si este no los tenía, y la
     * fila duplicada se borra.
     */
    private suspend fun mergeDuplicateAlbums() {
        val groups = albumGroupKeys()
            .filter { it.firstArtistId != null }
            .groupBy { it.tagTitle to it.firstArtistId }
        for (rows in groups.values) {
            if (rows.size < 2) continue
            val ids = rows.map { it.id }.sorted()
            val keepId = ids.first()
            for (dupId in ids.drop(1)) {
                fillAlbumGaps(keepId, dupId)
                moveSongAlbumLinks(keepId, dupId)
                moveAlbumArtistLinks(keepId, dupId)
                deleteAlbumById(dupId)
            }
        }
    }

    /** `UPDATE OR IGNORE` + limpieza: si un artista ya estaba enlazado a [keepId] Y a [dupId] a la
     * vez (no debería pasar, pero por si acaso), el repunte se ignora para no romper la clave
     * primaria, y el resto se descarta al borrar lo que quede en [dupId]. */
    private suspend fun moveAlbumArtistLinks(keepId: Long, dupId: Long) {
        moveAlbumArtistLinksTo(keepId, dupId)
        deleteAlbumArtistLinksOf(dupId)
    }

    /** Gemela de [moveAlbumArtistLinks] pero para `song_album`: mismo patrón `UPDATE OR IGNORE` +
     * limpieza de lo que no se haya podido reapuntar. */
    private suspend fun moveSongAlbumLinks(keepId: Long, dupId: Long) {
        moveSongAlbumLinksTo(keepId, dupId)
        deleteSongAlbumLinksOf(dupId)
    }

    // --- Edición desde el editor de metadatos ---

    /**
     * Guarda de una vez todo lo que el editor puede tocar de una canción. Va en una sola
     * [Transaction] para que no exista un instante intermedio en el que la canción se haya quedado
     * sin artistas o sin álbumes (la UI observa la base de datos y lo pintaría).
     *
     * Los nombres de [artistNames]/[albums]/[producerNames] REENLAZAN la canción: se busca la
     * entidad con ese nombre visible y, si no existe, se crea. Nunca se renombra un
     * artista/álbum/productor existente, porque eso afectaría a todas las demás canciones que
     * cuelgan de él.
     *
     * [albums] REEMPLAZA por completo los álbumes de la canción (igual que [artistNames]/
     * [producerNames] con los suyos), en el orden en que llega (posición 0 = álbum principal, ver
     * [com.untar.ultimusic.model.Song.album]): una lista vacía desengancha la canción de cualquier
     * álbum. A diferencia de artista/productor, aquí cada entrada trae también su propia posición
     * ([AlbumEdit.trackNumber]/[AlbumEdit.discNumber]), porque una misma canción puede ser la pista
     * 5 de un álbum y la 12 de otro.
     */
    @Transaction
    open suspend fun saveSongEdits(
        song: SongEntity,
        artistNames: List<String>,
        albums: List<AlbumEdit>,
        producerNames: List<String>
    ) {
        clearSongArtists(song.id)
        val artistIds = artistNames.map { resolveArtist(it) }
        for ((position, artistId) in artistIds.withIndex()) {
            insertSongArtist(SongArtistCrossRef(songId = song.id, artistId = artistId, position = position))
        }

        updateSong(song)

        // El "artista del álbum" con el que se crearía un álbum nuevo es el primero de la canción;
        // si la canción se ha quedado sin artista, el álbum se crea sin artista también. Se reutiliza
        // para CADA álbum de la lista, igual que antes se usaba para el único que había.
        val albumArtistName = artistNames.firstOrNull() ?: ""
        val albumArtistId = artistIds.firstOrNull()
        clearSongAlbums(song.id)
        for ((position, albumEdit) in albums.withIndex()) {
            val albumId = resolveAlbum(albumEdit.title, albumArtistName, albumArtistId)
            insertSongAlbum(
                SongAlbumCrossRef(
                    songId = song.id, albumId = albumId,
                    trackNumber = albumEdit.trackNumber, discNumber = albumEdit.discNumber,
                    position = position
                )
            )
        }

        // Ni artista, ni álbum ni productor tienen valor por defecto: si el usuario vacía el campo,
        // la canción se queda sin ninguno (y el que se quede huérfano desaparece de su pestaña).
        clearSongProducers(song.id)
        for ((position, name) in producerNames.withIndex()) {
            insertSongProducer(
                SongProducerCrossRef(songId = song.id, producerId = resolveProducer(name), position = position)
            )
        }

        // Un artista, álbum o productor del que ya no cuelga ninguna canción deja de tener sentido.
        pruneOrphanArtists()
        pruneOrphanAlbums()
        pruneOrphanProducers()
        mergeDuplicateAlbums()
    }

    /**
     * Gemela de [saveSongEdits] pero para el editor de metadatos de ÁLBUM (ver
     * [com.untar.ultimusic.ui.editor.AlbumEditorDialogFragment]): guarda la fila del álbum entera
     * (título, año, géneros, portada) y reenlaza sus artistas desde cero, igual que se reenlazan los
     * de una canción. No toca ninguna canción: solo la ficha del álbum en sí.
     */
    @Transaction
    open suspend fun saveAlbumEdits(album: AlbumEntity, artistNames: List<String>) {
        updateAlbum(album)

        clearAlbumArtists(album.id)
        for ((position, name) in artistNames.withIndex()) {
            insertAlbumArtist(
                AlbumArtistCrossRef(albumId = album.id, artistId = resolveArtist(name), position = position)
            )
        }

        // Un artista del que ya no cuelga ninguna canción deja de tener sentido (igual que tras
        // editar una canción); quitarlo de un álbum no borra sus canciones, así que en la práctica
        // esto rara vez borra nada, pero es la misma red de seguridad que usa saveSongEdits.
        pruneOrphanArtists()
        mergeDuplicateAlbums()
    }

    /**
     * Renombra el artista [id] de golpe para TODA la app (ver
     * [com.untar.ultimusic.ui.library.DetailViewModel.renameArtist]): cambia
     * [ArtistEntity.name] directamente, no el de cada canción suelta, porque ya es una fila propia
     * de Room de la que cuelgan todas sus canciones/álbumes (a diferencia de un género, que no tiene
     * tabla propia, ver [renameGenre]).
     *
     * Si YA existía otro artista con ese nombre visible (mismo criterio que [resolveArtist]), en vez
     * de dejar dos filas duplicadas se funden en una: sobrevive el que ya tenía el nombre, sus
     * canciones/álbumes se repuntan (mismo patrón `UPDATE OR IGNORE` + limpieza que
     * [mergeDuplicateAlbums]) y el renombrado desaparece solo vía [pruneOrphanArtists].
     *
     * Devuelve el id del artista que sobrevive (el mismo [id] en un renombrado normal, el del
     * existente si ha fundido dos en uno): [com.untar.ultimusic.ui.library.DetailViewModel.renameArtist]
     * lo necesita para poder seguir mirando al artista correcto si `id` ha dejado de existir.
     */
    @Transaction
    open suspend fun renameArtist(id: Long, newName: String): Long {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return id
        val current = findArtistById(id) ?: return id
        if (trimmed == current.name) return id
        val existing = findArtistByName(trimmed)
        if (existing != null && existing.id != id) {
            moveSongArtistLinksTo(existing.id, id)
            deleteSongArtistLinksOf(id)
            moveArtistAlbumLinksTo(existing.id, id)
            deleteArtistAlbumLinksOf(id)
            pruneOrphanArtists()
            return existing.id
        }
        updateArtist(current.copy(name = trimmed))
        return id
    }

    /**
     * Renombra el género [oldName] de golpe para TODA la app (ver
     * [com.untar.ultimusic.ui.collection.CollectionDetailViewModel.renameGenre]). A diferencia de un
     * artista ([renameArtist]), un género no es una fila propia de Room: vive serializado dentro de
     * [SongEntity.genres] (ver [Converters]), así que aquí no hay una sola fila que actualizar, sino
     * que hay que recorrer cada canción que lo lleve y reescribir su lista. `distinct()` evita dejar
     * el nombre nuevo duplicado si una canción ya llevaba los dos géneros a la vez (p. ej. renombrar
     * "Rock" a un "Pop" que esa canción ya tenía).
     */
    @Transaction
    open suspend fun renameGenre(oldName: String, newName: String) {
        val trimmed = newName.trim()
        if (trimmed.isEmpty() || trimmed == oldName) return
        for (song in allSongEntities()) {
            if (oldName !in song.genres) continue
            val genres = song.genres.map { if (it == oldName) trimmed else it }.distinct()
            updateSong(song.copy(genres = genres))
        }
        // Los álbumes también llevan sus propios géneros (editor de álbum), y son los que deciden
        // en qué ficha de género sale su tarjeta: sin esto, renombrar el género dejaría su carrusel
        // de álbumes vacío.
        for (album in allAlbumEntities()) {
            if (oldName !in album.genres) continue
            val genres = album.genres.map { if (it == oldName) trimmed else it }.distinct()
            updateAlbum(album.copy(genres = genres))
        }
    }

    @Query("SELECT * FROM albums")
    abstract suspend fun allAlbumEntities(): List<AlbumEntity>

    /** Busca el artista por su nombre visible, luego por el de etiqueta; si no existe, lo crea. */
    private suspend fun resolveArtist(name: String): Long {
        findArtistByName(name)?.let { return it.id }
        findArtistByTag(name)?.let { return it.id }
        return insertArtist(ArtistEntity(name = name, tagName = name, imageName = null))
    }

    /** Ídem para el productor. */
    private suspend fun resolveProducer(name: String): Long {
        findProducerByName(name)?.let { return it.id }
        findProducerByTag(name)?.let { return it.id }
        return insertProducer(ProducerEntity(name = name, tagName = name, imageName = null))
    }

    /**
     * Ídem para el álbum. Al crearlo se enlaza con el artista principal de la canción, si tiene
     * ([artistId] es null cuando la canción se ha quedado sin artista: el álbum se crea sin
     * ninguno, igual que un productor sin nombre no se enlaza a nada).
     */
    private suspend fun resolveAlbum(title: String, albumArtist: String, artistId: Long?): Long {
        findAlbumByTitle(title)?.let { return it.id }
        findAlbumByTag(title, albumArtist)?.let { return it.id }
        val albumId = insertAlbum(
            AlbumEntity(
                title = title,
                tagTitle = title,
                tagAlbumArtist = albumArtist,
                year = null,
                genres = emptyList(),
                imageName = null
            )
        )
        if (artistId != null) {
            insertAlbumArtist(AlbumArtistCrossRef(albumId = albumId, artistId = artistId))
        }
        return albumId
    }

    private suspend fun getOrCreateArtist(tagName: String, cache: MutableMap<String, Long>): Long =
        cache.getOrPut(tagName) {
            findArtistByTag(tagName)?.id
                ?: insertArtist(ArtistEntity(name = tagName, tagName = tagName, imageName = null))
        }

    private suspend fun getOrCreateProducer(tagName: String, cache: MutableMap<String, Long>): Long =
        cache.getOrPut(tagName) {
            findProducerByTag(tagName)?.id
                ?: insertProducer(ProducerEntity(name = tagName, tagName = tagName, imageName = null))
        }

    private suspend fun getOrCreateAlbum(
        tagTitle: String,
        tagAlbumArtist: String,
        year: Int?,
        genres: List<String>,
        artistIds: List<Long>
    ): Long {
        findAlbumByTag(tagTitle, tagAlbumArtist)?.let { return it.id }
        val albumId = insertAlbum(
            AlbumEntity(
                title = tagTitle,
                tagTitle = tagTitle,
                tagAlbumArtist = tagAlbumArtist,
                year = year,
                genres = genres,
                imageName = null
            )
        )
        for ((position, artistId) in artistIds.withIndex()) {
            insertAlbumArtist(AlbumArtistCrossRef(albumId = albumId, artistId = artistId, position = position))
        }
        return albumId
    }
}

/**
 * Parte una etiqueta multivalor (nombres separados por comas) igual que hace el editor de
 * metadatos manual (ver `EditText.splitValues` en `MetadataEditorDialogFragment`): así un artista
 * o productor con varios colaboradores en la etiqueta original ("A, B") se enlaza como dos
 * personas, no como una sola con nombre compuesto.
 */

private fun splitTagNames(raw: String?): List<String> =
    raw?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()

/**
 * Un álbum a enlazar desde el editor de metadatos de canción (ver [LibraryDao.saveSongEdits]):
 * título más la posición ([trackNumber]/[discNumber]) que ocupa la canción DENTRO de él, ya que con
 * la relación N:M (ver [com.untar.ultimusic.data.db.entities.SongAlbumCrossRef]) esa posición es
 * del enlace, no de la canción.
 */
data class AlbumEdit(val title: String, val trackNumber: Int?, val discNumber: Int?)

/**
 * Convierte el resultado crudo del escaneo en su fila de la tabla de canciones. Los campos `og*`
 * (info de la canción original de un remix) quedan a null: no son datos de la etiqueta, los rellena
 * el usuario desde el editor cuando la canción sea efectivamente un remix. Ni el álbum ni el
 * productor aparecen aquí: los dos se enlazan aparte en su propia tabla de cruce (ver
 * [LibraryDao.reconcile], que inserta la fila de `song_album` justo después de esta).
 */
private fun ScannedSong.toEntity(hidden: Boolean): SongEntity = SongEntity(
    filePath = filePath,
    title = title,
    duration = duration,
    year = year,
    genres = genres,
    lyrics = null,
    language = null,
    imageName = null,
    comment = null,
    videoUrl = null,
    videoThumbnailName = null,
    hiddenByGreylist = hidden,
    ogTitle = null,
    ogArtist = null,
    ogYear = null,
    dateAdded = dateAdded,
    size = size
)
