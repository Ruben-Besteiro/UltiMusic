package com.untar.ultimusic.ui.player

import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Outline
import android.os.Bundle
import android.text.TextUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewOutlineProvider
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentDialog
import androidx.appcompat.app.AlertDialog
import androidx.core.os.bundleOf
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.google.android.material.imageview.ShapeableImageView
import com.google.android.material.progressindicator.CircularProgressIndicator
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.views.YouTubePlayerView
import com.untar.ultimusic.R
import com.untar.ultimusic.data.LibraryRepository
import com.untar.ultimusic.data.LyricsAutoFetcher
import com.untar.ultimusic.data.ThemePreferences
import com.untar.ultimusic.data.playlist.PlaylistRepository
import com.untar.ultimusic.model.Song
import com.untar.ultimusic.ui.CollectionKind
import com.untar.ultimusic.ui.PlayerViewModel
import com.untar.ultimusic.ui.common.GradientStrokeDrawable
import com.untar.ultimusic.ui.common.SquareFrameLayout
import com.untar.ultimusic.ui.common.ValueRuler
import com.untar.ultimusic.ui.common.attachVerticalDrag
import com.untar.ultimusic.ui.editor.LyricsSuggestionsDialogFragment
import com.untar.ultimusic.ui.editor.MetadataEditorDialogFragment
import com.untar.ultimusic.ui.library.DetailDialogFragment
import com.untar.ultimusic.ui.library.SongTagsDialogFragment
import com.untar.ultimusic.ui.playlists.AddToPlaylistDialogFragment
import com.untar.ultimusic.util.RepeatMode
import com.untar.ultimusic.util.AccentTint
import com.untar.ultimusic.util.CoverArt
import com.untar.ultimusic.util.CoverLoader
import com.untar.ultimusic.util.DynamicColor
import com.untar.ultimusic.util.LanguageDetector
import com.untar.ultimusic.util.LrcParser
import com.untar.ultimusic.util.LyricLine
import com.untar.ultimusic.util.LyricsCache
import com.untar.ultimusic.util.LyricsRomanizer
import com.untar.ultimusic.util.errorWithReason
import com.untar.ultimusic.util.LyricsTranslator
import com.untar.ultimusic.util.TimeFormat
import com.untar.ultimusic.util.YouTubeUrl
import com.untar.ultimusic.util.albumDisplay
import com.untar.ultimusic.util.artistDisplay
import com.untar.ultimusic.util.joinNonBlank
import com.untar.ultimusic.util.unknownArtist
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

/**
 * Ventana a pantalla completa con forma de iPod. Se abre de dos formas: tocando la carátula del
 * mini-reproductor (sube deslizándose sola, ver [Animation.UltiMusic.IPodEnterOnly]) o arrastrando
 * el propio mini-reproductor hacia arriba, en cuyo caso esta ventana se crea ya al empezar el
 * arrastre —escondida bajo la pantalla— y [followOpenDrag] la va destapando en vivo con el dedo
 * (ver `MiniPlayerController.setupDrag` y [suppressEnterAnim]). Se cierra siempre igual, venga de
 * donde venga la apertura: pulsando la "X", con el botón atrás o arrastrando hacia abajo desde una
 * zona sin controles (ver [attachVerticalDrag]); las tres vías pasan por [animateClose], que
 * traslada la ventana hasta salir por abajo antes de destruirla, así el gesto se ve siempre
 * continuo aunque se suelte a medio arrastrar. Comparte el [PlayerViewModel] de la actividad, así
 * que refleja siempre la misma reproducción que el mini-reproductor.
 *
 * Siempre muestra lo que suena de verdad y su cola, todo leído de [PlayerViewModel]: no tiene un
 * modo de navegación propio para elegir qué sonará. Ese papel lo hace, antes de llegar aquí, la
 * ficha de una lista o un género (ver
 * [com.untar.ultimusic.ui.collection.CollectionDetailDialogFragment]), que ya deja sonando la
 * colección elegida; esta ventana se limita a reflejarlo.
 *
 * Aparte de eso, la pantalla tiene un **modo vídeo** que se activa con el botón de la derecha de la
 * cabecera (ver [videoMode]).
 */
class IPodDialogFragment : DialogFragment() {

    private val playerViewModel: PlayerViewModel by activityViewModels()

    /**
     * True si esta instancia se abrió arrastrando el mini-reproductor (ver [forDrag]). En ese caso
     * la ventana no debe llevar NINGUNA animación propia: quien la abre así ya la traslada a mano en
     * vivo con el dedo (ver [followOpenDrag]), y una animación de ventana encima duplicaría el
     * movimiento.
     */
    private val suppressEnterAnim: Boolean get() = arguments?.getBoolean(ARG_SUPPRESS_ENTER_ANIM) ?: false

    /** Evita disparar [animateClose] dos veces (p.ej. arrastre + botón atrás casi a la vez). */
    private var closing = false

    /** Ayudante de arrastre para reordenar la fila que se suelte de la cola real (ver
     * [attachReorderTouchHelper]). */
    private var itemTouchHelper: ItemTouchHelper? = null

    // ===================================================================================
    // Modo vídeo.
    //
    // Con el botón de la cabecera, la pantalla del iPod cambia la carátula (o la cola) por el
    // videoclip de la canción. Pulsándolo otra vez se vuelve exactamente a como estaba.
    //
    // Solo suena una cosa a la vez: los términos de servicio de la API de YouTube prohíben aplicar
    // una pista de audio distinta a su vídeo (sección III.I.7 de sus políticas de desarrollador), así
    // que el vídeo NO es una capa muda sobre el audio local. Al entrar en modo vídeo se congela el
    // audio local (ver [startVideo]: si sonaba, se pausa justo antes de cargar el vídeo) y el
    // videoclip pasa a sonar de verdad, con sus propios mandos (play/pausa, barra, subtítulos...)
    // visibles y funcionando -ver [VideoScreenController.playerOptions]-, sin nada que le tape los
    // toques. Al salir (a mano, porque cambia la canción, porque el vídeo falla o porque la ventana
    // deja de estar en primer plano, ver [onPause]) pasa lo contrario: el vídeo se enmudece y se
    // pausa, y el audio local se reanuda justo donde se haya quedado el vídeo (ver [exitVideo]).
    //
    // El enlace del vídeo sale de `Song.videoUrl`, que rellena SIEMPRE el usuario: a mano en el
    // editor de metadatos, o eligiéndolo en el buscador ([VideoPickerDialogFragment]) que se abre
    // solo la primera vez, cuando el campo está vacío.
    // ===================================================================================

    /** True mientras la pantalla muestra el videoclip (sonando de verdad) en vez de la carátula/cola. */
    private var videoMode = false

    /**
     * Id de la canción cuyo vídeo se está viendo. Sirve para detectar que la canción ha cambiado
     * (con las flechas, o porque terminó) y salir solos del modo vídeo: el vídeo pertenece a una
     * canción concreta, y el de la siguiente puede no estar ni elegido todavía.
     */
    private var videoSongId: Long? = null

    /**
     * Qué se veía en la pantalla antes de entrar en modo vídeo (carátula o cola), para restaurarlo
     * al salir en vez de dejar siempre la carátula.
     */
    private var queueWasVisible = false

    /** Dueño del [YouTubePlayerView]. Se libera en [onDestroyView]. */
    private var videoController: VideoScreenController? = null

    /**
     * Referencia a la función `exitVideo` local de [onViewCreated] (que necesita las vistas de ahí),
     * para poder llamarla desde [onPause] cuando la ventana deja de estar en primer plano. Se limpia
     * en [onDestroyView] igual que [videoController].
     */
    private var exitVideoAction: (() -> Unit)? = null

