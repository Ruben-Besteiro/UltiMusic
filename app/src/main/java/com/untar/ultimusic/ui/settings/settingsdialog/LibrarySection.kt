package com.untar.ultimusic.ui.settings.settingsdialog

import android.content.res.ColorStateList
import android.net.Uri
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.untar.ultimusic.R
import com.untar.ultimusic.data.ArtistSeparatorPreferences
import com.untar.ultimusic.data.MinDurationPreferences
import com.untar.ultimusic.helpers.dialogs.ConfirmDialog
import com.untar.ultimusic.helpers.views.IntField
import com.untar.ultimusic.model.GreylistFolder
import com.untar.ultimusic.model.LibraryRoot
import com.untar.ultimusic.services.storage.SafStorage
import com.untar.ultimusic.ui.settings.FolderPickerDialogFragment
import com.untar.ultimusic.ui.settings.GreylistAdapter
import com.untar.ultimusic.ui.settings.LibraryRootAdapter
import com.untar.ultimusic.ui.settings.SettingsViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Qué entra en la fonoteca y cómo se agrupa: carpetas, lista gris, duración mínima, separadores y artistas en "Otros". */
class LibrarySection(fragment: Fragment) : SettingsSection(fragment) {

    private val settingsViewModel: SettingsViewModel by fragment.viewModels()

    private lateinit var btnRefreshLibrary: TextView
    private lateinit var libraryRootAdapter: LibraryRootAdapter
    private lateinit var greylistAdapter: GreylistAdapter
    private lateinit var artistSeparatorsGroup: ChipGroup
    private lateinit var artistSeparatorInput: EditText
    private lateinit var minDuration: IntField

    /** El umbral de "Otros" (ver [ArtistGroupingPreferences][com.untar.ultimusic.data.ArtistGroupingPreferences]). */
    private lateinit var artistGrouping: IntField

    override fun bind(view: View) {
        btnRefreshLibrary = view.findViewById(R.id.btnRefreshLibrary)
        artistSeparatorsGroup = view.findViewById(R.id.artistSeparatorsGroup)
        artistSeparatorInput = view.findViewById(R.id.artistSeparatorInput)

        btnRefreshLibrary.setOnClickListener { settingsViewModel.refreshLibrary() }
        setupLibraryRoots(view.findViewById(R.id.libraryRootsRecycler), view.findViewById(R.id.btnAddLibraryRoot))
        setupGreylist(view.findViewById(R.id.greylistRecycler), view.findViewById(R.id.btnAddGreylistFolder))
        setupArtistSeparators(view.findViewById(R.id.btnAddArtistSeparator))
        minDuration = IntField(
            view.findViewById(R.id.minDurationValue), { MinDurationPreferences.seconds.value }, MinDurationPreferences::set
        )
        artistGrouping = IntField(
            view.findViewById(R.id.artistGroupingValue),
            { settingsViewModel.artistGroupingThreshold.value },
            settingsViewModel::setArtistGroupingThreshold
        )
    }

    override fun observe(scope: CoroutineScope) {
        scope.launch { settingsViewModel.visibleRoots.collect { libraryRootAdapter.submit(it) } }
        scope.launch { settingsViewModel.greylistFolders.collect { greylistAdapter.submit(it) } }
        scope.launch { settingsViewModel.artistGroupingThreshold.collect(artistGrouping::show) }
        scope.launch { settingsViewModel.refreshProgress.collect(::showRefreshProgress) }
        scope.launch { MinDurationPreferences.seconds.collect(minDuration::show) }
        scope.launch { ArtistSeparatorPreferences.separators.collect(::showArtistSeparators) }
    }

    override fun tint(accent: Int) {
        // Solo al terminar el fundido: setAccent hace notifyDataSetChanged.
        if (!isFinalAccent(accent)) return
        greylistAdapter.setAccent(accent)
        for (i in 0 until artistSeparatorsGroup.childCount) {
            (artistSeparatorsGroup.getChildAt(i) as? Chip)?.chipStrokeColor = ColorStateList.valueOf(accent)
        }
    }

    private fun showRefreshProgress(progress: Int?) {
        btnRefreshLibrary.isEnabled = progress == null
        btnRefreshLibrary.alpha = if (progress == null) 1f else 0.6f
        btnRefreshLibrary.text =
            if (progress == null) context.getString(R.string.settings_refresh_library)
            else context.getString(R.string.settings_refresh_library_progress, progress)
    }

