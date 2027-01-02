package com.untar.ultimusic.playback

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.untar.ultimusic.appearance.DynamicColor
import com.untar.ultimusic.data.LyricsAutoFetcher
import com.untar.ultimusic.data.libraryrepository.LibraryRepository
import com.untar.ultimusic.data.RepeatMode
import com.untar.ultimusic.data.RepeatModeStore
import com.untar.ultimusic.model.Song
import com.untar.ultimusic.playback.playbackservice.EqualizerEffects
import com.untar.ultimusic.playback.playbackservice.EqualizerSettings
import com.untar.ultimusic.playback.playbackservice.PlayQueue
import com.untar.ultimusic.playback.playbackservice.PlaybackStateStore
import com.untar.ultimusic.playback.playbackservice.QueueAwarePlayer
import com.untar.ultimusic.playback.playbackservice.SleepTimer
import com.untar.ultimusic.playback.playbackservice.SongAccent
import com.untar.ultimusic.playback.playbackservice.VolumeBoost
import com.untar.ultimusic.playback.playbackservice.mediaItemOf
import com.untar.ultimusic.playback.playbackservice.playbackErrorMessage
import com.untar.ultimusic.services.storage.SafStorage
import com.untar.ultimusic.ui.MainActivity
import com.untar.ultimusic.ui.PlaybackProgress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * El motor de reproducción de verdad: dueño del [ExoPlayer], de los seis efectos de audio
 * (amplificador + ecualizador), de la cola en memoria y de su persistencia entre procesos. Antes
 * todo esto vivía en `PlayerViewModel` (ver [com.untar.ultimusic.ui.PlayerViewModel]); se ha
 * trasladado aquí, a un `Service`, para que la reproducción sobreviva a que el usuario cierre la
 * aplicación o apague la pantalla, y para poder mostrar la notificación con controles que pide
 * este fichero (ver la cabecera de [UltiMusicNotificationProvider]).
 *
 * **Por qué un `Service` y no un `ViewModel`.** Un `AndroidViewModel` como el de antes vive
 * mientras vive la `Activity`: en cuanto Android decide recuperar memoria quitando la aplicación
 * de "recientes", su `ViewModelStore` se destruye (`onCleared()`) y con él el `ExoPlayer`, aunque
 * el proceso siguiera vivo un instante más. Un `Service` en primer plano (con notificación) es la
 * pieza que el sistema operativo respeta: mientras haya una notificación de reproducción activa, no
 * mata el proceso, y `android:stopWithTask="false"` (ver `AndroidManifest.xml`) evita que cerrar la
 * aplicación desde recientes se lleve el `Service` por delante si en ese momento está sonando algo.
 *
 * **Por qué `MediaSessionService` y no un `Service` a secas.** [MediaSessionService] es la clase de
 * Media3 pensada exactamente para esto: envuelve el [ExoPlayer] en una [MediaSession] y, a cambio,
 * regala gratis buena parte de lo que pide un reproductor "de verdad" — la notificación con
 * [MediaStyle][androidx.media3.session.MediaStyleNotificationHelper.MediaStyle] (que es la única
 * forma de que la notificación sea también operable desde la pantalla de bloqueo) y responder a los
 * botones de auriculares Bluetooth. Eso sí sale de fábrica por el simple hecho de crear la
 * [MediaSession]; no hay una sola línea de código aquí que lo implemente a mano.
 *
 * Lo que **no** sale de fábrica, aunque uno lo dé por supuesto, es convivir con las demás
 * aplicaciones: ceder el audio cuando entra una llamada u otro reproductor, y pausarse al
 * desenchufar los auriculares. Eso son dos opciones del `ExoPlayer` de dentro y hay que pedirlas
 * explícitamente al construirlo (ver [player]); tenerlo envuelto en una [MediaSession] no las activa.
 *
 * **Por qué sigue habiendo una cola en memoria en vez de dársela entera al `ExoPlayer`.** El diseño
 * de toda la vida de UltiMusic es cargar **una** canción cada vez (`player.setMediaItem`, no
 * `setMediaItems`) y decidir la siguiente con lógica propia — importante para la "cola suelta" que
 * sigue con una canción al azar al agotarse (ver [PlayQueue]) y para que
 * [skipToNext]/[skipToPrevious] entiendan listas, géneros, álbumes... Como el `ExoPlayer`
 * de dentro por tanto NUNCA tiene más de un elemento en su propia lista, no sabe avanzar/retroceder
 * por sí solo; [QueueAwarePlayer] es el envoltorio que le enseña a la sesión (y por tanto a la
 * notificación y a la pantalla de bloqueo) a llamar a los métodos de aquí en vez de a los suyos.
 *
 * **Cómo habla con la interfaz.** `PlayerViewModel` (con ámbito de `MainActivity`) ya no tiene
 * ningún estado propio: al construirse arranca este `Service` (si no estaba ya arrancado) y expone
 * exactamente los mismos `StateFlow` que antes, pero rellenados a partir de los de aquí (ver
 * [instanceFlow] y `PlayerViewModel.serviceState`). Así ningún fragmento ni adaptador de la
 * aplicación ha tenido que cambiar una sola línea: siguen hablando con `PlayerViewModel` exactamente
 * igual que siempre.
 */
