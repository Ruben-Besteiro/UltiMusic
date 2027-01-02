package com.untar.ultimusic.services.musicbrainz

import android.net.Uri
import com.untar.ultimusic.helpers.network.ApiRateLimitException
import com.untar.ultimusic.helpers.network.HttpJson
import com.untar.ultimusic.helpers.network.HttpStatusException
import com.untar.ultimusic.helpers.network.RateLimitGuard
import com.untar.ultimusic.helpers.network.optText
import com.untar.ultimusic.helpers.text.TextMatch
import com.untar.ultimusic.model.DiscographyAlbum
import com.untar.ultimusic.model.DiscographyTrack
import com.untar.ultimusic.model.StoreLink
import java.io.IOException
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Cliente de MusicBrainz (musicbrainz.org), la base de datos musical libre editada por su
 * comunidad, para la discografía oficial de un artista (ver
 * [com.untar.ultimusic.ui.library.DiscographyDialogFragment]).
 *
 * No es [com.untar.ultimusic.services.itunes.ItunesApi]: el catálogo de álbumes de iTunes mezcla sin remedio la edición original de
 * cada disco con TODAS sus reediciones (remasterizada, deluxe, expandida, caja recopilatoria...) y
 * no distingue un álbum de estudio de un directo o un recopilatorio, así que una discografía sacada
 * de ahí saldría con "Kill 'Em All" repetido media docena de veces y bootlegs mezclados con
 * publicaciones oficiales. MusicBrainz agrupa esas ediciones bajo un único "grupo de publicación"
 * (`release-group`) y, crucialmente, sabe distinguir un álbum de estudio de un directo, un
 * recopilatorio o una banda sonora (`secondary-types`) — justo lo que hace falta para "álbumes y
 * EPs, sin singles ni recopilatorios". No es perfecto (la ficha de un artista muy versionado, sobre
 * todo con bootlegs, puede colar algún directo mal etiquetado o dejar fuera alguna rareza), pero es
 * sensiblemente más limpio que la alternativa.
 *
 * Es gratuita y sin clave ni cuenta, como las otras dos APIs de la aplicación, pero con una
 * condición propia: pide no pasar de una petición por segundo por IP (documentado, no solo
 * recomendado como en iTunes), así que aquí SÍ hay que espaciar las peticiones ANTES de mandarlas
 * (ver [paced]) y no solo reaccionar a un 429 como hace [RateLimitGuard] con las otras dos — de
 * hecho ni siquiera contesta 429 cuando se pasa: contesta 503 "currently busy" (comprobado a
 * mano), que sin este freno propio se leería como un fallo de red cualquiera y no evitaría que la
 * siguiente petición volviera a salir demasiado pronto.
 */
object MusicBrainzApi {

    private const val BASE_URL = "https://musicbrainz.org/ws/2"

    /** Cover Art Archive: una imagen por publicación, indexada por el mismo id de MusicBrainz. Se
     *  pide directamente como URL de imagen (redirige al archivo): no hace falta ninguna petición a
     *  la API de MusicBrainz para saber si existe, Coil ya sabe seguir la redirección y el `error()`
     *  de quien la carga se encarga de cuando no hay ninguna carátula subida. */
    private const val COVER_ART_ARCHIVE = "https://coverartarchive.org"

    /** Mínimo respiro entre dos peticiones (ver la documentación de la clase), con un pelín de
     *  margen sobre el segundo exacto que pide MusicBrainz. */
    private const val MIN_INTERVAL_MS = 1_100L

    /** Umbral de relevancia (0-100, lo da el propio buscador) para aceptar un artista sin
     *  coincidencia exacta de nombre; ver [resolveArtistId]. */
    private const val HIGH_SCORE_THRESHOLD = 95

    /** Tope de grabaciones de MusicBrainz que se consultan por canción (ver [downloadStores]): cada
     *  una cuesta dos peticiones a 1 por segundo, y un mismo ISRC puede casar con varias. */
    private const val MAX_RECORDINGS = 2

    /** Relaciones URL de MusicBrainz que significan "aquí se consigue el archivo". */
    private const val FREE_DOWNLOAD_TYPE = "download for free"
    private val STORE_RELATION_TYPES = setOf("purchase for download", FREE_DOWNLOAD_TYPE)

