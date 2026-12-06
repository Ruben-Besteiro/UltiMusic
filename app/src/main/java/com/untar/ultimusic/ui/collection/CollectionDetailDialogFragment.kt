package com.untar.ultimusic.ui.collection

import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.os.Bundle
import android.text.TextUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.EditText
import android.widget.ImageView
import android.widget.PopupMenu
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.ComponentDialog
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.untar.ultimusic.R
import com.untar.ultimusic.data.playlist.PlaylistRepository
import com.untar.ultimusic.model.Song
import com.untar.ultimusic.model.SystemTagKey
import com.untar.ultimusic.model.TagSummary
import com.untar.ultimusic.ui.CollectionKind
import com.untar.ultimusic.ui.PlayerViewModel
import com.untar.ultimusic.ui.common.ItemCardDecoration
import com.untar.ultimusic.ui.common.MiniPlayerController
import com.untar.ultimusic.ui.common.ShuffleToggleIcon
import com.untar.ultimusic.ui.common.SwipeToQueueGesture
import com.untar.ultimusic.ui.common.attachScrollbarDrag
import com.untar.ultimusic.ui.common.highlightNowPlaying
import com.untar.ultimusic.ui.common.attachSwipeToQueue
import com.untar.ultimusic.ui.common.sectionLetter
import com.untar.ultimusic.ui.editor.MetadataEditorDialogFragment
import com.untar.ultimusic.ui.library.AddSongsToTagDialogFragment
import com.untar.ultimusic.ui.library.DetailAlbumsAdapter
import com.untar.ultimusic.ui.library.DetailDialogFragment
import com.untar.ultimusic.ui.library.SongTagsDialogFragment
import com.untar.ultimusic.ui.library.TagEditorDialogFragment
import com.untar.ultimusic.ui.library.TagsViewModel
import com.untar.ultimusic.ui.playlists.AddSongsToPlaylistDialogFragment
import com.untar.ultimusic.ui.playlists.AddToPlaylistDialogFragment
import com.untar.ultimusic.ui.playlists.PlaylistsViewModel
import com.untar.ultimusic.util.AccentTint
import com.untar.ultimusic.util.CoverArt
import com.untar.ultimusic.util.DynamicColor
import com.untar.ultimusic.ui.sort.SortDialogFragment
import com.untar.ultimusic.util.CollectionShuffleStore
import com.untar.ultimusic.util.LibraryTab
import com.untar.ultimusic.util.PlaylistResumeStore
import com.untar.ultimusic.util.TimeFormat
import com.untar.ultimusic.util.joinNonBlank
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.File

/**
 * Ficha intermedia de una lista, un género o una etiqueta: cabecera teñida con el acento de lo que
 * suena (igual que [DetailDialogFragment]) con el resumen de la colección (nº de canciones +
 * duración) debajo, y sus canciones en una lista visualmente igual que la pestaña Canciones (ver
 * [CollectionSongsAdapter]). Se abre al tocar una lista, un género o una etiqueta en vez de saltar
 * directamente al iPod (ver [com.untar.ultimusic.ui.library.GenresFragment],
 * [com.untar.ultimusic.ui.library.TagsFragment] y
 * [com.untar.ultimusic.ui.playlists.PlaylistsFragment]): aquí se elige qué sonará, y tocar una fila
 * empieza a reproducir la colección de una — la ventana del iPod, si se abre después, solo refleja
 * lo que ya está sonando (ver [com.untar.ultimusic.ui.player.IPodDialogFragment]).
 *
 * Lleva su propio mini-reproductor abajo, igual que [DetailDialogFragment] y por el mismo motivo:
 * se entra a mirar/elegir canciones sin querer necesariamente controlar la reproducción de golpe.
 */
class CollectionDetailDialogFragment : DialogFragment() {

    private val viewModel: CollectionDetailViewModel by viewModels()
    private val playerViewModel: PlayerViewModel by activityViewModels()
    private val playlistsViewModel: PlaylistsViewModel by activityViewModels()
    private val tagsViewModel: TagsViewModel by activityViewModels()

