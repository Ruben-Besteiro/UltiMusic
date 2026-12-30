package com.untar.ultimusic.data.db.librarydao

import androidx.room.Query
import androidx.room.Transaction
import com.untar.ultimusic.data.db.relations.ArtistChannelCandidateRow
import com.untar.ultimusic.data.db.relations.SongVideoRow

/** Visitas de los vídeos y canales de los artistas. Forma parte de [LibraryDao]. */
interface YouTubeQueries {

    /** Todas las canciones con vídeo asignado, visibles (no ocultas por la lista gris): de ahí sale
     *  la lista de ids de vídeo que pedir a [com.untar.ultimusic.services.youtube.YouTubeStatsApi] en el
     *  refresco diario de visitas (ver `LibraryRepository.refreshYouTubeStatsIfDue`). Una canción
     *  oculta no se enseña en ningún sitio, así que pedir sus visitas sería cuota tirada. */
    @Query("SELECT id, videoUrl FROM songs WHERE videoUrl IS NOT NULL AND hiddenByGreylist = 0 AND missingSince = 0")
    suspend fun songsWithVideoUrl(): List<SongVideoRow>

    /** Guarda las visitas y el canal ya consultados a YouTube, mismo motivo que [SongQueries.setVideoUrl] para
     *  ser un UPDATE de dos columnas nada más: es un refresco en segundo plano sin formulario abierto
     *  de por medio, y reescribir la fila entera arriesgaría pisar una edición hecha mientras tanto. */
    @Query("UPDATE songs SET youtubeViewCount = :viewCount, youtubeChannelId = :channelId WHERE id = :songId")
    suspend fun setYoutubeViewCount(songId: Long, viewCount: Long, channelId: String?)

    /** [setYoutubeViewCount] fila a fila, pero las [stats] de todo el refresco en una sola
     *  transacción: así no hay ventana intermedia en la que solo la mitad de las canciones tengan
     *  su dato actualizado si el proceso se interrumpe a medias. */
    @Transaction
    suspend fun setYoutubeViewCounts(stats: Map<Long, Pair<Long, String?>>) {
        for ((songId, stat) in stats) setYoutubeViewCount(songId, stat.first, stat.second)
    }

    /**
     * Un canal candidato por cada combinación (artista, canal) que aparezca entre las canciones
     * donde ese artista es el PRINCIPAL (`x.position = 0`), con cuántas veces se repite. La usa
     * [com.untar.ultimusic.data.libraryrepository.LibraryRepository.refreshYouTubeStatsIfDue] para hallar, en Kotlin, la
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
    suspend fun artistChannelCandidates(): List<ArtistChannelCandidateRow>

    /** El/los artista(s) PRINCIPAL(es) de una canción (`position = 0`); en la práctica como mucho
     *  uno, pero se deja como lista para no asumir que la posición 0 nunca se repite. La usa
     *  [com.untar.ultimusic.data.libraryrepository.LibraryRepository.refreshYouTubeStatsForSong] para saber a qué
     *  artista(s) recalcular la popularidad tras cambiar el vídeo de una canción suelta, sin esperar
     *  al refresco diario completo. */
    @Query("SELECT artistId FROM song_artist WHERE songId = :songId AND position = 0")
    suspend fun principalArtistIds(songId: Long): List<Long>

    /** Guarda el canal ya resuelto (y sus suscriptores) de UN artista; [channelId]/[subscriberCount]
     *  van null cuando ninguno de sus candidatos ha resultado válido, para no dejar un dato
     *  desactualizado. */
    @Query(
        "UPDATE artists SET youtubeChannelId = :channelId, youtubeChannelSubscriberCount = :subscriberCount WHERE id = :artistId"
    )
    suspend fun setArtistYoutubeChannel(artistId: Long, channelId: String?, subscriberCount: Long?)

    /** [setArtistYoutubeChannel] artista a artista, pero todo el refresco en una sola transacción,
     *  mismo motivo que [setYoutubeViewCounts]. */
    @Transaction
    suspend fun setArtistYoutubeChannels(resolved: Map<Long, Pair<String, Long>?>) {
        for ((artistId, channel) in resolved) {
            setArtistYoutubeChannel(artistId, channel?.first, channel?.second)
        }
    }
}
