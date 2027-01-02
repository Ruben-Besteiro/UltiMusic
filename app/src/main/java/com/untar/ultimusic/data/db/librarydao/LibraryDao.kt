package com.untar.ultimusic.data.db.librarydao

import androidx.room.Dao
import androidx.room.Transaction
import com.untar.ultimusic.data.db.PlaylistDao
import com.untar.ultimusic.data.db.entities.AlbumEntity
import com.untar.ultimusic.data.db.entities.SongEntity
import com.untar.ultimusic.data.scan.ScannedSong

/**
 * Único DAO de la biblioteca. Las consultas sueltas están repartidas por temas en las interfaces de
 * esta carpeta, y las listas en [PlaylistDao]; aquí solo quedan las operaciones que tocan varias tablas
 * a la vez, cada una en UNA transacción. Su lógica vive en [LibraryReconciler] y [LibraryEditor], que
 * hay que llamar siempre desde aquí: por su cuenta no abren transacción.
 *
 * Es un solo DAO, y no uno por tema, porque un escaneo o un borrado tocan canciones, álbumes, listas y
 * carpetas a la vez.
 */
@Dao
abstract class LibraryDao : PlaylistDao(),
    SongQueries, AlbumQueries, ArtistQueries, LinkQueries, ScanQueries,
    FolderQueries, TagQueries, PlayEventQueries, YouTubeQueries, ImageQueries {

    /**
     * Concilia un escaneo con lo persistido. Debe recibir el resultado del escaneo ya hecho
     * (el escaneo es lento y va fuera de la transacción); aquí solo se toca la base de datos.
     * Las fases y su porqué, en [LibraryReconciler].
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
    ) = LibraryReconciler(this, newSongs, currentPaths, currentSizes, unreadablePrefixes).run()

    /**
     * Borra una canción por elección del usuario (menú de 3 puntos) y poda lo que se quede
     * huérfano, igual que hace la fase de bajas de [reconcile]. La saca también de todas las listas;
     * devuelve las que se han borrado por quedarse sin nada.
     */
    @Transaction
    open suspend fun deleteSong(songId: Long): List<String> {
        val emptiedPlaylists = removeFromAllPlaylists(songId)
        deleteSongById(songId)
        pruneOrphans()
        return emptiedPlaylists
    }

    /**
     * Guarda de una vez todo lo que el editor puede tocar de una canción. Va en una sola
     * [Transaction] para que no exista un instante intermedio en el que la canción se haya quedado
     * sin artistas o sin álbumes (la UI observa la base de datos y lo pintaría).
     *
     * Los nombres de [artistNames]/[albums]/[producerNames] REENLAZAN la canción: se busca la
     * entidad con ese nombre visible, sin distinguir mayúsculas, y si no existe, se crea. Nunca se
     * renombra un artista/álbum/productor existente, porque eso afectaría a todas las demás canciones
     * que cuelgan de él. La única excepción es corregir las mayúsculas de uno que la canción ya tenía:
     * como es el mismo para todas, o cambia en todas o la edición no serviría de nada.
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
    ) = LibraryEditor(this).saveSong(song, artistNames, albums, producerNames)

    /**
     * Gemela de [saveSongEdits] pero para el editor de metadatos de ÁLBUM (ver
     * [com.untar.ultimusic.ui.editor.AlbumEditorDialogFragment]): guarda la fila del álbum entera
     * (título, año, géneros, portada) y reenlaza sus artistas desde cero, igual que se reenlazan los
     * de una canción. No toca ninguna canción: solo la ficha del álbum en sí.
     */
    @Transaction
    open suspend fun saveAlbumEdits(album: AlbumEntity, artistNames: List<String>) =
        LibraryEditor(this).saveAlbum(album, artistNames)

    /**
     * Renombra el artista [id] de golpe para TODA la app (ver
     * [com.untar.ultimusic.ui.library.DetailViewModel.renameArtist]): cambia
     * `ArtistEntity.name` directamente, no el de cada canción suelta, porque ya es una fila propia
     * de Room de la que cuelgan todas sus canciones/álbumes (a diferencia de un género, que no tiene
     * tabla propia, ver [renameGenre]).
     *
     * Si YA existía otro artista con ese nombre visible (sin distinguir mayúsculas), en vez
     * de dejar dos filas duplicadas se funden en una: sobrevive el que ya tenía el nombre, sus
     * canciones/álbumes se repuntan (mismo patrón `UPDATE OR IGNORE` + limpieza que
     * [mergeDuplicateAlbums]) y el renombrado desaparece solo vía [pruneOrphanArtists].
     *
     * Devuelve el id del artista que sobrevive (el mismo [id] en un renombrado normal, el del
     * existente si ha fundido dos en uno): [com.untar.ultimusic.ui.library.DetailViewModel.renameArtist]
     * lo necesita para poder seguir mirando al artista correcto si `id` ha dejado de existir.
     */
    @Transaction
    open suspend fun renameArtist(id: Long, newName: String): Long = LibraryEditor(this).renameArtist(id, newName)

    /**
     * Renombra el género [oldName] de golpe para TODA la app (ver
     * [com.untar.ultimusic.ui.collection.CollectionDetailViewModel.renameGenre]). A diferencia de un
     * artista ([renameArtist]), un género no es una fila propia de Room: vive serializado dentro de
     * [SongEntity.genres] (ver `Converters`), así que aquí no hay una sola fila que actualizar, sino
     * que hay que recorrer cada canción que lo lleve y reescribir su lista. `distinct()` evita dejar
     * el nombre nuevo duplicado si una canción ya llevaba los dos géneros a la vez (p. ej. renombrar
     * "Rock" a un "Pop" que esa canción ya tenía). No distingue mayúsculas: cambia también "rock" y "ROCK".
     */
    @Transaction
    open suspend fun renameGenre(oldName: String, newName: String) = LibraryEditor(this).renameGenre(oldName, newName)
}