class PlaybackService : MediaSessionService() {

    /**
     * Ámbito de corrutinas del propio Service: vive mientras vive el proceso, se cancela en
     * [onDestroy]. `Dispatchers.Main.immediate` a propósito, igual que el `viewModelScope` que
     * tenía antes esta misma lógica: el `ExoPlayer` (como cualquier `Player` de Media3) solo se
     * puede tocar desde el hilo de su `Looper` de aplicación, que aquí es el principal. Sin esto,
     * las corrutinas caerían en `Dispatchers.Default` (un hilo de fondo cualquiera) y cualquier
     * llamada al reproductor desde dentro de un `launch` reventaría.
     */
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** Cuenta lo que suena de verdad cada canción para UltiMusic Recount (ver [PlayTracker]). */
    private val playTracker by lazy { PlayTracker(this) }

    private lateinit var mediaSession: MediaSession

    // Igual que en LibraryRepository/DynamicColor: hace falta un Context para construirlo, y un
    // Service NO tiene un Context válido hasta que el sistema llama a onCreate() (antes de eso, el
    // constructor no lo ha "adjuntado" todavía). `by lazy` difiere la construcción hasta el primer
    // uso de verdad, que siempre pasa después de onCreate().
    private val library by lazy { LibraryRepository.get(this) }

    /** La cola (ver [PlayQueue]): lo que suena y lo que viene después. */
    val playQueue by lazy {
        PlayQueue(serviceScope, library.songs) { shouldPlay -> loadCurrent(shouldPlay ?: player.playWhenReady) }
    }

    private val stateStore by lazy { PlaybackStateStore(this, library) }

    private val audioPrefs by lazy { getSharedPreferences("audio_settings", Context.MODE_PRIVATE) }
    val volumeBoost by lazy { VolumeBoost(this, audioPrefs, player.audioSessionId) }
    val equalizer by lazy { EqualizerSettings(audioPrefs, EqualizerEffects(player.audioSessionId)) }

    private val _currentSong = MutableStateFlow<Song?>(null)
    val currentSong = _currentSong.asStateFlow()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying = _isPlaying.asStateFlow()

    /** El color de acento de lo que suena. */
    val accent by lazy { SongAccent(this, serviceScope, currentSong) }

    private val _progress = MutableStateFlow(PlaybackProgress())
    val progress = _progress.asStateFlow()

