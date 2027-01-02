package com.untar.ultimusic.ui.common.detail

import android.app.Dialog
import android.os.Bundle
import android.view.LayoutInflater
import android.view.Menu
import android.view.View
import android.view.ViewGroup
import android.widget.SeekBar
import androidx.activity.ComponentDialog
import androidx.annotation.IdRes
import androidx.annotation.LayoutRes
import androidx.annotation.MenuRes
import androidx.core.view.forEach
import androidx.core.view.isVisible
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.untar.ultimusic.data.CollectionShuffleStore
import com.untar.ultimusic.R
import com.untar.ultimusic.helpers.dialogs.FullScreenDialog
import com.untar.ultimusic.helpers.views.SystemBars
import com.untar.ultimusic.helpers.lists.attachScrollbarDrag
import com.untar.ultimusic.helpers.lists.attachSwipeToQueue
import com.untar.ultimusic.helpers.lists.sectionLetter
import com.untar.ultimusic.helpers.songs.SongMenu
import com.untar.ultimusic.helpers.songs.SongSelection
import com.untar.ultimusic.model.Song
import com.untar.ultimusic.ui.CollectionKind
import com.untar.ultimusic.ui.PlayerViewModel
import com.untar.ultimusic.ui.common.ItemCardDecoration
import com.untar.ultimusic.ui.common.MiniPlayerController
import com.untar.ultimusic.ui.common.ShuffleToggleIcon
import com.untar.ultimusic.ui.common.highlightNowPlaying
import com.untar.ultimusic.ui.library.DetailDialogFragment
import com.untar.ultimusic.ui.sort.SortDialogFragment
import com.untar.ultimusic.covers.CoverArt
import com.untar.ultimusic.appearance.DynamicColor
import com.untar.ultimusic.model.LibraryTab
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Lo que tienen en común la ficha de un álbum, artista o país ([DetailDialogFragment]) y la de una
 * lista, género o etiqueta ([com.untar.ultimusic.ui.collection.CollectionDetailDialogFragment]), y
 * SOLO ellas dos: pantalla completa, cabecera teñida con el acento de lo que suena, carrusel de
 * tarjetas, lista de canciones con selección múltiple y mini-reproductor. Lo que también usa otra
 * pantalla va en su propia clase ([SongMenu], [SongSelection]...), no aquí.
 *
 * La subclase dice qué se enseña (los miembros abstractos) y rellena los huecos: la parte propia de la
 * cabecera ([onContentCreated], [onSongsShown], [onAccentChanged]) y sus botones ([onToolbarRefreshed],
 * [onToolbarItem]). Los dos layouts usan los mismos ids `songList…` y los dos menús los mismos
 * `action_shuffle`, `action_sort_songs` y `action_more_menu`.
 *
 * Es un [DialogFragment] a pantalla completa para abrirse encima de la pantalla principal sin cambiar
 * de Activity. A diferencia de otras ventanas (editores, ajustes, iPod), lleva mini-reproductor: se
 * entra a mirar canciones sin querer necesariamente controlar la reproducción, así que tiene sentido
 * poder pausarla o abrir el iPod sin salir.
 */
