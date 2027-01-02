package com.untar.ultimusic.ui.ipod

import android.text.TextUtils
import android.view.View
import android.widget.ImageButton
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.untar.ultimusic.R
import com.untar.ultimusic.data.libraryrepository.LibraryRepository
import com.untar.ultimusic.helpers.network.blockedByHermeticMode
import com.untar.ultimusic.helpers.songs.knownArtist
import com.untar.ultimusic.helpers.text.YouTubeUrl
import com.untar.ultimusic.helpers.views.OffsetControl
import com.untar.ultimusic.model.Song
import com.untar.ultimusic.ui.PlayerViewModel
import com.untar.ultimusic.ui.common.SquareFrameLayout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * El modo vídeo del iPod: con el botón de la cabecera, la pantalla cambia la carátula (o la cola) por el
 * videoclip de la canción, y pulsándolo otra vez vuelve exactamente a como estaba.
 *
 * Solo suena una cosa a la vez: los términos de servicio de la API de YouTube prohíben aplicar una pista
 * de audio distinta a su vídeo (sección III.I.7 de sus políticas de desarrollador), así que el vídeo NO es
 * una capa muda sobre el audio local. Al entrar ([start]) se congela el audio local y el videoclip pasa a
 * sonar de verdad, con sus propios mandos visibles (ver [VideoScreenController.playerOptions]). Al salir
 * ([exit]: a mano, porque cambia la canción, porque el vídeo falla o porque la ventana deja de estar en
 * primer plano) pasa lo contrario: el vídeo se enmudece y se pausa, y el audio local se reanuda justo
 * donde se haya quedado el vídeo.
 *
 * El enlace sale de `Song.videoUrl`, que rellena SIEMPRE el usuario: a mano en el editor de metadatos, o
 * eligiéndolo en el buscador ([VideoPickerDialogFragment]), que se abre solo cuando el campo está vacío.
 *
 * [onModeChanged] avisa al entrar y al salir, para esconder y devolver el resto de la pantalla, y
 * [onPosition] de por dónde va el vídeo en el tiempo del audio local.
 */
