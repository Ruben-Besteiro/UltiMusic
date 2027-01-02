package com.untar.ultimusic.ui.ipod

import android.view.View
import android.widget.ImageButton
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.untar.ultimusic.data.RepeatMode
import com.untar.ultimusic.R
import com.untar.ultimusic.helpers.songs.albumDisplay
import com.untar.ultimusic.helpers.songs.artistDisplay
import com.untar.ultimusic.helpers.songs.joinNonBlank
import com.untar.ultimusic.helpers.text.TimeFormat
import com.untar.ultimusic.model.Song
import com.untar.ultimusic.ui.CollectionKind
import com.untar.ultimusic.ui.PlayerViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * La cola del iPod, que se ve por encima de la carátula: tocar, arrastrar y marcar filas, el botón de
 * las 3 rayas que la enseña y la caja de información, que con la cola a la vista resume lo que queda.
 *
 * [openSelectionMenu] abre el menú de las canciones marcadas.
 */
class IPodQueue(
    view: View,
    private val player: PlayerViewModel,
    private val openSelectionMenu: (anchor: View) -> Unit
) {

    private val context = view.context
    private val resources = view.resources
    private val list = view.findViewById<RecyclerView>(R.id.queueList)
    private val expandHint = view.findViewById<TextView>(R.id.queueExpandHint)
    private val tvTitle = view.findViewById<TextView>(R.id.tvTitle)
    private val tvMeta = view.findViewById<TextView>(R.id.tvMeta)
    private val btnMenu = view.findViewById<ImageButton>(R.id.btnMenu)
    private val layoutManager = LinearLayoutManager(context)
    private val adapter: IPodQueueAdapter = IPodQueueAdapter(
        // Con selección activa, tocar una fila la marca/desmarca en vez de saltar a ella.
        onItemClick = { position ->
            if (player.queueSelection.isActive) toggleSelection(position) else player.selectFromQueue(position)
        },
        onItemLongClick = { toggleSelection(it) },
        onStartDrag = { holder -> dragHelper.startDrag(holder) },
        onReordered = { player.reorderQueue(it) }
    )
    private val dragHelper: ItemTouchHelper = reorderHelper()

    var isVisible: Boolean
        get() = list.isVisible
        set(value) {
            list.isVisible = value
            refreshEndDivider()
            updateInfo()
        }

    init {
        list.layoutManager = layoutManager
        list.adapter = adapter
        adapter.setAccent(player.accentTarget.value)
        dragHelper.attachToRecyclerView(list)
        btnMenu.setOnClickListener {
            if (player.queueSelection.isActive) openSelectionMenu(it) else isVisible = !isVisible
        }
    }

    fun observe(scope: CoroutineScope) {
        // coverRevision: editar la carátula de una canción de la cola puede reutilizar el nombre de
        // archivo, y sin ella no se vería el cambio.
        scope.launch {
            combine(player.queue, player.currentIndex, player.coverRevision) { queue, index, _ -> queue to index }
                .collect { (queue, index) ->
                    adapter.submit(queue, index)
                    updateInfo()
                    // Centrar la fila actual (la altura ya está disponible en post{}).
                    list.post {
                        layoutManager.scrollToPositionWithOffset(index, list.height / 2)
                        refreshEndDivider()
                    }
                }
        }
        // Todo lo demás que decide qué dice la caja de información.
        scope.launch {
            combine(
                player.currentSong, player.canGrow, player.repeatMode,
                player.isLooseQueue, player.currentCollectionKind
            ) { _, _, _, _, _ -> }.collect { updateInfo() }
        }
        // Mientras dure la selección, el botón de las 3 rayas es el de los 3 puntos.
        scope.launch {
            player.queueSelection.selectedIds.collect { ids ->
                adapter.setSelection(ids)
                btnMenu.setImageResource(if (ids.isNotEmpty()) R.drawable.ic_more_vert else R.drawable.ic_menu)
                updateInfo()
            }
        }
        // El altavoz de la fila que suena. Solo al terminar el fundido: setAccent repinta la cola
        // entera, y repetirlo en cada paso de los 0,3 s la reconstruiría decenas de veces.
        scope.launch {
            player.accentColor.collect { if (it == player.accentTarget.value) adapter.setAccent(it) }
        }
    }

    private fun toggleSelection(position: Int) {
        player.queue.value.getOrNull(position)?.let { player.queueSelection.toggle(it.id) }
    }

    /** Arrastre solo vertical, iniciado desde el manejador de cada fila (no por pulsación larga): mueve en
     *  memoria mientras se arrastra y guarda el orden final al soltar. */
    private fun reorderHelper() = ItemTouchHelper(
        object : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) {
            override fun isLongPressDragEnabled() = false

            override fun onMove(
                rv: RecyclerView, vh: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder
            ): Boolean {
                adapter.moveItem(vh.bindingAdapterPosition, target.bindingAdapterPosition)
                return true
            }

            override fun onSwiped(vh: RecyclerView.ViewHolder, direction: Int) {}

            override fun clearView(rv: RecyclerView, vh: RecyclerView.ViewHolder) {
                super.clearView(rv, vh)
                adapter.commitReorder()
            }
        }
    )

    /**
     * Decide si se pinta el divisor de "final de cola" en la última fila: solo si la cola no llega a
     * llenar la pantalla (si la llena, no hay hueco en blanco debajo que desambiguar). Como depende de
     * una medida de layout, va en un `post{}` **anidado** al que centra la fila actual: hay que esperar a
     * que ESE scroll se asiente antes de preguntar si algo es o no arrastrable.
     */
    private fun refreshEndDivider() {
        list.post {
            adapter.setShowEndDivider(!list.canScrollVertically(1) && !list.canScrollVertically(-1))
        }
    }

    /**
     * Actualiza la caja de información.
     *
     * Con la cola a la vista resume lo que QUEDA por sonar: arriba "Quedan N canciones" (sin contar la
     * actual) y debajo lo que duran juntas. Si no queda ninguna, el título se oculta del todo para que
     * el aviso ([endText]) suba y ocupe su sitio. Con canciones marcadas, enseña cuántas.
     *
     * Con la carátula, título y subtítulo de la canción, o solo el aviso si no suena nada.
     */
    private fun updateInfo() {
        val selected = player.queueSelection.selectedIds.value.size
        if (isVisible && selected > 0) {
            showInfo(title = null, resources.getQuantityString(R.plurals.song_selection_count, selected, selected))
            expandHint.isVisible = false
            return
        }
        val song = player.currentSong.value
        val queue = player.queue.value
        val remaining = queue.drop(player.currentIndex.value + 1)
        when {
            isVisible && remaining.isEmpty() -> showInfo(title = null, context.getString(endText()))
            isVisible -> showInfo(
                resources.getQuantityString(R.plurals.queue_remaining, remaining.size, remaining.size),
                TimeFormat.hhmmss(remaining.sumOf { it.duration })
            )
            song != null -> showInfo(song.title, metaLine(song))
            else -> showInfo(title = null, context.getString(R.string.ipod_nothing_playing))
        }
        // El aviso DENTRO de la propia cola, debajo de la fila que suena: solo mientras la actual es la
        // única que hay, antes de que se alargue sola (ver PlayQueue.continueWithRandomSong).
        expandHint.isVisible = isVisible && queue.size <= 1 && (player.isLooseQueue.value || player.canGrow.value)
        if (expandHint.isVisible) expandHint.setText(R.string.queue_expand_hint)
    }

    private fun showInfo(title: String?, meta: String) {
        tvTitle.isVisible = title != null
        if (title != null) tvTitle.text = title
        tvMeta.text = meta
    }

    /**
     * Qué decir cuando no queda nada por sonar: una cola suelta o una lista admiten seguir añadiendo
     * canciones a mano, así que invitan a hacerlo; el resto solo avisa de que se ha acabado.
     */
    private fun endText(): Int = when {
        player.queue.value.isEmpty() -> R.string.queue_empty
        player.isLooseQueue.value -> R.string.queue_hint_loose
        // Artista/género/etiqueta con canciones aún por sonar: la siguiente se elige al acabar esta.
        player.canGrow.value -> R.string.queue_expand_hint
        player.repeatMode.value == RepeatMode.ONE -> R.string.queue_repeat_one_hint
        player.repeatMode.value == RepeatMode.ALL -> R.string.queue_repeat_all_hint
        player.currentCollectionKind.value == CollectionKind.LISTA -> R.string.queue_hint_playlist
        else -> R.string.queue_end
    }

    /** "Artista | Álbum | Año", sin lo que falte. */
    private fun metaLine(song: Song): String =
        joinNonBlank(song.artistDisplay(context), song.albumDisplay(), song.year?.toString())
}
