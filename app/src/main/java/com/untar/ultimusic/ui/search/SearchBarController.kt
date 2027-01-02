package com.untar.ultimusic.ui.search

import android.content.res.ColorStateList
import android.transition.AutoTransition
import android.transition.Transition
import android.transition.TransitionListenerAdapter
import android.transition.TransitionManager
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.checkbox.MaterialCheckBox
import com.untar.ultimusic.R
import com.untar.ultimusic.covers.CoverArt
import com.untar.ultimusic.helpers.lists.attachScrollbarDrag
import com.untar.ultimusic.helpers.lists.attachSwipeToQueue
import com.untar.ultimusic.helpers.songs.SongMenu
import com.untar.ultimusic.helpers.views.Keyboard
import com.untar.ultimusic.model.Song
import com.untar.ultimusic.ui.PlayerViewModel
import com.untar.ultimusic.ui.common.BlurredBackground
import com.untar.ultimusic.ui.common.followImageColor
import com.untar.ultimusic.ui.common.highlightNowPlaying
import com.untar.ultimusic.ui.library.DetailDialogFragment
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

private const val ANIM_DURATION_MS = 180L

/**
 * Convierte la barra de búsqueda de [com.untar.ultimusic.ui.MainActivity] en un buscador de verdad,
 * sin pasar por un diálogo aparte: antes tocar la lupa abría un `SearchDialogFragment` a pantalla
 * completa, con su propia caja de texto; ahora la caja ES la barra de la toolbar, y lo único que
 * cambia al "abrir" el buscador es qué hay debajo de ella.
 *
 * Al tocar la barra ([expand]):
 * - El engranaje, la ayuda y "más opciones" desaparecen (`GONE`); como la barra es el único hijo
 *   con `layout_weight` de esa fila, se estira sola para ocupar el hueco que dejan libre. El icono
 *   de la lupa pasa a ser una flecha "atrás" que colapsa el buscador.
 * - `browseContent` (pestañas + reproductor) se cambia por `searchResultsContainer` (la lista de
 *   resultados), igual que hacía el diálogo pero sin abrir una ventana nueva.
 * - El botón "atrás" del sistema queda enganchado para colapsar en vez de cerrar la Activity
 *   mientras el buscador esté abierto (ver [backCallback]).
 *
 * Las dos transiciones usan [TransitionManager] (de plataforma, no hace falta la librería
 * `androidx.transition`) para que el cambio de anchos y visibilidades se anime solo, en vez de dar
 * un salto brusco.
 *
 * Todo el filtrado real lo sigue haciendo [SearchViewModel]; esta clase solo pinta lo que él calcula
 * y decide qué pasa al pulsar cada resultado, exactamente igual que hacía el diálogo anterior
 * (canción: suena con las demás encontradas detrás; álbum/artista: abre su ficha encima).
 */