    /**
     * Monta la lista de carpetas raíz adicionales, el botón que pide una carpeta NUEVA con el
     * selector del propio sistema (`ActivityResultContracts.OpenDocumentTree`: a diferencia de la
     * lista gris, aquí sí hace falta un permiso nuevo, ver [com.untar.ultimusic.services.storage.SafStorage]) y la
     * papelera de cada fila.
     */
    private fun setupLibraryRoots(container: LinearLayout, addFolderButton: View) {
        libraryRootAdapter = LibraryRootAdapter(container, onDelete = { root -> showRemoveLibraryRootDialog(root) })

        // Con null Android abriría el selector en la última carpeta usada (`UltiMusic`): se pide que
        // empiece en la raíz del almacenamiento interno, igual que los diálogos de MainActivity.
        addFolderButton.setOnClickListener {
            addLibraryRootLauncher.launch(SafStorage.musicPickerInitialUri())
        }
    }

    private val addLibraryRootLauncher =
        fragment.registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri == null) return@registerForActivityResult
            when (settingsViewModel.tryAddLibraryRoot(uri)) {
                SettingsViewModel.AddLibraryRootResult.SUCCESS -> Unit
                SettingsViewModel.AddLibraryRootResult.ALREADY_COVERED ->
                    toast(R.string.settings_library_root_error_nested)
            }
        }

    /**
     * Confirmación antes de quitar una carpeta raíz: a diferencia de la lista gris, aquí sí hay
     * riesgo real de perder datos (la próxima reconciliación borra de verdad las canciones exclusivas
     * de esa carpeta si no reaparecen con el mismo nombre en otra vigilada, ver
     * [com.untar.ultimusic.data.libraryrepository.LibraryRepository.removeLibraryRoot]).
     */
    private fun showRemoveLibraryRootDialog(root: LibraryRoot) {
        val treeUri = Uri.parse(root.path)
        val name = SafStorage.docPathOfTree(treeUri)?.substringAfterLast('/') ?: root.path
        ConfirmDialog.show(
            context, R.string.settings_library_root_delete_desc,
            ConfirmDialog.textAbout(context, R.string.settings_library_roots_remove_confirm, name),
            playerViewModel.accentTarget.value
        ) { settingsViewModel.removeLibraryRoot(treeUri) }
    }

    /**
     * Monta la lista de subcarpetas, el botón que abre el explorador de carpetas y la papelera de
     * cada fila. El resultado del explorador ([FolderPickerDialogFragment]) se escucha en el
     * `childFragmentManager`, porque se abre encima de esta pantalla con `show(fragment.childFragmentManager, ...)`.
     */
    private fun setupGreylist(recycler: RecyclerView, addFolderButton: View) {
        greylistAdapter = GreylistAdapter(
            onToggle = { folder, excluded -> settingsViewModel.setGreylistFolderExcluded(folder.path, excluded) },
            onDelete = { folder -> showRemoveGreylistFolderDialog(folder) }
        )
        recycler.layoutManager = LinearLayoutManager(context)
        recycler.adapter = greylistAdapter

        addFolderButton.setOnClickListener {
            FolderPickerDialogFragment.newInstance().show(fragment.childFragmentManager, FolderPickerDialogFragment.TAG)
        }

        fragment.childFragmentManager.setFragmentResultListener(
            FolderPickerDialogFragment.RESULT_KEY,
            fragment.viewLifecycleOwner
        ) { _, bundle ->
            bundle.getString(FolderPickerDialogFragment.RESULT_PATH)?.let(settingsViewModel::addGreylistFolder)
        }
    }

    /** Confirmación antes de quitar una subcarpeta, dejando claro que no se borra del dispositivo. */
    private fun showRemoveGreylistFolderDialog(folder: GreylistFolder) {
        val name = folder.path.substringAfterLast('/')
        ConfirmDialog.show(
            context, R.string.settings_greylist_delete_desc,
            ConfirmDialog.textAbout(context, R.string.settings_greylist_remove_confirm, name),
            playerViewModel.accentTarget.value
        ) { settingsViewModel.removeGreylistFolder(folder.path) }
    }

    private fun setupArtistSeparators(addButton: View) {
        fun add() {
            val typed = artistSeparatorInput.text.toString()
            if (ArtistSeparatorPreferences.add(typed)) {
                artistSeparatorInput.setText("")
            } else {
                toast(R.string.settings_artist_separators_invalid)
            }
        }
        addButton.setOnClickListener { add() }
        artistSeparatorInput.setOnEditorActionListener { _, _, _ -> add(); true }
    }

    private fun showArtistSeparators(separators: List<String>) {
        artistSeparatorsGroup.removeAllViews()
        val accent = playerViewModel.accentTarget.value
        separators.forEach { separator ->
            val chip = Chip(context).apply {
                text = separator
                isCloseIconVisible = true
                closeIconContentDescription = context.getString(R.string.settings_artist_separators_remove_desc, separator)
                chipStrokeColor = ColorStateList.valueOf(accent)
                chipStrokeWidth = resources.displayMetrics.density
                setOnCloseIconClickListener {
                    if (!ArtistSeparatorPreferences.remove(separator)) toast(R.string.settings_artist_separators_last)
                }
            }
            artistSeparatorsGroup.addView(chip)
        }
    }
}
