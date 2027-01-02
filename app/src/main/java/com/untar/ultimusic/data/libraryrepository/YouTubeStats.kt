package com.untar.ultimusic.data.libraryrepository

import com.untar.ultimusic.data.HermeticModePreferences
import com.untar.ultimusic.data.db.librarydao.LibraryDao
import com.untar.ultimusic.data.db.relations.ArtistChannelCandidateRow
import com.untar.ultimusic.services.youtube.YouTubeStatsApi
import com.untar.ultimusic.services.youtube.YouTubeStatsRefresh
import com.untar.ultimusic.helpers.text.YouTubeUrl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Visitas de los vídeos y suscriptores de los artistas. */
internal class YouTubeStats(
    private val dao: LibraryDao,
    private val scope: CoroutineScope
) {
    /**
     * Refresca las visitas (y el canal) de YouTube de todas las canciones con vídeo, como mucho una
     * vez al día (ver [YouTubeStatsRefresh]). La llama [com.untar.ultimusic.ui.SongsViewModel] al
     * terminar cada reconciliación con el filesystem, que es lo más parecido que hay a "abrir la
     * aplicación" sin depender de que la biblioteca ya esté cargada del todo, y también
     * [com.untar.ultimusic.ui.sort.YouTubeApiKeyDialogFragment] justo al guardar una clave nueva (para
     * no hacer esperar al usuario hasta el refresco del día siguiente).
     *
     * De paso resuelve el canal "de cada artista" y su número de suscriptores, guardándolos
     * directamente en su fila ([com.untar.ultimusic.data.db.entities.ArtistEntity.youtubeChannelId]/
     * [com.untar.ultimusic.data.db.entities.ArtistEntity.youtubeChannelSubscriberCount]): es lo que usa
     * `LibraryDao.observeArtistSummaries` para la popularidad de un artista (ver
     * [com.untar.ultimusic.model.PersonSummary.popularity]). La moda (el canal que más se repite entre
     * las canciones donde el artista es el principal) se calcula aquí, en Kotlin, a partir de
     * [LibraryDao.artistChannelCandidates]; SQL solo hace el `GROUP BY` de conteo, no decide cuál gana.
     *
     * Es best-effort y en segundo plano ([scope], no el de quien llama): un fallo de red o
     * de cuota no debe alargar ni romper la reconciliación, y las visitas/suscriptores son un dato
     * decorativo del subtítulo (y de un criterio de orden opcional), no algo de lo que dependa la
     * reproducción.
     *
     * Excepciones al tope diario: cuando el usuario cambia el vídeo de UNA canción desde el editor
     * (ver [refreshYouTubeStatsForSong]), y cuando pone o cambia la clave con [force] (ver más abajo).
     *
     * @param force Salta la comprobación de [YouTubeStatsRefresh.isDue] (pero no la de
     * [YouTubeStatsApi.isConfigured]). La usa [com.untar.ultimusic.ui.sort.YouTubeApiKeyDialogFragment]
     * al guardar una clave nueva O al cambiar una ya puesta: sin esto, si el usuario había introducido
     * vídeos sin clave (o con una que dejó de funcionar), el barrido de hoy ya se habría dado por
     * intentado -aunque no consiguiera nada por no haber clave todavía- y esos vídeos se quedarían sin
     * visitas hasta el refresco de mañana en vez de pedirse en cuanto la clave por fin sirve.
     */
    fun refreshYouTubeStatsIfDue(force: Boolean = false) {
        // Con el modo hermético, sin contarlo como hecho: UltiMusicApp lo pide al desactivarlo.
        if (HermeticModePreferences.isOn) return
        if (!YouTubeStatsApi.isConfigured || (!force && !YouTubeStatsRefresh.isDue)) return
        scope.launch {
            // Agrupadas por id de vídeo (no por canción): dos canciones podrían compartir el mismo
            // vídeo, y así se piden sus visitas una sola vez y se reparten entre todas las que lo
            // llevan.
            val songIdsByVideoId = dao.songsWithVideoUrl()
                .mapNotNull { row -> YouTubeUrl.videoId(row.videoUrl)?.let { it to row.id } }
                .groupBy({ it.first }, { it.second })
            if (songIdsByVideoId.isEmpty()) {
                YouTubeStatsRefresh.markRefreshed()
                return@launch
            }

            // Paso 1: visitas + canal de cada vídeo, guardados en la propia canción.
            val stats = mutableMapOf<Long, Pair<Long, String?>>()
            for (chunk in songIdsByVideoId.keys.chunked(YouTubeStatsApi.MAX_IDS_PER_CALL)) {
                val videoStats = YouTubeStatsApi.videoStats(chunk)
                for ((videoId, videoStat) in videoStats) {
                    songIdsByVideoId[videoId]?.forEach { songId -> stats[songId] = videoStat.viewCount to videoStat.channelId }
                }
            }
            dao.setYoutubeViewCounts(stats)

            // Paso 2: el canal de cada artista, de TODA la fonoteca.
            resolveArtistChannels(dao.artistChannelCandidates())

            // Se marca al final, no al principio: si el proceso se interrumpe a medias, la próxima
            // apertura de la aplicación vuelve a intentarlo entero en vez de darlo por hecho.
            YouTubeStatsRefresh.markRefreshed()
        }
    }

    /**
     * Refresco INMEDIATO de las visitas (y el canal) de UNA canción con vídeo, sin esperar al tope
     * de una vez al día de [refreshYouTubeStatsIfDue]. La llama
     * [com.untar.ultimusic.ui.editor.MetadataEditorViewModel.save] justo después de guardar, pero
     * SOLO cuando el vídeo ha cambiado de verdad (uno nuevo, o distinto del que tenía antes): es la
     * única edición que deja desactualizado el dato guardado — el resto de campos no tocan las
     * visitas, así que no hay nada que valga la pena volver a pedir.
     *
     * También recalcula, si la tiene, la popularidad del artista PRINCIPAL de esta canción: el canal
     * que se le acaba de guardar podría cambiar cuál es "el canal del artista" (la moda de sus
     * canciones), y esperar al refresco diario dejaría su ficha con un dato viejo hasta entonces.
     * Solo ESE artista, no toda la fonoteca: el barrido completo ya lo hace [refreshYouTubeStatsIfDue]
     * a diario.
     *
     * A propósito NO llama a [YouTubeStatsRefresh.markRefreshed]: el tope diario sigue intacto para
     * el resto de la fonoteca, esto es solo una excepción puntual para la canción que se acaba de
     * editar, no un refresco general adelantado.
     */
    fun refreshYouTubeStatsForSong(songId: Long, videoUrl: String) {
        if (!YouTubeStatsApi.isConfigured) return
        scope.launch {
            val videoId = YouTubeUrl.videoId(videoUrl) ?: return@launch
            val stat = YouTubeStatsApi.videoStats(listOf(videoId))[videoId] ?: return@launch
            dao.setYoutubeViewCount(songId, stat.viewCount, stat.channelId)

            val artistIds = dao.principalArtistIds(songId)
            if (artistIds.isEmpty()) return@launch
            resolveArtistChannels(dao.artistChannelCandidates().filter { it.artistId in artistIds })
        }
    }

    /**
     * Resuelve, para cada artista presente en [candidates], cuál es su canal (el más repetido entre
     * las canciones donde es el PRINCIPAL) y guarda sus suscriptores. Compartido por
     * [refreshYouTubeStatsIfDue] (con TODOS los candidatos de la fonoteca) y
     * [refreshYouTubeStatsForSong] (con los de un solo artista): la lógica de elegir moda y pedir
     * suscriptores es la misma, solo cambia el alcance de la lista de entrada.
     *
     * A propósito NO hay reserva a un segundo candidato si el más repetido resulta inválido: un
     * candidato secundario suele ser una sola canción resubida a otro canal (una versión, un cover, un
     * reupload de terceros), y sus suscriptores no tienen nada que ver con los del artista — usarlo
     * como reserva daría un dato falso, peor que no tener ninguno.
     */
    private suspend fun resolveArtistChannels(candidates: List<ArtistChannelCandidateRow>) {
        // artistChannelCandidates ya viene agrupado por (artista, canal) con su recuento; aquí solo
        // hace falta quedarse, por artista, con el candidato más repetido (la moda).
        val topChannelByArtist = candidates
            .groupBy({ it.artistId }, { it.channelId to it.cnt })
            .mapValues { (_, cands) -> cands.maxBy { it.second }.first }
        if (topChannelByArtist.isEmpty()) return

        // Una sola tanda de peticiones para los canales de TODOS los artistas de este lote, sin
        // repetir el mismo canal si lo comparten varios.
        val allChannelIds = topChannelByArtist.values.distinct()
        val channelSubscribers = mutableMapOf<String, Long>()
        // Canales cuya llamada SÍ ha respondido, aunque haya sido con datos vacíos (channelStats
        // devuelve null, no mapa vacío, cuando la llamada entera falla): sin esto no se puede
        // distinguir "YouTube contestó y este canal no tiene suscriptores válidos" de "la cuota se
        // agotó a media consulta y no llegamos a preguntar por él".
        val queriedChannelIds = mutableSetOf<String>()
        for (chunk in allChannelIds.chunked(YouTubeStatsApi.MAX_IDS_PER_CALL)) {
            val stats = YouTubeStatsApi.channelStats(chunk) ?: continue
            queriedChannelIds += chunk
            channelSubscribers.putAll(stats)
        }

        // Por artista: los suscriptores de su canal si YouTube los dio. Si YouTube respondió pero sin
        // dato válido (canal borrado, o con el recuento oculto), es un "sin canal" de verdad y se
        // borra (null). Si la llamada de ese canal falló entera, no se toca esa fila hoy: se
        // reintentará en el próximo refresco en vez de arriesgarse a borrar un dato bueno por un fallo
        // de red.
        val resolved = topChannelByArtist.mapNotNull { (artistId, channelId) ->
            when {
                channelId in channelSubscribers -> artistId to (channelId to channelSubscribers.getValue(channelId))
                channelId in queriedChannelIds -> artistId to null
                else -> null
            }
        }.toMap()
        dao.setArtistYoutubeChannels(resolved)
    }
}