class SearchBarController(
    private val activity: FragmentActivity,
    private val topBar: ViewGroup,
    private val btnSettings: View,
    private val btnHelp: View,
    private val btnSort: View,
    private val searchLeadingIcon: ImageView,
    private val searchInput: EditText,
    private val btnSearchClear: View,
    private val btnSearchSql: TextView,
    private val searchBar: View,
    private val contentArea: ViewGroup,
    private val browseContent: View,
    private val searchResultsContainer: View,
    private val recycler: RecyclerView,
    private val emptyView: TextView,
    private val lyricsRow: View,
    private val lyricsCheck: MaterialCheckBox,
    private val viewModel: SearchViewModel,
    private val playerViewModel: PlayerViewModel,
    private val lifecycleOwner: LifecycleOwner
) {
    private var expanded = false

    private lateinit var adapter: SearchAdapter

    /** Modo SQL: la caja es una consola contra la BD en vez de un buscador (ver [setSqlMode]). */
    private val sql = SqlModeController(
        activity, searchInput, searchBar, btnSearchSql, emptyView, viewModel, playerViewModel,
        isExpanded = { expanded },
        showRows = { adapter.submit(it) }
    )

    /** Habilitado solo mientras el buscador está abierto (ver [expand] / [collapse]). */
    private val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = collapse()
    }

    fun bind() {
        activity.onBackPressedDispatcher.addCallback(lifecycleOwner, backCallback)

        lifecycleOwner.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) = sql.dismissSuggestions()
        })

        val songMenu = SongMenu(
            activity, lifecycleOwner, activity.supportFragmentManager, playerViewModel,
            goToAlbum = {
                hideKeyboard()
                DetailDialogFragment.showAlbum(activity, it)
            },
            goToArtist = {
                hideKeyboard()
                DetailDialogFragment.showArtist(activity, it)
            }
        )
        adapter = SearchAdapter(
            onSongClick = ::playFromResults,
            onMenu = { anchor, song -> songMenu.show(anchor, song) },
            onAlbumClick = { album ->
                hideKeyboard()
                DetailDialogFragment.showAlbum(activity, album.id)
            },
            onPersonClick = { person ->
                hideKeyboard()
                DetailDialogFragment.showArtist(activity, person.id)
            }
        )
        recycler.layoutManager = LinearLayoutManager(activity)
        recycler.adapter = adapter

        // Misma barra de scroll arrastrable que las pestañas, sin la burbuja de la letra: los
        // resultados no van en orden alfabético sino agrupados por secciones (ver ScrollbarDrag).
        val scrollbar = recycler.attachScrollbarDrag()
        scrollbar.highlightNowPlaying(activity, playerViewModel) { pos, song, _, _ ->
            when (val row = adapter.resultAt(pos)) {
                is SearchResult.SongRow -> row.song.id == song.id
                is SearchResult.AlbumRow -> song.albums.any { it.album.id == row.album.id }
                is SearchResult.PersonRow -> song.artists.any { it.id == row.person.id }
                else -> false
            }
        }

        // Arrastrar una fila de canción hacia la derecha la añade a la cola, como en la pestaña
        // Canciones (ver SwipeToQueue.kt); las filas de cabecera/álbum/persona no responden (ver
        // SearchAdapter.songAt).
        attachSwipeToQueue(
            recycler,
            accentColor = { playerViewModel.accentTarget.value },
            canSwipe = { position -> adapter.songAt(position) != null }
        ) { position -> adapter.songAt(position)?.let { playerViewModel.addToQueue(it) } }

        // Tocar cualquier punto de la píldora (o la propia caja) expande el buscador y le da el
        // foco; la flecha/lupa de la izquierda, en cambio, colapsa cuando ya está expandido.
        searchInput.setOnClickListener { expand() }
        searchInput.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) {
                expand()
                sql.onFocus()
            } else if (sql.isOn) {
                // Perder el foco es el momento en que se ejecuta el comando.
                sql.dismissSuggestions()
                sql.execute()
            }
        }
        searchInput.setOnEditorActionListener { _, actionId, _ ->
            if (sql.isOn && actionId == EditorInfo.IME_ACTION_SEARCH) {
                sql.dismissSuggestions()
                hideKeyboard()
                sql.execute()
                true
            } else false
        }
        searchLeadingIcon.setOnClickListener { if (expanded) collapse() else expand() }
        btnSearchSql.setOnClickListener { setSqlMode(!sql.isOn) }

        searchInput.doAfterTextChanged { text ->
            val query = text?.toString().orEmpty()
            if (sql.isOn) sql.updateSuggestions() else viewModel.setQuery(query)
            btnSearchClear.isVisible = query.isNotEmpty()
        }
        btnSearchClear.setOnClickListener {
            searchInput.setText("")
            searchInput.requestFocus()
        }

        // El estado vive en el ViewModel: se queda como esté hasta que se desmarque o se cierre la app.
        lyricsCheck.setOnCheckedChangeListener { _, checked -> viewModel.setLyricsMode(checked) }
        lyricsRow.setOnClickListener { lyricsCheck.toggle() }
        lyricsRow.findViewById<TextView>(R.id.searchLyricsLabel)
            .followImageColor(lifecycleOwner, BlurredBackground.textColor)

        lifecycleOwner.lifecycleScope.launch {
            lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.lyricsMode.collect { on ->
                        if (lyricsCheck.isChecked != on) lyricsCheck.isChecked = on
                        if (!sql.isOn) showEmptyMessage(viewModel.found.value)
                    }
                }
                launch {
                    viewModel.found.collect { found ->
                        if (sql.isOn) return@collect
                        adapter.submit(found.rows)
                        showEmptyMessage(found)
                    }
                }
                launch { viewModel.sqlOutcome.collect { if (sql.isOn) sql.render() } }
                launch { viewModel.sqlSchema.collect { if (sql.isOn) sql.updateSuggestions() } }
                launch {
                    // Ver el comentario de CoverArt.revision: los resultados salen de las mismas
                    // listas de Canciones/Álbumes/Artistas, así que sufren la misma laguna si solo
                    // cambia una carátula reutilizando su nombre de archivo. Va aparte de los
                    // resultados porque el adaptador ahora compara listas (DiffUtil): reenviarle la
                    // misma lista no repintaría nada.
                    CoverArt.revision.collect { adapter.refreshCovers() }
                }
                // Los títulos de sección y la barra de scroll van con el color de la canción que
                // suena, como en las pestañas.
                launch {
                    playerViewModel.accentColor.collect { accent ->
                        adapter.setAccent(accent)
                        scrollbar.setAccentColor(accent)
                        sql.updateToggleColor()
                    }
                }
                // Sin marcar va sobre la foto de fondo, como su texto.
                launch {
                    combine(playerViewModel.accentColor, BlurredBackground.textColor, ::Pair).collect { (accent, onImage) ->
                        lyricsCheck.buttonTintList = ColorStateList(
                            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                            intArrayOf(accent, onImage ?: activity.getColor(R.color.um_on_surface_muted))
                        )
                    }
                }
            }
        }
    }

    private fun expand() {
        if (expanded) return
        expanded = true
        backCallback.isEnabled = true
        // Empieza a preparar el índice ya, mientras se anima la barra y sale el teclado: así la
        // primera tecla no espera (ver SearchViewModel.setActive).
        viewModel.setActive(true)

        // Mientras dura la animación se recoloca el scroll interno del campo en cada fotograma: la
        // transición le cambia el tamaño sin volver a maquetarlo, así que el EditText no recalcula su
        // desplazamiento y, en idiomas RTL (cursor a la derecha), el texto de ayuda se iba hacia el
        // centro a medida que la barra crecía y luego saltaba a su sitio.
        val keepTextInPlace = ViewTreeObserver.OnPreDrawListener {
            searchInput.scrollTo(0, 0)
            searchInput.bringPointIntoView(searchInput.selectionStart.coerceAtLeast(0))
            true
        }
        searchInput.viewTreeObserver.addOnPreDrawListener(keepTextInPlace)
        val expandTransition = AutoTransition().setDuration(ANIM_DURATION_MS)
        expandTransition.addListener(object : TransitionListenerAdapter() {
            override fun onTransitionEnd(transition: Transition) = finish()
            override fun onTransitionCancel(transition: Transition) = finish()
            private fun finish() {
                searchInput.viewTreeObserver.removeOnPreDrawListener(keepTextInPlace)
                searchInput.scrollTo(0, 0)
                searchInput.bringPointIntoView(searchInput.selectionStart.coerceAtLeast(0))
            }
        })
        TransitionManager.beginDelayedTransition(topBar, expandTransition)
        btnSettings.visibility = View.GONE
        btnHelp.visibility = View.GONE
        btnSort.visibility = View.GONE
        searchLeadingIcon.setImageResource(R.drawable.ic_arrow_back)
        searchLeadingIcon.contentDescription = activity.getString(R.string.search_back)
        btnSearchSql.visibility = View.VISIBLE
        sql.updateToggleColor()

        TransitionManager.beginDelayedTransition(contentArea, AutoTransition().setDuration(ANIM_DURATION_MS))
        browseContent.visibility = View.GONE
        searchResultsContainer.visibility = View.VISIBLE

        showEmptyMessage(viewModel.found.value)
        searchInput.post { Keyboard.show(searchInput) }
    }

    private fun collapse() {
        if (!expanded) return
        expanded = false
        backCallback.isEnabled = false

        // Antes de soltar el foco: si no, el modo SQL intentaría ejecutar lo que hubiera escrito.
        setSqlMode(false)
        btnSearchSql.visibility = View.GONE

        hideKeyboard()
        searchInput.clearFocus()
        searchInput.setText("") // dispara doAfterTextChanged -> viewModel.setQuery("")
        viewModel.setActive(false)

        TransitionManager.beginDelayedTransition(topBar, AutoTransition().setDuration(ANIM_DURATION_MS))
        btnSettings.visibility = View.VISIBLE
        btnHelp.visibility = View.VISIBLE
        btnSort.visibility = View.VISIBLE
        searchLeadingIcon.setImageResource(R.drawable.ic_search)
        searchLeadingIcon.contentDescription = activity.getString(R.string.action_search)

        TransitionManager.beginDelayedTransition(contentArea, AutoTransition().setDuration(ANIM_DURATION_MS))
        searchResultsContainer.visibility = View.GONE
        browseContent.visibility = View.VISIBLE
    }

    /** Mensaje del hueco central: cambia según si aún no se ha escrito nada o si no hay resultados. */
    private fun showEmptyMessage(found: SearchViewModel.Found) {
        emptyView.isVisible = found.rows.isEmpty()
        // La casilla solo está disponible con la lista vacía (recién abierto o sin resultados).
        lyricsRow.isVisible = found.rows.isEmpty() && !sql.isOn
        if (found.rows.isNotEmpty()) return
        emptyView.setTextColor(BlurredBackground.centerTextColor.value ?: activity.getColor(R.color.um_on_background))

        val query = viewModel.query.value.trim()
        emptyView.text =
            if (query.isEmpty() || found.query.isEmpty()) activity.getString(
                if (viewModel.lyricsMode.value) R.string.search_prompt_lyrics else R.string.search_prompt
            )
            else activity.getString(R.string.search_no_results, query)
    }

    /** Entra o sale del modo SQL (ver [SqlModeController]); al salir vuelve lo que hubiera buscado. */
    private fun setSqlMode(on: Boolean) {
        if (sql.isOn == on) return
        if (on) lyricsRow.isVisible = false // al salir, showEmptyMessage decide si se muestra
        sql.setOn(on)
        if (!on && expanded) {
            adapter.submit(viewModel.found.value.rows)
            showEmptyMessage(viewModel.found.value)
        }
    }

    /**
     * Reproduce la canción pulsada dejando el resto de canciones encontradas detrás, en el mismo
     * orden en que se ven (igual que un álbum: `playCollection`, no `play`).
     */
    private fun playFromResults(song: Song) {
        val songs = viewModel.matchedSongs
        val index = songs.indexOfFirst { it.id == song.id }
        if (index >= 0) playerViewModel.playCollection(songs, index)
    }

    /** Recoge el teclado. Hace falta antes de abrir una ficha encima (álbum/artista). */
    private fun hideKeyboard() = Keyboard.hide(searchInput)
}
