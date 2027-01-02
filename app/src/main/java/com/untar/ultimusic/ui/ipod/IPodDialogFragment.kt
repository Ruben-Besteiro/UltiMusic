package com.untar.ultimusic.ui.ipod

import android.app.Dialog
import android.graphics.Outline
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.ImageButton
import android.widget.PopupMenu
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.ComponentDialog
import androidx.core.os.bundleOf
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import coil.load
import com.google.android.material.imageview.ShapeableImageView
import com.untar.ultimusic.R
import com.untar.ultimusic.covers.CoverArt
import com.untar.ultimusic.covers.CoverLoader
import com.untar.ultimusic.data.KeepScreenOnPreferences
import com.untar.ultimusic.helpers.dialogs.FullScreenDialog
import com.untar.ultimusic.helpers.songs.SongMenu
import com.untar.ultimusic.helpers.text.TimeFormat
import com.untar.ultimusic.helpers.views.attachVerticalDrag
import com.untar.ultimusic.model.Song
import com.untar.ultimusic.ui.PlayerViewModel
import com.untar.ultimusic.ui.common.SquareFrameLayout
import com.untar.ultimusic.ui.library.DetailDialogFragment
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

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
 * cabecera (ver [IPodVideo]).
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

    // Las piezas de la ventana: cada una lleva su parte de la pantalla. Se crean en [onViewCreated].
    private var video: IPodVideo? = null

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
        FullScreenDialog.expand(dialog)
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
        video?.exit()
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
        // Con una selección múltiple activa en la cola (ver PlayerViewModel.queueSelection), la
        // "X", el botón atrás y el arrastre hacia abajo la limpian en vez de cerrar la ventana —
        // igual que DetailDialogFragment/CollectionDetailDialogFragment con la suya.
        if (playerViewModel.queueSelection.isActive) {
            playerViewModel.queueSelection.clear()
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
        // OJO: este recorte del contenedor NO basta para redondear un RecyclerView (ver que
        // `queueList` lleva el suyo) — cada vista con contenido rectangular visible necesita
        // el suyo; topBox solo cubre lo que no tiene ninguna otra forma de recortarse.
        val cornerRadius = view.resources.getDimension(R.dimen.ipod_display_corner_radius)
        listOf<View>(topBox, view.findViewById(R.id.queueList)).forEach { box ->
            box.clipToOutline = true
            box.outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, outline: Outline) {
                    outline.setRoundRect(0, 0, v.width, v.height, cornerRadius)
                }
            }
        }

        val queue = IPodQueue(view, playerViewModel, openSelectionMenu = ::showQueueSelectionMenu)
        val lyrics = IPodLyrics(this, view, playerViewModel)
        val tint = IPodTint(view)
        val cover = view.findViewById<ShapeableImageView>(R.id.cover)
        // Lo que se esconde en modo vídeo, porque lo lleva el propio reproductor de YouTube. De
        // play/pausa se esconde la celda entera (no solo el botón), para que buttonRow reparta su ancho
        // entre las 4 restantes: los otros botones no cambian de tamaño, solo la separación entre ellos.
        val ownControls = listOf<View>(view.findViewById(R.id.btnPlayPauseCell), view.findViewById(R.id.positionRow))
        var queueWasVisible = false
        val video = IPodVideo(
            this, view, playerViewModel,
            onModeChanged = { active ->
                // Al salir, la pantalla vuelve a como estaba: con la cola encima de la carátula o sin ella.
                if (active) queueWasVisible = queue.isVisible
                queue.isVisible = !active && queueWasVisible
                cover.isVisible = !active
                ownControls.forEach { it.isVisible = !active }
            },
            // Con el vídeo puesto el audio local está en pausa: es el vídeo quien lleva la letra.
            onPosition = lyrics::follow
        )
        this.video = video

        view.findViewById<View>(R.id.btnClose).setOnClickListener { animateClose(root) }
        // Tocar la caja de información abre el menú "Ir a" de la canción que suena. Con la cola
        // visible la caja lleva el aviso/la cuenta de seleccionadas, así que ahí no hace nada.
        view.findViewById<View>(R.id.infoBox).setOnClickListener { anchor ->
            if (!queue.isVisible) playerViewModel.currentSong.value?.let { showGoToMenu(anchor, it) }
        }
        // Mismo menú que el de cada fila en la pestaña Canciones, aplicado a la canción que suena.
        view.findViewById<View>(R.id.btnSongMenu).setOnClickListener { anchor ->
            playerViewModel.currentSong.value?.let { songMenu().show(anchor, it) }
        }
        view.findViewById<View>(R.id.btnPrev).setOnClickListener { playerViewModel.skipToPrevious() }
        view.findViewById<View>(R.id.btnNext).setOnClickListener { playerViewModel.skipToNext() }
        // Sin nada en reproducción lleva el icono de aleatorio y arranca una canción al azar de la
        // biblioteca que no esté en la lista gris.
        val btnPlayPause = view.findViewById<ImageButton>(R.id.btnPlayPauseBig)
        btnPlayPause.setOnClickListener {
            if (playerViewModel.currentSong.value == null) playerViewModel.playRandomFromLibrary()
            else playerViewModel.togglePlayPause()
        }

        val progressBar = view.findViewById<SeekBar>(R.id.ipodProgress)
        val tvPosition = view.findViewById<TextView>(R.id.tvPosition)
        val tvDuration = view.findViewById<TextView>(R.id.tvDuration)
        // Mientras se toca la barra, tvPosition enseña el tiempo destino y la actualización periódica
        // no pisa la posición.
        var userSeeking = false
        progressBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            private fun songDuration() = playerViewModel.currentSong.value?.duration ?: 0L

            override fun onProgressChanged(sb: SeekBar, prog: Int, fromUser: Boolean) {
                if (fromUser) tvPosition.text = TimeFormat.mmss(songDuration() * prog / 1000)
            }
            override fun onStartTrackingTouch(sb: SeekBar) { userSeeking = true }
            override fun onStopTrackingTouch(sb: SeekBar) {
                userSeeking = false
                val fraction = sb.progress / 1000f
                playerViewModel.seekToFraction(fraction)
                video.seekTo((songDuration() * fraction).toLong())
            }
        })

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                // El vídeo va primero: si ha cambiado la canción, tiene que salir antes que nada.
                video.observe(this)
                queue.observe(this)
                lyrics.observe(this)
                launch { playerViewModel.accentColor.collect { tint.apply(it) } }
                // Ajustes > Mantener pantalla encendida en el UltiMusicPod. keepScreenOn de la vista
                // (y no un flag de ventana) se apaga solo en cuanto el iPod deja de verse.
                launch { KeepScreenOnPreferences.enabled.collect { view.keepScreenOn = it } }
                // coverRevision: editar la carátula de la canción que suena la recarga aunque el nombre
                // de archivo se reutilice y currentSong no cambie "de verdad".
                launch {
                    combine(playerViewModel.currentSong, playerViewModel.coverRevision) { song, _ -> song }
                        .collect { song ->
                            if (song != null) {
                                cover.load(CoverArt.cover(requireContext(), song), CoverLoader.get(requireContext())) {
                                    error(R.drawable.cover_placeholder)
                                }
                            } else {
                                cover.setImageResource(R.drawable.cover_placeholder)
                            }
                            // Sin nada en reproducción no hay nada que arrastrar.
                            progressBar.isEnabled = song != null
                        }
                }
                launch {
                    combine(playerViewModel.currentSong, playerViewModel.isPlaying) { song, isPlaying ->
                        when {
                            song == null -> R.drawable.ic_shuffle
                            isPlaying -> R.drawable.ic_pause
                            else -> R.drawable.ic_play
                        }
                    }.collect { btnPlayPause.setImageResource(it) }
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
                    }
                }
            }
        }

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
                topBox.animateAspectRatio(if (video.isActive) 9f / 16f else 1f) {
                    lyricsExpandAnimating = false
                }
            }
        }
        */
    }

    /** Menú "Ir al álbum/artista" de [song] (ver el toque en [R.id.infoBox]). */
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

    /** Menú de 3 puntos de la selección múltiple de la cola: "Quitar de la cola" en vez de "Añadir a la
     *  cola", porque ya están en ella. */
    private fun showQueueSelectionMenu(anchor: View) = songMenu().showForSelection(
        anchor, playerViewModel.queue.value, playerViewModel.queueSelection, R.menu.menu_queue_selection
    )

    private fun songMenu() = SongMenu(
        requireContext(), viewLifecycleOwner, childFragmentManager, playerViewModel,
        goToAlbum = { DetailDialogFragment.showAlbum(requireActivity(), it) },
        goToArtist = { DetailDialogFragment.showArtist(requireActivity(), it) }
    )

    override fun onDestroyView() {
        video?.release()
        video = null
        // La selección de la cola vive en PlayerViewModel, no aquí (ver su comentario): por eso hay
        // que limpiarla a mano al cerrar la ventana, o seguiría marcada la próxima vez que se abra.
        playerViewModel.queueSelection.clear()
        super.onDestroyView()
    }

    companion object {
        private const val ARG_SUPPRESS_ENTER_ANIM = "suppress_enter_anim"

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
