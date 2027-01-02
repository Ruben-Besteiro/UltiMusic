package com.untar.ultimusic.ui

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnPreDraw
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.untar.ultimusic.R
import com.untar.ultimusic.data.libraryrepository.LibraryRepository
import com.untar.ultimusic.helpers.dialogs.ConfirmDialog
import com.untar.ultimusic.helpers.network.blockedByHermeticMode
import com.untar.ultimusic.helpers.songs.SongMenu
import com.untar.ultimusic.helpers.views.SystemBars
import com.untar.ultimusic.model.LibraryTab
import com.untar.ultimusic.recount.RecountReminder
import com.untar.ultimusic.services.storage.SafStorage
import com.untar.ultimusic.ui.common.BlurredBackground
import com.untar.ultimusic.ui.common.MiniPlayerController
import com.untar.ultimusic.ui.library.DetailDialogFragment
import com.untar.ultimusic.ui.library.TagsViewModel
import com.untar.ultimusic.ui.mainactivity.MainTabs
import com.untar.ultimusic.ui.mainactivity.OpenedFileHandler
import com.untar.ultimusic.ui.mainactivity.PlaybackMessages
import com.untar.ultimusic.ui.mainactivity.StartupNotices
import com.untar.ultimusic.ui.preview.PreviewSearchDialogFragment
import com.untar.ultimusic.ui.search.SearchBarController
import com.untar.ultimusic.ui.search.SearchViewModel
import com.untar.ultimusic.ui.settings.settingsdialog.SettingsDialogFragment
import com.untar.ultimusic.ui.sort.SortDialogFragment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Clave del Bundle con la pestaña actual, para restaurarla al recrear la Activity (ver setupTabs). */
private const val STATE_SELECTED_TAB = "selected_tab"

class MainActivity : AppCompatActivity() {

    // La cola de reproducción vive en PlayerViewModel (ámbito de actividad), compartida por el
    // mini-reproductor, SongsFragment y la ventana del iPod. Al pinchar una canción se inserta en
    // la posición 0 y la reproducción siempre mira la posición actual de la cola.

    private val songsViewModel: SongsViewModel by viewModels()
    private val playerViewModel: PlayerViewModel by viewModels()

    // Ámbito de actividad: antes vivía en SearchDialogFragment (un diálogo aparte), pero al buscar
    // ahora dentro de la propia toolbar (ver SearchBarController) el ViewModel se mueve aquí con
    // ella. Se olvida solo si la Activity muere de verdad, no cada vez que se colapsa la búsqueda.
    private val searchViewModel: SearchViewModel by viewModels()

    // Ámbito de actividad, MISMA instancia que obtienen los fragmentos/diálogos con
    // activityViewModels(). Se declara aquí (y no en TagsFragment, donde vivía antes) solo para
    // conectarle el bind de abajo antes de que exista ningún fragmento — ver el comentario de
    // onCreate.
    private val tagsViewModel: TagsViewModel by viewModels()

    /** Scope de proceso para tareas best-effort que deben sobrevivir a la Activity (exportar la BD). */
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Extremo a extremo sin enableEdgeToEdge(): usa APIs obsoletas en Android 15 (ver Android
        // vitals). Barras transparentes y recorte de pantalla van en el tema (Base.Theme.UltiMusic).
        SystemBars.edgeToEdge(window)
        com.untar.ultimusic.ui.common.DialogOpenLock.install(supportFragmentManager)
        setContentView(R.layout.activity_main)
        com.untar.ultimusic.ui.common.DialogOpenLock.wrap(window)
        // Fondo con desenfoque suave donde no hay tarjetas encima (las tarjetas usan uno más fuerte).
        // Se recalcula cada vez que se elige otra imagen en Ajustes; `collectLatest` descarta el
        // cálculo a medias si se elige otra antes de que acabe.
        lifecycleScope.launch {
            com.untar.ultimusic.data.BackgroundPreferences.selected.collectLatest {
                val soft = withContext(Dispatchers.Default) { BlurredBackground.lightBackground(applicationContext) }
                findViewById<android.widget.ImageView>(R.id.mainBackground).setImageBitmap(soft)
                // Las tarjetas de las listas pintan su versión borrosa en onDraw: sin esto
                // seguirían con la imagen anterior hasta el siguiente desplazamiento.
                invalidateRecyclers(findViewById(android.R.id.content))
            }
        }
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            findViewById<View>(R.id.statusBarScrim).layoutParams.height = systemBars.top
            findViewById<View>(R.id.navBarScrim).layoutParams.height = systemBars.bottom
            findViewById<View>(R.id.statusBarScrim).requestLayout()
            findViewById<View>(R.id.navBarScrim).requestLayout()
            insets
        }