class IPodVideo(
    private val fragment: Fragment,
    view: View,
    private val player: PlayerViewModel,
    private val onModeChanged: (active: Boolean) -> Unit,
    private val onPosition: (Long) -> Unit
) {

    private val context = view.context
    private val scope = fragment.viewLifecycleOwner.lifecycleScope
    private val topBox = view.findViewById<SquareFrameLayout>(R.id.topBox)
    private val btnVideo = view.findViewById<ImageButton>(R.id.btnVideo)
    private val offsetBox = view.findViewById<View>(R.id.videoOffsetBox)
    private val spinner = view.findViewById<View>(R.id.videoLoadingSpinner)

    /** El reproductor y lo que lo envuelve. El contenedor tiene que estar tan oculto como él fuera del modo
     *  vídeo, o taparía la carátula y la cola y sus filas dejarían de responder al tacto. */
    private val screens = listOf<View>(view.findViewById(R.id.youtubePlayer), view.findViewById(R.id.videoContainer))

    /** Si se ve el videoclip (sonando de verdad) en vez de la carátula o la cola. */
    var isActive = false
        private set

    /** La canción cuyo vídeo se ve. El vídeo pertenece a una canción concreta: el de la siguiente puede no
     *  estar ni elegido todavía. */
    private var songId: Long? = null

    /** Desplazamiento ya aplicado (ver `Song.videoOffsetMs`): sirve para detectar que se ha guardado otro. */
    private var appliedOffsetMs = 0L

    /** Vídeos elegidos en el buscador con esta ventana abierta, por id de canción: mandan sobre lo que
     *  traiga la canción, que puede tardar en llegar con el enlace nuevo. */
    private val pickedVideoIds = mutableMapOf<Long, String>()

    private val controller = VideoScreenController(
        view = view.findViewById(R.id.youtubePlayer),
        onPlaybackError = { exit() },
        onLoadingChanged = { loading -> spinner.isVisible = loading },
        onPositionTick = { positionMs -> if (isActive) onPosition(positionMs) }
    )

    /** La regla y la cifra editable del desplazamiento: se nota al instante en el vídeo, pero en Room solo
     *  se guarda el valor definitivo. */
    private val offset = OffsetControl(
        view.findViewById(R.id.ipodOffsetRuler), view.findViewById(R.id.ipodOffsetValue),
        onChange = { controller.setOffset(it.toLong(), player.currentPositionMs()) },
        onCommit = { saveOffset(it.toLong()) }
    )

    init {
        btnVideo.setOnClickListener { toggle() }
        fragment.childFragmentManager.setFragmentResultListener(
            VideoPickerDialogFragment.RESULT_KEY, fragment.viewLifecycleOwner
        ) { _, bundle ->
            val videoId = bundle.getString(VideoPickerDialogFragment.RESULT_VIDEO_ID)
            val song = player.currentSong.value
            if (videoId != null && song != null) onPicked(videoId, song)
        }
    }

    fun observe(scope: CoroutineScope) {
        scope.launch { player.currentSong.collect { onSong(it) } }
    }

    /** Suelta el reproductor de YouTube: lleva un WebView dentro, que seguiría vivo en segundo plano
     *  gastando batería y datos. */
    fun release() = controller.release()

    /** Salto inmediato del vídeo a [positionMs], sin esperar al siguiente tick de sincronización. */
    fun seekTo(positionMs: Long) {
        if (isActive) controller.seekTo(positionMs)
    }

    /**
     * Oculta el videoclip y devuelve el sonido al archivo local.
     *
     * La posición solo se traspasa si la canción que suena sigue siendo la del vídeo. Si el vídeo estaba
     * sonando, el audio local se reanuda siempre: al entrar se puso en pausa, y al pasar de canción
     * PlaybackService deja la nueva igual que estaba la anterior.
     */
    fun exit() {
        if (!isActive) return
        val song = player.currentSong.value
        val wasVideoPlaying = controller.wasPlaying()
        controller.setAudible(false)
        if (song != null && song.id == songId) {
            if (song.duration > 0) {
                player.seekToFraction((controller.localPositionMs().toFloat() / song.duration).coerceIn(0f, 1f))
            }
            if (wasVideoPlaying) resumeAudio()
        } else if (song != null && wasVideoPlaying) {
            // El aviso de que ha cambiado la canción llega mientras PlaybackService la está cargando, y al
            // acabar la dejaría en pausa: Main (y no Main.immediate) espera a que termine.
            scope.launch(Dispatchers.Main) { resumeAudio() }
        }
        controller.pause()
        songId = null
        spinner.isVisible = false
        showScreen(false)
    }

    private fun resumeAudio() {
        if (!player.isPlaying.value) player.togglePlayPause()
    }

    /**
     * Muestra el videoclip arrancando justo donde va el audio local y le pasa el sonido. El audio local
     * se congela ANTES de leer su posición: así ambos arrancan del mismo punto y no hay ni un instante
     * con los dos sonando a la vez.
     */
    private fun start(videoId: String, song: Song) {
        songId = song.id
        offset.show(song.videoOffsetMs.toInt())
        showScreen(true)
        val wasPlaying = player.isPlaying.value
        if (wasPlaying) player.togglePlayPause()
        controller.setAudible(true)
        controller.load(videoId, { player.currentPositionMs() }, { wasPlaying }, song.videoOffsetMs)
        appliedOffsetMs = song.videoOffsetMs
    }

    private fun showScreen(active: Boolean) {
        isActive = active
        onModeChanged(active)
        screens.forEach { it.isVisible = active }
        offsetBox.isVisible = active
        btnVideo.setImageResource(if (active) R.drawable.ic_music_note else R.drawable.ic_video)
        // De cuadrada a 16:9 para no dejar bandas vacías arriba y abajo del videoclip, y al revés.
        topBox.animateAspectRatio(if (active) VIDEO_ASPECT_RATIO else 1f)
    }

    private fun onSong(song: Song?) {
        if (!isActive) return
        if (song == null || song.id != songId) {
            exit()
            return
        }
        // Se ha guardado otro desplazamiento, aquí o en el editor de metadatos. La comparación evita
        // reposicionar (con el saltito que da) al guardar cualquier otra cosa.
        if (song.videoOffsetMs != appliedOffsetMs) {
            appliedOffsetMs = song.videoOffsetMs
            controller.setOffset(song.videoOffsetMs, player.currentPositionMs())
            offset.show(song.videoOffsetMs.toInt())
        }
    }

    private fun toggle() {
        if (isActive) {
            exit()
            return
        }
        // También con el vídeo ya elegido: solo se guarda el enlace, y verlo es pedírselo a YouTube.
        if (context.blockedByHermeticMode()) return
        val song = player.currentSong.value
        val videoId = song?.let { pickedVideoIds[it.id] ?: YouTubeUrl.videoId(it.videoUrl) }
        when {
            song == null -> Toast.makeText(context, R.string.video_no_song, Toast.LENGTH_SHORT).show()
            videoId != null -> start(videoId, song)
            // Todavía no tiene vídeo: que lo elija el usuario. Se guarda y no se vuelve a preguntar.
            song.videoUrl.isNullOrBlank() -> VideoPickerDialogFragment.newInstance(searchQuery(song))
                .show(fragment.childFragmentManager, "video_picker")
            // Tiene algo escrito, pero no es un enlace de YouTube reconocible.
            else -> Toast.makeText(context, R.string.video_bad_url, Toast.LENGTH_LONG).show()
        }
    }

    /**
     * "Título Artista". No se mete el álbum ni el año porque estrechan la búsqueda más de la cuenta. Si
     * es un remix se busca por su propio título, no por el original: el videoclip que se quiere es el suyo.
     */
    private fun searchQuery(song: Song): String =
        listOfNotNull(song.title, song.knownArtist(context)).joinToString(" ")

    private fun onPicked(videoId: String, song: Song) {
        pickedVideoIds[song.id] = videoId
        scope.launch {
            val videoUrl = YouTubeUrl.watchUrl(videoId)
            val thumbnailName = LibraryRepository.get(context).setVideoUrl(song, videoUrl)
            player.refreshSong(song.copy(videoUrl = videoUrl, videoThumbnailName = thumbnailName))
        }
        Toast.makeText(
            context,
            TextUtils.expandTemplate(context.resources.getText(R.string.video_picker_saved), song.title),
            Toast.LENGTH_SHORT
        ).show()
        start(videoId, song)
    }

    private fun saveOffset(offsetMs: Long) {
        controller.setOffset(offsetMs, player.currentPositionMs())
        val song = player.currentSong.value ?: return
        scope.launch {
            LibraryRepository.get(context).setVideoOffsetMs(song, offsetMs)
            player.refreshSong(song.copy(videoOffsetMs = offsetMs))
        }
    }

    private companion object {
        /** Alto/ancho de un vídeo 16:9. */
        const val VIDEO_ASPECT_RATIO = 9f / 16f
    }
}