    /** Status de release cuyos enlaces nunca se enseñan: los recopilatorios piratas que la comunidad
     *  da de alta como "Bootleg" traen "download for free" a webs de piratería (p. ej. rsload.net).
     *  Se aplica también a la grabación: si TODOS sus lanzamientos son Bootleg, tampoco se enseñan
     *  los enlaces que cuelgan de ella (ver [downloadStores]). */
    private const val BOOTLEG_STATUS = "bootleg"

    private val rateLimitGuard = RateLimitGuard("MusicBrainz")

    /** Instante de la última petición mandada a este servicio, para el freno de [paced]. Todas las
     *  peticiones de una discografía se hacen en secuencia (nunca a la vez), así que basta con una
     *  marca de tiempo simple, sin candado. */
    @Volatile
    private var lastRequestAtMs = 0L

    /**
     * Discografía oficial de [artistName]: álbumes y EPs (sin singles, directos, recopilatorios,
     * bandas sonoras...), ordenados por fecha de publicación, cada uno con su lista de pistas.
     *
     * Puede tardar varios segundos: aparte de resolver el artista y pedir su lista de publicaciones
     * (dos peticiones), hace falta UNA petición más por cada álbum para traer su lista de pistas
     * (ver [tracksFor]), y todas van espaciadas por el freno de [paced]. Quien llame debe enseñar un
     * indicador de carga mientras tanto.
     *
     * Con [albumTitle] solo se piden las pistas de ese álbum (ver [onlyAlbum]).
     *
     * Vacía —sin lanzar— si el artista o el álbum no se encuentran en MusicBrainz. Cualquier fallo de red o del
     * propio servicio se deja subir tal cual, para que quien llame distinga "no hay nada que
     * enseñar" de "no se ha podido comprobar" (mismo reparto que [com.untar.ultimusic.services.itunes.ItunesApi]).
     */
    suspend fun discography(artistName: String, albumTitle: String? = null): List<DiscographyAlbum> = withContext(Dispatchers.IO) {
        val artistId = resolveArtistId(artistName) ?: return@withContext emptyList()
        val all = releaseGroupsOf(artistId)
        val wanted = if (albumTitle == null) all else onlyAlbum(all, albumTitle)
        var failure: Throwable? = null
        val albums = wanted.mapNotNull { rg ->
            // A diferencia de resolveArtistId/releaseGroupsOf (donde un fallo de red aborta la
            // discografía entera, ver la documentación de esta función), aquí se salta solo ESTE
            // álbum: con quince peticiones en secuencia, que una tropiece no debería tirar las
            // catorce que sí han ido bien. Un reintento antes de rendirse, aparte de los que
            // ya hace paced() si el servicio está saturado.
            val tracks = runCatching { tracksFor(rg.optString("id")) }
                .recoverCatching { tracksFor(rg.optString("id")) }
                .getOrElse { failure = it; emptyList() }
            if (tracks.isEmpty()) return@mapNotNull null
            DiscographyAlbum(
                title = rg.optString("title"),
                year = rg.optText("first-release-date")?.take(4)?.toIntOrNull(),
                coverUrl = "$COVER_ART_ARCHIVE/release-group/${rg.optString("id")}/front-250",
                tracks = tracks
            )
        }
        // Si no ha salido ninguno y alguno ha fallado, no se sabe que no haya nada: es un fallo.
        if (albums.isEmpty()) failure?.let { throw it }
        albums
    }

    /** De [groups], el álbum titulado [title]. Solo si ninguno se llama exactamente así valen los
     *  parecidos ("Jazz (Deluxe)" en el dispositivo es "Jazz"): si no, "Queen" traería "Queen II". */
    private fun onlyAlbum(groups: List<JSONObject>, title: String): List<JSONObject> {
        val normalized = TextMatch.normalize(title)
        return groups.filter { normalized.isNotEmpty() && TextMatch.normalize(it.optString("title")) == normalized }
            .ifEmpty { groups.filter { TextMatch.looselyEqual(it.optString("title"), title) } }
    }

    // --- Resolver el artista ---

