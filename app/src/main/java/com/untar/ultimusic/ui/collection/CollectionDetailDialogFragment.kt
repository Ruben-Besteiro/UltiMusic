package com.untar.ultimusic.ui.collection

import android.content.res.ColorStateList
import android.os.Bundle
import android.view.Menu
import android.view.View
import android.widget.ImageView
import android.widget.PopupMenu
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.viewModels
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.untar.ultimusic.R
import com.untar.ultimusic.helpers.dialogs.ConfirmDialog
import com.untar.ultimusic.helpers.dialogs.NameDialog
import com.untar.ultimusic.helpers.songs.SongActions
import com.untar.ultimusic.helpers.text.TimeFormat
import com.untar.ultimusic.helpers.views.AccentTint
import com.untar.ultimusic.model.Song
import com.untar.ultimusic.model.SystemTagKey
import com.untar.ultimusic.model.TagSummary
import com.untar.ultimusic.ui.CollectionKind
import com.untar.ultimusic.ui.common.detail.Card
import com.untar.ultimusic.ui.common.detail.SongListDialogFragment
import com.untar.ultimusic.ui.common.detail.SongRowCallbacks
import com.untar.ultimusic.ui.common.detail.toCard
import com.untar.ultimusic.ui.library.AddSongsToTagDialogFragment
import com.untar.ultimusic.ui.library.DetailDialogFragment
import com.untar.ultimusic.ui.library.TagEditorDialogFragment
import com.untar.ultimusic.ui.library.TagsViewModel
import com.untar.ultimusic.ui.playlists.AddSongsToPlaylistDialogFragment
import com.untar.ultimusic.ui.playlists.PlaylistsViewModel
import com.untar.ultimusic.model.LibraryTab
import com.untar.ultimusic.util.PlaylistResumeStore
import com.untar.ultimusic.helpers.songs.joinNonBlank
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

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
 * Lo que comparte con la ficha de un álbum o artista está en [SongListDialogFragment].
 */
