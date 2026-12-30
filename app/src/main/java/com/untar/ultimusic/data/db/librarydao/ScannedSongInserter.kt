package com.untar.ultimusic.data.db.librarydao

import com.untar.ultimusic.data.db.entities.AlbumArtistCrossRef
import com.untar.ultimusic.data.db.entities.AlbumEntity
import com.untar.ultimusic.data.db.entities.ArtistEntity
import com.untar.ultimusic.data.db.entities.ProducerEntity
import com.untar.ultimusic.data.db.entities.SongAlbumCrossRef
import com.untar.ultimusic.data.db.entities.SongArtistCrossRef
import com.untar.ultimusic.data.db.entities.SongEntity
import com.untar.ultimusic.data.db.entities.SongProducerCrossRef
import com.untar.ultimusic.data.scan.ScannedSong

/**
 * Da de alta canciones escaneadas, creando o enlazando sus artistas, álbum y productores. Vale para un
 * solo escaneo, por las cachés.
 */
internal class ScannedSongInserter(private val dao: LibraryDao) {

    // Un artista/álbum/productor aparece en muchas canciones (todas las de un álbum comparten álbum y
    // casi siempre artista), y sin esto cada alta repetía las mismas consultas `findXByTag`. Las
    // claves replican exactamente la comparación de esas consultas (igualdad estricta de etiqueta), y
    // es seguro cachear porque, mientras se insertan, nada borra filas en esta transacción.
    private val artistCache = HashMap<String, Long>()
    private val producerCache = HashMap<String, Long>()
    private val albumCache = HashMap<Pair<String, String>, Long>()

    suspend fun insert(s: ScannedSong, hidden: Boolean) {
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
                val albumArtistIds = albumArtistNames.map { getOrCreateArtist(it) }
                getOrCreateAlbum(albumTitle, albumArtistTag, s.year, s.genres, albumArtistIds)
            }.also { albumCache[albumKey] = it }
        } else {
            null
        }

        val songId = dao.insertSong(s.toEntity(hidden = hidden))
        // El escaneo de una etiqueta solo puede dar UN álbum por canción (es lo que trae la
        // etiqueta ID3/similar): la posición 0 la deja como "álbum principal" (ver
        // [com.untar.ultimusic.model.Song.album]); álbumes adicionales solo se añaden a mano
        // desde el editor de metadatos (ver [LibraryDao.saveSongEdits]).
        if (albumId != null) {
            dao.insertSongAlbum(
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
        val artistIds = splitTagNames(s.artist).map { getOrCreateArtist(it) }
        for ((position, artistId) in artistIds.withIndex()) {
            dao.insertSongArtist(SongArtistCrossRef(songId = songId, artistId = artistId, position = position))
        }

        // El productor solo se enlaza si la etiqueta traía uno: no inventamos un "Productor
        // desconocido" que llenaría la pestaña de ruido. Mismo tratamiento de comas que el
        // artista.
        for ((position, producerName) in splitTagNames(s.producer).withIndex()) {
            val producerId = getOrCreateProducer(producerName)
            dao.insertSongProducer(SongProducerCrossRef(songId = songId, producerId = producerId, position = position))
        }
    }

    private suspend fun getOrCreateArtist(tagName: String): Long =
        artistCache.getOrPut(tagName) {
            dao.findArtistByTag(tagName)?.id
                ?: dao.insertArtist(ArtistEntity(name = tagName, tagName = tagName, imageName = null))
        }

    private suspend fun getOrCreateProducer(tagName: String): Long =
        producerCache.getOrPut(tagName) {
            dao.findProducerByTag(tagName)?.id
                ?: dao.insertProducer(ProducerEntity(name = tagName, tagName = tagName, imageName = null))
        }

    private suspend fun getOrCreateAlbum(
        tagTitle: String,
        tagAlbumArtist: String,
        year: Int?,
        genres: List<String>,
        artistIds: List<Long>
    ): Long {
        dao.findAlbumByTag(tagTitle, tagAlbumArtist)?.let { return it.id }
        val albumId = dao.insertAlbum(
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
            dao.insertAlbumArtist(AlbumArtistCrossRef(albumId = albumId, artistId = artistId, position = position))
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