    /**
     * El `id` (MBID) de [artistName] en MusicBrainz, o null si no hay ningún candidato razonable.
     * Se prefiere una coincidencia EXACTA normalizada (ver [TextMatch.normalize]) entre los primeros
     * resultados; si no hay ninguna, se acepta el más relevante según el propio buscador de
     * MusicBrainz (campo `score`, 0-100) siempre que sea muy alto — una variante de escritura menor
     * ("Beyoncé" sin tilde, por ejemplo) no debería dejar al usuario sin discografía por un detalle
     * así.
     */
    private suspend fun resolveArtistId(artistName: String): String? {
        if (artistName.isBlank()) return null
        val url = "$BASE_URL/artist/?query=${URLEncoder.encode("artist:${luceneQuote(artistName)}", "UTF-8")}" +
            "&fmt=json&limit=5"
        // Un fallo de red o del propio servicio se deja subir tal cual (ver la documentación de
        // discography()): solo un array "artists" vacío o ausente —la petición SÍ ha respondido,
        // simplemente no hay ningún artista con ese nombre— cuenta como "no encontrado".
        val results = JSONObject(paced(url)).optJSONArray("artists") ?: return null

        val normalizedQuery = TextMatch.normalize(artistName)
        var bestFallback: JSONObject? = null
        for (i in 0 until results.length()) {
            val candidate = results.getJSONObject(i)
            if (TextMatch.normalize(candidate.optString("name")) == normalizedQuery) {
                return candidate.optString("id")
            }
            if (bestFallback == null && candidate.optInt("score", 0) >= HIGH_SCORE_THRESHOLD) {
                bestFallback = candidate
            }
        }
        return bestFallback?.optString("id")
    }

    // --- País del artista ---

    /**
     * País de [artistName] según MusicBrainz, en código ISO 3166-1 alfa-2 ("JP", "ES"...), o null
     * si no hay ningún artista que case de verdad o el que casa no tiene país. Lo usa
     * [com.untar.ultimusic.data.ArtistCountryFetcher].
     *
     * Solo vale una coincidencia EXACTA tras [countryNormalize] contra el nombre, el nombre de
     * ordenación o cualquier ALIAS del candidato: así "Deco27" encuentra a "DECO*27" y "Jay Chou" a
     * "周杰倫". A diferencia de [resolveArtistId] aquí no hay plan B por `score`: una bandera
     * equivocada se ve mucho más que una discografía de más, y es preferible no poner ninguna.
     * Entre varios homónimos exactos de países distintos decide cuál tiene grabaciones con
     * [songTitles] (los títulos de las canciones de ese artista en la fonoteca).
     *
     * Solo cuenta el campo `country`: un artista cuya zona es una ciudad sin país enlazado se queda
     * sin bandera. Un fallo de red o del servicio se deja subir, para no darlo por "sin país".
     */
    suspend fun artistCountry(artistName: String, songTitles: List<String>): String? = withContext(Dispatchers.IO) {
        val wanted = countryNormalize(artistName)
        if (wanted.isEmpty()) return@withContext null
        val quoted = luceneQuote(artistName)
        val url = "$BASE_URL/artist/?query=${URLEncoder.encode("artist:$quoted OR alias:$quoted", "UTF-8")}" +
            "&fmt=json&limit=10"
        val results = JSONObject(paced(url)).optJSONArray("artists") ?: return@withContext null
        val exact = results.asList().filter { candidate ->
            val names = buildList {
                add(candidate.optString("name"))
                add(candidate.optString("sort-name"))
                candidate.optJSONArray("aliases")?.asList()?.forEach { add(it.optString("name")) }
            }
            names.any { countryNormalize(it) == wanted }
        }
        if (exact.isEmpty()) return@withContext null
        fun JSONObject.country(): String? = optString("country").takeIf { it.length == 2 }?.uppercase()

        // Un solo artista con ese nombre, o varios pero todos del mismo país: no hay duda.
        if (exact.map { it.country() }.distinct().size == 1) return@withContext exact.first().country()

        // Homónimos de países distintos. La relevancia del buscador no sirve para elegir: con "XI"
        // ganaba un artista de Malawi (99) al japonés de "Freedom Dive" (86), y con "DIANA" una
        // cantante suiza de música popular. Lo que decide es cuál tiene grabaciones con los títulos
        // de las canciones que el usuario tiene de ese artista; si ninguno o varios empatados de
        // países distintos, sin país.
        val titles = songTitles.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(MAX_TITLES)
        if (titles.isEmpty()) return@withContext null
        val titleQuery = titles.joinToString(" OR ") { "recording:${luceneQuote(it)}" }
        val hits = exact.take(MAX_HOMONYMS).map { candidate ->
            val query = "arid:${candidate.optString("id")} AND ($titleQuery)"
            val recordingsUrl = "$BASE_URL/recording/?query=${URLEncoder.encode(query, "UTF-8")}&fmt=json&limit=1"
            candidate to JSONObject(paced(recordingsUrl)).optInt("count", 0)
        }
        val top = hits.maxOf { it.second }
        if (top == 0) return@withContext null
        val winners = hits.filter { it.second == top }.map { it.first.country() }.distinct()
        winners.singleOrNull()
    }

