package com.untar.ultimusic.ui.library

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.untar.ultimusic.R
import com.untar.ultimusic.helpers.lists.AlbumRow
import com.untar.ultimusic.helpers.lists.DiffedList
import com.untar.ultimusic.model.AlbumSummary

/**
 * Rejilla de álbumes: una carátula cuadrada grande con el título y el artista debajo. El número de
 * columnas no lo decide el adaptador, sino el `GridLayoutManager` que le pone [AlbumsFragment].
 */
class AlbumsAdapter(
    private val onAlbumClick: (AlbumSummary) -> Unit
) : RecyclerView.Adapter<AlbumRow>() {

    /** Ver [DiffedList]: solo se repintan las filas que cambian de verdad. */
    private val albums = DiffedList<AlbumSummary>(this) { it.id }

    fun submit(list: List<AlbumSummary>) = albums.submit(list)

    fun albumAt(position: Int): AlbumSummary? = if (position in 0 until albums.size) albums[position] else null

    override fun getItemCount(): Int = albums.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): AlbumRow {
        val inflater = LayoutInflater.from(parent.context)
        return AlbumRow(inflater.inflate(R.layout.item_album_card, parent, false))
    }

    override fun onBindViewHolder(holder: AlbumRow, position: Int) {
        holder.bind(albums[position], onAlbumClick)
    }
}