    /**
     * Vídeos elegidos en el buscador durante esta sesión, por id de canción.
     *
     * Hace falta porque [PlayerViewModel] guarda una **copia en memoria** de las canciones de la
     * cola: no observa la base de datos, así que el `videoUrl` que acabamos de escribir en Room no
     * aparece en `currentSong` hasta que la cola se reconstruye. Sin este mapa, apagar y volver a
     * encender el modo vídeo en la misma sesión abriría otra vez el buscador para una canción a la
     * que ya se le había elegido vídeo.
     */
    private val pickedVideoIds = mutableMapOf<Long, String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NO_FRAME, R.style.Theme_UltiMusic_IPodDialog)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.dialog_ipod, container, false)

    /**
     * El botón atrás del sistema, por defecto, cierra el diálogo de golpe sin animación. Se
     * intercepta para que pase por [animateClose] igual que la "X" y el arrastre, y así el cierre
     * se vea siempre igual venga de donde venga. Se parte de [ComponentDialog] en vez de un
     * [Dialog] a secas porque es lo que devuelve la implementación por defecto de
     * [DialogFragment.onCreateDialog]: perderlo dejaría sin dueño de ciclo de vida a la ventana del
     * diálogo (y sin soporte del gesto de "atrás" predictivo).
     */
    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog =
        object : ComponentDialog(requireContext(), theme) {
            @Suppress("DEPRECATION")
            override fun onBackPressed() {
                val root = view
                if (root != null) animateClose(root) else super.onBackPressed()
            }
        }

    override fun onStart() {
        // Hay que fijar la animación de ventana ANTES de super.onStart(), que es quien muestra el
        // diálogo: hacerlo después llegaría tarde para la animación de entrada. Sin animación
        // propia de salida nunca (ver [Animation.UltiMusic.IPodEnterOnly]): el cierre siempre lo
        // anima [animateClose] a mano, para poder arrancarlo desde una posición a medio camino si
        // viene de un arrastre. Si además se abrió arrastrando el mini-reproductor, tampoco lleva
        // animación de entrada (ver [suppressEnterAnim]): ya la trae hecha a mano el arrastre.
        dialog?.window?.setWindowAnimations(
            if (suppressEnterAnim) 0 else R.style.Animation_UltiMusic_IPodEnterOnly
        )
        super.onStart()
        // Ocupar toda la pantalla (por defecto un diálogo se ajusta a su contenido).
        dialog?.window?.setLayout(MATCH_PARENT, MATCH_PARENT)
    }

    /**
     * Se llama tanto si otra ventana tapa esta (incluido apagarse la pantalla) como al mandar la
     * aplicación a segundo plano. En modo vídeo hay que salir de él aquí y no esperar a [onStop]: los
     * términos de servicio de la API de YouTube prohíben un "background player" (sección III.I.9 de
     * sus políticas de desarrollador), es decir, que siga sonando sin estar a la vista, y [onPause]
     * es lo primero que dispara Android en cuanto deja de estarlo.
     */
    override fun onPause() {
        super.onPause()
        if (videoMode) exitVideoAction?.invoke()
    }

    /**
     * Traslada la ventana en vivo mientras el usuario mantiene el dedo arrastrando el
     * mini-reproductor hacia arriba: [fraction] 0f la deja escondida del todo bajo la pantalla y 1f
     * la deja en su sitio. La llama `MiniPlayerController.setupDrag` en cada MOVE del gesto. No
     * hace nada si la vista todavía no existe (el primer MOVE que crea esta ventana puede llegar
     * antes de que su vista esté lista).
     */
    fun followOpenDrag(fraction: Float) {
        val screenHeight = resources.displayMetrics.heightPixels.toFloat()
        view?.translationY = screenHeight * (1f - fraction.coerceIn(0f, 1f))
    }

    /**
     * Al soltar el dedo tras arrastrar el mini-reproductor: si se superó el umbral, termina de
     * abrirse deslizándose el resto del camino; si no, se esconde otra vez y se destruye (con la
     * misma animación de cierre que cualquier otro cierre, ver [animateClose]).
     */
    fun finishOpenDrag(committed: Boolean) {
        val root = view ?: return
        if (committed) {
            root.animate().translationY(0f).setDuration(OPEN_DRAG_ANIM_MS).start()
        } else {
            animateClose(root)
        }
    }

    /**
     * Cierra la ventana trasladando [root] hasta salir por abajo y solo entonces la destruye.
     * Arranca siempre desde la posición actual de [root] (0 si estaba totalmente abierta, o a medio
     * camino si el cierre viene de soltar un arrastre a medias), así el gesto se ve siempre
     * continuo. La usan la "X", el botón atrás y el arrastre hacia abajo (ver [onViewCreated]).
     */
    private fun animateClose(root: View) {
        // Con una selección múltiple activa en la cola (ver PlayerViewModel.queueSelectedIds), la
        // "X", el botón atrás y el arrastre hacia abajo la limpian en vez de cerrar la ventana —
        // igual que DetailDialogFragment/CollectionDetailDialogFragment con la suya.
        if (playerViewModel.queueSelectedIds.value.isNotEmpty()) {
            playerViewModel.clearQueueSelection()
            return
        }
        if (closing) return
        closing = true
        val screenHeight = resources.displayMetrics.heightPixels.toFloat()
        root.animate()
            .translationY(screenHeight)
            .setDuration(CLOSE_ANIM_MS)
            .withEndAction { dismiss() }
            .start()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        // La actividad es edge-to-edge; añadimos padding para no dibujar bajo las barras de sistema.
        val root = view.findViewById<View>(R.id.ipodRoot)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        // Igual que el mini-reproductor se abre arrastrando hacia arriba, el iPod se cierra
        // arrastrando hacia abajo (ver [attachVerticalDrag]), y [root] ya sigue el dedo en vivo
        // mientras se arrastra. Al soltar por encima del umbral, [animateClose] completa el
        // cierre desde donde esté (no hace falta "devolverla" a 0 antes: eso daría el salto que
        // este mismo mecanismo evita). Solo llega el gesto en las zonas sin un control propio
        // debajo (botones, barra de progreso, cola): eso ya evita que les robe el toque a esos
        // controles.
        val closeThreshold = 96 * resources.displayMetrics.density
        root.attachVerticalDrag(upward = false, triggerDistancePx = closeThreshold) { animateClose(root) }

        val topBox = view.findViewById<SquareFrameLayout>(R.id.topBox)
        // Recorta topBox a esquinas redondeadas (mismo radio que dibuja el marco de
        // ipod_display) para que el vídeo no asome esquinas rectas por fuera del marco: a
        // diferencia de `cover` (que se redondea sola, ver más abajo), el YouTubePlayerView no
        // tiene manera propia de recortarse en forma redondeada. Antes se intentó recortar solo él
        // (ver VideoScreenController), pero su wrap_content no siempre coincidía con el tamaño real
        // de topBox y dejaba el redondeado descuadrado (esquinas de arriba bien, las de abajo no);
        // recortar el contenedor entero vale igual en modo carátula (cuadrado) que en modo vídeo
        // (16:9, ver animateAspectRatio más abajo) sin recalcular nada al cambiar de forma.
        //
        // OJO: este recorte del contenedor NO basta para redondear un RecyclerView (ver el propio
        // recorte de `queueList` más abajo) — cada vista con contenido rectangular visible necesita
        // el suyo; topBox solo cubre lo que no tiene ninguna otra forma de recortarse.
        val cornerRadius = view.resources.getDimension(R.dimen.ipod_display_corner_radius)
        topBox.clipToOutline = true
        topBox.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, outline: Outline) {
                outline.setRoundRect(0, 0, v.width, v.height, cornerRadius)
            }
        }
        val cover = view.findViewById<ShapeableImageView>(R.id.cover)
        val queueList = view.findViewById<RecyclerView>(R.id.queueList)
        val queueExpandHint = view.findViewById<TextView>(R.id.queueExpandHint)
        // El recorte de topBox de arriba no basta para redondearlo a él: `cover` se ve bien porque
        // se redondea SOLA con su propio `shapeAppearanceOverlay` (una ShapeableImageView recorta su
        // propio contenido, no depende del padre), pero un RecyclerView no tiene ese mecanismo — y
        // hasta que llevó fondo propio (el velo semitransparente sobre la carátula) no se notaba,
        // porque no había nada que asomara por las esquinas. Por eso necesita su PROPIO recorte, con
        // el mismo radio que topBox.
        queueList.clipToOutline = true
        queueList.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, outline: Outline) {
                outline.setRoundRect(0, 0, v.width, v.height, cornerRadius)
            }
        }
        val tvPosition = view.findViewById<TextView>(R.id.tvPosition)
        val tvDuration = view.findViewById<TextView>(R.id.tvDuration)
        val tvTitle = view.findViewById<TextView>(R.id.tvTitle)
        val tvMeta = view.findViewById<TextView>(R.id.tvMeta)
        val lyricsBox = view.findViewById<RecyclerView>(R.id.lyricsBox)
        // Botón "Ver más" desactivado (por si vuelve): ver también dialog_ipod.xml.
        // val btnExpandLyrics = view.findViewById<TextView>(R.id.btnExpandLyrics)
        val btnTranslateLyrics = view.findViewById<ImageView>(R.id.btnTranslateLyrics)
        val btnRomanizeLyrics = view.findViewById<TextView>(R.id.btnRomanizeLyrics)
        val btnEditLyrics = view.findViewById<ImageView>(R.id.btnEditLyrics)
        val lyricsSearchProgress = view.findViewById<ProgressBar>(R.id.lyricsSearchProgress)
        lyricsSearchProgress.indeterminateTintList = ColorStateList.valueOf(playerViewModel.accentTarget.value)
        // Fila entera de tvPosition/ipodProgress/tvDuration: en modo vídeo se oculta junta (ver
        // [startVideo]/[exitVideo] y el comentario de positionRow en el XML).
        val positionRow = view.findViewById<View>(R.id.positionRow)
        val progressBar = view.findViewById<SeekBar>(R.id.ipodProgress)
        val btnClose = view.findViewById<ImageButton>(R.id.btnClose)
        val btnMenu = view.findViewById<ImageButton>(R.id.btnMenu)
        val btnPrev = view.findViewById<ImageButton>(R.id.btnPrev)
        val btnNext = view.findViewById<ImageButton>(R.id.btnNext)
        // La celda entera (no solo el botón) se oculta en modo vídeo, para que buttonRow reparta su
        // ancho entre las 4 celdas restantes: los otros cuatro botones no cambian de tamaño, solo la
        // separación entre ellos (ver [startVideo]).
        val btnPlayPauseCell = view.findViewById<View>(R.id.btnPlayPauseCell)
        val btnPlayPause = view.findViewById<ImageButton>(R.id.btnPlayPauseBig)
        val btnSongMenu = view.findViewById<ImageButton>(R.id.btnSongMenu)
        val btnVideo = view.findViewById<ImageButton>(R.id.btnVideo)
        val youtubePlayer = view.findViewById<YouTubePlayerView>(R.id.youtubePlayer)
        // Envuelve a youtubePlayer (FrameLayout normal, sin tragarse el toque): tiene que estar tan
        // oculto como él fuera de modo vídeo, o se queda tapando a `cover` y `queueList` (que están
        // debajo en topBox) y sus filas dejan de responder al tacto.
        val videoContainer = view.findViewById<FrameLayout>(R.id.videoContainer)
        val videoLoadingSpinner = view.findViewById<CircularProgressIndicator>(R.id.videoLoadingSpinner)
        val videoOffsetBox = view.findViewById<View>(R.id.videoOffsetBox)
        val videoOffsetRuler = view.findViewById<ValueRuler>(R.id.ipodOffsetRuler)
        val videoOffsetValue = view.findViewById<EditText>(R.id.ipodOffsetValue)

        val loader = CoverLoader.get(requireContext())

        // Adaptador de la cola en reproducción. Se puede reordenar arrastrando (ver
        // [attachReorderTouchHelper]).
        val queueAdapter = IPodQueueAdapter(
            // Con selección activa, tocar una fila la marca/desmarca en vez de saltar a ella; igual
            // que SongsFragment (ver el comentario de IPodQueueAdapter sobre selección múltiple).
            onItemClick = { position ->
                if (playerViewModel.queueSelectedIds.value.isEmpty()) {
                    playerViewModel.selectFromQueue(position)
                } else {
                    playerViewModel.queue.value.getOrNull(position)?.let {
                        playerViewModel.toggleQueueSelection(it.id)
                    }
                }
            },
            onItemLongClick = { position ->
                playerViewModel.queue.value.getOrNull(position)?.let { song ->
                    if (playerViewModel.queueSelectedIds.value.isEmpty()) {
                        playerViewModel.startQueueSelection(song.id)
                    } else {
                        playerViewModel.toggleQueueSelection(song.id)
                    }
                }
            },
            onStartDrag = { holder -> itemTouchHelper?.startDrag(holder) },
            onReordered = { newQueue -> playerViewModel.reorderQueue(newQueue) }
        )
        queueAdapter.setAccent(playerViewModel.accentTarget.value)
        val queueLayoutManager = LinearLayoutManager(requireContext())
        queueList.layoutManager = queueLayoutManager
        queueList.adapter = queueAdapter
        attachReorderTouchHelper(
            queueList,
            onMove = { from, to -> queueAdapter.moveItem(from, to) },
            onDropped = { queueAdapter.commitReorder() }
        )

        // Letra (ver IPodLyricsAdapter). lyricLines guarda las marcas de tiempo (vacío si la letra
        // no está sincronizada); es lo que usa el collect de playerViewModel.progress más abajo
        // para saber qué línea resaltar y centrar en cada momento.
        val lyricsAdapter = IPodLyricsAdapter()
        lyricsAdapter.setAccent(playerViewModel.accentTarget.value)
        val lyricsLayoutManager = LinearLayoutManager(requireContext())
        lyricsBox.layoutManager = lyricsLayoutManager
        lyricsBox.adapter = lyricsAdapter
        var lyricLines: List<LyricLine> = emptyList()
        // Desplazamiento letra/audio de la canción que suena (ver Song.lyricsOffsetMs, ajustado en
        // el editor de metadatos); se suma a la posición real antes de buscar la línea actual, igual
        // que videoController.sync suma su propio offset a la posición del vídeo.
        var lyricsOffsetMs = 0L
        // Desplazamiento de vídeo ya aplicado al controlador activo (ver Song.videoOffsetMs). Solo
        // sirve para detectar, en el collect de currentSong de más abajo, que el editor de metadatos
        // acaba de guardar un valor distinto: no se toca mientras se arrastra el slider (eso no llega
        // aquí hasta guardar, ver MetadataEditorDialogFragment.setupOffsetControls), solo al guardar.
        var appliedVideoOffsetMs = 0L
        // Estado del botón "あ" (ver más abajo): true mientras lyricsBox muestra la traducción en
        // vez de la letra original. Se resetea solo al cambiar de canción (ver el collect de
        // currentSong), nunca se arrastra de una canción a otra.
        var lyricsTranslated = false
        // True mientras LyricsTranslator está trabajando (identificando idioma, bajando el modelo
        // si hace falta, o traduciendo línea a línea): evita que un segundo toque al botón dispare
        // otra traducción por encima de la que ya está en marcha.
        var translatingLyrics = false
        // Botón de arriba a la izquierda (ver LyricsRomanizer): true mientras lyricsBox muestra la
        // letra pasada a la escritura del idioma de la app. Excluyente con lyricsTranslated: las dos
        // versiones salen de la letra ORIGINAL, así que pulsar una pisa la otra.
        var lyricsRomanized = false
        // True mientras LyricsRomanizer trabaja (puede ir a Google): evita un segundo toque encima.
        var romanizingLyrics = false

        /**
         * Resalta y centra la línea de letra que toca a [positionMs] (posición del audio local, SIN
         * [lyricsOffsetMs] todavía sumado). La llama tanto el collect de [PlayerViewModel.progress]
         * de más abajo (modo normal) como [VideoScreenController]'s `onPositionTick` (modo vídeo, ver
         * `startVideo`): mientras dura el modo vídeo el audio local está pausado y su `progress` deja
         * de avanzar, así que sin este segundo camino la letra se quedaba clavada en cuanto se
         * entraba en modo vídeo en vez de seguir el vídeo, que es el audio real en ese momento.
         */
        fun highlightLyricLine(positionMs: Long) {
            if (lyricLines.isEmpty()) return
            val index = LrcParser.currentIndex(lyricLines, positionMs + lyricsOffsetMs)
            if (lyricsAdapter.setCurrentLine(index) && index >= 0) {
                // Caben 5 filas: la actual va en la posición 2 (una fila encima, tres debajo). El
                // offset es la altura de una fila (la de un hijo ya medido; si aún no hay, 1/5 de la caja).
                val rowHeight = lyricsBox.getChildAt(0)?.height?.takeIf { it > 0 } ?: (lyricsBox.height / 5)
                lyricsLayoutManager.scrollToPositionWithOffset(index, rowHeight)
            }
        }

        /**
         * Pinta [lyricsBox] con la letra ORIGINAL (sin traducir) de [song]: sincronizada línea a
         * línea si tiene marcas LRC, una única fila con el texto entero si no, o nada si no tiene
         * letra (la busca sola [LyricsAutoFetcher]; mientras, se ve el spinner, y si no encuentra
         * nada queda el lápiz). Deja [lyricLines] y [lyricsOffsetMs] listos para el collect de
         * progress de más abajo. La usan tanto el collect de currentSong como el botón "あ" al
         * volver de la traducción.
         */
        val paintOriginalLyrics = { song: Song? ->
            val rawLyrics = song?.lyrics?.takeIf { it.isNotBlank() }
            lyricLines = rawLyrics?.let { LrcParser.parse(it) } ?: emptyList()
            lyricsOffsetMs = song?.lyricsOffsetMs ?: 0L
            when {
                lyricLines.isNotEmpty() -> lyricsAdapter.submit(lyricLines.map { it.text }, synced = true)
                rawLyrics != null -> lyricsAdapter.submit(listOf(rawLyrics), synced = false)
                else -> lyricsAdapter.submit(emptyList(), synced = false)
            }
        }

        /**
         * Muestra/oculta el botón "あ": solo si suena algo, tiene letra y su idioma no es el del
         * sistema. NO mira [Song.language] para decidirlo —ese campo solo se rellena al editar la
         * letra a mano en el editor de metadatos (ver [LanguageDetector] y
         * `MetadataEditorDialogFragment.updateLanguageFromLyrics`), así que una letra puesta desde
         * el buscador de lrclib.net (el propio recuadro de la letra, o
         * [LyricsSuggestionsDialogFragment]) se queda sin él y el botón nunca aparecería aunque la
         * letra esté clarísimamente en otro idioma—: en su lugar redetecta el idioma EN VIVO sobre
         * el propio texto, con [LanguageDetector.detectTag] (asíncrono, por eso [song]?.id se
         * revalida al llegar la respuesta: si para entonces ya suena otra canción, el resultado se
         * descarta en vez de aplicarse a destiempo).
         */
        val updateTranslateButtonVisibility = { song: Song? ->
            val lyrics = song?.lyrics?.takeIf { it.isNotBlank() }
            if (lyrics == null) {
                btnTranslateLyrics.isVisible = false
            } else {
                val songId = song.id
                LanguageDetector.detectTag(lyrics) { tag ->
                    if (playerViewModel.currentSong.value?.id == songId) {
                        val sourceLanguage = tag?.let { Locale.forLanguageTag(it).language }
                        btnTranslateLyrics.isVisible =
                            !sourceLanguage.isNullOrEmpty() && sourceLanguage != Locale.getDefault().language
                    }
                }
            }
        }

        /**
         * Muestra/oculta el botón de la "A" (romanizar): solo si el idioma de la app tiene destino
         * ([LyricsRomanizer.targetFor]) y la letra tiene alguna escritura ajena a ese destino. Va
         * por escritura Unicode, no por idioma detectado, así que es síncrono y no necesita red.
         */
        val updateRomanizeButtonVisibility = { song: Song? ->
            val target = LyricsRomanizer.targetFor()
            val lyrics = song?.lyrics?.takeIf { it.isNotBlank() }
            if (target == null || lyrics == null) {
                btnRomanizeLyrics.isVisible = false
            } else {
                btnRomanizeLyrics.text = LyricsRomanizer.glyph(target)
                btnRomanizeLyrics.isVisible = LyricsRomanizer.needsConversion(lyrics, target)
            }
        }

        // Botón "A": pasa la letra original a la escritura del idioma de la app. Segundo toque,
        // vuelve a la original. Mismo orden de filas que lyricsBox, así la letra sincronizada sigue
        // resaltando la fila correcta.
        btnRomanizeLyrics.setOnClickListener {
            val song = playerViewModel.currentSong.value ?: return@setOnClickListener
            val target = LyricsRomanizer.targetFor() ?: return@setOnClickListener
            if (lyricsRomanized) {
                paintOriginalLyrics(song)
                lyricsRomanized = false
                return@setOnClickListener
            }
            val originalLines =
                if (lyricLines.isNotEmpty()) lyricLines.map { it.text }
                else listOfNotNull(song.lyrics?.takeIf { it.isNotBlank() })
            if (originalLines.isEmpty()) return@setOnClickListener
            if (romanizingLyrics) return@setOnClickListener
            romanizingLyrics = true
            btnRomanizeLyrics.isEnabled = false
            btnRomanizeLyrics.alpha = 0.4f
            val timesMs = lyricLines.takeIf { it.isNotEmpty() }?.map { it.timeMs }
            viewLifecycleOwner.lifecycleScope.launch {
                // Con la romanización ya guardada en UltiMusic/conversions (LyricsCache) no hay
                // petición ni aviso: es instantáneo.
                val converted = LyricsCache.getOrCompute(
                    requireContext(), song, LyricsCache.Kind.ROMANIZATION, LyricsCache.suffixFor(target),
                    originalLines, timesMs,
                    onMiss = {
                        Toast.makeText(requireContext(), R.string.ipod_romanize_lyrics_working, Toast.LENGTH_SHORT).show()
                    }
                ) {
                    val source = LyricsRomanizer.resolveSourceLanguage(song.language, song.lyrics.orEmpty())
                    LyricsRomanizer.convert(originalLines, target, source)
                }
                romanizingLyrics = false
                btnRomanizeLyrics.isEnabled = true
                btnRomanizeLyrics.alpha = 1f
                // Misma guarda que el botón "?": si ya suena otra canción o el usuario ha traducido
                // mientras tanto, lo que llega tarde se descarta.
                if (playerViewModel.currentSong.value?.id != song.id || lyricsRomanized || lyricsTranslated) {
                    return@launch
                }
                val convertedLines = converted.getOrElse { error ->
                    Toast.makeText(
                        requireContext(),
                        requireContext().errorWithReason(R.string.ipod_romanize_lyrics_failed, error),
                        Toast.LENGTH_LONG
                    ).show()
                    return@launch
                }
                lyricsAdapter.submit(convertedLines, synced = lyricLines.isNotEmpty())
                lyricsRomanized = true
            }
        }

        // Lápiz de abajo a la izquierda: abre el mismo buscador de lrclib.net que la lupa del campo
        // "Letra" del editor de metadatos ([MetadataEditorDialogFragment.openLyricsPicker]), para
        // corregir lo que haya puesto la búsqueda automática ([LyricsAutoFetcher]) o ponerla a mano
        // si no encontró nada. El resultado se guarda directo en Room (ver el listener de
        // [LyricsSuggestionsDialogFragment.RESULT_KEY] más abajo), como el enlace del vídeo.
        btnEditLyrics.setOnClickListener {
            val song = playerViewModel.currentSong.value ?: return@setOnClickListener
            val artist = song.artists.firstOrNull()?.name
                ?.takeIf { it != unknownArtist(requireContext()) }
                .orEmpty()
            LyricsSuggestionsDialogFragment.newInstance(song.title, artist, song.duration)
                .show(childFragmentManager, TAG_LYRICS_SUGGESTIONS)
        }

        /**
         * Decide si [queueAdapter] pinta el divisor de "final de cola" en su última fila: solo si la
         * cola es corta y no llega a llenar la pantalla (si la llena, no hay hueco en blanco debajo
         * que desambiguar, y el divisor quedaría fuera de la vista hasta hacer scroll). Como depende
         * de una medida de layout, va en un `post{}` **anidado** al que centra la fila actual: hay que
         * esperar a que ESE scroll también se asiente antes de preguntar si algo es o no arrastrable.
         * Solo se aplica a la cola real, nunca a la lista de una lista en modo navegación.
         */
        val refreshEndDivider = {
            if (queueList.adapter === queueAdapter) {
                queueList.post {
                    val fitsWithoutScrolling =
                        !queueList.canScrollVertically(1) && !queueList.canScrollVertically(-1)
                    queueAdapter.setShowEndDivider(fitsWithoutScrolling)
                }
            }
        }

        btnClose.setOnClickListener { animateClose(root) }

        // Botón de 3 puntos: mismo menú que el de cada fila en la pestaña Canciones (encolar,
        // añadir a lista, editar metadatos, borrar), pero aplicado a la canción que suena de
        // verdad ([PlayerViewModel.currentSong]), esté o no la ventana en modo navegación: ahí es
        // donde vive esta canción en pantalla (carátula, título, letra...), así que es la que este
        // botón debe poder editar/encolar/borrar. Sin canción sonando no hay nada que ofrecer.
        // Tocar la caja de información abre el menú "Ir a" de la canción que suena. Con la cola
        // visible la caja lleva el aviso/la cuenta de seleccionadas, así que ahí no hace nada.
        view.findViewById<View>(R.id.infoBox).setOnClickListener { anchor ->
            if (queueList.isVisible) return@setOnClickListener
            val song = playerViewModel.currentSong.value ?: return@setOnClickListener
            showGoToMenu(anchor, song)
        }

        btnSongMenu.setOnClickListener { anchor ->
            val song = playerViewModel.currentSong.value ?: return@setOnClickListener
            showSongMenu(anchor, song)
        }

        // ---------------------------------------------------------------------------------------
        // Entrada y salida del modo vídeo.
        //
        // `exitVideo` se declara ANTES de crear el controlador porque este último lo necesita en su
        // callback de error (si el vídeo falla, se sale solo del modo vídeo). Por eso usa el campo
        // [videoController] en vez de la variable local `controller`, que todavía no existe aquí.
        // ---------------------------------------------------------------------------------------

        /**
         * Oculta el videoclip y vuelve a la carátula/cola, devolviendo el sonido al archivo local.
         *
         * Solo se traspasa la posición/estado si la canción que suena de verdad sigue siendo la
         * misma cuyo vídeo se veía ([videoSongId]): si ya cambió (la cola avanzó sola, o el vídeo
         * falló y esto se llama junto con la siguiente canción ya sonando), no hay nada que traspasar
         * -PlaybackService ya está reproduciendo lo que toque, tocar su posición aquí lo descuadraría.
         */
        val exitVideo = {
            val controller = videoController
            val song = playerViewModel.currentSong.value
            if (controller != null && song != null && song.id == videoSongId) {
                val resumeMs = controller.localPositionMs()
                val wasVideoPlaying = controller.wasPlaying()
                controller.setAudible(false)
                if (song.duration > 0) {
                    playerViewModel.seekToFraction((resumeMs.toFloat() / song.duration).coerceIn(0f, 1f))
                }
                // El audio local se congeló al entrar en modo vídeo (ver [startVideo]): se reanuda
                // solo si el vídeo se quedó sonando, para dejarlo en el mismo estado en que estaba.
                if (wasVideoPlaying && !playerViewModel.isPlaying.value) {
                    playerViewModel.togglePlayPause()
                }
            }
            videoController?.pause()

            videoMode = false
            videoSongId = null

            youtubePlayer.isVisible = false
            videoContainer.isVisible = false
            videoLoadingSpinner.isVisible = false
            videoOffsetBox.isVisible = false
            // La carátula vuelve a verse siempre (en modo vídeo era lo único que se ocultaba del
            // todo, ver [startVideo]); lo que decide si además se ve la cola encima, semitransparente,
            // es queueWasVisible.
            cover.isVisible = true
            queueList.isVisible = queueWasVisible
            // Los mandos del iPod recuperan el play/pausa y la barra: en modo vídeo los llevaba el
            // propio reproductor de YouTube (ver [startVideo]). Al volver a contar btnPlayPauseCell
            // en el reparto de buttonRow, los otros cuatro recuperan solos su espacio original -sin
            // tocar su tamaño, solo cambia lo que los separa (ver el comentario de [startVideo]).
            btnPlayPauseCell.isVisible = true
            positionRow.isVisible = true
            refreshEndDivider()
            updateInfoBox(queueList, tvTitle, tvMeta, queueExpandHint)
            btnVideo.setImageResource(R.drawable.ic_video)
            // Vuelve a ser cuadrada, como fuera del modo vídeo.
            topBox.animateAspectRatio(1f)
        }
        exitVideoAction = exitVideo

        // Dueño del reproductor de YouTube: mientras dura el modo vídeo, sus propios mandos llevan
        // play/pausa/barra/subtítulos (ver [VideoScreenController.playerOptions]), no los del iPod
        // (escondidos, ver [startVideo]). Si el vídeo falla, se sale del modo vídeo solo y el audio
        // local se reanuda donde se congeló (ver [exitVideo]).
        val controller = VideoScreenController(
            view = youtubePlayer,
            onPlaybackError = { if (videoMode) exitVideo() },
            onLoadingChanged = { loading -> videoLoadingSpinner.isVisible = loading },
            onPositionTick = { positionMs -> if (videoMode) highlightLyricLine(positionMs) }
        )
        videoController = controller

        // Regla (+ cifra editable a su derecha) de desplazamiento del modo vídeo. Viven fuera de
        // startVideo/exitVideo porque solo hace falta engancharlas una vez; esas dos funciones solo
        // las muestran/ocultan y les ponen el valor de la canción (ver [showIpodOffset]).
        //
        // [updatingIpodOffsetUi] evita que sincronizar la regla y la cifra entre sí se confunda con
        // un cambio del usuario y entre en bucle; es el mismo patrón que
        // MetadataEditorDialogFragment.updatingOffsetUi, del que esta caja es una versión reducida
        // (sin guardado explícito: aquí no hay botón "Guardar", así que se aplica y se guarda solo).
        var updatingIpodOffsetUi = false

        /** Refleja [ms] en la regla y en la cifra a la vez, cuadrando la regla a su muesca de
         * [MetadataEditorDialogFragment.OFFSET_STEP_MS] más cercana. Calco de
         * MetadataEditorDialogFragment.showOffset. */
        fun showIpodOffset(ms: Int) {
            updatingIpodOffsetUi = true
            val notch = Math.round(ms / MetadataEditorDialogFragment.OFFSET_STEP_MS.toFloat())
            if (videoOffsetRuler.currentValue != notch) videoOffsetRuler.setValue(notch, notify = false)
            if (videoOffsetValue.text.toString() != ms.toString()) {
                videoOffsetValue.setText(ms.toString())
                videoOffsetValue.setSelection(videoOffsetValue.text.length)
            }
            updatingIpodOffsetUi = false
        }

        /** Lo escrito en la cifra, dentro del rango permitido; 0 si está vacío o a medio escribir.
         * Calco de MetadataEditorDialogFragment.clampedOffsetOrZero. */
        fun clampedIpodOffsetOrZero(): Int =
            videoOffsetValue.text.toString().toIntOrNull()
                ?.coerceIn(-MetadataEditorDialogFragment.OFFSET_MAX_MS, MetadataEditorDialogFragment.OFFSET_MAX_MS)
                ?: 0

        /** Aplica [offsetMs] al vídeo en directo y lo guarda en la canción (ver
         * LibraryRepository.setVideoOffsetMs), tanto si viene de soltar la regla como de confirmar
         * la cifra escrita a mano. */
        fun applyIpodOffset(offsetMs: Long) {
            controller.setOffset(offsetMs, playerViewModel.currentPositionMs())
            val song = playerViewModel.currentSong.value ?: return
            viewLifecycleOwner.lifecycleScope.launch {
                LibraryRepository.get(requireContext()).setVideoOffsetMs(song, offsetMs)
                playerViewModel.refreshSong(song.copy(videoOffsetMs = offsetMs))
            }
        }

        videoOffsetRuler.minValue = -MetadataEditorDialogFragment.OFFSET_MAX_MS / MetadataEditorDialogFragment.OFFSET_STEP_MS
        videoOffsetRuler.maxValue = MetadataEditorDialogFragment.OFFSET_MAX_MS / MetadataEditorDialogFragment.OFFSET_STEP_MS
        videoOffsetRuler.onValueChanged = { notch ->
            if (!updatingIpodOffsetUi) {
                val ms = notch * MetadataEditorDialogFragment.OFFSET_STEP_MS
                showIpodOffset(ms)
                // En caliente, en cada muesca arrastrada: se nota al instante en el vídeo (ver
                // VideoScreenController.setOffset), sin esperar a soltar el dedo ni al siguiente
                // tick de sync(). El guardado en Room, en cambio, espera a [onReleased].
                controller.setOffset(ms.toLong(), playerViewModel.currentPositionMs())
            }
        }
        videoOffsetRuler.onReleased = {
            // Solo se guarda al soltar (ver ValueRuler.onReleased): arrastrar no debe escribir en
            // Room en cada píxel, solo el valor definitivo.
            applyIpodOffset((videoOffsetRuler.currentValue * MetadataEditorDialogFragment.OFFSET_STEP_MS).toLong())
        }

        // La caja admite cualquier milisegundo exacto escrito a mano. Mientras se escribe, se
        // refleja en la regla (cuadrando a la muesca de 100 ms más cercana) Y se previsualiza en el
        // vídeo al instante, igual que arrastrar la regla (setValue va con notify=false para no
        // duplicar esa previsualización a través de onValueChanged). Lo que SÍ espera a confirmar
        // (ver más abajo) es el guardado en Room: aplicarlo ya en cada tecla es barato (un seekTo
        // más), pero escribir en la base de datos en cada pulsación sería tan ruidoso como guardar
        // en cada píxel arrastrado.
        videoOffsetValue.doAfterTextChanged { text ->
            if (updatingIpodOffsetUi) return@doAfterTextChanged
            val typed = text?.toString()?.toIntOrNull() ?: return@doAfterTextChanged
            updatingIpodOffsetUi = true
            val notch = Math.round(typed / MetadataEditorDialogFragment.OFFSET_STEP_MS.toFloat())
            if (videoOffsetRuler.currentValue != notch) videoOffsetRuler.setValue(notch, notify = false)
            updatingIpodOffsetUi = false
            val clamped = typed.coerceIn(-MetadataEditorDialogFragment.OFFSET_MAX_MS, MetadataEditorDialogFragment.OFFSET_MAX_MS)
            controller.setOffset(clamped.toLong(), playerViewModel.currentPositionMs())
        }
        // Al pulsar "hecho" la caja se cuadra dentro del rango (por si quedó a medio escribir un
        // "-" o se pasó del tope), se aplica de una vez y se cierra el teclado, igual que
        // MetadataEditorDialogFragment.setupOffsetControls.
        videoOffsetValue.setOnEditorActionListener { _, _, _ ->
            val clamped = clampedIpodOffsetOrZero()
            showIpodOffset(clamped)
            applyIpodOffset(clamped.toLong())
            val imm = requireContext().getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.hideSoftInputFromWindow(videoOffsetValue.windowToken, 0)
            videoOffsetValue.clearFocus()
            true
        }
        videoOffsetValue.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) {
                val clamped = clampedIpodOffsetOrZero()
                showIpodOffset(clamped)
                applyIpodOffset(clamped.toLong())
            }
        }

        /**
         * Muestra el videoclip arrancando justo donde va el audio local, y le pasa el sonido: el
         * audio local se congela AQUÍ (se pausa si estaba sonando) antes de cargar el vídeo, y no se
         * reanuda hasta salir del modo vídeo (ver [exitVideo]) -nunca suenan los dos a la vez, ver el
         * comentario de cabecera de la sección "Modo vídeo".
         */
        val startVideo = { videoId: String, song: Song ->
            videoMode = true
            videoSongId = song.id
            // Se recuerda si se estaba viendo la cola para devolver la pantalla a como estaba.
            queueWasVisible = queueList.isVisible
            cover.isVisible = false
            queueList.isVisible = false
            updateInfoBox(queueList, tvTitle, tvMeta, queueExpandHint)

            youtubePlayer.isVisible = true
            videoContainer.isVisible = true
            videoOffsetBox.isVisible = true
            showIpodOffset(song.videoOffsetMs.toInt())

            btnVideo.setImageResource(R.drawable.ic_music_note)
            // La pantalla del iPod pasa de cuadrada a 16:9 para no dejar bandas vacías arriba y
            // abajo del videoclip.
            topBox.animateAspectRatio(VIDEO_ASPECT_RATIO)

            // Se congela el audio local ANTES de leer su posición/estado para el vídeo: así ambos
            // arrancan del mismo punto exacto, y no hay ni un instante con los dos sonando a la vez.
            val wasPlaying = playerViewModel.isPlaying.value
            if (wasPlaying) playerViewModel.togglePlayPause()
            // Los mandos propios del iPod se esconden: mientras dure el modo vídeo, play/pausa y la
            // barra los lleva el reproductor de YouTube (controles reales, ver
            // VideoScreenController.playerOptions). btnPlayPauseCell se oculta entero (no solo el
            // botón), y no solo el botón, para que buttonRow reparta su ancho entre las 4 celdas
            // restantes: los otros cuatro botones mantienen su tamaño (52dp) y lo que cambia es la
            // separación entre ellos, que crece igual que la propia celda.
            btnPlayPauseCell.isVisible = false
            positionRow.isVisible = false

            controller.setAudible(true)
            controller.load(
                videoId,
                { playerViewModel.currentPositionMs() },
                { wasPlaying },
                song.videoOffsetMs
            )
            appliedVideoOffsetMs = song.videoOffsetMs
        }

        // --- Cableado del modo NORMAL (se sobrescribe si entramos en navegación) ---
        val setupNormalControls = {
            // El botón de las 3 rayas muestra/oculta la cola por encima de la carátula (que se ve
            // siempre, incluso con la cola encima: ver el velo semitransparente de queueList en el
            // XML). Se comporta exactamente igual en modo vídeo: ahí muestra/oculta la misma cola,
            // ahora por encima del videoclip (ver el orden de queueList y videoContainer en el XML).
            btnMenu.setImageResource(R.drawable.ic_menu)
            btnMenu.setOnClickListener {
                // Con selección activa este mismo botón abre el menú de la selección en vez de
                // mostrar/ocultar la cola (ver el `launch` de queueSelectedIds más abajo, que le
                // cambia el icono a los 3 puntos mientras dure).
                if (playerViewModel.queueSelectedIds.value.isNotEmpty()) {
                    showQueueSelectionMenu(it)
                } else {
                    queueList.isVisible = !queueList.isVisible
                    refreshEndDivider()
                    updateInfoBox(queueList, tvTitle, tvMeta, queueExpandHint)
                }
            }
            btnPrev.setOnClickListener { playerViewModel.skipToPrevious() }
            btnNext.setOnClickListener { playerViewModel.skipToNext() }
            // El play/pausa siempre gobierna el audio local, esté o no visible el vídeo. Sin nada
            // en reproducción (arranque en limpio) lleva el icono de aleatorio (ver el collect de
            // currentSong+isPlaying más abajo) y arranca una canción al azar de la biblioteca que
            // no esté en la lista gris; a partir de ahí vuelve a comportarse como play/pausa normal.
            btnPlayPause.setOnClickListener {
                if (playerViewModel.currentSong.value == null) {
                    playerViewModel.playRandomFromLibrary()
                } else {
                    playerViewModel.togglePlayPause()
                }
            }
        }
        setupNormalControls()

        // Botón "Ver más/Ver menos": encoge topBox (carátula, cola o vídeo, lo que se esté viendo)
        // SOLO en el eje vertical hasta convertirlo en una línea horizontal y ocultarlo del todo
        // (misma animación corta que el cambio entre modo carátula y modo vídeo, ver
        // SquareFrameLayout.animateAspectRatio), cediéndole su hueco a lyricsBox — que ya lo
        // absorbe solo, por tener layout_weight=1 en el mismo LinearLayout vertical que topBox. Al
        // volver, la proporción objetivo es la que le toque a lo que topBox esté mostrando AHORA
        // (cuadrada en modo carátula/cola, 16:9 en modo vídeo): así encaja también si el modo vídeo
        // se ha alternado mientras la letra estaba desplegada.
        // DESACTIVADO por ahora (por si vuelve), junto con el botón en dialog_ipod.xml.
        /*
        var lyricsExpanded = false
        var lyricsExpandAnimating = false
        btnExpandLyrics.setOnClickListener {
            if (lyricsExpandAnimating) return@setOnClickListener
            lyricsExpandAnimating = true
            lyricsExpanded = !lyricsExpanded
            btnExpandLyrics.setText(
                if (lyricsExpanded) R.string.ipod_lyrics_collapse else R.string.ipod_lyrics_expand
            )
            if (lyricsExpanded) {
                topBox.animateAspectRatio(0f) {
                    topBox.isVisible = false
                    lyricsExpandAnimating = false
                }
            } else {
                topBox.isVisible = true
                topBox.animateAspectRatio(if (videoMode) VIDEO_ASPECT_RATIO else 1f) {
                    lyricsExpandAnimating = false
                }
            }
        }
        */

        // Botón "?": traduce la letra visible al idioma del sistema con LyricsTranslator (Lingva
        // Translate, sin clave ni cuenta de por medio), en el mismo orden que lyricsBox (así una
        // letra sincronizada sigue resaltando la fila correcta). Un segundo toque, ya traducida,
        // vuelve a la letra original sin llamar de nuevo al traductor.
        btnTranslateLyrics.setOnClickListener {
            if (translatingLyrics) return@setOnClickListener
            val song = playerViewModel.currentSong.value ?: return@setOnClickListener
            if (lyricsTranslated) {
                paintOriginalLyrics(song)
                lyricsTranslated = false
                return@setOnClickListener
            }
            val originalLines =
                if (lyricLines.isNotEmpty()) lyricLines.map { it.text }
                else listOfNotNull(song.lyrics?.takeIf { it.isNotBlank() })
            if (originalLines.isEmpty()) return@setOnClickListener

            translatingLyrics = true
            // isEnabled a secas no se nota a la vista (el fondo/texto del botón no tienen un estado
            // "deshabilitado" propio, solo pierde el ripple): la petición puede tardar un momento,
            // así que sin más pista un toque que SÍ ha hecho algo se ve igual que uno que no ha
            // hecho nada. El aviso y la atenuación cubren esa espera.
            btnTranslateLyrics.isEnabled = false
            btnTranslateLyrics.alpha = 0.4f
            val timesMs = lyricLines.takeIf { it.isNotEmpty() }?.map { it.timeMs }
            viewLifecycleOwner.lifecycleScope.launch {
                // Con la traducción ya guardada en UltiMusic/translations (LyricsCache) no hay
                // petición ni aviso: es instantáneo.
                val translated = LyricsCache.getOrCompute(
                    requireContext(), song, LyricsCache.Kind.TRANSLATION, java.util.Locale.getDefault().language,
                    originalLines, timesMs,
                    onMiss = {
                        Toast.makeText(requireContext(), R.string.ipod_translate_lyrics_working, Toast.LENGTH_SHORT).show()
                    }
                ) { LyricsTranslator.translate(originalLines) }
                translatingLyrics = false
                btnTranslateLyrics.isEnabled = true
                btnTranslateLyrics.alpha = 1f
                // Si la canción ha cambiado mientras se traducía (o el usuario ya volvió a la
                // original a mano), la traducción que llega tarde se descarta: pintarla ahora
                // pisaría la letra de otra canción, o una que ya no toca mostrar.
                if (playerViewModel.currentSong.value?.id != song.id || lyricsTranslated) return@launch
                translated.onSuccess {
                    lyricsAdapter.submit(it, synced = lyricLines.isNotEmpty())
                    lyricsTranslated = true
                    lyricsRomanized = false
                }.onFailure { error ->
                    Toast.makeText(
                        requireContext(),
                        requireContext().errorWithReason(R.string.ipod_translate_lyrics_failed, error),
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }

        // Arrastrar/tocar la barra mueve la reproducción; mientras se toca, mostramos el tiempo
        // destino en tvPosition y evitamos que la actualización periódica pise la posición. Esto
        // controla lo que suena de verdad, así que funciona igual en modo navegación: mientras se
        // elige canción de una lista, la barra sigue perteneciendo a la reproducción real.
        var userSeeking = false
        progressBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, prog: Int, fromUser: Boolean) {
                if (fromUser) {
                    val dur = playerViewModel.currentSong.value?.duration ?: 0L
                    tvPosition.text = TimeFormat.mmss(dur * prog / 1000)
                }
            }
            override fun onStartTrackingTouch(sb: SeekBar) { userSeeking = true }
            override fun onStopTrackingTouch(sb: SeekBar) {
                userSeeking = false
                val fraction = sb.progress / 1000f
                playerViewModel.seekToFraction(fraction)
                if (videoMode) {
                    val dur = playerViewModel.currentSong.value?.duration ?: 0L
                    // Salto inmediato: no esperamos al siguiente tick de sincronización.
                    controller.seekTo((dur * fraction).toLong())
                }
            }
        })

        btnVideo.setOnClickListener {
            if (videoMode) {
                exitVideo()
                return@setOnClickListener
            }
            val song = playerViewModel.currentSong.value
            if (song == null) {
                Toast.makeText(requireContext(), R.string.video_no_song, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            // Lo elegido en esta sesión manda sobre lo que traiga la canción (ver [pickedVideoIds]).
            val videoId = pickedVideoIds[song.id] ?: YouTubeUrl.videoId(song.videoUrl)
            if (videoId != null) {
                startVideo(videoId, song)
                return@setOnClickListener
            }
            if (song.videoUrl.isNullOrBlank()) {
                // Todavía no tiene vídeo: que lo elija el usuario. Al volver del buscador se guarda
                // y ya no se vuelve a preguntar nunca más por esta canción.
                VideoPickerDialogFragment.newInstance(searchQuery(song))
                    .show(childFragmentManager, TAG_VIDEO_PICKER)
                return@setOnClickListener
            }
            // Tiene algo escrito, pero no es un enlace de YouTube reconocible.
            Toast.makeText(requireContext(), R.string.video_bad_url, Toast.LENGTH_LONG).show()
        }

        // El buscador devuelve el vídeo elegido por aquí (ver [VideoPickerDialogFragment]).
        childFragmentManager.setFragmentResultListener(
            VideoPickerDialogFragment.RESULT_KEY,
            viewLifecycleOwner
        ) { _, bundle ->
            val videoId = bundle.getString(VideoPickerDialogFragment.RESULT_VIDEO_ID)
            val song = playerViewModel.currentSong.value
            if (videoId != null && song != null) {
                pickedVideoIds[song.id] = videoId
                // Se guarda en la canción; como Room es reactivo, el editor de metadatos y todo lo
                // demás ven el enlace nuevo al instante.
                viewLifecycleOwner.lifecycleScope.launch {
                    val videoUrl = YouTubeUrl.watchUrl(videoId)
                    val thumbnailName = LibraryRepository.get(requireContext()).setVideoUrl(song, videoUrl)
                    playerViewModel.refreshSong(
                        song.copy(videoUrl = videoUrl, videoThumbnailName = thumbnailName)
                    )
                }
                Toast.makeText(
                    requireContext(),
                    TextUtils.expandTemplate(resources.getText(R.string.video_picker_saved), song.title),
                    Toast.LENGTH_SHORT
                ).show()
                startVideo(videoId, song)
            }
        }

        // El buscador de letras devuelve el texto elegido por aquí (ver btnEditLyrics más arriba). Se guarda directo en Room, sin formulario abierto de por medio, igual que el
        // enlace del vídeo: al reemitir, currentSong llega ya con la letra nueva y el collect de
        // más abajo la pinta sola.
        childFragmentManager.setFragmentResultListener(
            LyricsSuggestionsDialogFragment.RESULT_KEY,
            viewLifecycleOwner
        ) { _, bundle ->
            val lyrics = bundle.getString(LyricsSuggestionsDialogFragment.RESULT_LYRICS)
            val song = playerViewModel.currentSong.value
            if (lyrics != null && song != null) {
                viewLifecycleOwner.lifecycleScope.launch {
                    LibraryRepository.get(requireContext()).setLyrics(song, lyrics)
                    playerViewModel.refreshSong(song.copy(lyrics = lyrics))
                }
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                // Ajustes > Mantener pantalla encendida en el UltiMusicPod. keepScreenOn de la vista
                // (y no un flag de ventana) se apaga solo en cuanto el iPod deja de verse.
                launch {
                    com.untar.ultimusic.data.KeepScreenOnPreferences.enabled.collect { requireView().keepScreenOn = it }
                }
                launch {
                    // El título, la carátula y el resto de info reflejan siempre lo que suena de
                    // verdad, esté o no la ventana en modo navegación de una lista: nunca se debe
                    // fingir que no suena nada si en realidad sí suena algo (aunque sea de otro origen).
                    //
                    // Se combina con coverRevision (ver su comentario en PlaybackService) para que
                    // editar la carátula de la canción que suena la recargue aquí también, aunque el
                    // nombre de archivo se reutilice y currentSong no cambie "de verdad".
                    combine(playerViewModel.currentSong, playerViewModel.coverRevision) { song, _ -> song }
                        .collect { song ->
                        // El vídeo pertenece a UNA canción: si ha cambiado (flechas, fin de la
                        // canción, salto en la cola...), se sale solo del modo vídeo y el sonido
                        // vuelve al archivo local, que es el que sabe seguir la cola. El vídeo de la
                        // siguiente canción puede no estar ni elegido todavía.
                        if (videoMode && song?.id != videoSongId) exitVideo()
                        // El editor de metadatos guarda el nuevo desplazamiento en Room y, si esta es
                        // la canción que suena, PlayerViewModel.refreshSong reemite currentSong con él
                        // ya puesto (ver MetadataEditorDialogFragment). Si el vídeo de esa canción está
                        // en pantalla, se reposiciona al instante con el offset nuevo, en vez de esperar
                        // a salir y volver a entrar en modo vídeo. La comparación con
                        // [appliedVideoOffsetMs] evita reposicionar (con el saltito que eso da) en cada
                        // guardado que no toque el offset, p. ej. al editar solo la letra. La misma
                        // rama recoloca la regla y la cifra propias del iPod (ver [showIpodOffset]
                        // más arriba): así se refleja tanto un cambio hecho en el editor de
                        // metadatos como el que acaban de guardar ellas mismas al soltar/confirmar.
                        if (videoMode && song != null && song.id == videoSongId &&
                            song.videoOffsetMs != appliedVideoOffsetMs
                        ) {
                            appliedVideoOffsetMs = song.videoOffsetMs
                            videoController?.setOffset(song.videoOffsetMs, playerViewModel.currentPositionMs())
                            showIpodOffset(song.videoOffsetMs.toInt())
                        }
                        if (song != null) {
                            cover.load(CoverArt.cover(requireContext(), song), loader) {
                                error(R.drawable.cover_placeholder)
                            }
                        } else {
                            cover.setImageResource(R.drawable.cover_placeholder)
                        }
                        updateInfoBox(queueList, tvTitle, tvMeta, queueExpandHint)
                        // La letra es la que el usuario haya escrito o elegido en el editor de
                        // metadatos. Si tiene marcas de tiempo LRC (una sugerencia sincronizada de
                        // lrclib.net, ver LrcParser) se pinta línea a línea, resaltando la que toca
                        // cantar ahora (lo hace el collect de progress, más abajo); si no, una única
                        // fila con el texto entero, o nada si no hay ninguna. Al
                        // cambiar de canción se vuelve SIEMPRE a la letra original, nunca se arrastra
                        // una traducción de la canción anterior (ver el botón "あ" más abajo).
                        paintOriginalLyrics(song)
                        lyricsTranslated = false
                        lyricsRomanized = false
                        romanizingLyrics = false
                        btnRomanizeLyrics.isEnabled = true
                        btnRomanizeLyrics.alpha = 1f
                        updateRomanizeButtonVisibility(song)
                        // Por si venía de otra canción con una traducción todavía en marcha: el
                        // botón de ESTA canción tiene que nacer siempre habilitado.
                        translatingLyrics = false
                        btnTranslateLyrics.isEnabled = true
                        btnTranslateLyrics.alpha = 1f
                        updateTranslateButtonVisibility(song)
                        // Sin nada en reproducción no hay nada que arrastrar: se deshabilita la barra.
                        progressBar.isEnabled = song != null
                    }
                }
                launch {
                    // El botón siempre refleja el audio local, esté o no visible el vídeo. Sin
                    // canción, muestra el icono de aleatorio en vez de play (ver su listener en
                    // [setupNormalControls]).
                    combine(playerViewModel.currentSong, playerViewModel.isPlaying) { song, isPlaying ->
                        song to isPlaying
                    }.collect { (song, isPlaying) ->
                        btnPlayPause.setImageResource(
                            when {
                                song == null -> R.drawable.ic_shuffle
                                isPlaying -> R.drawable.ic_pause
                                else -> R.drawable.ic_play
                            }
                        )
                    }
                }
                launch {
                    playerViewModel.progress.collect { p ->
                        // durationMs es 0 hasta que ExoPlayer prepara; caemos en song.duration.
                        val total = if (p.durationMs > 0) p.durationMs
                        else playerViewModel.currentSong.value?.duration ?: 0L
                        tvDuration.text = TimeFormat.mmss(total)
                        if (!userSeeking) {
                            tvPosition.text = TimeFormat.mmss(p.positionMs)
                            progressBar.progress =
                                if (p.durationMs > 0) ((p.positionMs * 1000) / p.durationMs).toInt()
                                else 0
                        }
                        // Letra sincronizada: qué línea toca cantar ahora. Mientras dura el modo
                        // vídeo esto no avanza (el audio local está pausado, ver [videoMode] más
                        // arriba); es [controller]'s `onPositionTick` quien la sigue resaltando
                        // entonces con la posición real del vídeo (ver highlightLyricLine).
                        highlightLyricLine(p.positionMs)
                    }
                }
                launch {
                    // Todo lo que en el XML es amarillo (contornos del cuerpo, de la pantalla, del
                    // recuadro de información y de la rueda, más los cuatro botones y la barra de
                    // progreso) pasa a llevar el color de la carátula que suena.
                    playerViewModel.accentColor.collect { accent ->
                        tintIPod(view, accent)
                        lyricsAdapter.setAccent(accent)
                        lyricsSearchProgress.indeterminateTintList = ColorStateList.valueOf(accent)
                    }
                }
                launch {
                    // Spinner mientras se busca la letra de la canción que suena, y lápiz siempre
                    // que suene algo (ver btnEditLyrics más arriba).
                    combine(playerViewModel.currentSong, LyricsAutoFetcher.searching) { song, searching ->
                        song to (song != null && song.lyrics.isNullOrBlank() && song.id in searching)
                    }.collect { (song, isSearching) ->
                        lyricsSearchProgress.isVisible = isSearching
                        btnEditLyrics.isVisible = song != null && !isSearching
                    }
                }
                launch {
                    // La vista de cola muestra la cola tal cual está: historial ya reproducido,
                    // actual y lo encolado a mano. coverRevision entra por lo mismo que en el
                    // collect de currentSong de más arriba: sin ella, editar la carátula de una
                    // canción de la cola no se reflejaría aquí si el nombre de archivo se reutiliza.
                    combine(
                        playerViewModel.queue,
                        playerViewModel.currentIndex,
                        playerViewModel.coverRevision
                    ) { q, i, _ -> q to i }
                        .collect { (queue, index) ->
                            queueAdapter.submit(queue, index)
                            // El resumen de la caja de info ("Quedan N canciones" + duración) cuenta
                            // lo que hay en la cola, así que hay que rehacerlo también cuando cambia
                            // la cola sin cambiar la canción: encolar algo a mano con la cola a la
                            // vista, por ejemplo.
                            updateInfoBox(queueList, tvTitle, tvMeta, queueExpandHint)
                            // Centrar la fila actual (la altura ya está disponible en post{}).
                            queueList.post {
                                queueLayoutManager.scrollToPositionWithOffset(
                                    index, queueList.height / 2
                                )
                                refreshEndDivider()
                            }
                        }
                }
                // Selección múltiple por pulsación larga en la cola (ver IPodQueueAdapter/
                // PlayerViewModel.queueSelectedIds): mientras dure, btnMenu cambia del icono de las 3
                // rayas al de los 3 puntos (ver su listener más arriba, que abre showQueueSelectionMenu
                // en vez de mostrar/ocultar la cola) e infoBox enseña la cuenta (ver updateInfoBox).
                // Si la cola de un artista/género/etiqueta pasa a poder o no seguir creciendo (p. ej. al
                // cambiar su aleatorio estando en la última), el aviso del final tiene que cambiar.
                launch {
                    playerViewModel.canGrow.collect { updateInfoBox(queueList, tvTitle, tvMeta, queueExpandHint) }
                }
                // Y lo mismo con el botón de repetir del mini-reproductor (ver queueEndText).
                launch {
                    playerViewModel.repeatMode.collect { updateInfoBox(queueList, tvTitle, tvMeta, queueExpandHint) }
                }
                launch {
                    playerViewModel.queueSelectedIds.collect { ids ->
                        queueAdapter.setSelection(ids)
                        btnMenu.setImageResource(if (ids.isNotEmpty()) R.drawable.ic_more_vert else R.drawable.ic_menu)
                        updateInfoBox(queueList, tvTitle, tvMeta, queueExpandHint)
                    }
                }
            }
        }

    }

    /**
     * Engancha a [queueList] un arrastre solo vertical, iniciado desde el manejador de cada fila (no
     * por pulsación larga): [onMove] mueve en memoria mientras se arrastra, y [onDropped] persiste el
     * orden final al soltar.
     *
     * Desengancha primero cualquier [itemTouchHelper] anterior, por si esta ventana ya llevaba uno
     * enganchado de una llamada previa.
     */
    private fun attachReorderTouchHelper(
        queueList: RecyclerView,
        onMove: (from: Int, to: Int) -> Unit,
        onDropped: () -> Unit
    ) {
        itemTouchHelper?.attachToRecyclerView(null)
        val callback = object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0
        ) {
            override fun isLongPressDragEnabled() = false
            override fun onMove(
                rv: RecyclerView,
                vh: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean {
                onMove(vh.bindingAdapterPosition, target.bindingAdapterPosition)
                return true
            }
            override fun onSwiped(vh: RecyclerView.ViewHolder, direction: Int) {}
            override fun clearView(rv: RecyclerView, vh: RecyclerView.ViewHolder) {
                super.clearView(rv, vh)
                onDropped()
            }
        }
        itemTouchHelper = ItemTouchHelper(callback).also { it.attachToRecyclerView(queueList) }
    }

    /**
     * Aplica el color [accent] a los botones, la barra de progreso, los contornos del iPod (cuerpo,
     * pantalla, recuadro de info, fila de botones, círculos de cada botón y recuadro de la letra),
     * el relleno del cuerpo, y el icono de altavoz de la fila "sonando ahora" de la cola.
     *
     * Es el sitio donde se ve mejor la regla de los dos amarillos (ver [AccentTint]): todo lo que en
     * el XML era `um_gold` lleva el acento tal cual, y lo que era `um_gold_dark` lo lleva
     * atenuado ([DynamicColor.dark]).
     */
    private fun tintIPod(view: View, accent: Int) {
        AccentTint.icons(
            view, accent,
            R.id.btnMenu, R.id.btnPrev, R.id.btnNext, R.id.btnPlayPauseBig, R.id.btnSongMenu
        )
        view.findViewById<SeekBar>(R.id.ipodProgress).progressTintList =
            ColorStateList.valueOf(accent)
        // ValueRuler no es un GradientDrawable de fondo (ver AccentTint.stroke): su color propio se
        // fija directo, igual que offsetRuler en el editor de metadatos.
        view.findViewById<ValueRuler>(R.id.ipodOffsetRuler).accentColor = accent

        // Los contornos del iPod son un degradado (ver strokeStart/strokeEnd), no un color liso:
        // un `<stroke>` de XML no admite degradado, así que estos fondos son GradientStrokeDrawable
        // (ver su doc) y se crean aquí la primera vez; las siguientes (cada paso del fundido de
        // acento) solo se actualizan los colores. El relleno y la geometría replican los
        // drawable/ipod_*.xml, que quedan como fondo inicial hasta este primer paso.
        //
        // El cuerpo es el único sitio de la app pintado con `@color/um_gold_dark`, así que es el
        // único que lleva el acento atenuado (relleno = DynamicColor.dark(accent)).
        val ctx = requireContext()
        val density = resources.displayMetrics.density
        val surface = ctx.getColor(R.color.um_surface_variant)
        // Oscuro: claro arriba -> acento abajo. Claro: al revés, acento arriba -> oscuro abajo (en el
        // tema claro DynamicColor.light ya devuelve el tono oscuro, ver DynamicColor.themed).
        val tone = DynamicColor.light(accent)
        val isLight = ThemePreferences.isLight()
        val strokeStart = if (isLight) accent else tone
        val strokeEnd = if (isLight) tone else accent
        val ring = R.dimen.ipod_stroke_button_ring
        val box = R.dimen.ipod_stroke_info_box
        // id, grosor, ovalado, radio (dp) y relleno
        class StrokeSpec(val id: Int, val width: Int, val oval: Boolean, val radiusDp: Float, val fill: Int)

        // Aquí es donde se define qué tendrá el gradiente. Si no está aquí, no lo tiene.
        val specs = listOf(
            StrokeSpec(R.id.ipodBody, R.dimen.ipod_stroke_body, false, 28f, DynamicColor.dark(accent)),
            StrokeSpec(R.id.topBox, R.dimen.ipod_stroke_display, false, 12f, ctx.getColor(R.color.um_cover_placeholder)),
            StrokeSpec(R.id.infoBox, box, false, 10f, surface),
            StrokeSpec(R.id.lyricsBox, box, false, 10f, surface),
            StrokeSpec(R.id.buttonRow, box, false, 100f, surface),
            StrokeSpec(R.id.videoOffsetBox, box, false, 10f, surface),
            StrokeSpec(R.id.btnMenu, ring, true, 0f, surface),
            StrokeSpec(R.id.btnPrev, ring, true, 0f, surface),
            StrokeSpec(R.id.btnPlayPauseBig, ring, true, 0f, surface),
            StrokeSpec(R.id.btnSongMenu, ring, true, 0f, surface),
            StrokeSpec(R.id.btnNext, ring, true, 0f, surface)
        )
        for (spec in specs) {
            val target = view.findViewById<View>(spec.id) ?: continue
            val existing = target.background as? GradientStrokeDrawable
            if (existing != null) {
                existing.fillColor = spec.fill
                existing.setStrokeColors(strokeStart, strokeEnd)
            } else {
                target.background = GradientStrokeDrawable(
                    oval = spec.oval,
                    cornerRadiusPx = spec.radiusDp * density,
                    strokeWidthPx = resources.getDimension(spec.width),
                    fillColor = spec.fill,
                    strokeStart = strokeStart,
                    strokeEnd = strokeEnd
                )
            }
        }

        // El icono de altavoz de la fila "sonando ahora" también sigue el acento.
        // Solo al terminar el fundido (accent == destino): setAccent hace notifyDataSetChanged y
        // repetirlo en cada paso de los 0,3 s reconstruiría toda la cola decenas de veces.
        if (accent == playerViewModel.accentTarget.value) {
            (view.findViewById<RecyclerView>(R.id.queueList).adapter as? IPodQueueAdapter)?.setAccent(accent)
        }
    }

    /**
     * Qué decir en [R.id.tvMeta] mientras se ve la cola en vez de la carátula (ver [updateInfoBox]):
     * una cola suelta o una lista admiten seguir añadiendo canciones a mano, así que invitan a
     * hacerlo; el resto (género, álbum, artista, o una colección sin tipo conocido) son fijas y
     * solo avisan de que se han acabado.
     */
    private fun queueEndText(): String {
        if (playerViewModel.queue.value.isEmpty()) return getString(R.string.queue_empty)
        if (playerViewModel.isLooseQueue.value) return getString(R.string.queue_hint_loose)
        // Artista/género/etiqueta con canciones aún por sonar: la siguiente se elige al acabar esta.
        if (playerViewModel.canGrow.value) return getString(R.string.queue_expand_hint)
        when (playerViewModel.repeatMode.value) {
            RepeatMode.ONE -> return getString(R.string.queue_repeat_one_hint)
            RepeatMode.ALL -> return getString(R.string.queue_repeat_all_hint)
            RepeatMode.OFF -> Unit
        }
        return if (playerViewModel.currentCollectionKind.value == CollectionKind.LISTA) {
            getString(R.string.queue_hint_playlist)
        } else {
            getString(R.string.queue_end)
        }
    }

    /** Construye la línea "Artista | Álbum | Año" omitiendo el año si no existe. */
    private fun metaLine(song: Song): String =
        joinNonBlank(song.artistDisplay(requireContext()), song.albumDisplay(), song.year?.toString())

    /**
     * Actualiza [R.id.infoBox] según si se ve la cola/lista o la carátula.
     *
     * En modo cola/lista la caja resume lo que QUEDA por sonar: [tvTitle] lleva "Quedan N canciones"
     * (sin contar la actual, que ya está sonando) y [tvMeta], debajo, lo que duran todas ellas
     * juntas. Cuando no queda ninguna —la actual es la última— no hay nada que resumir, así que
     * [tvTitle] se oculta del todo (`GONE`, no solo vacío) para que [tvMeta] suba y ocupe su sitio
     * con el aviso de la cola ([queueEndText]).
     *
     * En modo carátula, [tvTitle] vuelve a verse con el título de la canción y [tvMeta] baja a su
     * papel normal de subtítulo. Sin canción (app recién abierta en frío, antes de elegir nada) no
     * hay título ni subtítulo que mostrar, así que se trata igual que la cola vacía: [tvTitle] se
     * oculta y [tvMeta] lleva el aviso, ocupando toda la caja.
     *
     * De paso actualiza [queueExpandHint], el aviso DENTRO del propio contenedor de la cola (debajo
     * de la fila que suena, ver dialog_ipod.xml): solo cuando la canción actual es la ÚNICA que hay
     * en la cola (recién tocada desde Canciones o desde un género, antes de que
     * [continueWithRandomSong][com.untar.ultimusic.playback.PlaybackService.continueWithRandomSong]
     * la haya alargado con la primera canción de más). Es un aviso aparte de [queueEndText]: ese vive
     * siempre en infoBox (incluida una cola suelta ya alargada, sin nada manual por delante);
     * este solo aparece una vez, al principio.
     */
    private fun updateInfoBox(
        queueList: RecyclerView,
        tvTitle: TextView,
        tvMeta: TextView,
        queueExpandHint: TextView
    ) {
        // Selección múltiple activa en la cola (ver PlayerViewModel.queueSelectedIds y el `launch`
        // que la colecta más abajo): infoBox se pisa con la cuenta de seleccionadas, igual que la
        // barra principal cambia su texto por "N seleccionadas" (ver MainActivity.setupToolbar).
        val selectedIds = playerViewModel.queueSelectedIds.value
        if (queueList.isVisible && selectedIds.isNotEmpty()) {
            tvTitle.isVisible = false
            tvMeta.text = resources.getQuantityString(
                R.plurals.song_selection_count, selectedIds.size, selectedIds.size
            )
            queueExpandHint.isVisible = false
            return
        }
        val song = playerViewModel.currentSong.value
        if (queueList.isVisible) {
            // drop() ya devuelve vacío si la actual es la última (o si no hay cola).
            val remaining = playerViewModel.queue.value
                .drop(playerViewModel.currentIndex.value + 1)
            if (remaining.isEmpty()) {
                tvTitle.isVisible = false
                tvMeta.text = queueEndText()
            } else {
                tvTitle.isVisible = true
                tvTitle.text = resources.getQuantityString(
                    R.plurals.queue_remaining, remaining.size, remaining.size
                )
                tvMeta.text = TimeFormat.hhmmss(remaining.sumOf { it.duration })
            }
        } else if (song != null) {
            tvTitle.isVisible = true
            tvTitle.text = song.title
            tvMeta.text = metaLine(song)
        } else {
            tvTitle.isVisible = false
            tvMeta.text = getString(R.string.ipod_nothing_playing)
        }

        val showExpandHint = queueList.isVisible &&
            (playerViewModel.isLooseQueue.value || playerViewModel.canGrow.value) &&
            playerViewModel.queue.value.size <= 1
        queueExpandHint.isVisible = showExpandHint
        if (showExpandHint) queueExpandHint.text = getString(R.string.queue_expand_hint)
    }

    /**
     * Texto con el que se abre el buscador de YouTube: "Título Artista". No se mete el álbum ni el
     * año porque estrechan la búsqueda más de la cuenta y muchos videoclips no los llevan en su
     * título. Si la canción es un remix, se busca por su propio título, no por el original: el
     * videoclip que se quiere ver es el del remix.
     */
    private fun searchQuery(song: Song): String {
        val artist = song.artists.firstOrNull()?.name
            ?.takeIf { it != unknownArtist(requireContext()) }
        return listOfNotNull(song.title, artist).joinToString(" ")
    }

    /**
     * Menú de 3 puntos de [song] (ver [R.id.btnSongMenu]): idéntico al de cada fila de la pestaña
     * Canciones (mismo [R.menu.menu_song_item]), salvo que aquí la canción no es la de una fila
     * pulsada sino la que suena de verdad. "Añadir a la cola" no reordena nada: [song] ya está
     * sonando, así que solo repite el mismo comportamiento que en Canciones (útil para volver a
     * encolarla más adelante en la cola sin buscarla).
     */
    private fun showGoToMenu(anchor: View, song: Song) {
        if (song.album == null && song.artists.isEmpty()) return
        PopupMenu(anchor.context, anchor).apply {
            menuInflater.inflate(R.menu.menu_go_to, menu)
            menu.findItem(R.id.action_go_to_album)?.isVisible = song.album != null
            menu.findItem(R.id.action_go_to_artist)?.isVisible = song.artists.isNotEmpty()
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    R.id.action_go_to_album -> {
                        song.album?.let { DetailDialogFragment.showAlbum(requireActivity(), it.id) }
                        true
                    }
                    R.id.action_go_to_artist -> {
                        song.artists.firstOrNull()?.let {
                            DetailDialogFragment.showArtist(requireActivity(), it.id)
                        }
                        true
                    }
                    else -> false
                }
            }
            show()
        }
    }

    private fun showSongMenu(anchor: View, song: Song) {
        PopupMenu(anchor.context, anchor).apply {
            menuInflater.inflate(R.menu.menu_song_item, menu)
            // Solo tiene sentido "ir a" lo que la canción de verdad tenga.
            menu.findItem(R.id.action_go_to_album)?.isVisible = song.album != null
            menu.findItem(R.id.action_go_to_artist)?.isVisible = song.artists.isNotEmpty()
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    R.id.action_add_to_queue -> { playerViewModel.addToQueue(song); true }
                    R.id.action_add_to_playlist -> { showAddToPlaylist(song); true }
                    R.id.action_go_to_album -> {
                        song.album?.let { DetailDialogFragment.showAlbum(requireActivity(), it.id) }
                        true
                    }
                    R.id.action_go_to_artist -> {
                        song.artists.firstOrNull()?.let {
                            DetailDialogFragment.showArtist(requireActivity(), it.id)
                        }
                        true
                    }
                    R.id.action_edit_metadata -> {
                        if (childFragmentManager.findFragmentByTag(TAG_METADATA_EDITOR) == null) {
                            MetadataEditorDialogFragment.newInstance(song.id)
                                .show(childFragmentManager, TAG_METADATA_EDITOR)
                        }
                        true
                    }
                    R.id.action_edit_tags -> {
                        if (childFragmentManager.findFragmentByTag(SongTagsDialogFragment.TAG) == null) {
                            SongTagsDialogFragment.newInstance(song.id)
                                .show(childFragmentManager, SongTagsDialogFragment.TAG)
                        }
                        true
                    }
                    R.id.action_share_song -> { com.untar.ultimusic.util.ShareSong.share(requireContext(), song); true }
                    R.id.action_delete_song -> { showDeleteSongDialog(song); true }
                    else -> false
                }
            }
            show()
        }
    }

    /** Igual que `SongsFragment.showAddToPlaylist`. */
    private fun showAddToPlaylist(song: Song) {
        if (childFragmentManager.findFragmentByTag(AddToPlaylistDialogFragment.TAG) != null) return
        viewLifecycleOwner.lifecycleScope.launch {
            val filename = File(song.filePath).name
            val repo = PlaylistRepository.get()
            val names = repo.listPlaylistNames()
            val contained = repo.playlistsContainingAll(listOf(filename))
            val checked = BooleanArray(names.size) { names[it] in contained }
            AddToPlaylistDialogFragment.newInstance(listOf(filename), names, checked)
                .show(childFragmentManager, AddToPlaylistDialogFragment.TAG)
        }
    }

    /**
     * Confirmación antes de borrar de verdad el archivo del dispositivo. Igual que
     * `SongsFragment.showDeleteDialog`, pero sin `SongsViewModel` (esta ventana no tiene uno propio):
     * borra directamente con [LibraryRepository] y olvida la canción de todas las listas.
     */
    private fun showDeleteSongDialog(song: Song) {
        val dialog = AlertDialog.Builder(requireContext())
            .setTitle(R.string.delete_song)
            .setMessage(TextUtils.expandTemplate(resources.getText(R.string.delete_song_confirm), song.title))
            .setNegativeButton(R.string.dialog_cancel, null)
            .setPositiveButton(R.string.delete_song) { _, _ ->
                viewLifecycleOwner.lifecycleScope.launch {
                    LibraryRepository.get(requireContext()).deleteSong(song)
                    PlaylistRepository.get().removeSongFromAll(File(song.filePath).name)
                }
            }
            .show()
        AccentTint.buttons(dialog, playerViewModel.accentTarget.value)
    }

    /** Menú de 3 puntos de la selección múltiple de la cola (ver menu_queue_selection.xml y
     *  [R.id.btnMenu] mientras dura, más arriba): mismas acciones que [R.menu.menu_song_selection]
     *  (el de la pestaña Canciones, ver `MainActivity.showSelectionMenu`) salvo "Añadir a la cola",
     *  que aquí no pinta nada -ya están en ella-, sustituida por "Quitar de la cola". */
    private fun showQueueSelectionMenu(anchor: View) {
        val ids = playerViewModel.queueSelectedIds.value
        val selected = playerViewModel.queue.value.filter { it.id in ids }
        if (selected.isEmpty()) return
        PopupMenu(requireContext(), anchor).apply {
            menuInflater.inflate(R.menu.menu_queue_selection, menu)
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    R.id.action_remove_from_queue -> {
                        playerViewModel.clearQueueSelection()
                        playerViewModel.removeFromQueue(ids)
                        true
                    }
                    R.id.action_add_to_playlist -> { showAddToPlaylistForQueueSelection(selected); true }
                    R.id.action_edit_metadata -> { showMetadataEditorForQueueSelection(selected); true }
                    R.id.action_edit_tags -> { showEditTagsForQueueSelection(selected); true }
                    R.id.action_share_song -> { playerViewModel.clearQueueSelection(); com.untar.ultimusic.util.ShareSong.share(requireContext(), selected); true }
                    R.id.action_delete_song -> { showDeleteDialogForQueueSelection(selected); true }
                    else -> false
                }
            }
            show()
        }
    }

    /** Igual que [showAddToPlaylist] pero para varias canciones a la vez (ver
     *  `MainActivity.showAddToPlaylistForSelection`). */
    private fun showAddToPlaylistForQueueSelection(selected: List<Song>) {
        playerViewModel.clearQueueSelection()
        if (childFragmentManager.findFragmentByTag(AddToPlaylistDialogFragment.TAG) != null) return
        viewLifecycleOwner.lifecycleScope.launch {
            val filenames = selected.map { File(it.filePath).name }
            val repo = PlaylistRepository.get()
            val names = repo.listPlaylistNames()
            val contained = repo.playlistsContainingAll(filenames)
            val checked = BooleanArray(names.size) { names[it] in contained }
            AddToPlaylistDialogFragment.newInstance(filenames, names, checked)
                .show(childFragmentManager, AddToPlaylistDialogFragment.TAG)
        }
    }

    private fun showMetadataEditorForQueueSelection(selected: List<Song>) {
        playerViewModel.clearQueueSelection()
        if (childFragmentManager.findFragmentByTag(TAG_METADATA_EDITOR) == null) {
            MetadataEditorDialogFragment.newInstance(selected.map { it.id })
                .show(childFragmentManager, TAG_METADATA_EDITOR)
        }
    }

    private fun showEditTagsForQueueSelection(selected: List<Song>) {
        playerViewModel.clearQueueSelection()
        if (childFragmentManager.findFragmentByTag(SongTagsDialogFragment.TAG) == null) {
            SongTagsDialogFragment.newInstance(selected.map { it.id })
                .show(childFragmentManager, SongTagsDialogFragment.TAG)
        }
    }

    /** Igual que [showDeleteSongDialog] pero para varias canciones a la vez (ver
     *  `MainActivity.showDeleteDialogForSelection`). */
    private fun showDeleteDialogForQueueSelection(selected: List<Song>) {
        playerViewModel.clearQueueSelection()
        val dialog = AlertDialog.Builder(requireContext())
            .setTitle(R.string.delete_song)
            .setMessage(resources.getQuantityString(R.plurals.delete_songs_confirm, selected.size, selected.size))
            .setNegativeButton(R.string.dialog_cancel, null)
            .setPositiveButton(R.string.delete_song) { _, _ ->
                viewLifecycleOwner.lifecycleScope.launch {
                    val repository = LibraryRepository.get(requireContext())
                    val playlists = PlaylistRepository.get()
                    for (song in selected) {
                        repository.deleteSong(song)
                        playlists.removeSongFromAll(File(song.filePath).name)
                    }
                }
            }
            .show()
        AccentTint.buttons(dialog, playerViewModel.accentTarget.value)
    }

    override fun onDestroyView() {
        // El audio local nunca se pausó por el modo vídeo, así que aquí no hay nada que devolver.
        // El reproductor de YouTube lleva un WebView dentro: hay que liberarlo a mano o seguiría
        // vivo en segundo plano gastando batería y datos (ver [VideoScreenController.release]).
        videoController?.release()
        videoController = null
        exitVideoAction = null
        // La selección de la cola vive en PlayerViewModel, no aquí (ver su comentario): por eso hay
        // que limpiarla a mano al cerrar la ventana, o seguiría marcada la próxima vez que se abra.
        playerViewModel.clearQueueSelection()
        super.onDestroyView()
    }

    companion object {
        private const val ARG_SUPPRESS_ENTER_ANIM = "suppress_enter_anim"
        private const val TAG_VIDEO_PICKER = "video_picker"
        private const val TAG_METADATA_EDITOR = "metadataEditor"
        private const val TAG_LYRICS_SUGGESTIONS = "lyrics_suggestions"

        /** Alto/ancho de un vídeo 16:9, para que la pantalla del iPod se ajuste a él en modo vídeo. */
        private const val VIDEO_ASPECT_RATIO = 9f / 16f

        /** Duración de la animación que completa la apertura al soltar por encima del umbral. */
        private const val OPEN_DRAG_ANIM_MS = 180L

        /** Duración de la animación de cierre (ver [animateClose]). */
        private const val CLOSE_ANIM_MS = 200L

        /**
         * Instancia para abrir arrastrando el mini-reproductor hacia arriba (ver
         * `MiniPlayerController.setupDrag`): sin animación de ventana propia y con [followOpenDrag]
         * disponible para trasladarla en vivo desde el primer momento.
         */
        fun forDrag() = IPodDialogFragment().apply {
            arguments = bundleOf(ARG_SUPPRESS_ENTER_ANIM to true)
        }
    }
}