    /** Títulos de canciones del usuario que se usan para desempatar homónimos (ver [artistCountry]). */
    private const val MAX_TITLES = 5

    /** Homónimos que se comprueban como mucho: cada uno es una petición más a 1 por segundo. */
    private const val MAX_HOMONYMS = 4

    /**
     * Como [TextMatch.normalize] (sin mayúsculas ni signos, para que "DECO*27" y "Deco27" sean el
     * mismo nombre) pero además quitando tildes de las letras latinas y pasando los caracteres de
     * ancho completo a normales ("Ｂｅｙｏｎｃé" → "beyonce"). Las marcas que acompañan a otros
     * alfabetos (el dakuten japonés, por ejemplo) se respetan: quitarlas juntaría nombres distintos.
     */
    private fun countryNormalize(value: String): String {
        val decomposed = java.text.Normalizer.normalize(value, java.text.Normalizer.Form.NFKD)
        val out = StringBuilder()
        var previous = ' '
        for (c in decomposed) {
            if (Character.getType(c) == Character.NON_SPACING_MARK.toInt() && previous.code < 0x250) continue
            previous = c
            if (c.isLetterOrDigit()) out.append(c.lowercaseChar())
        }
        return out.toString()
    }

    // --- Publicaciones (álbumes y EPs) ---

    /**
     * Grupos de publicación de tipo álbum o EP de [artistId] que no llevan NINGÚN tipo secundario
     * (directo, recopilatorio, banda sonora, remix...) — ver la documentación de la clase sobre por
     * qué esto y no el catálogo crudo de iTunes. Ordenados por fecha de la primera publicación (los
     * que no la tienen, al final).
     *
     * Se usa el buscador (`/release-group/`, con `query`) y no el navegador por artista
     * (`/release-group?artist=`) precisamente porque el navegador no deja filtrar por "sin tipo
     * secundario" en el propio servidor: con un artista muy versionado (bootlegs, sobre todo) puede
     * devolver miles de grupos entre los que habría que paginar a mano para separar los pocos
     * álbumes de estudio del resto, una petición por página a 1 por segundo. El buscador hace ese
     * filtrado él mismo y basta con una sola petición.
     */
    private suspend fun releaseGroupsOf(artistId: String): List<JSONObject> {
        val query = "arid:$artistId AND (primarytype:Album OR primarytype:EP) AND NOT secondarytype:*"
        val url = "$BASE_URL/release-group/?query=${URLEncoder.encode(query, "UTF-8")}&fmt=json&limit=100"
        val results = JSONObject(paced(url)).optJSONArray("release-groups") ?: JSONArray()
        return results.asList().sortedBy { it.optText("first-release-date") ?: "9999" }
    }

    // --- Pistas de un álbum ---

    /** Una edición oficial de un álbum, con sus pistas agrupadas por disco/medio TAL CUAL las trae
     *  esa edición (ver [tracksFor]: el índice de cada elemento de [media] es el número de disco,
     *  1-based). */
    private data class ReleaseCandidate(val date: String?, val media: List<List<JSONObject>>) {
        val totalTracks: Int get() = media.sumOf { it.size }
    }