    /**
     * Se incrementa cada vez que [refreshSong] sustituye una canción por su versión recién
     * guardada, aunque por casualidad quede exactamente igual que la anterior (`Song.equals`) —
     * puede pasar con la carátula, porque el editor de metadatos reutiliza el mismo nombre de
     * archivo al reemplazar una imagen (ver
     * [CoverArt.reserveFileName][com.untar.ultimusic.covers.CoverArt.reserveFileName]).
     *
     * Sin esto, en ese caso concreto [_currentSong] y la cola no reemitirían de verdad
     * (`MutableStateFlow` conflaría el valor nuevo con el viejo por ser iguales), así que ninguna
     * vista que muestre esa carátula se enteraría del cambio. [SongAccent.update] no tiene este problema
     * porque es una llamada directa, no algo que dependa de que un StateFlow reemita; por eso el
     * acento sí se refrescaba solo y la imagen no. Quien pinte una carátula sacada de
     * `currentSong`/`queue` debe recargarla también cuando esto cambie, no solo cuando esos flujos
     * cambien.
     */
    private val _coverRevision = MutableStateFlow(0)
    val coverRevision = _coverRevision.asStateFlow()

    private val _missingFile = MutableSharedFlow<Song>(extraBufferCapacity = 1)
    val missingFile = _missingFile.asSharedFlow()

    /** Avisa cuando una canción ha fallado al reproducirse (tras reintentarlo una vez, ver
     *  [Player.Listener.onPlayerError] en [player]) y se ha saltado a la siguiente. Ya viene
     *  formateado en español, con el motivo si se ha podido identificar (ver [playbackErrorMessage]). */
    private val _playbackError = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val playbackError = _playbackError.asSharedFlow()

    /** Id de la canción a la que ya se le ha dado su único reintento tras un [PlaybackException]
     *  (ver [onPlayerError][Player.Listener.onPlayerError] en [player]). Se limpia al cargar
     *  cualquier canción por el camino normal ([loadCurrent]), así que un reintento solo cuenta
     *  para el intento que lo disparó, no para una repetición posterior de la misma canción. */
    private var errorRetrySongId: Long? = null

    private var loadJob: Job? = null

    /**
     * La restauración de la cola guardada, mientras está en marcha (ver [restorePlaybackState]).
     * Resolver los ids contra la base de datos es asíncrono, así que un Service recién creado —el
     * que revive `MainActivity.onResume` al volver de segundo plano— pasa un rato con [playQueue]
     * vacía aunque haya estado guardado. Las órdenes que dependen de la
     * cola esperan a que esto termine en vez de caer en saco roto (ver [withQueue]).
     */
    private var restoreJob: Job? = null

