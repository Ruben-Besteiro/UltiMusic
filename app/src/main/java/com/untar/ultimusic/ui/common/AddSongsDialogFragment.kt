package com.untar.ultimusic.ui.common

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.untar.ultimusic.R
import com.untar.ultimusic.helpers.dialogs.FullScreenDialog
import com.untar.ultimusic.model.Song
import com.untar.ultimusic.ui.PlayerViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/**
 * Añadir varias canciones de golpe a algo (botón "+" de
 * [com.untar.ultimusic.ui.collection.CollectionDetailDialogFragment]): pantalla completa con un
 * buscador y las canciones que TODAVÍA no están ahí, cada una con su casilla. Se marca en LOCAL (ver
 * [SongChecklist]) y se aplica todo al pulsar el tick, así que cerrar sin confirmar no cambia nada.
 *
 * Cada subclase dice a qué se añaden: una lista o una etiqueta.
 */
abstract class AddSongsDialogFragment : DialogFragment() {

    private val playerViewModel: PlayerViewModel by activityViewModels()

    protected abstract val title: String

    /** Las canciones que se pueden añadir, filtradas por el texto del buscador. */
    protected abstract fun songs(query: Flow<String>): Flow<List<Song>>

    /** [songIds] nunca viene vacío y va en el orden de la lista. */
    protected abstract fun add(songIds: List<Long>)

    private val checklist by lazy { SongChecklist(::songs) }

    /** Para no añadirlas dos veces si se toca el tick otra vez antes de que se cierre. */
    private var applying = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        FullScreenDialog.setStyle(this)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.dialog_add_songs, container, false)

    override fun onStart() {
        super.onStart()
        FullScreenDialog.expand(dialog)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val list = view.findViewById<RecyclerView>(R.id.addSongsList)
        val emptyView = view.findViewById<View>(R.id.addSongsEmpty)
        view.findViewById<TextView>(R.id.addSongsTitle).text = title

        FullScreenDialog.avoidSystemBars(
            view.findViewById(R.id.addSongsRoot), view.findViewById(R.id.addSongsBar), keyboard = true
        )

        val adapter = SongCheckboxAdapter(onToggle = { song -> checklist.toggle(song.id) })
        list.layoutManager = LinearLayoutManager(requireContext())
        list.adapter = adapter

        view.findViewById<View>(R.id.btnCloseAddSongs).setOnClickListener { dismiss() }
        view.findViewById<View>(R.id.btnConfirmAddSongs).setOnClickListener { applyAndClose() }
        view.findViewById<EditText>(R.id.addSongsSearchInput)
            .doAfterTextChanged { text -> checklist.search(text?.toString().orEmpty()) }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    checklist.shown.collect { songs ->
                        adapter.submit(songs)
                        emptyView.isVisible = songs.isEmpty()
                    }
                }
                launch { checklist.checked.collect(adapter::setChecked) }
                launch { playerViewModel.accentColor.collect(adapter::setAccentColor) }
            }
        }
    }

    private fun applyAndClose() {
        if (applying) return
        applying = true
        lifecycleScope.launch {
            val songIds = checklist.selection()
            if (songIds.isNotEmpty()) add(songIds)
            // AllowingStateLoss: la app puede haber pasado a segundo plano mientras se leía la lista.
            dismissAllowingStateLoss()
        }
    }
}