    /**
     * Lista de pistas de la edición "canónica" del grupo de publicación [releaseGroupId]: entre
     * todas sus ediciones oficiales (remasterizaciones, prensados por país, vinilo partido en
     * caras, promocionales sueltos que a veces quedan mal enlazados al grupo...) se elige la que
     * MÁS SE REPITE por número total de pistas —el recuento "de consenso" entre todas las
     * ediciones oficiales, mucho más fiable que quedarse con la que menos pistas tenga: una
     * promocional de dos temas sueltos, si la hay, sería justo esa mínima y no el álbum real—.
     *
     * El recuento de consenso se calcula SOLO entre las ediciones de un único disco/medio, y no
     * entre todas: así una vinilo repartida en dos caras (que trae las MISMAS pistas que la
     * edición normal, solo que partidas en dos con la numeración de cada una empezando de nuevo
     * en 1, ver [DiscographyTrack.discNumber]) no puede colarse por casualidad como si fuera el
     * recuento real. Solo se cae a TODAS las ediciones (de uno o más discos) si no hay ninguna de
     * un único disco. Empate de recuento, el más pequeño (la edición base, no una ampliada que por
     * lo que sea empatara en frecuencia); empate de fecha, la más antigua.
     *
     * Vacía si el grupo no tiene ninguna edición oficial con pistas (fallo de red puntual, o
     * simplemente sin datos en MusicBrainz).
     */
    private suspend fun tracksFor(releaseGroupId: String): List<DiscographyTrack> {
        val url = "$BASE_URL/release?release-group=$releaseGroupId&inc=recordings&status=official" +
            "&fmt=json&limit=100"
        val releases = JSONObject(paced(url)).optJSONArray("releases") ?: return emptyList()

        val candidates = releases.asList().mapNotNull { release ->
            val mediaArray = release.optJSONArray("media")?.asList() ?: return@mapNotNull null
            val media: List<List<JSONObject>> = mediaArray.map { medium ->
                medium.optJSONArray("tracks")?.asList() ?: emptyList()
            }
            if (media.sumOf { it.size } == 0) return@mapNotNull null
            ReleaseCandidate(release.optText("date"), media)
        }
        if (candidates.isEmpty()) return emptyList()

        val singleMedium = candidates.filter { it.media.size == 1 }
        val pool = singleMedium.ifEmpty { candidates }

        val countFrequency = pool.groupingBy { it.totalTracks }.eachCount()
        val maxFrequency = countFrequency.values.maxOrNull() ?: return emptyList()
        val consensusCount = countFrequency.filterValues { it == maxFrequency }.keys.min()

        val best = pool.filter { it.totalTracks == consensusCount }
            .minByOrNull { it.date ?: "9999" }
            ?: return emptyList()

        return best.media.flatMapIndexed { discIndex, mediumTracks ->
            mediumTracks.map { track ->
                val recording = track.optJSONObject("recording")
                DiscographyTrack(
                    title = track.optString("title").ifBlank { recording?.optString("title").orEmpty() },
                    discNumber = discIndex + 1,
                    trackNumber = track.optInt("position", 0),
                    durationMs = track.optLong("length", 0L).takeIf { it > 0L }
                        ?: recording?.optLong("length", 0L)?.takeIf { it > 0L }
                )
            }
        }
    }

    // --- Tiendas de descarga de una canción ---