abstract class SongListDialogFragment(
    @param:LayoutRes private val layout: Int,
    @param:MenuRes private val toolbarMenu: Int
) : DialogFragment() {

    protected val playerViewModel: PlayerViewModel by activityViewModels()

    // --- Lo que dice cada ficha ---

    protected abstract val songs: StateFlow<List<Song>>
    protected abstract val cards: Flow<List<Card>>
    protected abstract val selection: SongSelection

    /** Título sin selección en marcha; null mientras no se sabe. Si cambia, [refreshToolbar]. */
    protected abstract val screenTitle: CharSequence?

    /** Con qué tipo se reproduce y qué interruptor de aleatorio lleva (ver [CollectionShuffleStore]). */
    protected abstract val collectionKind: CollectionKind?

    /** Qué orden cambia el ojo de la barra; null = sin ojo. */
    protected abstract val sortTab: LibraryTab?

    /** Si el botón de 3 puntos sale también sin selección, con el menú de [showMoreMenu]. */
    protected abstract val hasMoreMenu: Boolean

    /** Opción del menú de cada canción que no pinta nada en esta ficha. */
    @get:IdRes
    protected open val hiddenSongMenuItem: Int? = null

    protected abstract fun createAdapter(callbacks: SongRowCallbacks): SongListAdapter<*>
    protected abstract fun play(songs: List<Song>, index: Int)
    protected abstract fun showMoreMenu(anchor: View)

    // --- Huecos opcionales ---

    protected open fun onContentCreated(view: View) = Unit
    protected open fun onSongsShown(list: List<Song>) = Unit

    /** [accent] es el de lo que suena; [onHeader], el color de texto que se lee sobre la cabecera. */
    protected open fun onAccentChanged(accent: Int, onHeader: Int) = Unit

    /** Visibilidad de los botones propios. */
    protected open fun onToolbarRefreshed(menu: Menu, selecting: Boolean) = Unit
    protected open fun onToolbarItem(@IdRes itemId: Int): Boolean = false

    /** Para observar lo que haga falta mientras la ficha se ve. */
    protected open fun CoroutineScope.observeDetails() = Unit

    /** Arrastrar una fila hacia la derecha la añade a la cola (ver SwipeToQueue.kt). */
    protected open fun attachGestures(recycler: RecyclerView, onAddToQueue: (position: Int) -> Unit) {
        attachSwipeToQueue(recycler, accentColor = { playerViewModel.accentTarget.value }, onAddToQueue = onAddToQueue)
    }

    // --- El esqueleto ---

    private lateinit var toolbar: MaterialToolbar

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        FullScreenDialog.setStyle(this)
    }

    /** El botón atrás del sistema, con una selección en marcha, la limpia en vez de cerrar la ficha. */
    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog =
        object : ComponentDialog(requireContext(), theme) {
            @Suppress("DEPRECATION")
            override fun onBackPressed() {
                if (selection.isActive) selection.clear() else super.onBackPressed()
            }
        }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(layout, container, false)

    override fun onStart() {
        super.onStart()
        FullScreenDialog.expand(dialog)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        toolbar = view.findViewById(R.id.songListToolbar)
        MiniPlayerController(
            view.findViewById(R.id.miniPlayer), view.findViewById<SeekBar>(R.id.songProgress),
            playerViewModel, parentFragmentManager, viewLifecycleOwner
        ).bind()
        // El hueco de arriba se lo come la toolbar (que está DENTRO de la cabecera de color), así que
        // ese color llega hasta detrás de la hora y la batería.
        FullScreenDialog.avoidSystemBars(view.findViewById(R.id.songListRoot), toolbar)

        val songMenu = SongMenu(
            requireContext(), viewLifecycleOwner, parentFragmentManager, playerViewModel,
            goToAlbum = { DetailDialogFragment.showAlbum(this, it) },
            goToArtist = { DetailDialogFragment.showArtist(this, it) }
        )
        setUpToolbar(songMenu)
        onContentCreated(view)
        refreshToolbar()

        val showList = setUpSongs(view, songMenu)
        val showCards = setUpCarousel(view)
        val header = view.findViewById<View>(R.id.songListHeader)

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                showList()
                showCards()
                launch { selection.selectedIds.collect { refreshToolbar() } }
                launch {
                    // El interruptor del aleatorio se repinta al tocarlo (o si cambia desde otra ficha
                    // del mismo tipo), sin esperar a que cambie el acento.
                    val kind = collectionKind ?: return@launch
                    CollectionShuffleStore.flow(kind).collect { refreshShuffleIcon(playerViewModel.accentColor.value) }
                }
                launch {
                    // Toda la ficha sigue el acento de LO QUE SUENA, el mismo que lleva el resto de la
                    // aplicación, no el de su propia carátula: así no desentona con el mini-reproductor.
                    playerViewModel.accentColor.collect { accent -> applyAccent(accent, header) }
                }
                observeDetails()
            }
        }
    }

    private fun setUpToolbar(songMenu: SongMenu) {
        toolbar.setNavigationOnClickListener { if (selection.isActive) selection.clear() else dismiss() }
        toolbar.inflateMenu(toolbarMenu)
        toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                // Interruptor del aleatorio de ESTE tipo de ficha (todos los álbumes, todas las
                // listas..., ver CollectionShuffleStore): no reproduce nada.
                R.id.action_shuffle -> collectionKind?.let { CollectionShuffleStore.toggle(requireContext(), it) }
                R.id.action_sort_songs -> showSort()
                R.id.action_more_menu -> {
                    val anchor = toolbar.findViewById<View>(R.id.action_more_menu) ?: toolbar
                    if (selection.isActive) songMenu.showForSelection(anchor, songs.value, selection)
                    else showMoreMenu(anchor)
                }
                else -> return@setOnMenuItemClickListener onToolbarItem(item.itemId)
            }
            true
        }
    }

    private fun showSort() {
        val tab = sortTab ?: return
        if (parentFragmentManager.findFragmentByTag(SortDialogFragment.TAG) != null) return
        SortDialogFragment.newInstance(tab).show(parentFragmentManager, SortDialogFragment.TAG)
    }

    /** Monta la lista de canciones. Devuelve cómo mantenerla al día mientras la ficha se ve. */
    private fun setUpSongs(view: View, songMenu: SongMenu): CoroutineScope.() -> Unit {
        val recycler = view.findViewById<RecyclerView>(R.id.songListRecycler)
        val emptyView = view.findViewById<View>(R.id.emptyView)
        lateinit var adapter: SongListAdapter<*>
        adapter = createAdapter(
            SongRowCallbacks(
                // Con selección activa, tocar una fila la marca o desmarca en vez de reproducir.
                onClick = { position ->
                    val list = adapter.currentSongs()
                    val song = list.getOrNull(position)
                    if (song != null) {
                        if (selection.isActive) selection.toggle(song.id) else play(list, position)
                    }
                },
                onLongClick = { position -> adapter.songAt(position)?.let { selection.toggle(it.id) } },
                onMenu = { anchor, song -> songMenu.show(anchor, song, hiddenSongMenuItem) }
            )
        )
        recycler.layoutManager = LinearLayoutManager(requireContext())
        recycler.adapter = adapter
        val scrollbar = recycler.attachScrollbarDrag { position -> sectionLetter(adapter.songAt(position)?.title) }
        scrollbar.highlightNowPlaying(viewLifecycleOwner, playerViewModel) { pos, song, _, _ ->
            adapter.songAt(pos)?.id == song.id
        }
        attachGestures(recycler) { position -> adapter.songAt(position)?.let { playerViewModel.addToQueue(it) } }

        return {
            launch {
                // Con CoverArt.revision: cambiar solo una carátula no cambia nada en la canción que sale
                // de Room si el nombre de archivo se reutiliza, y la lista no se enteraría.
                combine(songs, CoverArt.revision) { list, _ -> list }.collect { list ->
                    adapter.submit(list)
                    emptyView.isVisible = list.isEmpty()
                    onSongsShown(list)
                }
            }
            launch { selection.selectedIds.collect { adapter.setSelection(it) } }
            launch {
                playerViewModel.accentColor.collect { accent ->
                    scrollbar.setAccentColor(accent)
                    adapter.setAccentColor(accent)
                }
            }
        }
    }

    /** Monta el carrusel de tarjetas, oculto si no hay ninguna. Devuelve lo mismo que [setUpSongs]. */
    private fun setUpCarousel(view: View): CoroutineScope.() -> Unit {
        val recycler = view.findViewById<RecyclerView>(R.id.songListCarousel)
        val divider = view.findViewById<View>(R.id.songListCarouselDivider)
        val adapter = CardCarouselAdapter { card ->
            when (card) {
                is Card.Album -> DetailDialogFragment.showAlbum(this, card.id)
                is Card.Artist -> DetailDialogFragment.showArtist(this, card.id)
            }
        }
        recycler.layoutManager = LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
        recycler.adapter = adapter
        // Tarjeta con el acento detrás de cada elemento, como en el resto de listas; se resalta el
        // álbum que contiene lo que suena o el artista que lo canta.
        val decoration = ItemCardDecoration(resources.displayMetrics.density)
        recycler.addItemDecoration(decoration)
        decoration.highlight = { pos ->
            val song = playerViewModel.currentSong.value
            song != null && adapter.cardAt(pos)?.isOf(song) == true
        }
        return {
            launch {
                combine(cards, CoverArt.revision) { list, _ -> list }.collect { list ->
                    adapter.submit(list)
                    recycler.isVisible = list.isNotEmpty()
                    divider.isVisible = list.isNotEmpty()
                }
            }
            launch { playerViewModel.currentSong.collect { recycler.invalidate() } }
            launch { playerViewModel.accentColor.collect { decoration.setAccentColor(it, recycler) } }
        }
    }

    /** Título y botones de la barra según haya o no selección. La subclase la llama cuando cambia algo
     *  de lo que dependen ([screenTitle], [sortTab], [hasMoreMenu]). Con selección solo queda el botón de
     *  3 puntos, que pasa a abrir el menú de las canciones marcadas. */
    protected fun refreshToolbar() {
        val selecting = selection.isActive
        val menu = toolbar.menu
        menu.findItem(R.id.action_shuffle)?.isVisible = !selecting
        menu.findItem(R.id.action_sort_songs)?.isVisible = !selecting && sortTab != null
        menu.findItem(R.id.action_more_menu)?.isVisible = selecting || hasMoreMenu
        val count = selection.selectedIds.value.size
        toolbar.title =
            if (selecting) resources.getQuantityString(R.plurals.song_selection_count, count, count) else screenTitle
        onToolbarRefreshed(menu, selecting)
    }

    private fun applyAccent(accent: Int, header: View) {
        val background = DynamicColor.asBackground(accent)
        val onHeader = DynamicColor.onColor(background)
        header.setBackgroundColor(background)
        dialog?.window?.let { SystemBars.iconsOver(it, background) }
        toolbar.setTitleTextColor(onHeader)
        toolbar.setNavigationIconTint(onHeader)
        toolbar.menu.forEach { if (it.itemId != R.id.action_shuffle) it.icon?.setTint(onHeader) }
        refreshShuffleIcon(accent)
        onAccentChanged(accent, onHeader)
    }

    /** Pinta el interruptor del aleatorio con su estado (ver [ShuffleToggleIcon]). */
    private fun refreshShuffleIcon(accent: Int) {
        val kind = collectionKind ?: return
        val background = DynamicColor.asBackground(accent)
        toolbar.menu.findItem(R.id.action_shuffle)?.icon = ShuffleToggleIcon.build(
            requireContext(), CollectionShuffleStore.isOn(kind), background, DynamicColor.onColor(background)
        )
    }
}
