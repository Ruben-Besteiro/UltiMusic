package com.untar.ultimusic.playback

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.audiofx.BassBoost
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.media.audiofx.PresetReverb
import android.media.audiofx.Virtualizer
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.untar.ultimusic.R
import com.untar.ultimusic.data.AccentThemePreferences
import com.untar.ultimusic.data.DynamicColorPreferences
import com.untar.ultimusic.data.library.LibraryRepository
import com.untar.ultimusic.data.LyricsAutoFetcher
import com.untar.ultimusic.data.SleepTimerPreferences
import com.untar.ultimusic.model.Song
import com.untar.ultimusic.ui.CollectionKind
import com.untar.ultimusic.ui.EqBand
import com.untar.ultimusic.ui.EqPreset
import com.untar.ultimusic.ui.MainActivity
import com.untar.ultimusic.ui.PlaybackProgress
import com.untar.ultimusic.ui.boostGainDb
import com.untar.ultimusic.ui.BOOST_LIMIT_PERCENT
import com.untar.ultimusic.ui.BOOST_MAX_PERCENT
import com.untar.ultimusic.ui.BOOST_MIN_PERCENT
import com.untar.ultimusic.util.RepeatMode
import com.untar.ultimusic.util.RepeatModeStore
import com.untar.ultimusic.util.CoverArt
import com.untar.ultimusic.util.DynamicColor
import com.untar.ultimusic.util.Headphones
import com.untar.ultimusic.util.PlaylistHistoryStore
import com.untar.ultimusic.util.PlaylistResumeStore
import com.untar.ultimusic.util.CollectionShuffleStore
import com.untar.ultimusic.util.SafStorage
import com.untar.ultimusic.util.artistDisplay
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
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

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
 * sigue con una canción al azar al agotarse (ver [continueWithRandomSong]) y para que
 * [next]/[skipToNext]/[skipToPrevious] entiendan listas, géneros, álbumes... Como el `ExoPlayer`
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

    private val playbackPrefs: SharedPreferences by lazy {
        getSharedPreferences("playback_state", Context.MODE_PRIVATE)
    }

    private val _queue = MutableStateFlow<List<Song>>(emptyList())
    val queue = _queue.asStateFlow()

    private val _currentIndex = MutableStateFlow(0)
    val currentIndex = _currentIndex.asStateFlow()

    private val _isLooseQueue = MutableStateFlow(false)
    val isLooseQueue = _isLooseQueue.asStateFlow()

    private val librarySongsPool = MutableStateFlow<List<Song>>(emptyList())

    /**
     * Cola que CRECE de una en una: la de un artista, un género o una etiqueta (ver [startGrowing]).
     * En vez de meter todas sus canciones de golpe, la cola empieza con la tocada y, cada vez que
     * se acaba, se elige la siguiente en ese momento (ver [growAndAdvance]). Nunca se repite ninguna,
     * y cuando se acaban la cola se para.
     *
     * @property kind de qué tipo de ficha viene (decide qué aleatorio mira, ver [CollectionShuffleStore]).
     * @property pool todas sus canciones, en el orden del ojo de la ficha en el momento de tocarla.
     * @property used las que ya han entrado en la cola en esta sesión (la tocada incluida).
     * @property cursor posición en [pool] de la última que entró: sin aleatorio se sigue desde ahí.
     */
    private data class Growing(
        val kind: CollectionKind,
        val pool: List<Song>,
        val used: Set<Long>,
        val cursor: Int
    )

    private var growing: Growing? = null

    /**
     * Si la cola que crece todavía tiene canciones por sonar al acabarse lo que hay en la cola. La
     * usan el iPod (para avisar de que la cola seguirá sola en vez de decir que se ha acabado) y
     * "siguiente" de la notificación (ver [QueueAwarePlayer.hasNextMediaItem]).
     */
    private val _canGrow = MutableStateFlow(false)
    val canGrow = _canGrow.asStateFlow()

    /**
     * Las canciones de un álbum o una lista en su orden de verdad, tal como llegaron a
     * [playCollection]: si su aleatorio se quita a mitad de reproducción, lo que queda por sonar
     * vuelve a este orden (ver [onShuffleChanged]). Null si la cola no es de un álbum ni de una lista.
     */
    private var collectionBase: List<Song>? = null

    private val _currentSong = MutableStateFlow<Song?>(null)
    val currentSong = _currentSong.asStateFlow()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying = _isPlaying.asStateFlow()

    private val _progress = MutableStateFlow(PlaybackProgress())
    val progress = _progress.asStateFlow()

    private val _accentColor = MutableStateFlow(DynamicColor.DEFAULT)
    val accentColor = _accentColor.asStateFlow()

    /**
     * Se emite justo DESPUÉS de que [accentColor] tenga el color de [song] ya extraído de su carátula.
     * Sirve para que la interfaz arranque a la vez el fundido del acento y el de la tarjeta de lo que
     * suena (si no, ésta empezaría en cuanto cambia la canción y el acento medio segundo después).
     * [seq] hace que se emita aunque la canción y el color no cambien.
     */
    data class AccentUpdate(val song: Song?, val seq: Int)

    private val _accentUpdate = MutableStateFlow(AccentUpdate(null, 0))
    val accentUpdate = _accentUpdate.asStateFlow()

    /**
     * Se incrementa cada vez que [refreshSong] sustituye una canción por su versión recién
     * guardada, aunque por casualidad quede exactamente igual que la anterior (`Song.equals`) —
     * puede pasar con la carátula, porque el editor de metadatos reutiliza el mismo nombre de
     * archivo al reemplazar una imagen (ver
     * [CoverArt.reserveFileName][com.untar.ultimusic.util.CoverArt.reserveFileName]).
     *
     * Sin esto, en ese caso concreto [_currentSong] y [_queue] no reemitirían de verdad
     * (`MutableStateFlow` conflaría el valor nuevo con el viejo por ser iguales), así que ninguna
     * vista que muestre esa carátula se enteraría del cambio. `updateAccent` no tiene este problema
     * porque es una llamada directa, no algo que dependa de que un StateFlow reemita; por eso el
     * acento sí se refrescaba solo y la imagen no. Quien pinte una carátula sacada de
     * `currentSong`/`queue` debe recargarla también cuando esto cambie, no solo cuando esos flujos
     * cambien.
     */
    private val _coverRevision = MutableStateFlow(0)
    val coverRevision = _coverRevision.asStateFlow()

    private val _currentPlaylistName = MutableStateFlow<String?>(null)
    val currentPlaylistName = _currentPlaylistName.asStateFlow()

    private val _currentCollectionKind = MutableStateFlow<CollectionKind?>(null)
    val currentCollectionKind = _currentCollectionKind.asStateFlow()

    private val _missingFile = MutableSharedFlow<Song>(extraBufferCapacity = 1)
    val missingFile = _missingFile.asSharedFlow()

    private val _currentSongAddedToQueue = MutableSharedFlow<Song>(extraBufferCapacity = 1)
    val currentSongAddedToQueue = _currentSongAddedToQueue.asSharedFlow()

    private val _songsAddedToQueue = MutableSharedFlow<Int>(extraBufferCapacity = 1)
    val songsAddedToQueue = _songsAddedToQueue.asSharedFlow()

    /** Avisa cuando se intenta añadir a la cola sin que suene nada (p. ej. justo tras abrir la app
     *  en frío, antes de tocar una canción): no hay "cola" a la que añadir. */
    private val _cannotAddToEmptyQueue = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val cannotAddToEmptyQueue = _cannotAddToEmptyQueue.asSharedFlow()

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

    private var accentJob: Job? = null
    private var loadJob: Job? = null

    /**
     * La restauración de la cola guardada, mientras está en marcha (ver [restorePlaybackState]).
     * Resolver los ids contra la base de datos es asíncrono, así que un Service recién creado —el
     * que revive `MainActivity.onResume` al volver de segundo plano— pasa un rato con [_queue]
     * vacía y [_isLooseQueue] en false aunque haya estado guardado. Las órdenes que dependen de la
     * cola esperan a que esto termine en vez de caer en saco roto (ver [withQueue]).
     */
    private var restoreJob: Job? = null

    /** La espera a que cargue la biblioteca para seguir con una canción al azar (ver
     *  [continueWithRandomSong]). Se guarda para poder cancelarla si llega otra orden antes. */
    private var randomContinuationJob: Job? = null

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
     * (No confundir con el [AudioDeviceCallback] de más abajo, que mira los aparatos conectados por
     * otro motivo completamente distinto: el tope del amplificador de volumen, ver
     * [enforceHeadphoneLimit].)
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
                        // Al terminar una canción, avanzamos solos a la siguiente. (Cualificado: sin
                        // el this@, next() se resolvería al next() deprecado del propio ExoPlayer.)
                        // Con "repetir una" (ver RepeatModeStore) se vuelve a cargar la misma: pasa
                        // por loadCurrent para que cada vuelta cuente como una escucha más.
                        if (state == Player.STATE_ENDED) {
                            if (RepeatModeStore.mode.value == RepeatMode.ONE && _currentSong.value != null) {
                                loadCurrent(shouldPlay = true)
                            } else {
                                this@PlaybackService.next()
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
                        this@PlaybackService.next()
                    }
                })
            }
    }

    // ===================================================================================
    // Amplificador de volumen (ver la cabecera larga de esto en el PlayerViewModel de antes, se
    // mantiene sin cambios de fondo: solo se ha movido de sitio).
    // ===================================================================================

    private val audioPrefs: SharedPreferences by lazy {
        getSharedPreferences("audio_settings", Context.MODE_PRIVATE)
    }

    private var loudnessEnhancer: LoudnessEnhancer? = null

    private val _volumeBoost = MutableStateFlow(BOOST_MIN_PERCENT)
    val volumeBoost = _volumeBoost.asStateFlow()

    private val _limitDisabled = MutableStateFlow(false)
    val limitDisabled = _limitDisabled.asStateFlow()

    private val _limitForcedByHeadphones = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val limitForcedByHeadphones = _limitForcedByHeadphones.asSharedFlow()

    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
            enforceHeadphoneLimit()
        }
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {}
    }

    // ===================================================================================
    // Ecualizador (ver la cabecera larga de esto en el PlayerViewModel de antes).
    // ===================================================================================

    private var equalizer: Equalizer? = null
    private var bassBoost: BassBoost? = null
    private var virtualizer: Virtualizer? = null
    private var presetReverb: PresetReverb? = null
    private var dynamicsProcessing: DynamicsProcessing? = null

    var eqBands: List<EqBand> = emptyList()
        private set
    var bassBoostSupported: Boolean = false
        private set
    var virtualizerSupported: Boolean = false
        private set
    var reverbSupported: Boolean = false
        private set
    var dynamicsProcessingSupported: Boolean = false
        private set

    val reverbPresetNames = listOf(
        "Ninguno", "Habitación pequeña", "Habitación mediana", "Sala grande",
        "Salón mediano", "Salón grande", "Plancha"
    )

    private val _eqEnabled = MutableStateFlow(false)
    val eqEnabled = _eqEnabled.asStateFlow()

    private val _eqBandLevels = MutableStateFlow<List<Int>>(emptyList())
    val eqBandLevels = _eqBandLevels.asStateFlow()

    private val _bassBoostStrength = MutableStateFlow(0)
    val bassBoostStrength = _bassBoostStrength.asStateFlow()

    private val _virtualizerStrength = MutableStateFlow(0)
    val virtualizerStrength = _virtualizerStrength.asStateFlow()

    private val _reverbPreset = MutableStateFlow(0)
    val reverbPreset = _reverbPreset.asStateFlow()

    private val _dynamicsStrength = MutableStateFlow(0)
    val dynamicsStrength = _dynamicsStrength.asStateFlow()

    private val _eqPreGain = MutableStateFlow(50)
    val eqPreGain = _eqPreGain.asStateFlow()

    private val _currentPresetName = MutableStateFlow(FLAT_PRESET_NAME)
    val currentPresetName = _currentPresetName.asStateFlow()

    private val _userPresets = MutableStateFlow<List<EqPreset>>(emptyList())
    val userPresets = _userPresets.asStateFlow()

    private val predefinedPresets = mutableListOf<EqPreset>()
    val predefinedPresetNames: List<String> get() = predefinedPresets.map { it.name }
    val userModifiedPresetName: String get() = USER_MODIFIED_PRESET_NAME

    // ===================================================================================
    // Ciclo de vida del Service.
    // ===================================================================================

    override fun onCreate() {
        super.onCreate()

        probeEqCapabilities()
        createPredefinedPresets()
        restoreUserPresets()
        restoreAudioSettings()
        applyBoost()
        applyEq()

        val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audioManager.registerAudioDeviceCallback(audioDeviceCallback, Handler(Looper.getMainLooper()))
        enforceHeadphoneLimit()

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
        serviceScope.launch {
            library.songs.collect { librarySongsPool.value = it }
        }
        // Al encender/apagar el color dinámico en Ajustes, el acento de lo que suena cambia ya.
        serviceScope.launch {
            DynamicColorPreferences.enabled.drop(1).collect { _currentSong.value?.let(::updateAccent) }
        }
        // Igual con el tema de color: cambia el acento de lo que suena si no tiene carátula (o el
        // color dinámico está apagado) y, si no suena nada, el de toda la app.
        serviceScope.launch {
            AccentThemePreferences.color.drop(1).collect {
                val song = _currentSong.value
                if (song != null) {
                    updateAccent(song)
                } else {
                    accentJob?.cancel()
                    _accentColor.value = DynamicColor.DEFAULT
                    _accentUpdate.value = AccentUpdate(null, _accentUpdate.value.seq + 1)
                }
            }
        }
        // Lo que hay en la cola cambia qué puede elegir la cola que crece (no elige nada que ya
        // esté en ella, ver pickGrowingNext), así que [canGrow] se recalcula con cada cambio.
        serviceScope.launch { _queue.collect { refreshCanGrow() } }
        // Aleatorio de cada tipo de ficha (ver CollectionShuffleStore): si cambia el del tipo que
        // suena, lo que queda por sonar se recoloca ya.
        for (kind in CollectionKind.entries) {
            serviceScope.launch {
                CollectionShuffleStore.flow(kind).drop(1).collect { onShuffleChanged(kind) }
            }
        }
        startSleepTimerWatcher()
        restorePlaybackState()

        mediaSession = MediaSession.Builder(this, QueueAwarePlayer(player))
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
        val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audioManager.unregisterAudioDeviceCallback(audioDeviceCallback)
        loudnessEnhancer?.release(); loudnessEnhancer = null
        equalizer?.release(); equalizer = null
        bassBoost?.release(); bassBoost = null
        virtualizer?.release(); virtualizer = null
        presetReverb?.release(); presetReverb = null
        dynamicsProcessing?.release(); dynamicsProcessing = null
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
        _queue.value.firstOrNull { it.id == id } ?: _currentSong.value?.takeIf { it.id == id }

    /** URI inventado (no apunta a nada real) que identifica la carátula de [song] ante Media3;
     *  [CoverBitmapLoader] lo deshace para volver a sacar el id y resolver la carátula de verdad. */
    private fun coverUriFor(song: Song): Uri = Uri.parse("ultimusic://cover/${song.id}")

    /**
     * Envuelve [player] para que la sesión (y por tanto la notificación y la pantalla de bloqueo)
     * use el "siguiente"/"anterior" de UltiMusic en vez del de ExoPlayer: como aquí solo se carga
     * UNA canción cada vez (ver la cabecera de la clase), el ExoPlayer de dentro nunca tiene una
     * lista real que recorrer. [ForwardingPlayer] es la clase de Media3 pensada para reenviar
     * todo salvo lo que se pise aquí.
     */
    private inner class QueueAwarePlayer(player: Player) : ForwardingPlayer(player) {

        override fun hasNextMediaItem(): Boolean =
            _currentIndex.value < _queue.value.lastIndex || _isLooseQueue.value || _canGrow.value ||
                (RepeatModeStore.mode.value != RepeatMode.OFF && _queue.value.isNotEmpty())

        override fun hasPreviousMediaItem(): Boolean = _currentIndex.value > 0

        override fun seekToNext() = this@PlaybackService.skipToNext()
        override fun seekToNextMediaItem() = this@PlaybackService.skipToNext()
        override fun seekToPrevious() = this@PlaybackService.skipToPrevious()
        override fun seekToPreviousMediaItem() = this@PlaybackService.skipToPrevious()

        // ForwardingPlayer.isCommandAvailable() NO se calcula a partir de getAvailableCommands():
        // reenvía sin más al ExoPlayer de dentro (ver su javadoc, que pide sobreescribir los dos
        // juntos). Sin este override, algo tan directo como "¿hay siguiente?" seguiría mirando la
        // lista de reproducción real del ExoPlayer (que nunca tiene más de un elemento) y diría que
        // no, aunque getAvailableCommands() ya dijera que sí.
        override fun isCommandAvailable(command: Int): Boolean = when (command) {
            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> hasNextMediaItem()
            Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> hasPreviousMediaItem()
            else -> super.isCommandAvailable(command)
        }

        override fun getAvailableCommands(): Player.Commands =
            Player.Commands.Builder()
                .addAll(super.getAvailableCommands())
                .remove(Player.COMMAND_SEEK_TO_NEXT)
                .remove(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                .remove(Player.COMMAND_SEEK_TO_PREVIOUS)
                .remove(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                .addIf(Player.COMMAND_SEEK_TO_NEXT, hasNextMediaItem())
                .addIf(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, hasNextMediaItem())
                .addIf(Player.COMMAND_SEEK_TO_PREVIOUS, hasPreviousMediaItem())
                .addIf(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM, hasPreviousMediaItem())
                .build()
    }

    // ===================================================================================
    // Persistencia del estado de reproducción entre procesos (idéntico a como estaba antes).
    // ===================================================================================

    fun savePlaybackState() {
        val queue = _queue.value
        if (queue.isEmpty()) {
            playbackPrefs.edit().clear().apply()
            return
        }
        val currentSongId = queue.getOrNull(_currentIndex.value)?.id ?: return
        val g = growing
        playbackPrefs.edit()
            .putString(KEY_QUEUE, queue.joinToString(",") { it.id.toString() })
            .putLong(KEY_CURRENT_SONG_ID, currentSongId)
            .putLong(KEY_POSITION_MS, player.currentPosition.coerceAtLeast(0L))
            .putString(KEY_PLAYLIST_NAME, _currentPlaylistName.value)
            .putString(KEY_COLLECTION_KIND, _currentCollectionKind.value?.name)
            .putBoolean(KEY_RANDOM_CONTINUATION, _isLooseQueue.value)
            // La cola que crece (ver [Growing]): sin esto, al volver a abrir la aplicación la cola de
            // un artista se quedaría en lo que ya había y no seguiría alargándose.
            .putString(KEY_GROWING_POOL, g?.pool?.joinToString(",") { it.id.toString() })
            .putString(KEY_GROWING_USED, g?.used?.joinToString(","))
            .putInt(KEY_GROWING_CURSOR, g?.cursor ?: -1)
            .putString(KEY_COLLECTION_BASE, collectionBase?.joinToString(",") { it.id.toString() })
            .apply()
    }

    private fun idList(raw: String?): List<Long> =
        raw?.split(",")?.mapNotNull { it.toLongOrNull() }.orEmpty()

    /** [LibraryRepository.songsByIds] en el orden de [ids] (la consulta no promete ninguno). */
    private suspend fun songsInOrder(ids: List<Long>): List<Song> {
        if (ids.isEmpty()) return emptyList()
        val byId = library.songsByIds(ids).associateBy { it.id }
        return ids.mapNotNull { byId[it] }
    }

    private fun restorePlaybackState() {
        val queueIds = playbackPrefs.getString(KEY_QUEUE, null)
            ?.split(",")?.filter { it.isNotEmpty() }?.map { it.toLong() }
        if (queueIds.isNullOrEmpty()) return
        val currentSongId = playbackPrefs.getLong(KEY_CURRENT_SONG_ID, -1L)
        val positionMs = playbackPrefs.getLong(KEY_POSITION_MS, 0L)
        val playlistName = playbackPrefs.getString(KEY_PLAYLIST_NAME, null)
        val collectionKindName = playbackPrefs.getString(KEY_COLLECTION_KIND, null)
        val wasRandomContinuation = playbackPrefs.getBoolean(KEY_RANDOM_CONTINUATION, false)
        val growingPoolIds = idList(playbackPrefs.getString(KEY_GROWING_POOL, null))
        val growingUsed = idList(playbackPrefs.getString(KEY_GROWING_USED, null)).toSet()
        val growingCursor = playbackPrefs.getInt(KEY_GROWING_CURSOR, -1)
        val baseIds = idList(playbackPrefs.getString(KEY_COLLECTION_BASE, null))

        restoreJob = serviceScope.launch {
            // Solo lo reproducible, igual que la lista de Canciones: nada que no se pueda abrir.
            val restoredQueue = library.playableOnly(library.songsByIds(queueIds))
            if (restoredQueue.isEmpty()) return@launch
            val restoredPool = library.playableOnly(songsInOrder(growingPoolIds))
            val restoredBase = library.playableOnly(songsInOrder(baseIds))

            // Resolver la cola guardada contra la base de datos es una llamada suspend: tarda lo
            // suyo, y en ese hueco el usuario ya puede haber tocado una canción (una orden que
            // `PlayerViewModel` tenía pendiente y que se ejecuta en cuanto este Service se publica).
            // Si eso ha pasado, la cola de verdad es la suya y NO se pisa: sin esto, el toque se
            // quedaba a medias — la canción elegida saltaba de vuelta a la cola vieja y, encima, en
            // pausa, porque aquí abajo se recarga con shouldPlay = false.
            if (_queue.value.isNotEmpty()) return@launch

            _queue.value = restoredQueue
            _isLooseQueue.value = wasRandomContinuation
            _currentIndex.value = restoredQueue.indexOfFirst { it.id == currentSongId }
                .let { if (it >= 0) it else 0 }
            _currentPlaylistName.value = playlistName
            val kind = collectionKindName?.let {
                runCatching { CollectionKind.valueOf(it) }.getOrNull()
            }
            _currentCollectionKind.value = kind
            setGrowing(
                if (kind != null && kind.grows && restoredPool.isNotEmpty()) {
                    Growing(kind, restoredPool, growingUsed, growingCursor)
                } else {
                    null
                }
            )
            collectionBase = restoredBase.takeIf { it.isNotEmpty() && kind?.grows != true && !wasRandomContinuation }
            loadCurrent(shouldPlay = false, seekToMs = positionMs)
        }
    }

    // ===================================================================================
    // Cola SUELTA (canciones sueltas, álbum entero desde su ficha) — ver cabecera original.
    // ===================================================================================

    fun play(song: Song) {
        setGrowing(null)
        collectionBase = null
        _queue.value = listOf(song)
        _currentIndex.value = 0
        _isLooseQueue.value = true
        _currentPlaylistName.value = null
        _currentCollectionKind.value = null
        playCurrent()
    }

    /**
     * Reproduce una canción al azar de toda la biblioteca (nunca una de la lista gris, ver
     * [librarySongsPool]), como si el usuario la hubiera tocado directamente en Canciones: cola
     * suelta de una sola canción. La usan el botón de play del mini-reproductor y el del iPod
     * cuando no suena nada todavía (ver [MiniPlayerController]/[IPodDialogFragment]), que en ese
     * estado muestran el icono de aleatorio en vez del de play.
     */
    fun playRandomFromLibrary() {
        val pool = librarySongsPool.value
        if (pool.isNotEmpty()) {
            play(pool.random())
            return
        }
        // Mismo motivo que en [continueWithRandomSong]: el pozo puede no haber cargado todavía, y
        // un botón de play que no hace nada es peor que uno que tarda un instante.
        randomContinuationJob?.cancel()
        randomContinuationJob = serviceScope.launch {
            play(librarySongsPool.first { it.isNotEmpty() }.random())
        }
    }

    fun addToQueue(song: Song) {
        val q = _queue.value
        if (q.isEmpty()) {
            serviceScope.launch { _cannotAddToEmptyQueue.emit(Unit) }
            return
        }
        val currentId = q.getOrNull(_currentIndex.value)?.id
        if (song.id == currentId) {
            serviceScope.launch { _currentSongAddedToQueue.emit(song) }
            return
        }
        val idx = q.indexOfFirst { it.id == song.id }
        if (idx >= 0) {
            val withoutSong = q.filterIndexed { i, _ -> i != idx }
            _currentIndex.value = withoutSong.indexOfFirst { it.id == currentId }
                .let { if (it >= 0) it else _currentIndex.value }
            _queue.value = withoutSong + song
        } else {
            _queue.value = q + song
        }
        serviceScope.launch { _songsAddedToQueue.emit(1) }
    }

    fun addToQueue(songs: List<Song>) {
        if (songs.isEmpty()) return
        val q = _queue.value
        if (q.isEmpty()) {
            serviceScope.launch { _cannotAddToEmptyQueue.emit(Unit) }
            return
        }
        val ids = songs.map { it.id }.toHashSet()
        val currentId = q.getOrNull(_currentIndex.value)?.id

        val currentSongs = songs.filter { it.id == currentId }
        if (currentSongs.isNotEmpty()) {
            serviceScope.launch {
                currentSongs.forEach { _currentSongAddedToQueue.emit(it) }
            }
        }

        val toAppend = songs.filter { it.id != currentId }
        if (toAppend.isEmpty()) return

        val withoutThem = q.filterNot { it.id in ids }
        _currentIndex.value = withoutThem.indexOfFirst { it.id == currentId }
            .let { if (it >= 0) it else _currentIndex.value }
        _queue.value = withoutThem + toAppend
        serviceScope.launch { _songsAddedToQueue.emit(toAppend.size) }
    }

    /**
     * Aplica el nuevo orden de [newOrder] a la cola tal cual está sonando (arrastrar y soltar una
     * fila en [com.untar.ultimusic.ui.player.IPodQueueAdapter], modo normal del iPod). Mismas
     * canciones que ya había, solo reordenadas: no toca al reproductor en sí (`player` sigue cargado
     * con la misma canción, solo cambia su posición dentro de la lista), pero si el arrastre movió
     * justo la fila que suena, [_currentIndex] tiene que seguirla a su nueva posición para no
     * desincronizarse (mismo criterio que [addToQueue] al quitar de en medio una canción repetida).
     */
    fun reorderQueue(newOrder: List<Song>) {
        val currentId = _queue.value.getOrNull(_currentIndex.value)?.id
        _queue.value = newOrder
        val newIndex = newOrder.indexOfFirst { it.id == currentId }
        if (newIndex >= 0) _currentIndex.value = newIndex
    }

    /**
     * Quita de la cola las canciones marcadas (selección múltiple por pulsación larga en
     * [com.untar.ultimusic.ui.player.IPodQueueAdapter]): nunca la que suena AHORA, aunque esté
     * marcada -no tiene sentido "quitar de la cola" lo que se está reproduciendo en este mismo
     * instante, y hacerlo obligaría además a decidir qué pasa con la reproducción en curso-, así que
     * si [ids] solo contenía esa, la llamada no hace nada. El resto del reindexado es igual que
     * [reorderQueue]: la canción actual siempre se vuelve a encontrar (nunca se quita), solo cambia
     * de posición si alguna de las quitadas iba antes que ella.
     */
    fun removeFromQueue(ids: Set<Long>) {
        val currentId = _queue.value.getOrNull(_currentIndex.value)?.id
        val newQueue = _queue.value.filter { it.id !in ids || it.id == currentId }
        if (newQueue.size == _queue.value.size) return
        _queue.value = newQueue
        val newIndex = newQueue.indexOfFirst { it.id == currentId }
        if (newIndex >= 0) _currentIndex.value = newIndex
    }

    // ---------------------------------------------------------------------------------------------
    // COLECCIONES: fichas de álbum/artista, modo navegación del iPod para listas y géneros — ver
    // cabecera original.
    // ---------------------------------------------------------------------------------------------

    /**
     * Reproduce [collection] empezando por la de [startIndex]. Según de dónde venga:
     * - **Artista, género o etiqueta**: la cola crece de una en una (ver [startGrowing]).
     * - **Lista** (con [playlistName]): la cola entera con el sistema "sin repeticiones" (ver
     *   [buildListaQueue]), barajada si el aleatorio de las listas está puesto.
     * - **Álbum**: la cola entera; con el aleatorio de los álbumes, la tocada primero y el resto
     *   barajado detrás (ver [albumQueue]).
     * - **Sin tipo** (p. ej. resultados del buscador): [collection] tal cual, en [startIndex].
     */
    fun playCollection(
        collection: List<Song>,
        startIndex: Int,
        playlistName: String? = null,
        collectionKind: CollectionKind? = null,
        shouldPlay: Boolean = true
    ) {
        if (collection.isEmpty() || startIndex !in collection.indices) return
        if (collectionKind != null && collectionKind.grows) {
            startGrowing(collection, startIndex, playlistName, collectionKind, shouldPlay)
            return
        }
        setGrowing(null)
        // También sin tipo: es lo que vuelve a sonar con "repetir todo" (ver [repeatContext]).
        collectionBase = collection
        when {
            collectionKind == CollectionKind.LISTA && playlistName != null -> {
                val (queue, index) = buildListaQueue(collection, playlistName, collection[startIndex])
                _queue.value = queue
                _currentIndex.value = index
            }
            collectionKind == CollectionKind.ALBUM -> {
                val (queue, index) = albumQueue(collection, collection[startIndex])
                _queue.value = queue
                _currentIndex.value = index
            }
            else -> {
                _queue.value = collection
                _currentIndex.value = startIndex
            }
        }
        _isLooseQueue.value = false
        _currentPlaylistName.value = playlistName
        _currentCollectionKind.value = collectionKind
        loadCurrent(shouldPlay = shouldPlay)
    }

    /**
     * La cola de un álbum que empieza por [current]: el álbum en su orden (con [current] en su
     * sitio, así que las de antes quedan detrás en la cola por si se le da a "anterior"), o, con el
     * aleatorio de los álbumes puesto, [current] primero y todas las demás barajadas detrás.
     * Devuelve la cola y la posición de [current] en ella.
     */
    private fun albumQueue(base: List<Song>, current: Song): Pair<List<Song>, Int> =
        if (CollectionShuffleStore.isOn(CollectionKind.ALBUM)) {
            (listOf(current) + base.filter { it.id != current.id }.shuffled()) to 0
        } else {
            base to base.indexOfFirst { it.id == current.id }.coerceAtLeast(0)
        }

    // ---------------------------------------------------------------------------------------------
    // Cola que CRECE (artista, género, etiqueta) — ver [Growing].
    // ---------------------------------------------------------------------------------------------

    /**
     * Empieza a reproducir la canción [startIndex] de [pool] (las canciones de un artista, un género
     * o una etiqueta, en el orden del ojo de su ficha) con una cola que se va alargando sola de una
     * en una (ver [growAndAdvance]): sin repetir ninguna y parando al acabarse.
     */
    private fun startGrowing(
        pool: List<Song>,
        startIndex: Int,
        key: String?,
        kind: CollectionKind,
        shouldPlay: Boolean = true
    ) {
        val start = pool[startIndex]
        collectionBase = null
        setGrowing(Growing(kind = kind, pool = pool, used = setOf(start.id), cursor = startIndex))
        _queue.value = listOf(start)
        _currentIndex.value = 0
        _isLooseQueue.value = false
        _currentPlaylistName.value = key
        _currentCollectionKind.value = kind
        loadCurrent(shouldPlay = shouldPlay)
    }

    /** Fija [growing] y recalcula [canGrow] a la vez, para que nunca se desincronicen. */
    private fun setGrowing(g: Growing?) {
        growing = g
        refreshCanGrow()
    }

    private fun refreshCanGrow() {
        _canGrow.value = growing?.let { pickGrowingNext(it, peek = true) != null } ?: false
    }

    /**
     * Al acabarse la cola de un artista/género/etiqueta: elige la siguiente (ver [pickGrowingNext]),
     * la añade al final y la pone a sonar. Se elige justo en ese momento y no antes, a propósito: si
     * hubiera ya una elegida esperando al final de la cola, lo que el usuario añadiera con "Añadir a
     * cola" quedaría detrás de ella en vez de justo después de la actual. Devuelve false si ya no
     * quedan canciones sin sonar (la cola se acaba ahí).
     */
    private fun growAndAdvance(shouldPlay: Boolean): Boolean {
        val g = growing ?: return false
        val (index, song) = pickGrowingNext(g) ?: return false
        setGrowing(g.copy(used = g.used + song.id, cursor = index))
        _queue.value = _queue.value + freshCopy(song)
        _currentIndex.value = _queue.value.lastIndex
        loadCurrent(shouldPlay = shouldPlay)
        return true
    }

    /**
     * La próxima canción de [g] que aún no ha sonado, con su posición en [Growing.pool]: al azar
     * con el aleatorio de su tipo puesto; si no, la primera que venga DESPUÉS de [Growing.cursor] en
     * el orden del ojo. Sin aleatorio nunca se vuelve atrás: si se tocó la 5 de 20, suenan de la 5
     * a la 20 y ahí se acaba. Null si no queda ninguna.
     *
     * Tampoco elige ninguna que ya esté en la cola (p. ej. añadida a mano): sonaría dos veces.
     * Con [peek] solo se pregunta si queda alguna (ver [canGrow]): devuelve la primera sin sortear.
     */
    private fun pickGrowingNext(g: Growing, peek: Boolean = false): Pair<Int, Song>? {
        val inQueue = _queue.value.mapTo(HashSet()) { it.id }
        val shuffle = CollectionShuffleStore.isOn(g.kind)
        val candidates = g.pool.withIndex().filter { (index, song) ->
            song.id !in g.used && song.id !in inQueue && (shuffle || index > g.cursor)
        }
        if (candidates.isEmpty()) return null
        val chosen = if (shuffle && !peek) candidates.random() else candidates.first()
        return chosen.index to chosen.value
    }

    /**
     * La versión más reciente de [song] que haya en la biblioteca: [Growing.pool] es una foto de
     * cuando se tocó la ficha, y si la canción se ha editado desde entonces, lo editado es lo que
     * tiene que salir al entrar en la cola.
     */
    private fun freshCopy(song: Song): Song =
        librarySongsPool.value.firstOrNull { it.id == song.id } ?: song

    /**
     * Ha cambiado el aleatorio de [kind] (ver [CollectionShuffleStore]). Si lo que suena no es de
     * ese tipo, no se toca nada: se notará la próxima vez que se reproduzca desde una ficha de ese
     * tipo. Si lo es, se recoloca lo que queda por sonar sin cortar la canción actual:
     * - Artista/género/etiqueta: nada que recolocar (la siguiente aún no está elegida, ver
     *   [growAndAdvance]); solo puede cambiar si quedan canciones por sonar, ver [canGrow].
     * - Lista: se reconstruye con [buildListaQueue], igual que al tocar una canción.
     * - Álbum: lo que ya ha sonado se queda; lo que falta se baraja, o vuelve al orden del álbum.
     */
    private fun onShuffleChanged(kind: CollectionKind) {
        if (_currentCollectionKind.value != kind) return
        val current = _currentSong.value ?: return
        when (kind) {
            CollectionKind.ARTIST, CollectionKind.GENRE, CollectionKind.TAG, CollectionKind.SONGS -> refreshCanGrow()
            CollectionKind.LISTA -> {
                val name = _currentPlaylistName.value ?: return
                reorderActiveListaQueue(name, collectionBase ?: return)
            }
            CollectionKind.ALBUM -> {
                val base = collectionBase ?: return
                if (base.none { it.id == current.id }) return
                if (CollectionShuffleStore.isOn(kind)) {
                    val played = _queue.value.take(_currentIndex.value + 1)
                    val playedIds = played.mapTo(HashSet()) { it.id }
                    _queue.value = played + base.filter { it.id !in playedIds }.shuffled()
                } else {
                    _queue.value = base
                    _currentIndex.value = base.indexOfFirst { it.id == current.id }
                }
            }
        }
    }

    /**
     * Construye la cola de una Lista con su sistema "sin repeticiones" (ver el botón de barajar de
     * `CollectionDetailDialogFragment`): las canciones de [songs] que ya sonaron esta vuelta -según
     * el historial persistido de [playlistName] ([PlaylistHistoryStore])- se colocan ANTES de
     * [current], en el mismo orden en que sonaron -así la última en sonar queda pegada justo delante,
     * en la posición -1, tanto si [current] nunca había sonado como si el usuario está reeligiendo a
     * mano una que ya sonó (ver [jumpTo])-; las que faltan por sonar van detrás, en el orden base de
     * la lista: el orden normal de [songs] (el propio de la lista, manual/de archivo) si el
     * aleatorio de las Listas ([CollectionShuffleStore], uno para todas) está desactivado, recién
     * barajado si está activado.
     *
     * No graba nada en el historial -eso lo hace únicamente [loadCurrent], el único punto por el que
     * pasa cualquier cambio de canción actual-, así que es segura de llamar tanto para arrancar una
     * vuelta nueva como para solo reordenar lo que queda por sonar sin interrumpir lo que ya suena
     * (ver [onShuffleChanged]).
     *
     * Devuelve la cola construida junto con el índice de [current] dentro de ella.
     */
    private fun buildListaQueue(songs: List<Song>, playlistName: String, current: Song): Pair<List<Song>, Int> {
        // [songs] ya llega en el orden normal de la lista (manual/de archivo, ver PlaylistRepository)
        // -no hay que ordenarlo aparte-, así que el único caso que toca tocarlo es el barajado.
        val base = if (CollectionShuffleStore.isOn(CollectionKind.LISTA)) songs.shuffled() else songs
        val byId = base.associateBy { it.id }
        val historyIds = PlaylistHistoryStore.getHistory(playlistName)
        val already = historyIds.mapNotNull { id -> if (id != current.id) byId[id] else null }
        val historySet = historyIds.toSet()
        val upcoming = base.filter { it.id != current.id && it.id !in historySet }
        return (already + current + upcoming) to already.size
    }

    /**
     * Vacía del todo el historial "sin repeticiones" de [playlistName] (botón de reinicio de la
     * ficha, ver [PlaylistHistoryStore.clear]). Si esa Lista es la que está sonando ahora mismo, las
     * canciones que acaban de dejar de estar "ya sonadas" vuelven a estar disponibles de inmediato
     * -se reordena lo que queda por sonar sin cortar la canción actual, mismo criterio que
     * [onShuffleChanged]-, en vez de esperar a que se toque una canción nueva para que se note.
     */
    fun resetListaHistory(playlistName: String, songs: List<Song>) {
        PlaylistHistoryStore.clear(playlistName)
        reorderActiveListaQueue(playlistName, songs)
    }

    /**
     * Si [playlistName] es la Lista que está sonando ahora mismo, reconstruye la cola con
     * [buildListaQueue] sin interrumpir la canción actual -la usan [onShuffleChanged] y
     * [resetListaHistory], que tocan justo lo que [buildListaQueue] lee (el modo de barajado y el
     * historial) y necesitan que se note al instante si esa Lista ya está sonando-. Si no es la que
     * suena, no hace nada: el cambio se aplicará solo por su cuenta la próxima vez que se toque una
     * canción de [playlistName] (ver [playCollection]).
     */
    private fun reorderActiveListaQueue(playlistName: String, songs: List<Song>) {
        if (_currentCollectionKind.value != CollectionKind.LISTA || _currentPlaylistName.value != playlistName) return
        val current = _currentSong.value ?: return
        if (songs.none { it.id == current.id }) return
        val (queue, index) = buildListaQueue(songs, playlistName, current)
        _queue.value = queue
        _currentIndex.value = index
    }

    fun next() {
        val shouldPlay = player.playWhenReady
        if (_currentIndex.value < _queue.value.lastIndex) {
            _currentIndex.value += 1
            loadCurrent(shouldPlay = shouldPlay)
        } else if (_isLooseQueue.value) {
            continueWithRandomSong(shouldPlay = shouldPlay)
        } else if (!growAndAdvance(shouldPlay = shouldPlay)) {
            // Artista/género/etiqueta/Canciones elige la siguiente ahora; si ya no queda ninguna (o
            // la cola es fija, como la de un álbum), se acaba: se para, o vuelve a empezar.
            repeatContext(shouldPlay = shouldPlay)
        }
    }

    /**
     * "Repetir todo" (ver [RepeatModeStore]) al acabarse la cola: se borra y vuelve a empezar desde
     * la PRIMERA canción de lo que sonaba (no desde la que se tocó), igual que Spotify. Con el
     * aleatorio de ese tipo puesto, empieza por una al azar y se vuelve a barajar. En una lista se
     * vacía también su historial "sin repeticiones", para que la vuelta empiece de cero. Lo añadido
     * a mano con "Añadir a cola" se pierde con la cola. Sin "repetir todo" no hace nada (se para).
     */
    private fun repeatContext(shouldPlay: Boolean) {
        if (RepeatModeStore.mode.value != RepeatMode.ALL) return
        val kind = _currentCollectionKind.value
        val name = _currentPlaylistName.value
        val shuffle = kind != null && CollectionShuffleStore.isOn(kind)
        val g = growing
        val base = (g?.pool ?: collectionBase ?: _queue.value).map(::freshCopy)
        if (base.isEmpty()) return
        val start = if (shuffle) base.indices.random() else 0
        if (g != null) {
            startGrowing(base, start, name, g.kind, shouldPlay)
            return
        }
        if (kind == CollectionKind.LISTA && name != null) PlaylistHistoryStore.clear(name)
        playCollection(base, start, name, kind, shouldPlay)
    }

    /** Darle a siguiente/anterior a mano con "repetir una" pasa a "repetir todo", como en Spotify. */
    private fun leaveRepeatOne() {
        if (RepeatModeStore.mode.value == RepeatMode.ONE) RepeatModeStore.set(RepeatMode.ALL)
    }

    /**
     * Alarga la cola suelta (la de tocar una canción en la pestaña Canciones) con una canción al
     * azar de toda la biblioteca y la reproduce. Los géneros ya no pasan por aquí: crecen con su
     * propio sistema (ver [startGrowing]).
     *
     * [librarySongsPool] lo rellena un `Flow` de Room que se empieza a recoger en [onCreate], así
     * que en un Service **recién creado** —el que revive `MainActivity.onResume` al volver de
     * segundo plano— puede estar todavía vacío. Antes eso era un `return` a secas: la cola se
     * acababa, el "siguiente" no hacía nada y no había forma de enterarse. Ahora se espera a la
     * primera lista de verdad y se sigue donde se había quedado.
     */
    private fun continueWithRandomSong(shouldPlay: Boolean) {
        val pool = librarySongsPool.value
        if (pool.isNotEmpty()) {
            appendRandomSong(pool, shouldPlay)
            return
        }
        randomContinuationJob?.cancel()
        randomContinuationJob = serviceScope.launch {
            appendRandomSong(librarySongsPool.first { it.isNotEmpty() }, shouldPlay)
        }
    }

    private fun appendRandomSong(pool: List<Song>, shouldPlay: Boolean) {
        val previousId = _currentSong.value?.id
        val candidates = pool.filter { it.id != previousId }.ifEmpty { pool }
        _queue.value = _queue.value + candidates.random()
        _currentIndex.value = _queue.value.lastIndex
        loadCurrent(shouldPlay = shouldPlay)
    }

    /**
     * Ejecuta [command] cuando la cola ya esté puesta. Con el Service recién creado, [_instance] se
     * publica al final de [onCreate] y eso destraba al instante la orden que `PlayerViewModel`
     * tuviera pendiente (ver su `withService`), pero [restorePlaybackState] todavía está resolviendo
     * los ids contra la base de datos: [_queue] está vacía y [_isLooseQueue] en false. Una orden de
     * "siguiente"/"anterior"/"play" que entrara en ese instante se evaluaba contra esa cola vacía y
     * no hacía nada, en silencio y para siempre. Aquí se espera a que la restauración aterrice.
     *
     * Las órdenes que TRAEN su propia cola ([play], [playCollection]…) no pasan por aquí a propósito:
     * mandan ellas, y la restauración ya se aparta sola si se le adelantan.
     */
    private fun withQueue(command: () -> Unit) {
        val job = restoreJob
        if (job == null || !job.isActive || _queue.value.isNotEmpty()) {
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
            jumpTo(_currentIndex.value - 1, forcePlay = false)
        }
    }

    fun skipToNext() = withQueue {
        leaveRepeatOne()
        // Mismo camino que el avance automático al acabarse una canción (incluido "repetir todo").
        next()
    }

    fun jumpTo(d: Int, forcePlay: Boolean = true) {
        if (d !in _queue.value.indices) return
        val oldIndex = _currentIndex.value
        _currentIndex.value = d

        if (d != oldIndex) {
            loadCurrent(shouldPlay = if (forcePlay) true else player.playWhenReady)
        }
    }

    /**
     * Tocar directamente una fila de [com.untar.ultimusic.ui.player.IPodQueueAdapter] (a diferencia
     * de [jumpTo], que también usan [skipToPrevious]/[skipToNext] para moverse una posición cada vez
     * -esas nunca deben reordenar nada, solo seguir la cola tal cual está-, aquí el usuario puede
     * elegir CUALQUIER fila a mano).
     *
     * Para una Lista, si la fila tocada en [position] ya sonó esta vuelta (está en el historial de
     * [PlaylistHistoryStore]), se respeta la elección reconstruyendo la cola con [buildListaQueue] en
     * vez de solo mover el índice: la canción elegida pasa a sonar y la que sonaba justo antes queda
     * pegada detrás (posición -1), sin duplicarse en el historial al volver a sonar (ver
     * [PlaylistHistoryStore.recordPlayed], que se dispara desde [loadCurrent]). Si la fila tocada NO
     * había sonado (próxima normal, incluida una que el usuario haya arrastrado a mano dentro de la
     * cola) o el contexto no es una Lista, se comporta exactamente como [jumpTo]: no se toca el orden
     * del resto de la cola, para no destruir un reordenado manual.
     */
    fun selectFromQueue(position: Int) {
        val queue = _queue.value
        if (position !in queue.indices) return
        val playlistName = _currentPlaylistName.value
        if (_currentCollectionKind.value == CollectionKind.LISTA && playlistName != null) {
            val tapped = queue[position]
            if (tapped.id in PlaylistHistoryStore.getHistory(playlistName)) {
                val (newQueue, newIndex) = buildListaQueue(queue, playlistName, tapped)
                _queue.value = newQueue
                _currentIndex.value = newIndex
                loadCurrent(shouldPlay = true)
                return
            }
        }
        jumpTo(position)
    }

    private fun playCurrent() {
        loadCurrent(shouldPlay = true)
    }

    /**
     * Carga en el reproductor la canción que toca según [_currentIndex].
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
        val index = _currentIndex.value
        val song = _queue.value.getOrNull(index) ?: return
        _currentSong.value = song
        updateAccent(song)
        // "Posición actual"/REANUDAR de una Lista (ver PlaylistResumeStore/CollectionDetailDialogFragment)
        // y el historial "sin repeticiones" (ver PlaylistHistoryStore/buildListaQueue): se graban SOLO
        // mientras la cola suena en el contexto de una lista, nunca para géneros, etiquetas ni una cola
        // suelta. loadCurrent() es el único punto por el que pasa CUALQUIER cambio de canción actual
        // (playCollection, next/prev, jumpTo/selectFromQueue, continuación aleatoria,
        // restorePlaybackState), así que basta este único hook para que CUALQUIER forma de que una
        // canción pase a sonar -tocarla, avance automático, saltar en la cola del iPod, arrastrar y que
        // le llegue el turno- quede registrada en el historial exactamente una vez.
        if (_currentCollectionKind.value == CollectionKind.LISTA) {
            _currentPlaylistName.value?.let { name ->
                PlaylistResumeStore.setLastSong(name, song.id)
                PlaylistHistoryStore.recordPlayed(name, song.id, _queue.value.size)
            }
        }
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

        // Una canción "suelta" (Abrir con UltiMusic, ver MainActivity.handleViewIntent) trae su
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
            rewritePath(index, song, path)
            startPlayback(song, path, shouldPlay, seekToMs)
        }
    }

    private fun startPlayback(song: Song, path: String, shouldPlay: Boolean, seekToMs: Long) {
        player.setMediaItem(buildMediaItem(song, path))
        if (seekToMs > 0L) player.seekTo(seekToMs)
        player.prepare()
        if (shouldPlay) player.play() else player.pause()
    }

    /**
     * Traduce un [PlaybackException] al mensaje en español del Toast que ve el usuario cuando una
     * canción se salta por error (ver [onPlayerError][Player.Listener.onPlayerError] en [player]).
     * Solo se reconocen los códigos que de verdad pueden dar este reproductor con archivos locales;
     * para cualquier otro se avisa igualmente de que se ha saltado la canción, pero sin inventarse
     * una causa que no se sabe.
     */
    private fun playbackErrorMessage(song: Song, error: PlaybackException): String {
        val reason = when (error.errorCode) {
            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ->
                getString(R.string.playback_error_file_not_found)
            PlaybackException.ERROR_CODE_IO_NO_PERMISSION ->
                getString(R.string.playback_error_no_permission)
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED ->
                getString(R.string.playback_error_decoding)
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE ->
                getString(R.string.playback_error_io)
            else -> null
        }
        return if (reason != null) {
            getString(R.string.playback_error_skip_known, song.title, reason)
        } else {
            getString(R.string.playback_error_skip_unknown, song.title)
        }
    }

    /**
     * Empaqueta la canción en un [MediaItem] con su [MediaMetadata] (título, artista, álbum y el
     * URI inventado de su carátula, ver [coverUriFor]): sin esto, la notificación no tendría qué
     * enseñar más que un hueco en blanco. Antes bastaba con `MediaItem.fromUri(...)` porque nadie
     * miraba esta metadata; ahora la mira la notificación (y, con ella, la pantalla de bloqueo).
     */
    private fun buildMediaItem(song: Song, path: String): MediaItem {
        val artistName = song.artistDisplay(this)
        val albumName = song.album?.title
        val metadata = MediaMetadata.Builder()
            .setTitle(song.title)
            .setArtist(artistName)
            .setAlbumTitle(albumName)
            .setArtworkUri(coverUriFor(song))
            .build()
        return MediaItem.Builder()
            .setMediaId(song.id.toString())
            .setUri(SafStorage.uriForDomainPath(path) ?: Uri.EMPTY)
            .setMediaMetadata(metadata)
            .build()
    }

    private fun rewritePath(index: Int, song: Song, path: String) {
        val fixed = song.copy(filePath = path)
        val queue = _queue.value
        if (queue.getOrNull(index)?.id == song.id) {
            _queue.value = queue.toMutableList().also { it[index] = fixed }
        }
        if (_currentSong.value?.id == song.id) _currentSong.value = fixed
    }

    /**
     * Sustituye la canción [fresh] (por su id) en la cola y, si es la que suena, en [_currentSong],
     * por esta versión recién guardada — TODOS sus campos, no solo la carátula. Se llama tras
     * cualquier guardado del editor de metadatos: sin esto, la letra, el título o cualquier otro
     * campo editado de la canción que suena de verdad se quedaban con el valor viejo hasta que
     * arrancaba otra canción (que sí recarga [Song] fresca desde el repositorio, ver [play]), por
     * mucho que Room ya tuviera el cambio guardado.
     */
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

    fun refreshSong(fresh: Song) {
        fun patch(song: Song) = if (song.id == fresh.id) fresh else song
        _queue.value = _queue.value.map(::patch)
        _coverRevision.value++
        if (_currentSong.value?.id == fresh.id) {
            _currentSong.value = fresh
            updateAccent(fresh)
        }
    }

    private fun updateAccent(song: Song) {
        accentJob?.cancel()
        accentJob = serviceScope.launch {
            _accentColor.value = DynamicColor.fromCover(this@PlaybackService, CoverArt.cover(this@PlaybackService, song))
            _accentUpdate.value = AccentUpdate(song, _accentUpdate.value.seq + 1)
        }
    }

    fun seekToFraction(fraction: Float) {
        val duration = player.duration
        if (duration > 0) {
            player.seekTo((duration * fraction.coerceIn(0f, 1f)).toLong())
        }
    }

    /**
     * Temporizador de apagado (ver [SleepTimerPreferences]): con un valor distinto de 0, la cuenta
     * empieza al ponerse a sonar y, al acabar, pausa. Una pausa manual NO la cancela (si se reanuda
     * de madrugada, sigue queriendo apagarse); al vencer se reinicia y vuelve a empezar con la
     * siguiente reproducción. Cambiar el número en Ajustes la reinicia, y 0 la cancela.
     *
     * `collectLatest` sobre (minutos, sonando) hace todo eso solo: un cambio de minutos cancela la
     * cuenta en curso, y `sleepTimerDeadline` conserva el plazo entre pausas y reanudaciones.
     */
    private fun startSleepTimerWatcher() {
        serviceScope.launch {
            SleepTimerPreferences.minutes.collectLatest { minutes ->
                sleepTimerDeadline = 0L
                if (minutes <= 0) return@collectLatest
                _isPlaying.collectLatest inner@{ playing ->
                    if (!playing && sleepTimerDeadline == 0L) return@inner
                    if (sleepTimerDeadline == 0L) {
                        sleepTimerDeadline = SystemClock.elapsedRealtime() + minutes * 60_000L
                    }
                    val remaining = sleepTimerDeadline - SystemClock.elapsedRealtime()
                    if (remaining > 0) delay(remaining)
                    sleepTimerDeadline = 0L
                    if (player.isPlaying) player.pause()
                }
            }
        }
    }

    /** Momento (`elapsedRealtime`) en que vence el temporizador de apagado, o 0 si no hay cuenta. */
    private var sleepTimerDeadline = 0L

    fun togglePlayPause() = withQueue {
        if (_currentSong.value == null) return@withQueue
        if (player.isPlaying) player.pause() else player.play()
    }

    fun currentPositionMs(): Long = player.currentPosition.coerceAtLeast(0L)

    // --- Amplificador de volumen ---

    fun setVolumeBoost(percent: Int) {
        val max = if (_limitDisabled.value) BOOST_MAX_PERCENT else BOOST_LIMIT_PERCENT
        val clamped = percent.coerceIn(BOOST_MIN_PERCENT, max)
        if (clamped == _volumeBoost.value) return
        _volumeBoost.value = clamped
        applyBoost()
        saveAudioSettings()
    }

    fun setLimitDisabled(disabled: Boolean): Headphones.Check {
        if (disabled) {
            val check = Headphones.check(this)
            if (check != Headphones.Check.NONE) return check
        }
        _limitDisabled.value = disabled
        if (!disabled && _volumeBoost.value > BOOST_LIMIT_PERCENT) {
            _volumeBoost.value = BOOST_LIMIT_PERCENT
            applyBoost()
        }
        saveAudioSettings()
        return Headphones.Check.NONE
    }

    private fun enforceHeadphoneLimit() {
        if (!_limitDisabled.value) return
        if (Headphones.check(this) == Headphones.Check.NONE) return
        setLimitDisabled(false)
        _limitForcedByHeadphones.tryEmit(Unit)
    }

    private fun applyBoost() {
        val percent = _volumeBoost.value
        if (percent <= BOOST_MIN_PERCENT) {
            loudnessEnhancer?.release()
            loudnessEnhancer = null
            return
        }
        val enhancer = loudnessEnhancer ?: try {
            LoudnessEnhancer(player.audioSessionId).also { loudnessEnhancer = it }
        } catch (e: Exception) {
            null
        } ?: return
        try {
            val gainMb = (boostGainDb(percent) * 100.0).roundToInt()
            enhancer.setTargetGain(gainMb)
            enhancer.enabled = true
        } catch (e: Exception) {
            // Si el efecto se ha muerto (sin recursos de audio), se sigue oyendo sin amplificar.
        }
    }

    // --- Ecualizador ---

    fun setEqEnabled(enabled: Boolean) {
        if (enabled == _eqEnabled.value) return
        _eqEnabled.value = enabled
        applyEq()
        saveAudioSettings()
    }

    fun setEqBandLevel(band: Int, levelMb: Int) {
        val info = eqBands.getOrNull(band) ?: return
        val clamped = levelMb.coerceIn(info.minLevelMb, info.maxLevelMb)
        val levels = _eqBandLevels.value
        if (band !in levels.indices || levels[band] == clamped) return
        _eqBandLevels.value = levels.toMutableList().apply { this[band] = clamped }
        markEqAsModified()
        try {
            equalizer?.setBandLevel(band.toShort(), effectiveBandLevel(band, clamped).toShort())
        } catch (e: Exception) {
            // Igual que en applyBoost.
        }
        saveAudioSettings()
    }

    fun setBassBoostStrength(percent: Int) {
        val clamped = percent.coerceIn(0, 100)
        if (clamped == _bassBoostStrength.value) return
        _bassBoostStrength.value = clamped
        markEqAsModified()
        try {
            bassBoost?.setStrength((clamped * 10).toShort())
        } catch (e: Exception) {
            // Igual que en applyBoost.
        }
        saveAudioSettings()
    }

    fun setVirtualizerStrength(percent: Int) {
        val clamped = percent.coerceIn(0, 100)
        if (clamped == _virtualizerStrength.value) return
        _virtualizerStrength.value = clamped
        markEqAsModified()
        try {
            virtualizer?.setStrength((clamped * 10).toShort())
        } catch (e: Exception) {
            // Igual que en applyBoost.
        }
        saveAudioSettings()
    }

    fun setReverbPreset(preset: Int) {
        val clamped = preset.coerceIn(0, reverbPresetNames.lastIndex)
        if (clamped == _reverbPreset.value) return
        _reverbPreset.value = clamped
        markEqAsModified()
        try {
            presetReverb?.preset = clamped.toShort()
        } catch (e: Exception) {
            // Igual que en applyBoost.
        }
        saveAudioSettings()
    }

    fun setDynamicsStrength(percent: Int) {
        val clamped = percent.coerceIn(0, 100)
        if (clamped == _dynamicsStrength.value) return
        _dynamicsStrength.value = clamped
        markEqAsModified()
        try {
            dynamicsProcessing?.setMbcBandAllChannelsTo(0, buildCompressorBand(clamped))
        } catch (e: Exception) {
            // Igual que en applyBoost.
        }
        saveAudioSettings()
    }

    fun setEqPreGain(percent: Int) {
        val clamped = percent.coerceIn(0, 100)
        if (clamped == _eqPreGain.value) return
        _eqPreGain.value = clamped
        markEqAsModified()
        applyEq()
        saveAudioSettings()
    }

    fun resetEqualizer() {
        _eqBandLevels.value = eqBands.map { 0 }
        _bassBoostStrength.value = 0
        _virtualizerStrength.value = 0
        _reverbPreset.value = 0
        _dynamicsStrength.value = 0
        _eqPreGain.value = 50
        _currentPresetName.value = FLAT_PRESET_NAME
        applyEq()
        saveAudioSettings()
    }

    private fun preGainMb(): Int = (_eqPreGain.value - 50) * 20

    private fun effectiveBandLevel(index: Int, storedLevel: Int): Int {
        val band = eqBands.getOrNull(index) ?: return storedLevel
        return (storedLevel + preGainMb()).coerceIn(band.minLevelMb, band.maxLevelMb)
    }

    private fun applyEq() {
        if (!_eqEnabled.value) {
            releaseEqEffects()
            return
        }
        ensureEqEffects()
        try {
            equalizer?.let { eq ->
                _eqBandLevels.value.forEachIndexed { index, level ->
                    eq.setBandLevel(index.toShort(), effectiveBandLevel(index, level).toShort())
                }
                eq.enabled = _eqEnabled.value
            }
            bassBoost?.let { bb ->
                bb.setStrength((_bassBoostStrength.value * 10).toShort())
                bb.enabled = _eqEnabled.value
            }
            virtualizer?.let { vt ->
                vt.setStrength((_virtualizerStrength.value * 10).toShort())
                vt.enabled = _eqEnabled.value
            }
            presetReverb?.let { pr ->
                pr.preset = _reverbPreset.value.toShort()
                pr.enabled = _eqEnabled.value
            }
            dynamicsProcessing?.let { dp ->
                dp.setMbcBandAllChannelsTo(0, buildCompressorBand(_dynamicsStrength.value))
                dp.enabled = _eqEnabled.value
            }
        } catch (e: Exception) {
            // Igual que en applyBoost.
        }
    }

    private fun buildCompressorBand(strengthPercent: Int): DynamicsProcessing.MbcBand {
        val t = strengthPercent / 100f
        return DynamicsProcessing.MbcBand(
            /* enabled = */ true,
            /* cutoffFrequency = */ 0f,
            /* attackTime = */ 10f,
            /* releaseTime = */ 150f,
            /* ratio = */ 1f + 3f * t,
            /* threshold = */ -10f - 20f * t,
            /* kneeWidth = */ 5f,
            /* noiseGateThreshold = */ -90f,
            /* expanderRatio = */ 1f,
            /* preGain = */ 0f,
            /* postGain = */ 6f * t
        )
    }

    private fun buildDynamicsProcessingConfig(): DynamicsProcessing.Config =
        DynamicsProcessing.Config.Builder(
            DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
            /* channelCount = */ 2,
            /* preEqInUse = */ false, /* preEqBandCount = */ 0,
            /* mbcInUse = */ true, /* mbcBandCount = */ 1,
            /* postEqInUse = */ false, /* postEqBandCount = */ 0,
            /* limiterInUse = */ true
        ).build()

    private fun probeEqCapabilities() {
        try {
            val probeEq = try {
                Equalizer(0, player.audioSessionId)
            } catch (e: Exception) {
                null
            }
            eqBands = probeEq?.let { eq ->
                val range = eq.bandLevelRange
                (0 until eq.numberOfBands.toInt()).map { band ->
                    EqBand(
                        centerFreqHz = eq.getCenterFreq(band.toShort()) / 1000,
                        minLevelMb = range[0].toInt(),
                        maxLevelMb = range[1].toInt()
                    )
                }
            } ?: emptyList()
            probeEq?.release()

            val probeBass = try {
                BassBoost(0, player.audioSessionId)
            } catch (e: Exception) {
                null
            }
            bassBoostSupported = probeBass?.strengthSupported == true
            probeBass?.release()

            val probeVirt = try {
                Virtualizer(0, player.audioSessionId)
            } catch (e: Exception) {
                null
            }
            virtualizerSupported = probeVirt?.strengthSupported == true
            probeVirt?.release()

            val probeReverb = try {
                PresetReverb(0, player.audioSessionId)
            } catch (e: Exception) {
                null
            }
            reverbSupported = probeReverb != null
            probeReverb?.release()

            val probeDynamics = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                try {
                    DynamicsProcessing(0, player.audioSessionId, buildDynamicsProcessingConfig())
                } catch (e: Exception) {
                    null
                }
            } else {
                null
            }
            dynamicsProcessingSupported = probeDynamics != null
            probeDynamics?.release()
        } catch (e: Exception) {
            eqBands = emptyList()
            bassBoostSupported = false
            virtualizerSupported = false
            reverbSupported = false
            dynamicsProcessingSupported = false
        }
    }

    private fun ensureEqEffects() {
        if (equalizer == null) {
            equalizer = try { Equalizer(0, player.audioSessionId) } catch (e: Exception) { null }
        }
        if (bassBoost == null) {
            bassBoost = try { BassBoost(0, player.audioSessionId) } catch (e: Exception) { null }
        }
        if (virtualizer == null) {
            virtualizer = try { Virtualizer(0, player.audioSessionId) } catch (e: Exception) { null }
        }
        if (presetReverb == null) {
            presetReverb = try { PresetReverb(0, player.audioSessionId) } catch (e: Exception) { null }
        }
        if (dynamicsProcessing == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            dynamicsProcessing = try {
                DynamicsProcessing(0, player.audioSessionId, buildDynamicsProcessingConfig())
            } catch (e: Exception) {
                null
            }
        }
    }

    private fun releaseEqEffects() {
        equalizer?.release(); equalizer = null
        bassBoost?.release(); bassBoost = null
        virtualizer?.release(); virtualizer = null
        presetReverb?.release(); presetReverb = null
        dynamicsProcessing?.release(); dynamicsProcessing = null
    }

    private fun createPredefinedPresets() {
        if (eqBands.isEmpty()) return
        val numBands = eqBands.size
        val zero = List(numBands) { 0 }

        predefinedPresets.clear()
        predefinedPresets.add(EqPreset(FLAT_PRESET_NAME, zero, 0, 0))
        predefinedPresets.add(EqPreset("Rock",
            zero.toMutableList().apply {
                if (numBands >= 2) set(0, 80)
                if (numBands >= 3) set(numBands / 3, -50)
                if (numBands >= 1) set(numBands - 1, 100)
            }.toList(), 30, 0))
        predefinedPresets.add(EqPreset("Pop",
            zero.toMutableList().apply {
                if (numBands >= 2) set(0, 60)
                if (numBands >= 1) set(numBands - 1, 70)
            }.toList(), 20, 10))
        predefinedPresets.add(EqPreset("Jazz",
            zero.toMutableList().apply {
                if (numBands >= 2) set(0, 100)
                if (numBands >= 1) set(numBands - 1, -80)
            }.toList(), 40, 0))
        predefinedPresets.add(EqPreset("Clásica",
            zero.toMutableList().apply {
                if (numBands >= 3) set(numBands / 2, 50)
            }.toList(), 0, 0))
        predefinedPresets.add(EqPreset("Heavy Metal",
            zero.toMutableList().apply {
                if (numBands >= 2) set(0, 150)
                if (numBands >= 1) set(numBands - 1, 150)
            }.toList(), 50, 20))
        predefinedPresets.add(EqPreset("Hip-Hop",
            zero.toMutableList().apply {
                if (numBands >= 2) set(0, 120)
                if (numBands >= 3) set(numBands / 2, -60)
            }.toList(), 60, 0))
        predefinedPresets.add(EqPreset("Dance",
            zero.toMutableList().apply {
                if (numBands >= 2) set(0, 100)
                if (numBands >= 3) set(numBands / 3, -70)
                if (numBands >= 1) set(numBands - 1, 80)
            }.toList(), 50, 30))
    }

    private fun restoreUserPresets() {
        try {
            val presetCount = audioPrefs.getInt(KEY_USER_PRESET_COUNT, 0)
            val presets = mutableListOf<EqPreset>()
            for (i in 0 until presetCount) {
                val name = audioPrefs.getString("$KEY_USER_PRESET_NAME_PREFIX$i", null) ?: continue
                val bandLevelStr = audioPrefs.getString("$KEY_USER_PRESET_LEVELS_PREFIX$i", null) ?: continue
                val bandLevels = bandLevelStr.split(",").mapNotNull { it.toIntOrNull() }
                if (bandLevels.size == eqBands.size) {
                    val bass = audioPrefs.getInt("$KEY_USER_PRESET_BASS_PREFIX$i", 0)
                    val virt = audioPrefs.getInt("$KEY_USER_PRESET_VIRT_PREFIX$i", 0)
                    presets.add(EqPreset(name, bandLevels, bass, virt))
                }
            }
            _userPresets.value = presets
        } catch (e: Exception) {
            _userPresets.value = emptyList()
        }
    }

    fun applyPreset(presetName: String) {
        val preset = predefinedPresets.find { it.name == presetName }
            ?: _userPresets.value.find { it.name == presetName }
            ?: return
        if (preset.bandLevels.size != eqBands.size) return
        _currentPresetName.value = presetName
        _eqBandLevels.value = preset.bandLevels.mapIndexed { index, level ->
            level.coerceIn(eqBands[index].minLevelMb, eqBands[index].maxLevelMb)
        }
        _bassBoostStrength.value = preset.bassBoostStrength.coerceIn(0, 100)
        _virtualizerStrength.value = preset.virtualizerStrength.coerceIn(0, 100)
        applyEq()
        saveAudioSettings()
    }

    fun saveUserPreset(name: String) {
        val newPreset = EqPreset(name, _eqBandLevels.value, _bassBoostStrength.value, _virtualizerStrength.value)
        val existing = _userPresets.value.toMutableList()
        existing.removeAll { it.name == name }
        existing.add(newPreset)
        _userPresets.value = existing
        _currentPresetName.value = name
        persistUserPresets(existing)
    }

    fun deleteUserPreset(name: String) {
        val remaining = _userPresets.value.filter { it.name != name }
        _userPresets.value = remaining
        if (_currentPresetName.value == name) _currentPresetName.value = FLAT_PRESET_NAME
        persistUserPresets(remaining)
    }

    private fun persistUserPresets(presets: List<EqPreset>) {
        val editor = audioPrefs.edit()
        editor.putInt(KEY_USER_PRESET_COUNT, presets.size)
        presets.forEachIndexed { index, preset ->
            editor.putString("$KEY_USER_PRESET_NAME_PREFIX$index", preset.name)
            editor.putString("$KEY_USER_PRESET_LEVELS_PREFIX$index", preset.bandLevels.joinToString(","))
            editor.putInt("$KEY_USER_PRESET_BASS_PREFIX$index", preset.bassBoostStrength)
            editor.putInt("$KEY_USER_PRESET_VIRT_PREFIX$index", preset.virtualizerStrength)
        }
        editor.apply()
    }

    fun markEqAsModified() {
        if (_currentPresetName.value != USER_MODIFIED_PRESET_NAME) {
            _currentPresetName.value = USER_MODIFIED_PRESET_NAME
        }
    }

    private fun restoreAudioSettings() {
        _limitDisabled.value = audioPrefs.getBoolean(KEY_LIMIT_DISABLED, false)
        val max = if (_limitDisabled.value) BOOST_MAX_PERCENT else BOOST_LIMIT_PERCENT
        _volumeBoost.value = audioPrefs.getInt(KEY_VOLUME_BOOST, BOOST_MIN_PERCENT)
            .coerceIn(BOOST_MIN_PERCENT, max)

        _eqEnabled.value = audioPrefs.getBoolean(KEY_EQ_ENABLED, false)
        _eqBandLevels.value = eqBands.mapIndexed { index, band ->
            audioPrefs.getInt("$KEY_EQ_BAND_PREFIX$index", 0).coerceIn(band.minLevelMb, band.maxLevelMb)
        }
        _bassBoostStrength.value = audioPrefs.getInt(KEY_BASS_BOOST, 0).coerceIn(0, 100)
        _virtualizerStrength.value = audioPrefs.getInt(KEY_VIRTUALIZER, 0).coerceIn(0, 100)
        _reverbPreset.value = audioPrefs.getInt(KEY_REVERB_PRESET, 0).coerceIn(0, reverbPresetNames.lastIndex)
        _dynamicsStrength.value = audioPrefs.getInt(KEY_DYNAMICS_STRENGTH, 0).coerceIn(0, 100)
        _eqPreGain.value = audioPrefs.getInt(KEY_EQ_PRE_GAIN, 50).coerceIn(0, 100)
        _currentPresetName.value = audioPrefs.getString(KEY_CURRENT_PRESET, FLAT_PRESET_NAME) ?: FLAT_PRESET_NAME
    }

    private fun saveAudioSettings() {
        val editor = audioPrefs.edit()
            .putInt(KEY_VOLUME_BOOST, _volumeBoost.value)
            .putBoolean(KEY_LIMIT_DISABLED, _limitDisabled.value)
            .putBoolean(KEY_EQ_ENABLED, _eqEnabled.value)
            .putInt(KEY_BASS_BOOST, _bassBoostStrength.value)
            .putInt(KEY_VIRTUALIZER, _virtualizerStrength.value)
            .putInt(KEY_REVERB_PRESET, _reverbPreset.value)
            .putInt(KEY_DYNAMICS_STRENGTH, _dynamicsStrength.value)
            .putInt(KEY_EQ_PRE_GAIN, _eqPreGain.value)
            .putString(KEY_CURRENT_PRESET, _currentPresetName.value)
        _eqBandLevels.value.forEachIndexed { index, level -> editor.putInt("$KEY_EQ_BAND_PREFIX$index", level) }
        editor.apply()
    }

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

        private const val FLAT_PRESET_NAME = "Plano"
        private const val USER_MODIFIED_PRESET_NAME = "Usuario"
        /** Ver [skipToPrevious]. */
        private const val SKIP_PREVIOUS_RESTART_THRESHOLD_MS = 5_000L

        private const val KEY_QUEUE = "queue_ids"
        private const val KEY_CURRENT_SONG_ID = "current_song_id"
        private const val KEY_POSITION_MS = "position_ms"
        private const val KEY_PLAYLIST_NAME = "playlist_name"
        private const val KEY_COLLECTION_KIND = "collection_kind"
        private const val KEY_RANDOM_CONTINUATION = "random_continuation"
        private const val KEY_GROWING_POOL = "growing_pool"
        private const val KEY_GROWING_USED = "growing_used"
        private const val KEY_GROWING_CURSOR = "growing_cursor"
        private const val KEY_COLLECTION_BASE = "collection_base"
        private const val KEY_VOLUME_BOOST = "volume_boost"
        private const val KEY_LIMIT_DISABLED = "limit_disabled"
        private const val KEY_EQ_ENABLED = "eq_enabled"
        private const val KEY_EQ_BAND_PREFIX = "eq_band_"
        private const val KEY_BASS_BOOST = "bass_boost"
        private const val KEY_VIRTUALIZER = "virtualizer"
        private const val KEY_REVERB_PRESET = "reverb_preset"
        private const val KEY_DYNAMICS_STRENGTH = "dynamics_strength"
        private const val KEY_EQ_PRE_GAIN = "eq_pre_gain"
        private const val KEY_CURRENT_PRESET = "current_preset"
        private const val KEY_USER_PRESET_COUNT = "user_preset_count"
        private const val KEY_USER_PRESET_NAME_PREFIX = "user_preset_name_"
        private const val KEY_USER_PRESET_LEVELS_PREFIX = "user_preset_levels_"
        private const val KEY_USER_PRESET_BASS_PREFIX = "user_preset_bass_"
        private const val KEY_USER_PRESET_VIRT_PREFIX = "user_preset_virt_"
    }
}