    /**
     * Dónde se puede conseguir el archivo de una canción, según los enlaces curados por la
     * comunidad de MusicBrainz: relaciones URL de tipo `purchase for download` y `download for
     * free`, tanto en la propia grabación (su sección "Relationships") como en cada lanzamiento que
     * la contiene (sus "External links"). Es lo que alimenta el botón de tiendas del buscador de
     * fragmentos (ver [com.untar.ultimusic.ui.preview.StoreLinksDialogFragment]).
     *
     * Las tiendas no tienen API pública de búsqueda, y rastrear sus webs es frágil y va contra los
     * términos de varias; estos enlaces, en cambio, son datos abiertos (CC0) y apuntan directamente
     * a la página de la grabación o del lanzamiento. A cambio la cobertura es la que haya añadido la
     * comunidad: una canción a la venta puede salir sin ningún enlace.
     *
     * [isrc] identifica la grabación exacta y es lo primero que se prueba; sin él (o si MusicBrainz
     * no lo conoce) se busca por título+artista. Son entre 3 y 5 peticiones espaciadas por [paced]
     * (unos 4-5 s), así que quien llame debe enseñar un indicador de carga.
     *
     * Una fila por tienda (la primera que aparezca, con las de la grabación por delante de las de
     * los lanzamientos). Se descartan las de Apple: no se puede comprar ni descargar desde Android
     * ni desde su web; también todo lo Bootleg (los lanzamientos con ese status y las grabaciones
     * que solo aparecen en ellos). Las descargas gratis solo se enseñan si no hay NINGUNA tienda de
     * pago: ahí lo normal es que el propio artista la regale; si se vende, un enlace gratis es casi
     * seguro piratería. Vacía —sin lanzar— si no hay ninguna; los fallos de red o del servicio se
     * dejan subir para distinguir "no hay tiendas" de "no se ha podido comprobar".
     */
    suspend fun downloadStores(title: String, artist: String, isrc: String?): List<StoreLink> =
        withContext(Dispatchers.IO) {
            val links = LinkedHashMap<String, StoreLink>()
            for (recordingId in recordingIdsFor(title, artist, isrc)) {
                // Una sola petición trae los enlaces de TODAS las ediciones de esta grabación.
                val releasesUrl = "$BASE_URL/release?recording=$recordingId&inc=url-rels&fmt=json&limit=100"
                val releases = (JSONObject(paced(releasesUrl)).optJSONArray("releases") ?: JSONArray()).asList()
                val legit = releases.filter { !it.optString("status").equals(BOOTLEG_STATUS, ignoreCase = true) }
                // Grabación que solo existe en lanzamientos Bootleg: es bootleg ella también, y sus
                // propios enlaces tampoco se enseñan. Sin ningún lanzamiento no hay nada que lo diga.
                if (releases.isNotEmpty() && legit.isEmpty()) continue

                val recording = JSONObject(paced("$BASE_URL/recording/$recordingId?inc=url-rels&fmt=json"))
                collectStoreLinks(recording.optJSONArray("relations"), links)
                legit.forEach { collectStoreLinks(it.optJSONArray("relations"), links) }
            }
            val all = links.values.toList()
            if (all.any { !it.free }) all.filter { !it.free } else all
        }

    /**
     * Las grabaciones de MusicBrainz que corresponden a la canción, como mucho [MAX_RECORDINGS].
     * Primero por ISRC; si no lo hay, MusicBrainz no lo conoce o la petición falla por otro motivo
     * que un rate limit, por título+artista quedándose solo con los candidatos de título igual
     * (normalizado, ver [TextMatch]) y puntuación alta, y sin "live" en la desambiguación (un
     * directo trae otros enlaces, los de su concierto, no los de la canción de estudio).
     */
    private suspend fun recordingIdsFor(title: String, artist: String, isrc: String?): List<String> {
        if (!isrc.isNullOrBlank()) {
            val fromIsrc = try {
                JSONObject(paced("$BASE_URL/isrc/${URLEncoder.encode(isrc, "UTF-8")}?fmt=json"))
                    .optJSONArray("recordings")?.asList().orEmpty()
                    .map { it.optString("id") }
                    .filter { it.isNotBlank() }
            } catch (limited: ApiRateLimitException) {
                throw limited
            } catch (unknown: IOException) {
                // 404: MusicBrainz no tiene ese ISRC. Se sigue por el buscador de texto.
                emptyList()
            }
            if (fromIsrc.isNotEmpty()) return fromIsrc.take(MAX_RECORDINGS)
        }
        if (title.isBlank()) return emptyList()

        val query = buildString {
            append("recording:").append(luceneQuote(title))
            if (artist.isNotBlank()) append(" AND artist:").append(luceneQuote(artist))
        }
        val url = "$BASE_URL/recording/?query=${URLEncoder.encode(query, "UTF-8")}&fmt=json&limit=5"
        val candidates = JSONObject(paced(url)).optJSONArray("recordings")?.asList().orEmpty()
        return candidates
            .filter {
                it.optInt("score", 0) >= HIGH_SCORE_THRESHOLD &&
                    TextMatch.looselyEqual(title, it.optString("title")) &&
                    !it.optString("disambiguation").contains("live", ignoreCase = true)
            }
            .map { it.optString("id") }
            .filter { it.isNotBlank() }
            .take(MAX_RECORDINGS)
    }