        onBackPressedDispatcher.addCallback(this, selectionBackCallback)
        setupToolbar()
        setupSearch()
        setupTabs(savedInstanceState?.getInt(STATE_SELECTED_TAB, 0) ?: 0)
        setupMiniPlayer()
        setupDynamicColor()
        startLibrary()                 /** Escaneo de la fonoteca: ya no hay que pedir ninguna carpeta **/
        requestNotificationPermissionIfNeeded()
        openedFile.onCreate(intent)    /** "Abrir con UltiMusic" desde un gestor de archivos **/
        handleRecountIntent(intent)    /** Toque en la notificación de UltiMusic Recount **/
        notices.offer(firstCreate = savedInstanceState == null)   /** Recount, actualización o valoración **/
    }

    /**
     * Con `launchMode="singleTask"` (ver el manifiesto), si la app ya estaba abierta el sistema NO
     * crea una `MainActivity` nueva: reutiliza esta y el archivo llega aquí en vez de a [onCreate].
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openedFile.onNewIntent(intent)
        handleRecountIntent(intent)
    }

    /** "Abrir con UltiMusic". */
    private val openedFile = OpenedFileHandler(this) { playerViewModel.play(it) }

    private val notices by lazy { StartupNotices(this, playerViewModel) }

    private lateinit var tabs: MainTabs

    /**
     * UltiMusic Recount, cuando llega de fuera: el usuario ha tocado la notificación de
     * diciembre (ver [RecountReminder]). El extra se consume al leerlo para que, si el
     * sistema reentrega el mismo `Intent` -al girar la pantalla, por ejemplo-, la pantalla no se
     * vuelva a abrir sola encima de lo que estuviera haciendo.
     */
    private fun handleRecountIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(RecountReminder.EXTRA_OPEN_RECOUNT, false) != true) return
        intent.removeExtra(RecountReminder.EXTRA_OPEN_RECOUNT)
        notices.openRecount()
    }

    /**
     * Permiso de la notificación de reproducción ([com.untar.ultimusic.playback.PlaybackService]).
     * Solo hace falta pedirlo a partir de Android 13 (API 33): en versiones anteriores, mostrar una
     * notificación no requiere permiso del usuario. Se pide directamente, sin diálogo de aviso
     * previo (a diferencia del de almacenamiento): es de bajo riesgo y, si se deniega, la aplicación
     * sigue funcionando exactamente igual, solo que sin notificación ni controles en la pantalla de
     * bloqueo.
     */
    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS)
            == PackageManager.PERMISSION_GRANTED
        ) return
        grantNotificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
    }

    private val grantNotificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { /* Se deniegue o
            no, no hay nada más que hacer aquí: ver el porqué en requestNotificationPermissionIfNeeded. */ }

    /**
     * Arranque de la fonoteca. Ya no hay ningún diálogo: los datos de la app viven en el
     * almacenamiento interno (ver [com.untar.ultimusic.services.storage.AppStorage]) y la carpeta de música se
     * elige desde el aviso de "no hay canciones" (ver SongsFragment) o desde Ajustes. Sin ninguna
     * carpeta concedida el escaneo no hace nada y la lista sale vacía, con ese aviso.
     */
    private fun startLibrary() {
        songsViewModel.loadIfNeeded()
        offerLegacyRootsRelinkIfNeeded()
    }

    /**
     * Al arrancar, si queda alguna canción catalogada ANTES de la migración a SAF sin
     * re-enlazar (ver [LibraryRepository.hasUnlinkedLegacySongs]), ofrece re-conceder también
     * Download/Music/una raíz propia con el mismo selector. Se pregunta como mucho una vez en la vida
     * de la instalación ([SafStorage.hasOfferedLegacyRootsRelink]): quien la salta siempre puede
     * añadir una carpeta más tarde a mano desde Ajustes > Carpetas de la fonoteca, con el mismo
     * selector.
     */
    private fun offerLegacyRootsRelinkIfNeeded() {
        if (SafStorage.hasOfferedLegacyRootsRelink(this)) return
        lifecycleScope.launch {
            if (!LibraryRepository.get(this@MainActivity).hasUnlinkedLegacySongs()) return@launch
            SafStorage.markOfferedLegacyRootsRelink(this@MainActivity)
            ConfirmDialog.show(
                this@MainActivity, R.string.relink_legacy_roots_title, getString(R.string.relink_legacy_roots_message),
                playerViewModel.accentTarget.value,
                positive = R.string.relink_legacy_roots_action, negative = R.string.relink_legacy_roots_skip
            ) { grantExtraLibraryRoot.launch(SafStorage.musicPickerInitialUri()) }
        }
    }

    private val grantExtraLibraryRoot =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri == null) return@registerForActivityResult
            lifecycleScope.launch { LibraryRepository.get(this@MainActivity).addLibraryRoot(uri) }
        }


    /** OBTENEMOS LA LISTA DE CANCIONES **/
    override fun onResume() {
        super.onResume()
        songsViewModel.loadIfNeeded()
        // Si un permiso se ha revocado/concedido fuera de la app, la lista se ajusta ya: nada que no
        // se pueda abrir se queda listado.
        lifecycleScope.launch { LibraryRepository.get(this@MainActivity).recheckRootPermissions() }
        // Estando la aplicación en segundo plano, el sistema puede haber matado el PlaybackService
        // (no está en primer plano mientras no suene nada). Lo revivimos aquí, al volver, en vez de
        // esperar a que el usuario toque una canción: así la cola y el mini-reproductor ya están de
        // vuelta cuando mira. Si el Service sigue vivo —el caso normal—, esto no hace nada.
        //
        // En el arranque en frío, después del primer fotograma: crear el Service son ~350 ms del
        // hilo principal que no tienen por qué retrasar lo primero que se ve (ver PlayerViewModel.init).
        if (firstFrameDrawn) {
            playerViewModel.ensureServiceRunning()
        } else {
            window.decorView.doOnPreDraw { decor ->
                // doOnPreDraw corre justo ANTES de dibujar ese fotograma; el post, justo después.
                decor.post {
                    firstFrameDrawn = true
                    if (!isDestroyed) playerViewModel.ensureServiceRunning()
                }
            }
        }
    }

    /** Ver onResume: si ya se ha pintado algo, el Service se puede arrancar sin esperar. */
    private var firstFrameDrawn = false

    /**
     * Al pasar a segundo plano, se pasa el WAL a `ultimusic.db` (ver
     * [LibraryRepository.checkpointDatabase]): la copia automática de Android suele hacerse con la
     * app en segundo plano, y así copia una BD completa. El scope de la app garantiza que termine
     * aunque la Activity se destruya. También guardamos qué estaba sonando: si Android
     * mata el proceso mientras la app está en segundo plano (frecuente pasado un rato), sin esto
     * `PlayerViewModel` se recrearía en blanco y la app "olvidaría" la canción, aunque la base de
     * datos siga intacta.
     */
    override fun onStop() {
        super.onStop()
        playerViewModel.savePlaybackState()
        val repository = LibraryRepository.get(this)
        appScope.launch { repository.checkpointDatabase() }
    }

    /** Fuerza a repintar las decoraciones (las tarjetas borrosas) de todas las listas bajo [view]. */
    private fun invalidateRecyclers(view: View) {
        if (view is RecyclerView) view.invalidateItemDecorations()
        if (view is ViewGroup) for (i in 0 until view.childCount) invalidateRecyclers(view.getChildAt(i))
    }

    private fun setupToolbar() {
        // El engranaje de la izquierda abre los ajustes; el "+" de la derecha, el buscador de
        // fragmentos. La barra de búsqueda del centro la engancha setupSearch().
        findViewById<View>(R.id.btnSettings).setOnClickListener { showSettings() }
        findViewById<View>(R.id.btnHelp).setOnClickListener { showPreviewSearch() }

        val btnSort = findViewById<ImageButton>(R.id.btnSort)
        btnSort.setOnClickListener {
            if (!songsViewModel.selection.isActive) showSort() else showSelectionMenu(btnSort)
        }

        val searchBar = findViewById<View>(R.id.searchBar)
        val tvSelectionCount = findViewById<TextView>(R.id.tvSelectionCount)

        // Mientras haya canciones marcadas (pulsación larga en la pestaña Canciones, ver
        // SongsAdapter/SongsFragment): el ojo de ordenar se convierte en el menú de 3 puntos de la
        // selección y la barra de búsqueda deja su hueco a "N seleccionadas". songsViewModel es la
        // MISMA instancia de ámbito de actividad que usa SongsFragment, así que esto se entera al
        // instante de cada marca/desmarca.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                songsViewModel.selection.selectedIds.collect { ids ->
                    val selecting = ids.isNotEmpty()
                    btnSort.setImageResource(if (selecting) R.drawable.ic_more_vert else R.drawable.ic_eye)
                    btnSort.contentDescription =
                        getString(if (selecting) R.string.song_selection_more else R.string.action_sort)
                    selectionBackCallback.isEnabled = selecting
                    searchBar.visibility = if (selecting) View.GONE else View.VISIBLE
                    tvSelectionCount.visibility = if (selecting) View.VISIBLE else View.GONE
                    if (selecting) {
                        tvSelectionCount.text =
                            resources.getQuantityString(R.plurals.song_selection_count, ids.size, ids.size)
                    }
                }
            }
        }
    }

    /**
     * Atrás, mientras hay una selección múltiple activa, la limpia en vez de salir de la
     * aplicación (MainActivity es la raíz). Se activa/desactiva en el `collect` de
     * [setupToolbar] según [SongsViewModel.selection].
     */
    private val selectionBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            songsViewModel.selection.clear()
        }
    }

    /** Abre el buscador de fragmentos (ver [PreviewSearchDialogFragment]). El guard evita apilar
     * dos si se toca el botón dos veces seguidas antes de que aparezca el primero. */
    private fun showPreviewSearch() {
        if (supportFragmentManager.findFragmentByTag(PreviewSearchDialogFragment.TAG) != null) return
        if (blockedByHermeticMode()) return
        PreviewSearchDialogFragment.newInstance()
            .show(supportFragmentManager, PreviewSearchDialogFragment.TAG)
    }

    /**
     * Abre el diálogo de ordenar (ver [SortDialogFragment]) de la pestaña que se esté viendo AHORA
     * en el ViewPager, no una fija: es lo que espera el usuario al tocar el ojo mientras mira, por
     * ejemplo, la pestaña de Artistas. Las posiciones del ViewPager y de [LibraryTab] van en el mismo
     * orden a propósito (ver [MainPagerAdapter]), así que basta con el índice de `values()`.
     */
    private fun showSort() {
        if (supportFragmentManager.findFragmentByTag(SortDialogFragment.TAG) != null) return
        val tab = LibraryTab.values().getOrNull(findViewById<ViewPager2>(R.id.viewPager).currentItem) ?: return
        SortDialogFragment.newInstance(tab).show(supportFragmentManager, SortDialogFragment.TAG)
    }

    /** Menú de 3 puntos de las canciones marcadas en la pestaña Canciones. */
    private fun showSelectionMenu(anchor: View) {
        SongMenu(
            this, this, supportFragmentManager, playerViewModel,
            goToAlbum = { DetailDialogFragment.showAlbum(this, it) },
            goToArtist = { DetailDialogFragment.showArtist(this, it) }
        ).showForSelection(anchor, songsViewModel.songs.value, songsViewModel.selection)
    }

    /**
     * Abre la pantalla de ajustes. La guarda del `findFragmentByTag` evita que dos toques seguidos
     * apilen dos pantallas idénticas.
     */
    private fun showSettings() {
        if (supportFragmentManager.findFragmentByTag(SettingsDialogFragment.TAG) == null) {
            SettingsDialogFragment().show(supportFragmentManager, SettingsDialogFragment.TAG)
        }
    }

    /**
     * Convierte la barra de búsqueda de la toolbar en un buscador de verdad: ver
     * [SearchBarController] para el porqué de cada pieza.
     */
    private fun setupSearch() {
        SearchBarController(
            activity = this,
            topBar = findViewById<ViewGroup>(R.id.toolbar),
            btnSettings = findViewById(R.id.btnSettings),
            btnHelp = findViewById(R.id.btnHelp),
            btnSort = findViewById(R.id.btnSort),
            searchLeadingIcon = findViewById<ImageView>(R.id.searchLeadingIcon),
            searchInput = findViewById<EditText>(R.id.searchInput),
            btnSearchClear = findViewById(R.id.btnSearchClear),
            btnSearchSql = findViewById<TextView>(R.id.btnSearchSql),
            searchBar = findViewById(R.id.searchBar),
            contentArea = findViewById<ViewGroup>(R.id.contentArea),
            browseContent = findViewById(R.id.browseContent),
            searchResultsContainer = findViewById(R.id.searchResultsContainer),
            recycler = findViewById<RecyclerView>(R.id.recyclerSearchResults),
            emptyView = findViewById<TextView>(R.id.searchEmptyView),
            lyricsRow = findViewById(R.id.searchLyricsRow),
            lyricsCheck = findViewById(R.id.searchLyricsCheck),
            viewModel = searchViewModel,
            playerViewModel = playerViewModel,
            lifecycleOwner = this
        ).bind()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_SELECTED_TAB, tabs.current)
    }

    private fun setupTabs(initialTab: Int) {
        tabs = MainTabs(this, findViewById(R.id.viewPager), findViewById(R.id.tabLayout)) { position ->
            // La selección múltiple es solo de la pestaña Canciones (posición 0, ver
            // SongsViewModel.selection): si se sale de ella, se limpia sola en vez de
            // quedarse "colgada" con el menú de 3 puntos puesto en otra pestaña.
            if (position != 0) songsViewModel.selection.clear()
        }
        tabs.setup(initialTab)
    }

    /**
     * El enganche del propio mini-reproductor (título, play/pausa, arrastre para abrir el iPod,
     * color dinámico) vive en [MiniPlayerController], compartido con
     * [com.untar.ultimusic.ui.library.DetailDialogFragment]. Los avisos de la
     * reproducción (archivo desaparecido, añadido a la cola...) son de [PlaybackMessages].
     */
    private fun setupMiniPlayer() {
        val miniPlayer = findViewById<View>(R.id.miniPlayer)
        val progress = findViewById<SeekBar>(R.id.songProgress)
        MiniPlayerController(miniPlayer, progress, playerViewModel, supportFragmentManager, this).bind()
        PlaybackMessages(this, playerViewModel).bind()
    }

    /**
     * Tiñe con el color de la canción que suena el indicador y el texto de la pestaña activa. El
     * resto de lo que antes era amarillo fijo (barra de progreso y botones del mini-reproductor) lo
     * tiñe [MiniPlayerController], compartido con la ficha de detalle.
     *
     * El color lo calcula [PlayerViewModel] a partir de la carátula (ver
     * [com.untar.ultimusic.appearance.DynamicColor]); aquí solo se aplica. Mientras no suena
     * nada vale el amarillo de siempre, así que la app arranca igual que antes.
     */
    private fun setupDynamicColor() {
        // La barra superior, la de pestañas y las franjas de las barras del sistema NO
        // siguen el acento: se quedan en el gris oscuro (um_surface) y los botones de
        // arriba en el gris claro (um_on_background) que traen de activity_main.xml.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { playerViewModel.accentColor.collect(tabs::setAccent) }
        }
    }
}
