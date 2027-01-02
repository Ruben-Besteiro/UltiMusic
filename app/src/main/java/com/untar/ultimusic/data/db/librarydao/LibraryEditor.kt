package com.untar.ultimusic.data.db.librarydao

import com.untar.ultimusic.data.db.entities.AlbumArtistCrossRef
import com.untar.ultimusic.data.db.entities.AlbumEntity
import com.untar.ultimusic.data.db.entities.ArtistEntity
import com.untar.ultimusic.data.db.entities.ProducerEntity
import com.untar.ultimusic.data.db.entities.SongAlbumCrossRef
import com.untar.ultimusic.data.db.entities.SongArtistCrossRef
import com.untar.ultimusic.data.db.entities.SongEntity
import com.untar.ultimusic.data.db.entities.SongProducerCrossRef
import com.untar.ultimusic.helpers.text.containsName
import com.untar.ultimusic.helpers.text.findByName
import com.untar.ultimusic.helpers.text.nameKey

/**
 * Un álbum a enlazar desde el editor de metadatos de canción (ver [LibraryDao.saveSongEdits]):
 * título más la posición ([trackNumber]/[discNumber]) que ocupa la canción DENTRO de él, ya que con
 * la relación N:M (ver [com.untar.ultimusic.data.db.entities.SongAlbumCrossRef]) esa posición es
 * del enlace, no de la canción.
 */
data class AlbumEdit(val title: String, val trackNumber: Int?, val discNumber: Int?)

/**
 * Lo que hacen los editores y los renombrados de la app. Cada función se llama desde la de [LibraryDao]
 * que abre la transacción, y allí se explica qué hace y por qué.
 */
internal class LibraryEditor(private val dao: LibraryDao) {

    suspend fun saveSong(
        song: SongEntity,
        artistNames: List<String>,
        albums: List<AlbumEdit>,
        producerNames: List<String>
    ) {
        val oldArtists = dao.artistsOfSong(song.id)
        dao.clearSongArtists(song.id)
        val artistIds = artistNames.distinctBy(::nameKey).map { resolveArtist(it, oldArtists) }
        for ((position, artistId) in artistIds.withIndex()) {
            dao.insertSongArtist(SongArtistCrossRef(songId = song.id, artistId = artistId, position = position))
        }

        dao.updateSong(song)

        // El "artista del álbum" con el que se crearía un álbum nuevo es el primero de la canción;
        // si la canción se ha quedado sin artista, el álbum se crea sin artista también. Se reutiliza
        // para CADA álbum de la lista, igual que antes se usaba para el único que había.
        val albumArtistName = artistNames.firstOrNull() ?: ""
        val albumArtistId = artistIds.firstOrNull()
        val oldAlbums = dao.albumsOfSong(song.id)
        dao.clearSongAlbums(song.id)
        for ((position, albumEdit) in albums.distinctBy { nameKey(it.title) }.withIndex()) {
            val albumId = resolveAlbum(albumEdit.title, albumArtistName, albumArtistId, oldAlbums)
            dao.insertSongAlbum(
                SongAlbumCrossRef(
                    songId = song.id, albumId = albumId,
                    trackNumber = albumEdit.trackNumber, discNumber = albumEdit.discNumber,
                    position = position
                )
            )
        }

        // Ni artista, ni álbum ni productor tienen valor por defecto: si el usuario vacía el campo,
        // la canción se queda sin ninguno (y el que se quede huérfano desaparece de su pestaña).
        val oldProducers = dao.producersOfSong(song.id)
        dao.clearSongProducers(song.id)
        for ((position, name) in producerNames.distinctBy(::nameKey).withIndex()) {
            dao.insertSongProducer(
                SongProducerCrossRef(songId = song.id, producerId = resolveProducer(name, oldProducers), position = position)
            )
        }

        // Un artista, álbum o productor del que ya no cuelga ninguna canción deja de tener sentido.
        dao.pruneOrphans()
        dao.mergeDuplicateAlbums()
    }

    suspend fun saveAlbum(album: AlbumEntity, artistNames: List<String>) {
        dao.updateAlbum(album)

        val oldArtists = dao.artistsOfAlbum(album.id)
        dao.clearAlbumArtists(album.id)
        for ((position, name) in artistNames.distinctBy(::nameKey).withIndex()) {
            dao.insertAlbumArtist(
                AlbumArtistCrossRef(albumId = album.id, artistId = resolveArtist(name, oldArtists), position = position)
            )
        }

        // Un artista del que ya no cuelga ninguna canción deja de tener sentido (igual que tras
        // editar una canción); quitarlo de un álbum no borra sus canciones, así que en la práctica
        // esto rara vez borra nada, pero es la misma red de seguridad que usa [saveSong].
        dao.pruneOrphanArtists()
        dao.mergeDuplicateAlbums()
    }