    /** Añade a [into] los enlaces de tienda de [relations] (el array `relations` de una grabación o
     * de un lanzamiento), una vez por tienda: si ya hay uno de esa tienda no se pisa, salvo un gratis por uno de pago. */
    private fun collectStoreLinks(relations: JSONArray?, into: MutableMap<String, StoreLink>) {
        for (relation in relations?.asList().orEmpty()) {
            val type = relation.optString("type")
            if (type !in STORE_RELATION_TYPES) continue
            val url = relation.optJSONObject("url")?.optString("resource")
                ?.takeIf { it.startsWith("http") } ?: continue
            val host = Uri.parse(url).host?.lowercase()?.removePrefix("www.") ?: continue
            if (host == "apple.com" || host.endsWith(".apple.com")) continue
            val name = storeName(host)
            val link = StoreLink(name = name, url = url, free = type == FREE_DOWNLOAD_TYPE)
            // El de pago pisa al gratis de la misma tienda: si no, al descartar los gratis en
            // [downloadStores] se perdería la tienda entera.
            val existing = into[name]
            if (existing == null || (existing.free && !link.free)) into[name] = link
        }
    }

    /** Nombre legible de la tienda a partir del dominio; los que no se reconocen se enseñan tal cual. */
    private fun storeName(host: String): String = when {
        host == "bandcamp.com" || host.endsWith(".bandcamp.com") -> "Bandcamp"
        host.contains("amazon.") -> "Amazon"
        host == "qobuz.com" || host.endsWith(".qobuz.com") -> "Qobuz"
        host == "newgrounds.com" || host.endsWith(".newgrounds.com") -> "Newgrounds"
        else -> host
    }

    // --- Peticiones HTTP ---

    /**
     * GET espaciado al menos [MIN_INTERVAL_MS] desde la petición anterior a este mismo servicio (ver
     * la documentación de la clase): MusicBrainz no reacciona con un 429 reintentable como iTunes o
     * Genius, así que aquí el freno tiene que ir ANTES de mandar la petición, no solo después de un
     * fallo.
     *
     * Aun respetando el ritmo contesta 503 a muchas, porque el límite que salta es el de TODOS sus
     * usuarios juntos (`X-RateLimit-Zone: global`, `Retry-After: 1`): medido el 1 ene 2027, 11 de 15
     * seguidas, pero insistiendo una vez por segundo todas salieron en 4 intentos o menos. Por eso se
     * insiste aquí, para todas las peticiones, y cada intento pasa también por el freno.
     */
    private suspend fun paced(url: String): String {
        var attempt = 1
        while (true) {
            // Si han cerrado la pantalla, no se pide nada más.
            currentCoroutineContext().ensureActive()
            // El candado hace falta desde que hay dos clientes a la vez (la discografía y la búsqueda
            // de países de ArtistCountryFetcher): sin él, los dos leerían la misma marca de tiempo y
            // saldrían juntos.
            pacingLock.withLock {
                val wait = MIN_INTERVAL_MS - (System.currentTimeMillis() - lastRequestAtMs)
                if (wait > 0) delay(wait)
                lastRequestAtMs = System.currentTimeMillis()
            }
            try {
                return HttpJson.get(url = url, service = "MusicBrainz", guard = rateLimitGuard, retryBusy = false)
            } catch (e: HttpStatusException) {
                if (!e.isBusy || attempt++ >= MAX_BUSY_ATTEMPTS) throw e
            }
        }
    }

    private val pacingLock = Mutex()

    /** Intentos por petición con el servicio saturado: unos 13 segundos como mucho. */
    private const val MAX_BUSY_ATTEMPTS = 12

    private fun JSONArray.asList(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }

    /** Envuelve [value] entre comillas para una búsqueda de frase exacta en Lucene (el lenguaje de
     *  consulta de MusicBrainz), escapando las comillas y barras invertidas que pudiera traer. */
    private fun luceneQuote(value: String): String =
        "\"${value.replace("\\", "\\\\").replace("\"", "\\\"")}\""
}