    /**
     * El reproductor. Las dos opciones del constructor son las que convierten un `ExoPlayer` "pelado"
     * en uno que se porta bien con el resto del móvil; **ninguna de las dos viene puesta de fábrica**,
     * hay que pedirlas a mano aunque haya una [MediaSession] por medio:
     *
     * - **[ExoPlayer.Builder.setAudioAttributes] con `handleAudioFocus = true`.** Es lo que hace que
     *   el reproductor pida el foco de audio al empezar y lo suelte al parar, y —lo que de verdad se
     *   nota— que reaccione cuando otro se lo quita: baja el volumen solo mientras suena un aviso del
     *   navegador ("ducking"), se pausa al entrar una llamada o al ponerse a sonar otra aplicación de
     *   música, y vuelve al terminar. Sin esto, UltiMusic seguía sonando por encima de todo lo demás.
     *   Las `AudioAttributes` que se le pasan (`USAGE_MEDIA` + `CONTENT_TYPE_MUSIC`) son, además, lo
     *   que le dice al sistema que esto es música: sirven para que el volumen que se ajuste sea el de
     *   multimedia y para que el móvil lo enrute donde toca.
     * - **[ExoPlayer.Builder.setHandleAudioBecomingNoisy].** Pausa al desenchufar los auriculares o al
     *   desconectarse los Bluetooth, en vez de ponerse a sonar de golpe por el altavoz del móvil.
     *
     * (No confundir con el aviso de auriculares de [VolumeBoost], que mira los aparatos conectados por
     * otro motivo completamente distinto: el tope del amplificador de volumen.)
     */
    private val player: ExoPlayer by lazy {
        // Búsqueda por bitrate constante: los formatos sin índice (AAC en ADTS crudo, `.aac`, y los
        // MP3/AMR sin cabecera Xing/VBRI) salen como "no se puede buscar" por defecto y la barra
        // de progreso no deja saltar. Con esto se estima la posición a partir del bitrate, que en
        // esos archivos es exacta (CBR) o casi (VBR).
        val extractors = DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true)
        ExoPlayer.Builder(this, DefaultMediaSourceFactory(this, extractors))
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ true
            )
            .setHandleAudioBecomingNoisy(true)
            .build()
            .apply {
                addListener(object : Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        _isPlaying.value = isPlaying
                        // Al contador de escuchas se le pasa `player.isPlaying`, NO el `isPlaying`
                        // que trae el aviso, y la diferencia importa: cuando una canción termina,
                        // onPlaybackStateChanged(STATE_ENDED) llama a next() ahí mismo, y el aviso
                        // de "ya no suena" de la canción VIEJA se entrega DESPUÉS de que la nueva ya
                        // haya abierto su sesión (Media3 encola los avisos que se generan mientras
                        // los está repartiendo). Con el valor del parámetro, ese aviso rezagado
                        // pausaría una sesión recién nacida; leyendo el estado real del reproductor
                        // en este instante, se responde a lo que pasa ahora y no a lo que pasó.
                        playTracker.setPlaying(player.isPlaying)
                    }

                    override fun onPlaybackStateChanged(state: Int) {
                        // Al terminar una canción, avanzamos solos a la siguiente.
                        // Con "repetir una" (ver RepeatModeStore) se vuelve a cargar la misma: pasa
                        // por loadCurrent para que cada vuelta cuente como una escucha más.
                        if (state == Player.STATE_ENDED) {
                            if (RepeatModeStore.mode.value == RepeatMode.ONE && _currentSong.value != null) {
                                loadCurrent(shouldPlay = true)
                            } else {
                                playQueue.next()
                            }
                        }
                    }

                    /**
                     * Un salto explícito dentro de la canción (arrastrar la barra de progreso,
                     * `seekToFraction`...), para [PlayTracker]: solo interesa `SEEK`, que es el
                     * motivo que Media3 da para "el propio código ha pedido esta posición", a
                     * diferencia de un cambio de posición por avanzar sonando normal (que ni
                     * siquiera dispara este aviso) o por pasar a la siguiente canción
                     * (`AUTO_TRANSITION`/`REMOVE`, que además llegan con la canción vieja ya
                     * cerrada por `playTracker.start` de la nueva).
                     */
                    override fun onPositionDiscontinuity(
                        oldPosition: Player.PositionInfo,
                        newPosition: Player.PositionInfo,
                        reason: Int
                    ) {
                        if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                            playTracker.onSeek(oldPosition.positionMs, newPosition.positionMs)
                        }
                    }

                    /**
                     * Sin esto el reproductor se queda mudo para siempre en cuanto una canción falla
                     * al cargar (archivo puntualmente ilegible, fallo del decodificador...): a
                     * diferencia de STATE_ENDED, un error dejar al ExoPlayer parado en STATE_IDLE y
                     * NO avanza solo a la siguiente. Aquí se le da a la canción problemática un único
                     * reintento (`player.prepare()` desde STATE_IDLE con error limpia el error y
                     * vuelve a intentar cargar el mismo MediaItem); si vuelve a fallar, se salta y se
                     * avisa por qué con un Toast (ver [playbackError] / `MainActivity`).
                     */
                    override fun onPlayerError(error: PlaybackException) {
                        val song = _currentSong.value ?: return
                        if (errorRetrySongId != song.id) {
                            errorRetrySongId = song.id
                            player.prepare()
                            return
                        }
                        errorRetrySongId = null
                        serviceScope.launch { _playbackError.emit(playbackErrorMessage(song, error)) }
                        playQueue.next()
                    }
                })
            }
    }

    // ===================================================================================
    // Ciclo de vida del Service.
    // ===================================================================================

    override fun onCreate() {
        super.onCreate()

        // Se crean ya: cargan lo guardado, aplican los efectos antes de que suene nada y se quedan
        // pendientes de los ajustes.
        equalizer
        volumeBoost
        accent

        serviceScope.launch {
            while (isActive) {
                if (player.playbackState != Player.STATE_IDLE) {
                    _progress.value = PlaybackProgress(
                        positionMs = player.currentPosition.coerceAtLeast(0L),
                        durationMs = player.duration.takeIf { it > 0 } ?: 0L
                    )
                }
                delay(500)
            }
        }
        SleepTimer(serviceScope, isPlaying) { if (player.isPlaying) player.pause() }
        restorePlaybackState()

        mediaSession = MediaSession.Builder(this, QueueAwarePlayer(player, playQueue, ::skipToNext, ::skipToPrevious))
            .setSessionActivity(openAppPendingIntent())
            .setBitmapLoader(CoverBitmapLoader(this))
            .build()
        addSession(mediaSession)
        setMediaNotificationProvider(UltiMusicNotificationProvider(this))

        // ÚLTIMA línea a propósito: publicarse en [_instance] es lo que destraba las órdenes que
        // `PlayerViewModel` hubiera dejado pendientes (ver su `withService`), y esas órdenes pueden
        // llamar a cualquier cosa de aquí. Si esto estuviera al principio de onCreate —como estaba—,
        // una orden pendiente podría entrar con el `mediaSession` todavía sin construir.
        _instance.value = this
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession = mediaSession

    // No hace falta sobreescribir onTaskRemoved (cerrar la aplicación desde "recientes"):
    // MediaSessionService ya trae por defecto exactamente el comportamiento que hace falta —
    // sigue en marcha si algo está sonando (gracias también a `stopWithTask="false"` en el
    // manifiesto) y se para solo, limpiamente, si no lo está.

    override fun onDestroy() {
        savePlaybackState()
        // Antes de soltar el reproductor y de cancelar serviceScope: cierra la escucha en curso (si ya
        // estaba anotada, le pone al día el tiempo escuchado). [PlayTracker] escribe desde un scope propio justo
        // para que la cancelación de más abajo no se la lleve por delante a mitad.
        playTracker.flush()
        volumeBoost.release()
        equalizer.release()
        mediaSession.release()
        player.release()
        serviceScope.cancel()
        _instance.value = null
        super.onDestroy()
    }

    private fun openAppPendingIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
        return PendingIntent.getActivity(this, 0, intent, flags)
    }

    /** Busca una canción por id entre lo que hay en memoria (la cola, o la que suena). Lo usa
     *  [CoverBitmapLoader] para resolver la carátula que pide la notificación. */
    fun findSong(id: Long): Song? =
        playQueue.queue.value.firstOrNull { it.id == id } ?: _currentSong.value?.takeIf { it.id == id }

    // ===================================================================================
    // Persistencia del estado de reproducción entre procesos (ver [PlaybackStateStore]).
    // ===================================================================================

    fun savePlaybackState() {
        when {
            playQueue.current != null -> stateStore.save(playQueue.state(), currentPositionMs())
            // La guardada aún se está recuperando: borrarla ahora sería perderla.
            restoreJob?.isActive == true -> return
            else -> stateStore.clear()
        }
    }

    private fun restorePlaybackState() {
        if (stateStore.isEmpty) return
        restoreJob = serviceScope.launch {
            val saved = stateStore.load() ?: return@launch
            // Resolver la cola guardada contra la base de datos es una llamada suspend: tarda lo
            // suyo, y en ese hueco el usuario ya puede haber tocado una canción (una orden que
            // `PlayerViewModel` tenía pendiente y que se ejecuta en cuanto este Service se publica).
            // Si eso ha pasado, la cola de verdad es la suya y NO se pisa: sin esto, el toque se
            // quedaba a medias — la canción elegida saltaba de vuelta a la cola vieja y, encima, en
            // pausa, porque aquí abajo se recarga con shouldPlay = false.
            if (playQueue.queue.value.isNotEmpty()) return@launch
            playQueue.restore(saved.queue)
            loadCurrent(shouldPlay = false, seekToMs = saved.positionMs)
        }
    }

    /** Darle a siguiente/anterior a mano con "repetir una" pasa a "repetir todo", como en Spotify. */
    private fun leaveRepeatOne() {
        if (RepeatModeStore.mode.value == RepeatMode.ONE) RepeatModeStore.set(RepeatMode.ALL)
    }

    /**
     * Ejecuta [command] cuando la cola ya esté puesta. Con el Service recién creado, [_instance] se
     * publica al final de [onCreate] y eso destraba al instante la orden que `PlayerViewModel`
     * tuviera pendiente (ver su `withService`), pero [restorePlaybackState] todavía está resolviendo
     * los ids contra la base de datos: [playQueue] está vacía. Una orden de
     * "siguiente"/"anterior"/"play" que entrara en ese instante se evaluaba contra esa cola vacía y
     * no hacía nada, en silencio y para siempre. Aquí se espera a que la restauración aterrice.
     *
     * Las órdenes que TRAEN su propia cola (tocar una canción, una ficha…) no pasan por aquí a propósito:
     * mandan ellas, y la restauración ya se aparta sola si se le adelantan.
     */
    private fun withQueue(command: () -> Unit) {
        val job = restoreJob
        if (job == null || !job.isActive || playQueue.queue.value.isNotEmpty()) {
            command()
            return
        }
        serviceScope.launch {
            job.join()
            command()
        }
    }

    /**
     * "Anterior": si la canción actual lleva sonando más de [SKIP_PREVIOUS_RESTART_THRESHOLD_MS], la
     * reinicia desde el principio en vez de saltar a la de antes — igual que el resto de
     * reproductores (Spotify, YouTube Music…): pasados los primeros segundos, lo más probable es que
     * el usuario quiera repetir esta, no la anterior. Por debajo del umbral se comporta como siempre.
     */
    fun skipToPrevious() = withQueue {
        leaveRepeatOne()
        if (player.currentPosition > SKIP_PREVIOUS_RESTART_THRESHOLD_MS) {
            player.seekTo(0)
        } else {
            playQueue.jumpTo(playQueue.currentIndex.value - 1)
        }
    }

    fun skipToNext() = withQueue {
        leaveRepeatOne()
        // Mismo camino que el avance automático al acabarse una canción (incluido "repetir todo").
        playQueue.next()
    }

    /**
     * Carga en el reproductor la canción que toca según [playQueue].
     *
     * **Por qué el camino normal es SÍNCRONO.** Aquí se llega, entre otros sitios, desde
     * `onPlaybackStateChanged(STATE_ENDED)`: al acabarse una canción hay que encadenar la siguiente.
     * Antes todo esto vivía dentro de un `serviceScope.launch`, así que entre que terminaba una
     * canción y empezaba la otra había un ida y vuelta a [Dispatchers.IO] (lo pide
     * [LibraryRepository.resolvePlayablePath]) durante el cual el `ExoPlayer` se quedaba parado en
     * `STATE_ENDED`. En ese hueco Media3 hace lo que debe: rehace la notificación viéndola ya como
     * "nada sonando" (ver `showPauseButton` en [UltiMusicNotificationProvider]) y saca el Service del
     * primer plano. Si el sistema aprovechaba para pararlo, [onDestroy] cancelaba [serviceScope] y
     * con él la corrutina que iba a cargar la canción siguiente: la reproducción se quedaba muerta
     * **sin error ni aviso ninguno**, que es exactamente el síntoma de "se acaba la última canción de
     * la cola y no ocurre absolutamente nada".
     *
     * Que el Service se muera ahí ya no debería pasar —`PlayerViewModel` lo mantiene *enlazado*, no
     * solo arrancado, ver su cabecera—, pero el camino síncrono se queda igualmente: no depender de
     * que una corrutina sobreviva para encadenar la canción siguiente es lo correcto por sí solo, y
     * de paso el reproductor deja de pasar por `STATE_ENDED` entre canción y canción.
     *
     * Con el camino rápido aquí abajo, la canción siguiente entra en el reproductor dentro de la
     * misma llamada que avisó del final: el reproductor no llega a quedarse quieto en `STATE_ENDED`,
     * la notificación no parpadea a "parado" y no hay corrutina que se pueda quedar a medias.
     * Comprobar que el archivo sigue donde dice la base de datos es un `stat()` sobre almacenamiento
     * local (microsegundos), nada que ver con leer etiquetas o recorrer carpetas; solo cuando ESO
     * falla —el usuario ha movido el archivo— se pasa al camino lento de siempre, que sí necesita
     * segundo plano y donde el retraso ya no importa porque la reproducción se ha cortado igualmente.
     */
    private fun loadCurrent(shouldPlay: Boolean = true, seekToMs: Long = 0L) {
        val song = playQueue.current ?: return
        _currentSong.value = song
        accent.update(song)
        // loadCurrent() es el único punto por el que pasa CUALQUIER cambio de canción actual (tocarla,
        // avance automático, saltar en la cola del iPod, continuación aleatoria, volver a abrir la app),
        // así que basta este único hook para que quede registrada exactamente una vez.
        playQueue.recordPlayed()
        // Y por el mismo motivo (este es el único punto por el que pasa cualquier cambio de canción
        // actual), aquí se cierra la sesión de escucha de la canción anterior -que se anota para
        // UltiMusic Recount en cuanto pasa del 70%, ver PlayTracker- y se abre la de esta. A
        // diferencia del historial de listas, el contador NO mira de qué colección venga la cola:
        // todo lo que suene cuenta, salga de una lista, de un género o de la cola suelta.
        playTracker.start(song)
        // Y lo mismo para la letra: si la canción no tiene, se busca en lrclib.net ahora.
        autoFetchLyrics(song)
        // Cualquier carga por el camino normal es un intento nuevo y limpio, aunque sea la misma
        // canción que acaba de fallar (p. ej. repetir la cola): el reintento de onPlayerError no
        // pasa por aquí (llama a player.prepare() directamente), así que esto no le pisa nada.
        errorRetrySongId = null

        loadJob?.cancel()

        // Una canción "suelta" (Abrir con UltiMusic, ver OpenedFileHandler) trae su
        // propio URI ya completo (`content://`/`file://`, nunca catalogada, `resolvePlayablePath` no
        // sabría qué hacer con ella): se reproduce tal cual, sin comprobar nada más. Una catalogada
        // usa su docPath (ver SongEntity.filePath), que sí se puede comprobar con SafStorage.
        val isAdHoc = "://" in song.filePath
        if (isAdHoc || (!song.filePath.startsWith("/") && SafStorage.exists(applicationContext, song.filePath))) {
            startPlayback(song, song.filePath, shouldPlay, seekToMs)
            return
        }

        // Camino lento: la ruta guardada se ha quedado obsoleta y hay que buscar el archivo por
        // nombre por toda la fonoteca (ver [LibraryRepository.resolvePlayablePath]).
        loadJob = serviceScope.launch {
            val path = library.resolvePlayablePath(song)
            if (path == null) {
                player.stop()
                // Si aún no hay carpeta concedida (instalación limpia: la cola guardada se restaura
                // al arrancar, antes de que el usuario conceda UltiMusic) TODOS los archivos
                // "faltan", y avisar de uno en concreto sería mentira: es solo falta de permiso.
                if (library.libraryFolderReadable()) {
                    _missingFile.emit(song)
                    // Y se reconcilia la fonoteca con el disco: la fila de este archivo (y cualquier
                    // otra que haya desaparecido igual) se da de baja y los flujos de Room repintan
                    // todos los recyclers, así que la canción no vuelve a salir en ninguna lista.
                    library.reconcile()
                }
                return@launch
            }
            rewritePath(song, path)
            startPlayback(song, path, shouldPlay, seekToMs)
        }
    }

    private fun startPlayback(song: Song, path: String, shouldPlay: Boolean, seekToMs: Long) {
        player.setMediaItem(mediaItemOf(song, path))
        if (seekToMs > 0L) player.seekTo(seekToMs)
        player.prepare()
        if (shouldPlay) player.play() else player.pause()
    }

    private fun rewritePath(song: Song, path: String) {
        val fixed = song.copy(filePath = path)
        playQueue.replace(fixed)
        if (_currentSong.value?.id == song.id) _currentSong.value = fixed
    }

    /**
     * Rellenado automático de letra al reproducir (ver [LyricsAutoFetcher]). Una canción "suelta"
     * (Abrir con UltiMusic) no está en la BD, así que no hay dónde guardarla. Al guardarse, la
     * canción releída de Room se mete en la cola con [refreshSong]: así el iPod (que lee
     * [currentSong]) la pinta al momento, y el resto de pantallas ya se enteran solas por Room.
     */
    private fun autoFetchLyrics(song: Song) {
        if (song.id <= 0L || "://" in song.filePath) return
        if (!LyricsAutoFetcher.needsSearch(song)) return
        serviceScope.launch {
            // La copia de la cola puede ir desfasada (p. ej. un "no encontrada" guardado hace un
            // rato no la toca): se decide con la fila de Room de ahora.
            val fresh = library.songsByIds(listOf(song.id)).firstOrNull() ?: return@launch
            if (!LyricsAutoFetcher.needsSearch(fresh)) return@launch
            LyricsAutoFetcher.fetchAndSave(this@PlaybackService, fresh)?.let(::refreshSong)
        }
    }

    /**
     * Sustituye la canción [fresh] (por su id) en la cola y, si es la que suena, en [_currentSong],
     * por esta versión recién guardada — TODOS sus campos, no solo la carátula. Se llama tras
     * cualquier guardado del editor de metadatos: sin esto, la letra, el título o cualquier otro
     * campo editado de la canción que suena de verdad se quedaban con el valor viejo hasta que
     * arrancaba otra canción (que sí recarga [Song] fresca desde el repositorio, ver [loadCurrent]), por
     * mucho que Room ya tuviera el cambio guardado.
     */
    fun refreshSong(fresh: Song) {
        playQueue.replace(fresh)
        _coverRevision.value++
        if (_currentSong.value?.id == fresh.id) {
            _currentSong.value = fresh
            accent.update(fresh)
        }
    }

    fun seekToFraction(fraction: Float) {
        val duration = player.duration
        if (duration > 0) {
            player.seekTo((duration * fraction.coerceIn(0f, 1f)).toLong())
        }
    }

    fun togglePlayPause() = withQueue {
        if (_currentSong.value == null) return@withQueue
        if (player.isPlaying) player.pause() else player.play()
    }

    fun currentPositionMs(): Long = player.currentPosition.coerceAtLeast(0L)

    companion object {
        /**
         * El propio `Service` en cuanto está arrancado (null mientras no lo está). Es el "puente"
         * que usa `PlayerViewModel` para reenviarle todas sus llamadas y sus `StateFlow`: no es una
         * conexión de verdad entre procesos (esto no lo necesita: `PlayerViewModel` y este `Service`
         * viven siempre en el mismo proceso de la aplicación), así que basta con esto en vez de
         * pasar por el `IBinder` de un `bindService`.
         *
         * Ojo, que `PlayerViewModel` **sí** hace `bindService` (ver su `ensureServiceRunning`), pero
         * para otra cosa completamente distinta: para que Android no pueda parar el `Service`
         * mientras la aplicación esté viva. Ese enlace no se usa para hablar; el `IBinder` que
         * devuelve se tira. Para hablar está esto.
         */
        private val _instance = MutableStateFlow<PlaybackService?>(null)
        val instanceFlow = _instance.asStateFlow()

        /** Ver [skipToPrevious]. */
        private const val SKIP_PREVIOUS_RESTART_THRESHOLD_MS = 5_000L
    }
}
