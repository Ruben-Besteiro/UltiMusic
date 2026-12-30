package com.untar.ultimusic.ui.common.detail

import android.annotation.SuppressLint
import android.view.View
import androidx.recyclerview.widget.RecyclerView
import com.untar.ultimusic.helpers.lists.DiffedList
import com.untar.ultimusic.model.Song
import com.untar.ultimusic.appearance.DynamicColor

/** Lo que avisa una fila de canción de una ficha: toque, pulsación larga (con su posición) y botón de
 *  3 puntos. */
class SongRowCallbacks(
    val onClick: (position: Int) -> Unit,
    val onLongClick: (position: Int) -> Unit,
    val onMenu: (anchor: View, song: Song) -> Unit
)

/** Lo común a las listas de canciones de las fichas: las canciones, cuáles están marcadas y el color
 *  de la marca. Cómo es cada fila lo pone la subclase. */
abstract class SongListAdapter<VH : RecyclerView.ViewHolder> : RecyclerView.Adapter<VH>() {

    protected val songs: MutableList<Song> = mutableListOf()

    /** Ids de las canciones marcadas; no vacío = selección múltiple activa. */
    protected var selectedIds: Set<Long> = emptySet()
        private set

    protected var accentColor: Int = DynamicColor.DEFAULT
        private set

    @SuppressLint("NotifyDataSetChanged")
    fun submit(list: List<Song>) {
        songs.clear()
        songs.addAll(list)
        notifyDataSetChanged()
    }

    fun setSelection(ids: Set<Long>) {
        if (selectedIds == ids) return
        selectedIds = ids
        repaintRows()
    }

    fun setAccentColor(color: Int) {
        if (accentColor == color) return
        accentColor = color
        if (selectedIds.isNotEmpty()) repaintRows()   // solo lo lleva la marca de selección
    }

    /** Las canciones en el orden en que se ven. */
    fun currentSongs(): List<Song> = songs.toList()

    fun songAt(position: Int): Song? = songs.getOrNull(position)

    override fun getItemCount(): Int = songs.size

    /** Sin notifyDataSetChanged: repinta en el sitio las filas que ya hay, sin rehacer la lista. */
    private fun repaintRows() = notifyItemRangeChanged(0, itemCount, DiffedList.PAYLOAD_REBIND)
}