class CollectionDetailDialogFragment :
    SongListDialogFragment(R.layout.dialog_collection_detail, R.menu.menu_collection_detail) {

    private val viewModel: CollectionDetailViewModel by viewModels()
    private val playlistsViewModel: PlaylistsViewModel by activityViewModels()
    private val tagsViewModel: TagsViewModel by activityViewModels()

    /** La etiqueta de esta ficha, tal como está ahora; null en listas y géneros. */
    private var tag: TagSummary? = null

    private lateinit var adapter: CollectionSongsAdapter
    private lateinit var summaryIcon: ImageView
    private lateinit var summaryText: TextView
    private lateinit var resumeBlock: PlaylistResumeBlock
    private lateinit var btnAddSongs: FloatingActionButton
    private var dragHelper: ItemTouchHelper? = null

    override val songs get() = viewModel.songs

    /** Solo un género tiene álbumes (ver [CollectionDetailViewModel.albums]). */
    override val cards: Flow<List<Card>> get() = viewModel.albums.map { list -> list.map { it.toCard() } }
    override val selection get() = viewModel.selection
    override val screenTitle: CharSequence get() = viewModel.displayTitle.value
    override val collectionKind get() = viewModel.currentKind

    /** Una lista tiene su orden manual, y "Descargada recientemente" ignora el ojo (ver
     *  [CollectionDetailViewModel.songs]). */
    override val sortTab: LibraryTab?
        get() = when (viewModel.currentKind) {
            CollectionKind.GENRE -> LibraryTab.GENRE_SONGS
            CollectionKind.TAG -> LibraryTab.TAG_SONGS.takeIf { tag?.systemKey != SystemTagKey.RECENTLY_ADDED.name }
            else -> null
        }

    /** Un género tiene acciones de toda la colección, y una etiqueta PERSONALIZADA, editar y borrar. Una
     *  lista no ofrece nada aquí: renombrar y borrar viven en el menú de su propia fila (ver
     *  PlaylistsAdapter). */
    override val hasMoreMenu: Boolean
        get() = when (viewModel.currentKind) {
            CollectionKind.GENRE -> true
            CollectionKind.TAG -> isCustomTag()
            else -> false
        }

    /** Mismo criterio que TagsAdapter.isCustom: las predefinidas y las de idioma no se pueden renombrar ni
     *  borrar. */
    private fun isCustomTag(): Boolean = tag?.let { it.systemKey == null && !it.isAutoAssigned } == true

    /** Botón "+" y X de cada fila: siempre en una lista; en una etiqueta, solo con membresía real (ver
     *  TagsViewModel.isEditable); nunca en un género, que sale de los metadatos. */
    private fun canAddAndRemove(): Boolean = when (viewModel.currentKind) {
        CollectionKind.LISTA -> true
        CollectionKind.TAG -> tag?.let(tagsViewModel::isEditable) == true
        else -> false
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val args = requireArguments()
        viewModel.setTarget(
            CollectionKind.valueOf(args.getString(ARG_KIND)!!),
            args.getString(ARG_KEY)!!
        )
        viewModel.bindPlaylistSongs { name -> playlistsViewModel.songsOf(name) }
        // Igual que arriba pero para una etiqueta: TagsViewModel COMPARTIDO de la actividad, no uno
        // propio. bindTagName resuelve el nombre actual a partir del id (ver
        // CollectionDetailViewModel.displayTitle): una fila de `tags` que ya no exista devuelve
        // null, y el `map` lo convierte en cadena vacía para no dejar el título a medio pintar.
        viewModel.bindTagSongs { id -> tagsViewModel.songsOfTag(id) }
        viewModel.bindTagName { id -> tagsViewModel.tags.map { list -> list.firstOrNull { it.id == id }?.name } }
        viewModel.bindTagSystemKey { id -> tagsViewModel.tags.map { list -> list.firstOrNull { it.id == id }?.systemKey } }
    }

    override fun onContentCreated(view: View) {
        summaryIcon = view.findViewById(R.id.collectionSummaryIcon)
        summaryText = view.findViewById(R.id.collectionSummaryText)
        resumeBlock = PlaylistResumeBlock(view)
        btnAddSongs = view.findViewById(R.id.btnAddSongs)
        btnAddSongs.setOnClickListener { showAddSongs() }
    }

    override fun createAdapter(callbacks: SongRowCallbacks): CollectionSongsAdapter {
        adapter = CollectionSongsAdapter(
            reorderable = viewModel.reorderable,
            callbacks = callbacks,
            onStartDrag = { holder -> dragHelper?.startDrag(holder) },
            onReordered = { newOrder ->
                viewModel.currentKey?.let { key -> playlistsViewModel.reorder(key, newOrder.map { it.id }) }
            },
            onRemove = { song -> showRemoveSongDialog(song) }
        )
        refreshRemovable()
        return adapter
    }

    private fun refreshRemovable() = adapter.setRemovable(
        canAddAndRemove(),
        if (viewModel.currentKind == CollectionKind.TAG) R.string.remove_song_from_tag_desc
        else R.string.remove_song_from_playlist_desc
    )

    /** Un género o una etiqueta no llenan la cola de golpe: empieza con la canción tocada y se va alargando
     *  de una en una siguiendo el orden del ojo, o al azar con su aleatorio puesto (ver
     *  PlayQueue.startGrowing). Una lista sí la llena entera. */
    override fun play(songs: List<Song>, index: Int) {
        playerViewModel.playCollection(songs, index, viewModel.currentKey, viewModel.currentKind)
    }

    /** Solo puede haber UN ItemTouchHelper por RecyclerView: si la ficha se reordena, el gesto de añadir a
     *  la cola va combinado en el suyo. */
    override fun attachGestures(recycler: RecyclerView, onAddToQueue: (position: Int) -> Unit) {
        if (viewModel.reorderable) {
            dragHelper = attachPlaylistReorder(
                recycler, adapter, accentColor = { playerViewModel.accentTarget.value }, onAddToQueue
            )
        } else {
            super.attachGestures(recycler, onAddToQueue)
        }
    }

    override fun CoroutineScope.observeDetails() {
        launch { viewModel.displayTitle.collect { refreshToolbar() } }
        if (viewModel.currentKind == CollectionKind.TAG) launch {
            tagsViewModel.tags.collect { tags ->
                tag = tags.firstOrNull { it.id == viewModel.currentKey?.toLongOrNull() }
                refreshRemovable()
                refreshToolbar()
            }
        }
        if (viewModel.currentKind == CollectionKind.LISTA) launch {
            // Se recalcula con cada cambio de canciones o de lo que suena, para que el texto siga la pista
            // mientras esta misma lista suena.
            combine(
                viewModel.songs,
                playerViewModel.currentCollectionKind,
                playerViewModel.currentPlaylistName,
                playerViewModel.currentSong
            ) { list, kind, playingName, _ ->
                list to (kind == CollectionKind.LISTA && playingName == viewModel.currentKey)
            }.collect { (list, playing) -> showResume(list, playing) }
        }
    }

    /** "Posición actual" de la lista y su botón REANUDAR, que se oculta mientras [playing] (ver
     *  [PlaylistResumeStore]). */
    private fun showResume(list: List<Song>, playing: Boolean) {
        val savedId = viewModel.currentKey?.let(PlaylistResumeStore::getLastSongId)
        val index = list.indexOfFirst { it.id == savedId }
        resumeBlock.show(list.getOrNull(index), playing) { play(list, index) }
    }

    override fun onSongsShown(list: List<Song>) {
        summaryText.text = joinNonBlank(
            resources.getQuantityString(R.plurals.song_count, list.size, list.size),
            TimeFormat.hhmmss(list.sumOf { it.duration })
        )
    }

    override fun onToolbarRefreshed(menu: Menu, selecting: Boolean) {
        btnAddSongs.isVisible = !selecting && canAddAndRemove()
    }

    override fun onAccentChanged(accent: Int, onHeader: Int) {
        summaryIcon.setColorFilter(onHeader)
        summaryText.setTextColor(onHeader)
        resumeBlock.setColor(onHeader)
        // El botón "+" es chrome de la app (como btnCreateTag de TagsFragment), no el color propio de la
        // etiqueta: sí le aplica la regla de amarillo dinámico.
        btnAddSongs.backgroundTintList = ColorStateList.valueOf(accent)
        AccentTint.contentOnAccent(btnAddSongs, accent)
    }

    // --- Menús y diálogos ---

    override fun showMoreMenu(anchor: View) {
        val tag = tag
        if (viewModel.currentKind == CollectionKind.TAG) {
            if (tag != null && isCustomTag()) showTagMenu(anchor, tag)
        } else {
            showCollectionMenu(anchor)
        }
    }

    /** Menú de 3 puntos: añadir la colección entera a la cola o a otra lista (ver
     * menu_collection_actions.xml). Solo llega a mostrarse para un Género (ver [hasMoreMenu]). */
    private fun showCollectionMenu(anchor: View) {
        PopupMenu(requireContext(), anchor).apply {
            menuInflater.inflate(R.menu.menu_collection_actions, menu)
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    R.id.action_add_collection_to_queue -> {
                        playerViewModel.addToQueue(songs.value)
                        true
                    }
                    R.id.action_add_collection_to_playlist -> { showAddCollectionToPlaylist(); true }
                    R.id.action_rename_genre -> { showRenameGenreDialog(); true }
                    else -> false
                }
            }
            show()
        }
    }

    /**
     * Renombra el género. A diferencia de una etiqueta (una fila de Room con su propio id), un género es solo
     * texto repetido en cada canción que lo lleva: [CollectionDetailViewModel.renameGenre] reescribe la lista
     * de géneros de cada una Y reapunta la ficha al nombre nuevo.
     */
    private fun showRenameGenreDialog() {
        val currentName = viewModel.currentKey ?: return
        NameDialog.show(
            requireContext(), R.string.action_rename, R.string.genre_name_hint,
            playerViewModel.accentTarget.value, initial = currentName
        ) { name -> viewModel.renameGenre(name) }
    }

    /** Menú de 3 puntos de la cabecera cuando la ficha es de una etiqueta PERSONALIZADA (ver
     *  [hasMoreMenu], que solo lo deja visible entonces): editar/borrar, mismo contenido y mismos destinos que el de su fila en TagsAdapter, para poder
     *  tocarla sin tener que salir de la ficha y volver a la pestaña Etiquetas. */
    private fun showTagMenu(anchor: View, tag: TagSummary) {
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
        ConfirmDialog.show(
            requireContext(), R.string.playlist_delete,
            ConfirmDialog.textAbout(requireContext(), R.string.tag_delete_confirm, tag.name),
            playerViewModel.accentTarget.value, positive = R.string.playlist_delete
        ) {
            tagsViewModel.deleteTag(tag.id)
            dismiss()
        }
    }

    /** Abre el diálogo de "añadir canciones de golpe" que toque según [CollectionDetailViewModel.currentKind]:
     *  [AddSongsToPlaylistDialogFragment] para una lista, [AddSongsToTagDialogFragment] para una
     *  etiqueta (con el botón "+" ya oculto para género y para una etiqueta calculada, ver
     *  [canAddAndRemove], no debería llegar a llamarse para ninguno de los dos). */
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

    /** Igual que `DetailDialogFragment.showAddAlbumToPlaylist`, pero con toda la colección. */
    private fun showAddCollectionToPlaylist() {
        SongActions.showAddToPlaylist(viewLifecycleOwner, parentFragmentManager, songs.value)
    }

    // Para la X de cada fila (ver el onRemove del adapter): solo se llama con currentKind ya resuelto a LISTA o a una
    // etiqueta editable, así que el `else` es inalcanzable en la práctica.
    private fun showRemoveSongDialog(song: Song) {
        val (titleRes, messageRes) = when (viewModel.currentKind) {
            CollectionKind.TAG -> R.string.remove_song_from_tag_desc to R.string.remove_song_from_tag_confirm
            else -> R.string.remove_song_from_playlist_desc to R.string.remove_song_from_playlist_confirm
        }
        ConfirmDialog.show(
            requireContext(), titleRes,
            ConfirmDialog.textAbout(requireContext(), messageRes, song.title),
            playerViewModel.accentTarget.value, positive = titleRes
        ) {
            when (viewModel.currentKind) {
                CollectionKind.LISTA -> playlistsViewModel.removeSongs(
                    viewModel.currentKey!!, listOf(song.id)
                )
                CollectionKind.TAG -> tagsViewModel.removeSongFromTag(song.id, currentTagId())
                else -> Unit
            }
        }
    }

    companion object {
        private const val ARG_KIND = "kind"
        private const val ARG_KEY = "key"
        private const val TAG = "collectionDetail"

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
