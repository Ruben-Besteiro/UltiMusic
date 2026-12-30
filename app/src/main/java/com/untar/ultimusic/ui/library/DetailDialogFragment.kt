package com.untar.ultimusic.ui.library

import android.graphics.Color
import android.os.Bundle
import android.text.TextUtils
import android.view.LayoutInflater
import android.view.Menu
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.viewModels
import coil.load
import com.google.android.material.imageview.ShapeableImageView
import com.untar.ultimusic.R
import com.untar.ultimusic.helpers.dialogs.NameDialog
import com.untar.ultimusic.helpers.songs.SongActions
import com.untar.ultimusic.model.PersonSummary
import com.untar.ultimusic.model.Song
import com.untar.ultimusic.ui.CollectionKind
import com.untar.ultimusic.ui.common.detail.Card
import com.untar.ultimusic.ui.common.detail.SongListDialogFragment
import com.untar.ultimusic.ui.common.detail.SongRowCallbacks
import com.untar.ultimusic.ui.common.detail.toCard
import com.untar.ultimusic.ui.common.hasTopDialog
import com.untar.ultimusic.ui.editor.AlbumEditorDialogFragment
import com.untar.ultimusic.util.CollectionShuffleStore
import com.untar.ultimusic.appearance.CountryFlags
import com.untar.ultimusic.covers.CoverArt
import com.untar.ultimusic.covers.CoverLoader
import com.untar.ultimusic.model.LibraryTab
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Ficha de un álbum, un artista o un país: cabecera con imagen y datos y, debajo, sus canciones. Cuál es se
 * pasa como argumento y lo resuelve [DetailViewModel]. Lo que comparte con la ficha de una lista, género o
 * etiqueta está en [SongListDialogFragment].
 */