    /** Etiqueta PERSONALIZADA que se está mirando ahora mismo, si la hay (ver el `launch` de
     *  `tagsViewModel.tags` en `onViewCreated`): la usa `showTagMenu` para editar/borrar sin tener
     *  que volver a resolverla al pulsar el botón de 3 puntos. */
    private var currentEditableTag: TagSummary? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NO_FRAME, R.style.Theme_UltiMusic_FullScreenDialog)
        val args = requireArguments()
        viewModel.setTarget(
            CollectionKind.valueOf(args.getString(ARG_KIND)!!),
            args.getString(ARG_KEY)!!
        )
        // El de una lista se resuelve con el PlaylistsViewModel COMPARTIDO de la actividad, no con
        // uno propio de esta ficha: así comparte su mismo tick y se entera al instante de cualquier
        // cambio de pertenencia, venga de donde venga (ver playlistSongsSource en el ViewModel).
        viewModel.bindPlaylistSongs { name -> playlistsViewModel.songsOf(name) }
        // Igual que arriba pero para una etiqueta: TagsViewModel COMPARTIDO de la actividad, no uno
        // propio. bindTagName resuelve el nombre actual a partir del id (ver
        // CollectionDetailViewModel.displayTitle): una fila de `tags` que ya no exista devuelve
        // null, y el `map` lo convierte en cadena vacía para no dejar el título a medio pintar.
        viewModel.bindTagSongs { id -> tagsViewModel.songsOfTag(id) }
        viewModel.bindTagName { id -> tagsViewModel.tags.map { list -> list.firstOrNull { it.id == id }?.name } }
        viewModel.bindTagSystemKey { id -> tagsViewModel.tags.map { list -> list.firstOrNull { it.id == id }?.systemKey } }
    }

    /** El botón atrás del sistema, con una selección múltiple activa (ver
     *  [CollectionDetailViewModel.selectedIds]), la limpia en vez de cerrar la ficha entera —
     *  igual que en [com.untar.ultimusic.ui.library.DetailDialogFragment]. */
    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog =
        object : ComponentDialog(requireContext(), theme) {
            @Suppress("DEPRECATION")
            override fun onBackPressed() {
                if (viewModel.selectedIds.value.isNotEmpty()) viewModel.clearSelection() else super.onBackPressed()
            }
        }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.dialog_collection_detail, container, false)

    override fun onStart() {
        super.onStart()
        val window = dialog?.window ?: return
        window.setLayout(MATCH_PARENT, MATCH_PARENT)
        WindowCompat.setDecorFitsSystemWindows(window, false)
    }

    override fun onResume() {
        super.onResume()
        // Mismo tick compartido que PlaylistsFragment.onResume: por si se editaron los archivos de
        // lista desde fuera de la app. Un género no tiene nada que releer aparte de la biblioteca,
        // que ya es reactiva por sí sola, así que esta llamada no le afecta.
        playlistsViewModel.refresh()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val root = view.findViewById<View>(R.id.collectionRoot)
        val toolbar = view.findViewById<MaterialToolbar>(R.id.collectionToolbar)
        val headerBox = view.findViewById<View>(R.id.collectionHeader)
        val summaryIcon = view.findViewById<ImageView>(R.id.collectionSummaryIcon)
        val summaryText = view.findViewById<TextView>(R.id.collectionSummaryText)
        val resumeBlock = view.findViewById<View>(R.id.collectionResumeBlock)
        val resumeIcon = view.findViewById<ImageView>(R.id.collectionResumeIcon)
        val resumeText = view.findViewById<TextView>(R.id.collectionResumeText)
        val btnResume = view.findViewById<MaterialButton>(R.id.btnResumePlaylist)
        val recycler = view.findViewById<RecyclerView>(R.id.recyclerCollectionSongs)
        val emptyView = view.findViewById<TextView>(R.id.emptyView)
        val btnAddSongs = view.findViewById<FloatingActionButton>(R.id.btnAddSongs)
        val recyclerAlbums = view.findViewById<RecyclerView>(R.id.recyclerCollectionAlbums)
        val albumsDivider = view.findViewById<View>(R.id.collectionAlbumsDivider)
        val miniPlayer = view.findViewById<View>(R.id.miniPlayer)
        val miniProgress = view.findViewById<SeekBar>(R.id.songProgress)
        MiniPlayerController(miniPlayer, miniProgress, playerViewModel, parentFragmentManager, viewLifecycleOwner)
            .bind()

        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, 0, bars.right, bars.bottom)
            toolbar.updatePadding(top = bars.top)
            insets
        }

        var itemTouchHelper: ItemTouchHelper? = null
        lateinit var adapter: CollectionSongsAdapter
        adapter = CollectionSongsAdapter(
            reorderable = viewModel.reorderable,
            // Con selección activa, tocar una fila la marca/desmarca en vez de reproducir; igual
            // que SongsFragment (ver el comentario de CollectionSongsAdapter sobre selección
            // múltiple).
            onSongClick = { position ->
                val songs = adapter.currentSongs()
                if (viewModel.selectedIds.value.isNotEmpty()) {
                    songs.getOrNull(position)?.let { viewModel.toggleSelection(it.id) }
                } else {
                    // Un género o una etiqueta no llenan la cola de golpe: empieza con la canción
                    // tocada y se va alargando de una en una siguiendo el orden del ojo, o al azar con
                    // su aleatorio puesto (ver PlaybackService.startGrowing). Una lista sí la llena
                    // entera (ver PlaybackService.playCollection).
                    playerViewModel.playCollection(songs, position, viewModel.currentKey, viewModel.currentKind)
                }
            },
            onSongLongClick = { position ->
                adapter.currentSongs().getOrNull(position)?.let { song ->
                    if (viewModel.selectedIds.value.isEmpty()) viewModel.startSelection(song.id)
                    else viewModel.toggleSelection(song.id)
                }
            },
            onStartDrag = { holder -> itemTouchHelper?.startDrag(holder) },
            // Vía el PlaylistsViewModel compartido, no un método propio de esta ficha: así el
            // nuevo orden también bombea el mismo tick que ve la pestaña de Listas (ver
            // viewModel.bindPlaylistSongs).
            onReordered = { newOrder ->
                viewModel.currentKey?.let { key ->
                    playlistsViewModel.reorder(key, newOrder.map { File(it.filePath).name })
                }
            },
            onAddToQueue = { song -> playerViewModel.addToQueue(song) },
            onAddToPlaylist = { song -> showAddToPlaylist(song) },
            onEditMetadata = { song ->
                if (parentFragmentManager.findFragmentByTag(EDITOR_TAG) == null) {
                    MetadataEditorDialogFragment.newInstance(song.id)
                        .show(parentFragmentManager, EDITOR_TAG)
                }
            },
            onEditTags = { song ->
                if (parentFragmentManager.findFragmentByTag(SongTagsDialogFragment.TAG) == null) {
                    SongTagsDialogFragment.newInstance(song.id)
                        .show(parentFragmentManager, SongTagsDialogFragment.TAG)
                }
            },
            onDeleteSong = { song -> showDeleteSongDialog(song) },
            onGoToAlbum = { song -> song.album?.let { DetailDialogFragment.showAlbum(this, it.id) } },
            onGoToArtist = { song ->
                song.artists.firstOrNull()?.let { DetailDialogFragment.showArtist(this, it.id) }
            },
            // Solo llega a pulsarse con la X visible, es decir con currentKind ya resuelto a LISTA o
            // a una etiqueta editable (ver el `when` de más abajo); el `!!`/currentTagId() son
            // seguros por lo mismo.
            onRemove = { song -> showRemoveSongDialog(song) }
        )
        recycler.layoutManager = LinearLayoutManager(requireContext())
        recycler.adapter = adapter
        val scrollbar = recycler.attachScrollbarDrag { position ->
            sectionLetter(viewModel.songs.value.getOrNull(position)?.title)
        }
        scrollbar.highlightNowPlaying(viewLifecycleOwner, playerViewModel) { pos, song, _, _ ->
            adapter.songAt(pos)?.id == song.id
        }

        // Carrusel de álbumes: solo sale en la ficha de un género (ver
        // CollectionDetailViewModel.albums, vacío para lista/etiqueta). Mismo montaje que el de la
        // ficha de artista en DetailDialogFragment.
        val albumsAdapter = DetailAlbumsAdapter(
            onAlbumClick = { album -> DetailDialogFragment.showAlbum(this, album.id) }
        )
        recyclerAlbums.layoutManager =
            LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
        recyclerAlbums.adapter = albumsAdapter
        val albumCards = ItemCardDecoration(resources.displayMetrics.density)
        recyclerAlbums.addItemDecoration(albumCards)
        albumCards.highlight = { pos ->
            val id = albumsAdapter.albumAt(pos)?.id
            id != null && playerViewModel.currentSong.value?.albums?.any { it.album.id == id } == true
        }

        // Arrastrar una fila hacia la derecha la añade a la cola, igual que en el resto de listas de
        // canciones (ver SwipeToQueue.kt). Aquí solo puede haber UN ItemTouchHelper por RecyclerView,
        // así que si además reordena (ver más abajo) el gesto va combinado en su mismo callback; si
        // no reordena (género), va suelto.
        val queueGesture = SwipeToQueueGesture(requireContext()) { playerViewModel.accentTarget.value }
        val onAddToQueue: (Int) -> Unit = { position ->
            adapter.currentSongs().getOrNull(position)?.let { playerViewModel.addToQueue(it) }
        }

        // Arrastre solo vertical desde el manejador de cada fila; un género no lo engancha, ver
        // CollectionSongsAdapter.reorderable (su manejador ya viene oculto).
        if (viewModel.reorderable) {
            val callback = object : ItemTouchHelper.SimpleCallback(
                ItemTouchHelper.UP or ItemTouchHelper.DOWN, ItemTouchHelper.END
            ) {
                override fun isLongPressDragEnabled() = false
                override fun onMove(
                    rv: RecyclerView,
                    vh: RecyclerView.ViewHolder,
                    target: RecyclerView.ViewHolder
                ): Boolean {
                    adapter.moveItem(vh.bindingAdapterPosition, target.bindingAdapterPosition)
                    return true
                }
                override fun getSwipeThreshold(vh: RecyclerView.ViewHolder): Float = queueGesture.swipeThreshold
                override fun getSwipeEscapeVelocity(defaultValue: Float): Float = queueGesture.swipeEscapeVelocity
                override fun onSwiped(vh: RecyclerView.ViewHolder, direction: Int) {}
                override fun clearView(rv: RecyclerView, vh: RecyclerView.ViewHolder) {
                    super.clearView(rv, vh)
                    adapter.commitReorder()
                    queueGesture.reset()
                }
                override fun onChildDraw(
                    c: Canvas,
                    rv: RecyclerView,
                    vh: RecyclerView.ViewHolder,
                    dX: Float,
                    dY: Float,
                    actionState: Int,
                    isCurrentlyActive: Boolean
                ) {
                    if (queueGesture.isQueueSwipe(actionState, vh, dX)) {
                        queueGesture.onChildDraw(c, vh, dX, onAddToQueue)
                    } else {
                        super.onChildDraw(c, rv, vh, dX, dY, actionState, isCurrentlyActive)
                    }
                }
            }
            itemTouchHelper = ItemTouchHelper(callback).also { it.attachToRecyclerView(recycler) }
        } else {
            attachSwipeToQueue(recycler, accentColor = { playerViewModel.accentTarget.value }, onAddToQueue = onAddToQueue)
        }

        toolbar.setNavigationOnClickListener {
            if (viewModel.selectedIds.value.isEmpty()) dismiss() else viewModel.clearSelection()
        }
        btnAddSongs.setOnClickListener { showAddSongs() }
        toolbar.inflateMenu(R.menu.menu_collection_detail)
        // El menú de 3 puntos tiene contenido distinto según de qué ficha se trate: para un Género
        // sigue siendo "añadir a la cola"/"añadir a lista" de toda la colección
        // (menu_collection_actions.xml, ver showCollectionMenu); para una Lista no ofrece nada aquí
        // (renombrar/borrar vive en el menú de 3 puntos de su propia fila, ver PlaylistsAdapter) así
        // que se queda oculto; para una Etiqueta PERSONALIZADA reaparece con editar/borrar
        // (menu_tag_item.xml, ver showTagMenu/currentEditableTag más abajo) — la misma acción que ya
        // ofrece su fila en TagsAdapter, para no obligar a salir de la ficha para poder tocarla.
        toolbar.menu.findItem(R.id.action_collection_menu)?.isVisible =
            viewModel.currentKind == CollectionKind.GENRE
        toolbar.menu.findItem(R.id.action_sort_collection_songs)?.isVisible = hasSortEye()
        toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_shuffle -> {
                    // Interruptor del aleatorio de ESTE tipo de ficha (todas las listas, todos los
                    // géneros o todas las etiquetas, ver CollectionShuffleStore): no reproduce nada.
                    // El icono se repinta solo con el `launch` que observa el interruptor.
                    viewModel.currentKind?.let { CollectionShuffleStore.toggle(requireContext(), it) }
                    true
                }
                R.id.action_sort_collection_songs -> {
                    val tab = when (viewModel.currentKind) {
                        CollectionKind.GENRE -> LibraryTab.GENRE_SONGS
                        CollectionKind.TAG -> LibraryTab.TAG_SONGS
                        else -> null
                    }
                    if (tab != null && parentFragmentManager.findFragmentByTag(SortDialogFragment.TAG) == null) {
                        SortDialogFragment.newInstance(tab).show(parentFragmentManager, SortDialogFragment.TAG)
                    }
                    true
                }
                R.id.action_collection_menu -> {
                    // Con selección activa este mismo botón (icono de 3 puntos) pasa a abrir el menú
                    // de la selección múltiple en vez del suyo normal (ver el `launch` de
                    // selectedIds más abajo, que además lo fuerza visible mientras dure).
                    if (viewModel.selectedIds.value.isNotEmpty()) {
                        showSelectionMenu(toolbar.findViewById<View>(R.id.action_collection_menu) ?: toolbar)
                    } else if (viewModel.currentKind == CollectionKind.TAG) {
                        currentEditableTag?.let { showTagMenu(toolbar, it) }
                    } else {
                        showCollectionMenu(toolbar, adapter)
                    }
                    true
                }
                else -> false
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                // Género/Lista lo pintan de golpe (su clave YA es el nombre); Etiqueta lo resuelve
                // buscando su id en TagsViewModel.tags, así que se colecta en vez de asignarse una
                // sola vez (ver CollectionDetailViewModel.displayTitle sobre el porqué).
                launch {
                    // Con selección activa el título se lo pisa el `launch` de selectedIds de más
                    // abajo (cuenta de seleccionadas): aquí solo se aplica si no se está
                    // seleccionando, igual que el título de DetailDialogFragment.
                    viewModel.displayTitle.collect { title ->
                        if (viewModel.selectedIds.value.isEmpty()) toolbar.title = title
                    }
                }
                // Botón "+" y X de cada fila: en una LISTA los dos se enseñan siempre (a cualquiera
                // se le puede añadir/quitar una canción). En una ETIQUETA solo con membresía real
                // (ver TagsViewModel.isEditable) -Vídeo sincronizado, Remix / Cover o una
                // personalizada-, nunca en las 3 calculadas. En un GÉNERO ninguno de los dos llega a mostrarse
                // (deriva solo de los metadatos, no se puede tocar a mano).
                when (viewModel.currentKind) {
                    CollectionKind.LISTA -> {
                        btnAddSongs.isVisible = true
                        adapter.setRemovable(true, R.string.remove_song_from_playlist_desc)
                    }
                    CollectionKind.TAG -> launch {
                        // Se colecta tagsViewModel.tags entero (no solo la actual) porque es lo que
                        // ya observa el resto de la app para esa lista, y aquí hace falta systemKey,
                        // que displayTitle no trae.
                        tagsViewModel.tags.collect { tags ->
                            val tag = tags.firstOrNull { it.id == viewModel.currentKey?.toLongOrNull() }
                            val editable = tag != null && tagsViewModel.isEditable(tag)
                            // Con selección activa el "+" se queda oculto y el menú de 3 puntos
                            // forzado visible (ver el `launch` de selectedIds más abajo): no se
                            // pisan aquí, solo se aplica la regla normal si NO se está seleccionando.
                            if (viewModel.selectedIds.value.isEmpty()) {
                                btnAddSongs.isVisible = editable
                            }
                            adapter.setRemovable(editable, R.string.remove_song_from_tag_desc)
                            // Editar/eliminar (menú de 3 puntos de la cabecera) solo para una
                            // PERSONALIZADA, mismo criterio que TagsAdapter.isCustom: las predefinidas
                            // no se pueden renombrar ni borrar.
                            val isCustom = tag != null && tag.systemKey == null && !tag.isAutoAssigned
                            currentEditableTag = if (isCustom) tag else null
                            if (viewModel.selectedIds.value.isEmpty()) {
                                toolbar.menu.findItem(R.id.action_collection_menu)?.isVisible = isCustom
                            }
                            // "Descargada recientemente" ignora el ojo (ver
                            // CollectionDetailViewModel.songs), así que no se enseña.
                            tagIgnoresSort = tag?.systemKey == SystemTagKey.RECENTLY_ADDED.name
                            if (viewModel.selectedIds.value.isEmpty()) {
                                toolbar.menu.findItem(R.id.action_sort_collection_songs)?.isVisible = hasSortEye()
                            }
                        }
                    }
                    else -> Unit
                }
                launch {
                    combine(viewModel.songs, CoverArt.revision) { list, _ -> list }.collect { list ->
                        adapter.submit(list)
                        emptyView.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
                        summaryText.text = joinNonBlank(
                            resources.getQuantityString(R.plurals.song_count, list.size, list.size),
                            TimeFormat.hhmmss(list.sumOf { it.duration })
                        )
                    }
                }
                launch {
                    combine(viewModel.albums, CoverArt.revision) { list, _ -> list }.collect { list ->
                        albumsAdapter.submit(list)
                        val visibility = if (list.isEmpty()) View.GONE else View.VISIBLE
                        recyclerAlbums.visibility = visibility
                        albumsDivider.visibility = visibility
                    }
                }
                launch { playerViewModel.currentSong.collect { recyclerAlbums.invalidate() } }
                // "Posición actual"/REANUDAR: SOLO para una Lista (ver PlaylistResumeStore). Se
                // recalcula con cada cambio de canciones/contexto de reproducción, no solo una vez,
                // para que el texto siga la pista mientras esta misma lista suena (el botón se
                // oculta entonces, pero el texto de arriba sigue vivo) y para detectar al vuelo
                // cuando deja de sonar.
                launch {
                    combine(
                        viewModel.songs,
                        playerViewModel.currentCollectionKind,
                        playerViewModel.currentPlaylistName,
                        playerViewModel.currentSong
                    ) { list, kind, playingName, _ -> Triple(list, kind, playingName) }
                        .collect { (list, kind, playingName) ->
                            val playlistName = viewModel.currentKey
                            val savedSong = if (viewModel.currentKind == CollectionKind.LISTA && playlistName != null) {
                                val savedId = PlaylistResumeStore.getLastSongId(playlistName)
                                list.firstOrNull { it.id == savedId }
                            } else {
                                null
                            }
                            if (savedSong == null) {
                                resumeBlock.visibility = View.GONE
                                return@collect
                            }
                            resumeBlock.visibility = View.VISIBLE
                            resumeText.text = getString(R.string.playlist_current_song, savedSong.title)
                            val playingThisPlaylist = kind == CollectionKind.LISTA && playingName == playlistName
                            btnResume.visibility = if (playingThisPlaylist) View.GONE else View.VISIBLE
                            btnResume.setOnClickListener {
                                val index = list.indexOfFirst { it.id == savedSong.id }
                                if (index >= 0) {
                                    playerViewModel.playCollection(list, index, playlistName, CollectionKind.LISTA)
                                }
                            }
                        }
                }
                launch {
                    // Repinta el interruptor del aleatorio al tocarlo, sin esperar a que cambie el acento.
                    val kind = viewModel.currentKind ?: return@launch
                    CollectionShuffleStore.flow(kind).collect {
                        refreshShuffleIcon(toolbar, playerViewModel.accentColor.value)
                    }
                }
                launch {
                    playerViewModel.accentColor.collect { accent ->
                        // Mismo acento que el resto de la app: el de lo que suena, no hay carátula
                        // propia de la que sacar uno (ver el comentario equivalente en
                        // DetailDialogFragment).
                        applyAccent(accent, headerBox, toolbar, summaryIcon, summaryText, resumeIcon, resumeText, btnResume)
                        scrollbar.setAccentColor(accent)
                        albumCards.setAccentColor(accent, recyclerAlbums)
                        // El botón "+" es chrome de la app (como btnCreateTag de TagsFragment), no
                        // el color propio de la etiqueta: sí le aplica la regla de amarillo dinámico.
                        btnAddSongs.backgroundTintList = ColorStateList.valueOf(accent)
                        AccentTint.contentOnAccent(btnAddSongs, accent)
                        adapter.setAccentColor(accent)
                    }
                }
                // Selección múltiple por pulsación larga (ver CollectionSongsAdapter/
                // CollectionDetailViewModel): mientras dure, el "+" se oculta y el menú de 3 puntos
                // (repurpuesto para abrir showSelectionMenu, ver el listener de arriba) se fuerza
                // visible pase lo que pase el tipo de ficha; al terminar, los dos vuelven a la regla
                // normal de cada tipo (ver el `when` de más arriba).
                launch {
                    viewModel.selectedIds.collect { ids ->
                        adapter.setSelection(ids)
                        val selecting = ids.isNotEmpty()
                        toolbar.menu.findItem(R.id.action_shuffle)?.isVisible = !selecting
                        toolbar.menu.findItem(R.id.action_sort_collection_songs)?.isVisible = !selecting && hasSortEye()
                        toolbar.menu.findItem(R.id.action_collection_menu)?.isVisible = selecting || when (viewModel.currentKind) {
                            CollectionKind.GENRE -> true
                            CollectionKind.TAG -> currentEditableTag != null
                            else -> false
                        }
                        btnAddSongs.isVisible = !selecting && when (viewModel.currentKind) {
                            CollectionKind.LISTA -> true
                            CollectionKind.TAG -> currentEditableTag != null
                            else -> false
                        }
                        toolbar.title = if (selecting) {
                            resources.getQuantityString(R.plurals.song_selection_count, ids.size, ids.size)
                        } else {
                            viewModel.displayTitle.value
                        }
                    }
                }
            }
        }
    }

    private fun applyAccent(
        accent: Int,
        headerBox: View,
        toolbar: MaterialToolbar,
        summaryIcon: ImageView,
        summaryText: TextView,
        resumeIcon: ImageView,
        resumeText: TextView,
        btnResume: MaterialButton
    ) {
        val background = DynamicColor.asBackground(accent)
        val onBackground = DynamicColor.onColor(background)

        headerBox.setBackgroundColor(background)
        toolbar.setTitleTextColor(onBackground)
        toolbar.setNavigationIconTint(onBackground)
        refreshShuffleIcon(toolbar, accent, onBackground)
        toolbar.menu.findItem(R.id.action_sort_collection_songs)?.icon?.setTint(onBackground)
        toolbar.menu.findItem(R.id.action_collection_menu)?.icon?.setTint(onBackground)
        summaryIcon.setColorFilter(onBackground)
        summaryText.setTextColor(onBackground)
        // Solo se pintan de golpe con el resto de la cabecera: su visibilidad/texto los maneja el
        // otro `launch` de arriba (ver PlaylistResumeStore), este solo repinta el color.
        resumeIcon.setColorFilter(onBackground)
        resumeText.setTextColor(onBackground)
        btnResume.setTextColor(onBackground)
        btnResume.iconTint = ColorStateList.valueOf(onBackground)
    }

    /** Si esta ficha lleva ojo de ordenar: solo género y etiqueta (una lista tiene su orden manual). */
    private fun hasSortEye(): Boolean =
        viewModel.currentKind == CollectionKind.GENRE ||
            (viewModel.currentKind == CollectionKind.TAG && !tagIgnoresSort)

    /** Si la etiqueta de esta ficha es "Descargada recientemente", que no usa el ojo. Lo fija el
     *  `collect` de `tagsViewModel.tags`. */
    private var tagIgnoresSort = false

    /**
     * Repinta `R.id.action_shuffle` con [ShuffleToggleIcon] según el interruptor de este tipo de
     * ficha (ver [CollectionShuffleStore]).
     *
     * [onBackground] se puede omitir -se recalcula a partir de [accent], igual que hace
     * [applyAccent]- para los sitios que no lo tienen ya calculado a mano (el `launch` que observa
     * el interruptor).
     */
    private fun refreshShuffleIcon(
        toolbar: MaterialToolbar,
        accent: Int,
        onBackground: Int = DynamicColor.onColor(DynamicColor.asBackground(accent))
    ) {
        val item = toolbar.menu.findItem(R.id.action_shuffle) ?: return
        val kind = viewModel.currentKind ?: return
        item.icon = ShuffleToggleIcon.build(
            requireContext(), CollectionShuffleStore.isOn(kind), DynamicColor.asBackground(accent), onBackground
        )
    }

    /** Menú de 3 puntos: añadir la colección entera a la cola o a otra lista (ver
     * menu_collection_actions.xml). Solo llega a mostrarse para un Género (ver `onViewCreated`,
     * que oculta el icono que lo abre para Lista/Etiqueta). */
    private fun showCollectionMenu(toolbar: MaterialToolbar, adapter: CollectionSongsAdapter) {
        val anchor = toolbar.findViewById<View>(R.id.action_collection_menu) ?: toolbar
        PopupMenu(requireContext(), anchor).apply {
            menuInflater.inflate(R.menu.menu_collection_actions, menu)
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    R.id.action_add_collection_to_queue -> {
                        playerViewModel.addToQueue(adapter.currentSongs())
                        true
                    }
                    R.id.action_add_collection_to_playlist -> { showAddCollectionToPlaylist(adapter); true }
                    R.id.action_rename_genre -> { showRenameGenreDialog(); true }
                    else -> false
                }
            }
            show()
        }
    }

    /**
     * Diálogo con un campo de texto para renombrar el género de esta ficha, precargado con su
     * nombre actual. A diferencia de renombrar una etiqueta ([showTagMenu]/[TagEditorDialogFragment],
     * una fila de Room con su propio id), un género es solo texto repetido en cada canción que lo
     * lleva: [CollectionDetailViewModel.renameGenre] hace el trabajo de fondo (reescribe la lista de
     * géneros de cada canción afectada) Y reapunta la ficha al nombre nuevo, así que aquí solo hace
     * falta pedirlo. Mismo patrón de campo de texto que `PlaylistsFragment.showNameDialog`.
     */
    private fun showRenameGenreDialog() {
        val currentName = viewModel.currentKey ?: return
        val accent = playerViewModel.accentTarget.value
        val input = EditText(requireContext()).apply {
            setText(currentName)
            setSelection(text.length)
            hint = getString(R.string.genre_name_hint)
            setSingleLine()
            backgroundTintList = AccentTint.underline(requireContext(), accent)
        }
        val padding = (resources.displayMetrics.density * 20).toInt()
        val dialog = AlertDialog.Builder(requireContext())
            .setTitle(R.string.action_rename)
            .setView(input, padding, padding / 2, padding, 0)
            .setNegativeButton(R.string.dialog_cancel, null)
            .setPositiveButton(R.string.dialog_ok) { _, _ ->
                viewModel.renameGenre(input.text.toString())
            }
            .create()
        dialog.setOnShowListener {
            val ok = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            ok.isEnabled = input.text.isNotBlank()
            input.doAfterTextChanged { ok.isEnabled = !it.isNullOrBlank() }
            val muted = ContextCompat.getColor(requireContext(), R.color.um_on_surface_muted)
            ok.setTextColor(
                ColorStateList(
                    arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
                    intArrayOf(muted, accent)
                )
            )
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(ColorStateList.valueOf(accent))
            AccentTint.title(dialog, accent)
        }
        dialog.show()
    }

    /** Menú de 3 puntos de la cabecera cuando la ficha es de una etiqueta PERSONALIZADA (ver el
     *  `launch` de `tagsViewModel.tags` en `onViewCreated`, que solo lo deja visible entonces):
     *  editar/borrar, mismo contenido y mismos destinos que el de su fila en TagsAdapter, para poder
     *  tocarla sin tener que salir de la ficha y volver a la pestaña Etiquetas. */
    private fun showTagMenu(toolbar: MaterialToolbar, tag: TagSummary) {
        val anchor = toolbar.findViewById<View>(R.id.action_collection_menu) ?: toolbar
        PopupMenu(requireContext(), anchor).apply {
            menuInflater.inflate(R.menu.menu_tag_item, menu)
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    R.id.action_edit_tag -> {
                        TagEditorDialogFragment.newEdit(tag).show(parentFragmentManager, TagEditorDialogFragment.TAG)
                        true
                    }
                    R.id.action_delete_tag -> { showDeleteTagDialog(tag); true }
                    else -> false
                }
            }
            show()
        }
    }

    /** Confirmación antes de borrar; misma redacción que `TagsFragment.showDeleteTagDialog`. A
     *  diferencia de esa, borrar aquí cierra también la ficha (ya no queda nada que mostrar). */
    private fun showDeleteTagDialog(tag: TagSummary) {
        val dialog = AlertDialog.Builder(requireContext())
            .setTitle(R.string.playlist_delete)
            .setMessage(TextUtils.expandTemplate(resources.getText(R.string.tag_delete_confirm), tag.name))
            .setNegativeButton(R.string.dialog_cancel, null)
            .setPositiveButton(R.string.playlist_delete) { _, _ ->
                tagsViewModel.deleteTag(tag.id)
                dismiss()
            }
            .show()
        AccentTint.buttons(dialog, playerViewModel.accentTarget.value)
    }

    /** Abre el diálogo de "añadir canciones de golpe" que toque según [CollectionDetailViewModel.currentKind]:
     *  [AddSongsToPlaylistDialogFragment] para una lista, [AddSongsToTagDialogFragment] para una
     *  etiqueta (con el botón "+" ya oculto para género y para una etiqueta calculada, ver el
     *  `launch` de `tagsViewModel.tags` de más arriba, esto no debería llegar a llamarse para
     *  ninguno de los dos). */
    private fun showAddSongs() {
        when (viewModel.currentKind) {
            CollectionKind.LISTA -> {
                val name = viewModel.currentKey ?: return
                if (parentFragmentManager.findFragmentByTag(AddSongsToPlaylistDialogFragment.TAG) == null) {
                    AddSongsToPlaylistDialogFragment.newInstance(name)
                        .show(parentFragmentManager, AddSongsToPlaylistDialogFragment.TAG)
                }
            }
            CollectionKind.TAG -> {
                if (parentFragmentManager.findFragmentByTag(AddSongsToTagDialogFragment.TAG) == null) {
                    AddSongsToTagDialogFragment.newInstance(currentTagId(), viewModel.displayTitle.value)
                        .show(parentFragmentManager, AddSongsToTagDialogFragment.TAG)
                }
            }
            else -> Unit
        }
    }

    /** [viewModel.currentKey] como `Long`, válido mientras se esté mirando una etiqueta (ver
     *  [CollectionDetailViewModel] sobre por qué la clave es el id como texto solo para
     *  [CollectionKind.TAG]). Solo lo llaman sitios que ya comprobaron `currentKind == TAG` antes -el
     *  botón "+" y la X de cada fila, ambos ocultos para lista/género/etiqueta calculada-, así que el
     *  `!!` no debería saltar nunca en la práctica. */
    private fun currentTagId(): Long = viewModel.currentKey!!.toLong()

    /** Igual que `SongsFragment.showAddToPlaylist`. */
    private fun showAddToPlaylist(song: Song) {
        if (parentFragmentManager.findFragmentByTag(AddToPlaylistDialogFragment.TAG) != null) return
        viewLifecycleOwner.lifecycleScope.launch {
            val filename = File(song.filePath).name
            val repo = PlaylistRepository.get()
            val names = repo.listPlaylistNames()
            val contained = repo.playlistsContainingAll(listOf(filename))
            val checked = BooleanArray(names.size) { names[it] in contained }
            AddToPlaylistDialogFragment.newInstance(listOf(filename), names, checked)
                .show(parentFragmentManager, AddToPlaylistDialogFragment.TAG)
        }
    }

    /** Igual que `DetailDialogFragment.showAddAlbumToPlaylist`, pero con toda la colección. */
    private fun showAddCollectionToPlaylist(adapter: CollectionSongsAdapter) {
        if (parentFragmentManager.findFragmentByTag(AddToPlaylistDialogFragment.TAG) != null) return
        viewLifecycleOwner.lifecycleScope.launch {
            val filenames = adapter.currentSongs().map { File(it.filePath).name }
            if (filenames.isEmpty()) return@launch
            val repo = PlaylistRepository.get()
            val names = repo.listPlaylistNames()
            val contained = repo.playlistsContainingAll(filenames)
            val checked = BooleanArray(names.size) { names[it] in contained }
            AddToPlaylistDialogFragment.newInstance(filenames, names, checked)
                .show(parentFragmentManager, AddToPlaylistDialogFragment.TAG)
        }
    }

    /** Confirmación antes de borrar de verdad el archivo del dispositivo (igual que en
     * DetailDialogFragment/SongsFragment). */
    // Igual que showDeleteSongDialog pero para la X de cada fila (ver el onRemove del adapter más
    // arriba): solo se llama con currentKind ya resuelto a LISTA o a una etiqueta editable, así que
    // el `else` es inalcanzable en la práctica.
    private fun showRemoveSongDialog(song: Song) {
        val (titleRes, messageRes) = when (viewModel.currentKind) {
            CollectionKind.TAG -> R.string.remove_song_from_tag_desc to R.string.remove_song_from_tag_confirm
            else -> R.string.remove_song_from_playlist_desc to R.string.remove_song_from_playlist_confirm
        }
        val dialog = AlertDialog.Builder(requireContext())
            .setTitle(titleRes)
            .setMessage(TextUtils.expandTemplate(resources.getText(messageRes), song.title))
            .setNegativeButton(R.string.dialog_cancel, null)
            .setPositiveButton(titleRes) { _, _ ->
                when (viewModel.currentKind) {
                    CollectionKind.LISTA -> playlistsViewModel.removeSongs(
                        viewModel.currentKey!!, listOf(File(song.filePath).name)
                    )
                    CollectionKind.TAG -> tagsViewModel.removeSongFromTag(song.id, currentTagId())
                    else -> Unit
                }
            }
            .show()
        AccentTint.buttons(dialog, playerViewModel.accentTarget.value)
    }

    private fun showDeleteSongDialog(song: Song) {
        val dialog = AlertDialog.Builder(requireContext())
            .setTitle(R.string.delete_song)
            .setMessage(TextUtils.expandTemplate(resources.getText(R.string.delete_song_confirm), song.title))
            .setNegativeButton(R.string.dialog_cancel, null)
            .setPositiveButton(R.string.delete_song) { _, _ -> viewModel.deleteSong(song) }
            .show()
        AccentTint.buttons(dialog, playerViewModel.accentTarget.value)
    }

    /** Menú de 3 puntos de la selección múltiple (ver menu_song_selection.xml, el mismo que usa
     *  [com.untar.ultimusic.ui.MainActivity.showSelectionMenu] para la pestaña Canciones): sin "Ir
     *  al...", que no tiene sentido para varias canciones a la vez. */
    private fun showSelectionMenu(anchor: View) {
        val ids = viewModel.selectedIds.value
        val selected = viewModel.songs.value.filter { it.id in ids }
        if (selected.isEmpty()) return
        PopupMenu(requireContext(), anchor).apply {
            menuInflater.inflate(R.menu.menu_song_selection, menu)
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    R.id.action_add_to_queue -> {
                        viewModel.clearSelection()
                        playerViewModel.addToQueue(selected)
                        true
                    }
                    R.id.action_add_to_playlist -> { showAddToPlaylistForSelection(selected); true }
                    R.id.action_edit_metadata -> { showMetadataEditorForSelection(selected); true }
                    R.id.action_edit_tags -> { showEditTagsForSelection(selected); true }
                    R.id.action_share_song -> { viewModel.clearSelection(); com.untar.ultimusic.util.ShareSong.share(requireContext(), selected); true }
                    R.id.action_delete_song -> { showDeleteDialogForSelection(selected); true }
                    else -> false
                }
            }
            show()
        }
    }

    /** Igual que [showAddToPlaylist] pero para varias canciones a la vez (ver
     *  `MainActivity.showAddToPlaylistForSelection`). */
    private fun showAddToPlaylistForSelection(selected: List<Song>) {
        viewModel.clearSelection()
        if (parentFragmentManager.findFragmentByTag(AddToPlaylistDialogFragment.TAG) != null) return
        viewLifecycleOwner.lifecycleScope.launch {
            val filenames = selected.map { File(it.filePath).name }
            val repo = PlaylistRepository.get()
            val names = repo.listPlaylistNames()
            val contained = repo.playlistsContainingAll(filenames)
            val checked = BooleanArray(names.size) { names[it] in contained }
            AddToPlaylistDialogFragment.newInstance(filenames, names, checked)
                .show(parentFragmentManager, AddToPlaylistDialogFragment.TAG)
        }
    }

    private fun showMetadataEditorForSelection(selected: List<Song>) {
        viewModel.clearSelection()
        if (parentFragmentManager.findFragmentByTag(EDITOR_TAG) == null) {
            MetadataEditorDialogFragment.newInstance(selected.map { it.id })
                .show(parentFragmentManager, EDITOR_TAG)
        }
    }

    private fun showEditTagsForSelection(selected: List<Song>) {
        viewModel.clearSelection()
        if (parentFragmentManager.findFragmentByTag(SongTagsDialogFragment.TAG) == null) {
            SongTagsDialogFragment.newInstance(selected.map { it.id })
                .show(parentFragmentManager, SongTagsDialogFragment.TAG)
        }
    }

    /** Igual que [showDeleteSongDialog] pero para varias canciones a la vez (ver
     *  `MainActivity.showDeleteDialogForSelection`). */
    private fun showDeleteDialogForSelection(selected: List<Song>) {
        viewModel.clearSelection()
        val dialog = AlertDialog.Builder(requireContext())
            .setTitle(R.string.delete_song)
            .setMessage(resources.getQuantityString(R.plurals.delete_songs_confirm, selected.size, selected.size))
            .setNegativeButton(R.string.dialog_cancel, null)
            .setPositiveButton(R.string.delete_song) { _, _ -> viewModel.deleteSongs(selected) }
            .show()
        AccentTint.buttons(dialog, playerViewModel.accentTarget.value)
    }

    companion object {
        private const val ARG_KIND = "kind"
        private const val ARG_KEY = "key"
        private const val TAG = "collectionDetail"
        private const val EDITOR_TAG = "metadataEditor"

        private fun show(manager: FragmentManager, kind: CollectionKind, key: String) {
            // Guarda anti-duplicado: dos toques rápidos abrirían dos fichas apiladas.
            val existing = manager.findFragmentByTag(TAG) as? DialogFragment
            if (existing != null) {
                // Una ficha que sigue registrada pero ya no está en pantalla (su ventana se cerró
                // sin pasar por dismiss(), p. ej. al desaparecer el género) bloqueaba para siempre
                // los toques siguientes: se descarta y se abre la nueva.
                if (existing.dialog?.isShowing == true) return
                existing.dismissAllowingStateLoss()
            }
            CollectionDetailDialogFragment().apply {
                arguments = Bundle().apply {
                    putString(ARG_KIND, kind.name)
                    putString(ARG_KEY, key)
                }
            }.show(manager, TAG)
        }

        fun showPlaylist(from: Fragment, name: String) = show(from.parentFragmentManager, CollectionKind.LISTA, name)

        fun showGenre(from: Fragment, name: String) = show(from.parentFragmentManager, CollectionKind.GENRE, name)

        /** [id], no nombre: ver la decisión de diseño de usar el id como clave de una etiqueta. */
        fun showTag(from: Fragment, id: Long) = show(from.parentFragmentManager, CollectionKind.TAG, id.toString())
    }
}