    suspend fun renameArtist(id: Long, newName: String): Long {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return id
        val current = dao.findArtistById(id) ?: return id
        if (trimmed == current.name) return id
        val existing = dao.allArtists().filter { it.id != id }.findByName(trimmed) { it.name }
        if (existing != null) {
            dao.moveArtistLinks(existing.id, id)
            dao.pruneOrphanArtists()
            return existing.id
        }
        dao.updateArtist(current.copy(name = trimmed))
        return id
    }

    suspend fun renameGenre(oldName: String, newName: String) {
        val trimmed = newName.trim()
        if (trimmed.isEmpty() || trimmed == oldName) return
        for (song in dao.allSongEntities()) {
            if (!song.genres.containsName(oldName)) continue
            dao.updateSong(song.copy(genres = replaceGenre(song.genres, oldName, trimmed)))
        }
        // Los álbumes también llevan sus propios géneros (editor de álbum), y son los que deciden
        // en qué ficha de género sale su tarjeta: sin esto, renombrar el género dejaría su carrusel
        // de álbumes vacío.
        for (album in dao.allAlbumEntities()) {
            if (!album.genres.containsName(oldName)) continue
            dao.updateAlbum(album.copy(genres = replaceGenre(album.genres, oldName, trimmed)))
        }
    }

    /** Si ya llevaba [newName] con otras mayúsculas, queda una vez y como lo acaba de escribir el usuario. */
    private fun replaceGenre(genres: List<String>, oldName: String, newName: String): List<String> {
        val replaced = setOf(nameKey(oldName), nameKey(newName))
        return genres.map { if (nameKey(it) in replaced) newName else it }.distinct()
    }

    /** True si el usuario solo ha corregido las mayúsculas de algo que la canción (o el álbum) ya tenía: se
     *  cambia para todas. Si no lo tenía, ha enlazado uno que ya existe y se queda como estaba. */
    private fun <T> onlyCaseFixed(found: T, old: List<T>, current: String, typed: String) =
        found in old && current != typed && nameKey(current) == nameKey(typed)

    /** Busca el artista por su nombre visible, luego por el de etiqueta; si no existe, lo crea. Primero
     *  entre [old], los que tenía antes de editar, y nunca distingue mayúsculas. */
    private suspend fun resolveArtist(name: String, old: List<ArtistEntity>): Long {
        val found = old.findByName(name) { it.name }
            ?: dao.findArtistByName(name)
            ?: dao.allArtists().let { all -> all.findByName(name) { it.name } ?: all.findByName(name) { it.tagName } }
        if (found != null) {
            if (onlyCaseFixed(found, old, found.name, name)) dao.updateArtist(found.copy(name = name))
            return found.id
        }
        return dao.insertArtist(ArtistEntity(name = name, tagName = name, imageName = null))
    }

    /** Ídem para el productor. */
    private suspend fun resolveProducer(name: String, old: List<ProducerEntity>): Long {
        val found = old.findByName(name) { it.name }
            ?: dao.findProducerByName(name)
            ?: dao.allProducers().let { all -> all.findByName(name) { it.name } ?: all.findByName(name) { it.tagName } }
        if (found != null) {
            if (onlyCaseFixed(found, old, found.name, name)) dao.updateProducer(found.copy(name = name))
            return found.id
        }
        return dao.insertProducer(ProducerEntity(name = name, tagName = name, imageName = null))
    }

    /**
     * Ídem para el álbum. Al crearlo se enlaza con el artista principal de la canción, si tiene
     * ([artistId] es null cuando la canción se ha quedado sin artista: el álbum se crea sin
     * ninguno, igual que un productor sin nombre no se enlaza a nada).
     */
    private suspend fun resolveAlbum(
        title: String, albumArtist: String, artistId: Long?, old: List<AlbumEntity>
    ): Long {
        // De los que ya tenía solo cuenta aquí el que cambia de mayúsculas: si no, "hits" -> "Hits" se iría al
        // "Hits" de otro artista. Con el título igual, se elige como siempre.
        val found = old.firstOrNull { onlyCaseFixed(it, old, it.title, title) }
            ?: dao.findAlbumByTitle(title)
            ?: dao.allAlbumEntities().let { all ->
                all.findByName(title) { it.title }
                    ?: all.filter { nameKey(it.tagAlbumArtist) == nameKey(albumArtist) }.findByName(title) { it.tagTitle }
            }
        if (found != null) {
            if (onlyCaseFixed(found, old, found.title, title)) dao.updateAlbum(found.copy(title = title))
            return found.id
        }
        val albumId = dao.insertAlbum(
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
            dao.insertAlbumArtist(AlbumArtistCrossRef(albumId = albumId, artistId = artistId))
        }
        return albumId
    }
}