class DetailDialogFragment :
    SongListDialogFragment(R.layout.dialog_library_detail, R.menu.menu_library_detail) {

    private val viewModel: DetailViewModel by viewModels()

    private lateinit var cover: ShapeableImageView
    private lateinit var infoLines: LinearLayout

    /** Color de los textos de la cabecera; se guarda para reteñir sus líneas al recrearlas. */
    private var headerTextColor: Int = Color.WHITE

    override val songs get() = viewModel.tracks

    /** Carrusel: los álbumes de un artista (vacío en un álbum) y, en un país, sus artistas en lugar de
     *  los álbumes, para no gastar el alto de dos carruseles. */
    override val cards: Flow<List<Card>>
        get() = if (viewModel.currentKind == DetailKind.COUNTRY) viewModel.artists.map { list -> list.map { it.toCard() } }
        else viewModel.albums.map { list -> list.map { it.toCard() } }

    override val selection get() = viewModel.selection

    override val screenTitle: CharSequence?
        get() = viewModel.header.value?.let {
            CountryFlags.withFlag(
                requireContext(), it.title, it.country, heightPx = (14 * resources.displayMetrics.density).toInt()
            )
        }

    override val collectionKind: CollectionKind?
        get() = when (viewModel.currentKind) {
            DetailKind.ALBUM -> CollectionKind.ALBUM
            // Un país se reproduce como un artista (cola que crece, mismo aleatorio).
            DetailKind.ARTIST, DetailKind.COUNTRY -> CollectionKind.ARTIST
            null -> null
        }

    /** Un álbum no lleva ojo: sus canciones van siempre por número de pista. */
    override val sortTab get() = LibraryTab.ARTIST_SONGS.takeIf { viewModel.sortsLikeArtist() }

    /** Un país no tiene acciones propias. */
    override val hasMoreMenu get() = viewModel.currentKind != DetailKind.COUNTRY

    /** "Ir a" la ficha en la que ya estamos no pinta nada. */
    override val hiddenSongMenuItem: Int?
        get() = when (viewModel.currentKind) {
            DetailKind.ALBUM -> R.id.action_go_to_album
            DetailKind.ARTIST -> R.id.action_go_to_artist
            DetailKind.COUNTRY, null -> null
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val args = requireArguments()
        viewModel.setTarget(
            DetailKind.valueOf(args.getString(ARG_KIND)!!),
            args.getLong(ARG_ID)
        )
    }

    override fun onContentCreated(view: View) {
        cover = view.findViewById(R.id.detailCover)
        infoLines = view.findViewById(R.id.detailInfoLines)
    }

    override fun createAdapter(callbacks: SongRowCallbacks) =
        DetailSongsAdapter(viewModel.currentKind!!, viewModel.currentAlbumId, callbacks)

    override fun play(songs: List<Song>, index: Int) {
        playerViewModel.playCollection(songs, index, collectionKind = collectionKind)
    }

    override fun CoroutineScope.observeDetails() {
        launch {
            // Con CoverArt.revision: editar solo la carátula no cambia nada en el DetailHeader que sale de
            // Room si el nombre de archivo se reutiliza, y la cabecera no se enteraría.
            combine(viewModel.header, CoverArt.revision) { header, _ -> header }.collect { header ->
                if (header != null) bindHeader(header)
                refreshToolbar()
            }
        }
    }

    // --- Cabecera ---

    private fun bindHeader(header: DetailHeader) {
        val flag = header.flag
        if (flag != null) {
            // Ficha de un país: la bandera entera en el hueco de la carátula, sin recortar.
            cover.background = null
            cover.scaleType = ImageView.ScaleType.FIT_CENTER
            cover.setImageResource(flag)
        } else {
            cover.load(CoverArt.cover(requireContext(), header.cover), CoverLoader.get(requireContext())) {
                error(R.drawable.cover_placeholder)
            }
        }

        // Las líneas de datos se crean a mano porque cuántas hay depende del tipo de ficha (un
        // álbum tiene año, un artista no) y de qué metadatos existan. Se vacía y se rehace entero:
        // son tres o cuatro vistas, no compensa la complejidad de reutilizarlas.
        infoLines.removeAllViews()
        val inflater = LayoutInflater.from(requireContext())
        header.lines.forEachIndexed { index, line ->
            val row = inflater.inflate(R.layout.item_detail_info, infoLines, false)
            row.findViewById<ImageView>(R.id.infoIcon).setImageResource(line.icon)
            row.findViewById<TextView>(R.id.infoText).text = line.text
            // Segunda forma de "ir al artista" además del menú de 3 puntos: tocar la línea de
            // artista, que en la cabecera de un álbum siempre es la primera (ver
            // DetailViewModel.toHeader).
            if (index == 0 && viewModel.currentKind == DetailKind.ALBUM) {
                row.setOnClickListener { goToAlbumArtist() }
            }
            infoLines.addView(row)
        }
        // Si el acento ya se había calculado, hay que reteñir las líneas recién creadas.
        applyTextColor()
    }

    override fun onAccentChanged(accent: Int, onHeader: Int) {
        headerTextColor = onHeader
        applyTextColor()
    }

    private fun applyTextColor() {
        for (i in 0 until infoLines.childCount) {
            val row = infoLines.getChildAt(i)
            row.findViewById<ImageView>(R.id.infoIcon)?.setColorFilter(headerTextColor)
            row.findViewById<TextView>(R.id.infoText)?.setTextColor(headerTextColor)
        }
    }

    // --- Botones de la barra ---

    override fun onToolbarRefreshed(menu: Menu, selecting: Boolean) {
        val album = !selecting && viewModel.currentKind == DetailKind.ALBUM
        menu.findItem(R.id.action_discography_album)?.isVisible = album
        menu.findItem(R.id.action_play_album)?.isVisible = album
        menu.findItem(R.id.action_discography)?.isVisible = !selecting && isRealArtist()
    }

    /** "Otros" agrupa a varios artistas a la vez: no tiene discografía que pedir ni nombre que cambiar. */
    private fun isRealArtist(): Boolean =
        viewModel.currentKind == DetailKind.ARTIST && viewModel.currentArtistId != PersonSummary.OTHERS_ARTIST_ID

    override fun onToolbarItem(itemId: Int): Boolean {
        when (itemId) {
            R.id.action_discography -> showArtistDiscography()
            R.id.action_discography_album -> showAlbumDiscography()
            R.id.action_play_album -> playAlbum()
            else -> return false
        }
        return true
    }

    private fun playAlbum() {
        val list = songs.value
        if (list.isEmpty()) return
        // Con el aleatorio de álbumes puesto, "desde el principio" no tiene sentido: la primera también
        // sale al azar (el resto ya lo baraja PlaybackService).
        play(list, if (CollectionShuffleStore.isOn(CollectionKind.ALBUM)) list.indices.random() else 0)
    }

    private fun showArtistDiscography() {
        val artistId = viewModel.currentArtistId ?: return
        val artistName = viewModel.header.value?.title ?: return
        DiscographyDialogFragment.show(this, artistId, artistName)
    }

    override fun showMoreMenu(anchor: View) {
        when (viewModel.currentKind) {
            DetailKind.ALBUM -> showAlbumMenu(anchor)
            DetailKind.ARTIST -> if (isRealArtist()) showArtistMenu(anchor)
            DetailKind.COUNTRY, null -> Unit
        }
    }

    /**
     * "Ir al artista" desde una ficha de álbum: el álbum en sí no guarda un artista con id (solo
     * el nombre ya resuelto para pintar, ver [DetailViewModel.toHeader]), así que se coge el primer
     * artista de la primera canción que lo tenga. La usan tanto el menú de 3 puntos como el toque en
     * la línea de artista de la cabecera (ver [bindHeader]).
     */
    private fun goToAlbumArtist() {
        songs.value.firstNotNullOfOrNull { it.artists.firstOrNull() }
            ?.let { showArtist(this, it.id) }
    }

    /**
     * Discografía de la ficha de ÁLBUM (botón de disco+lupa de la toolbar, ver
     * `menu_library_detail.xml`): mismo diálogo que el de la ficha de artista
     * ([DiscographyDialogFragment]), pero acotado a este único álbum en vez de a todo el catálogo
     * del artista (ver [DiscographyDialogFragment.showForAlbum]). El artista sale igual que en
     * [goToAlbumArtist]: el álbum en sí no guarda uno con id, así que se coge el primero que traiga
     * alguna de sus canciones.
     */
    private fun showAlbumDiscography() {
        val artist = songs.value.firstNotNullOfOrNull { it.artists.firstOrNull() } ?: return
        val albumTitle = viewModel.header.value?.title ?: return
        DiscographyDialogFragment.showForAlbum(this, artist.id, artist.name, albumTitle)
    }

    /** Menú de 3 puntos de la ficha de álbum. */
    private fun showAlbumMenu(anchor: View) {
        PopupMenu(requireContext(), anchor).apply {
            menuInflater.inflate(R.menu.menu_album_actions, menu)
            // Solo tiene sentido si alguna canción del álbum trae un artista enlazado (ver el mismo
            // filtro en SongsAdapter para el menú de una canción suelta).
            menu.findItem(R.id.action_go_to_artist)?.isVisible =
                songs.value.any { it.artists.isNotEmpty() }
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    R.id.action_add_album_to_playlist -> { showAddAlbumToPlaylist(); true }
                    R.id.action_add_album_to_queue -> {
                        playerViewModel.addToQueue(songs.value)
                        true
                    }
                    R.id.action_go_to_artist -> { goToAlbumArtist(); true }
                    R.id.action_edit_album -> {
                        val albumId = viewModel.currentAlbumId ?: return@setOnMenuItemClickListener true
                        if (parentFragmentManager.findFragmentByTag(ALBUM_EDITOR_TAG) == null) {
                            AlbumEditorDialogFragment.newInstance(albumId)
                                .show(parentFragmentManager, ALBUM_EDITOR_TAG)
                        }
                        true
                    }
                    R.id.action_delete_album -> { showDeleteAlbumDialog(); true }
                    else -> false
                }
            }
            show()
        }
    }

    /** Menú de 3 puntos de la ficha de artista: de momento solo "Renombrar" (ver
     *  menu_artist_actions.xml/showRenameArtistDialog). */
    private fun showArtistMenu(anchor: View) {
        PopupMenu(requireContext(), anchor).apply {
            menuInflater.inflate(R.menu.menu_artist_actions, menu)
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    R.id.action_rename_artist -> { showRenameArtistDialog(); true }
                    else -> false
                }
            }
            show()
        }
    }

    /** Renombra al artista. El nombre es una fila propia de Room, no texto suelto en cada canción, así que
     *  se refleja solo en TODA la app en cuanto se guarda, esta ficha incluida. */
    private fun showRenameArtistDialog() {
        val currentName = viewModel.header.value?.title ?: return
        NameDialog.show(
            requireContext(), R.string.action_rename, R.string.artist_name_hint,
            playerViewModel.accentTarget.value, initial = currentName
        ) { name -> if (name != currentName) viewModel.renameArtist(name) }
    }

    /**
     * "Añadir a lista" para el álbum entero: mismo diálogo de casillas que para una canción
     * suelta (ver [SongActions.showAddToPlaylist]), pero con TODAS las canciones del álbum, en el
     * orden de sus números de pista. Una casilla sale marcada cuando esa lista ya contiene el álbum COMPLETO.
     */
    private fun showAddAlbumToPlaylist() {
        SongActions.showAddToPlaylist(viewLifecycleOwner, parentFragmentManager, songs.value)
    }

    /** Confirmación antes de borrar TODAS las canciones del álbum del dispositivo. */
    private fun showDeleteAlbumDialog() {
        val title = viewModel.header.value?.title ?: return
        val message = TextUtils.expandTemplate(resources.getText(R.string.delete_album_confirm), title)
        SongActions.confirmDelete(requireContext(), songs.value, playerViewModel.accentTarget.value, message) { dismiss() }
    }

    companion object {
        private const val ARG_KIND = "kind"
        private const val ARG_ID = "id"
        private const val TAG = "libraryDetail"
        private const val ALBUM_EDITOR_TAG = "albumEditor"

        private fun show(manager: FragmentManager, kind: DetailKind, id: Long) {
            // Guarda anti-duplicado: dos toques rápidos abrirían dos fichas apiladas.
            // hasTopDialog y no findFragmentByTag: si la ficha de debajo (abierta antes del iPod)
            // sigue viva, "ir al artista/álbum" desde el iPod no abría nada.
            if (manager.hasTopDialog(TAG)) return
            DetailDialogFragment().apply {
                arguments = Bundle().apply {
                    putString(ARG_KIND, kind.name)
                    putLong(ARG_ID, id)
                }
            }.show(manager, TAG)
        }

        // childFragmentManager, no parentFragmentManager: cuando `from` es OTRA DetailDialogFragment
        // (navegando de un artista a un álbum suyo, o de un álbum a uno de sus artistas), las dos
        // fichas compartirían el mismo parentFragmentManager y por tanto el mismo TAG, y la guarda
        // anti-duplicado de arriba impediría abrir la segunda (encontraría la primera ya puesta con
        // ese tag). Con childFragmentManager cada ficha abre la siguiente en un manager propio, así
        // que se pueden apilar sin límite y el botón atrás de cada una solo cierra la suya.
        fun showAlbum(from: Fragment, albumId: Long) = show(from.childFragmentManager, DetailKind.ALBUM, albumId)

        fun showArtist(from: Fragment, artistId: Long) =
            show(from.childFragmentManager, DetailKind.ARTIST, artistId)

        /** Ficha de un país (pestaña de Artistas con "Ver países", ver CountrySummary). */
        fun showCountry(from: Fragment, code: String) =
            show(from.childFragmentManager, DetailKind.COUNTRY, countryId(code))

        // Mismo par de arriba, pero para abrirla desde una Activity en vez de un Fragment: la
        // barra de búsqueda de MainActivity ya no vive dentro de un diálogo (ver
        // com.untar.ultimusic.ui.search.SearchBarController), así que no tiene un
        // parentFragmentManager del que tirar.
        fun showAlbum(from: FragmentActivity, albumId: Long) =
            show(from.supportFragmentManager, DetailKind.ALBUM, albumId)

        fun showArtist(from: FragmentActivity, artistId: Long) =
            show(from.supportFragmentManager, DetailKind.ARTIST, artistId)
    }
}
