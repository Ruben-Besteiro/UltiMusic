package com.untar.ultimusic.helpers.lists

import android.view.View
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.google.android.material.imageview.ShapeableImageView
import com.untar.ultimusic.R
import com.untar.ultimusic.model.AlbumSummary
import com.untar.ultimusic.covers.CoverArt
import com.untar.ultimusic.covers.CoverLoader
import com.untar.ultimusic.helpers.songs.joinNonBlank
import com.untar.ultimusic.helpers.songs.unknownArtist

/** Un álbum en una lista: la tarjeta de la pestaña Álbumes (`item_album_card`) y la fila del buscador
 *  (`item_album_row`), que tienen los mismos ids. */
class AlbumRow(itemView: View) : RecyclerView.ViewHolder(itemView) {
    private val cover: ShapeableImageView = itemView.findViewById(R.id.albumCover)
    private val title: TextView = itemView.findViewById(R.id.albumTitle)
    private val subtitle: TextView = itemView.findViewById(R.id.albumSubtitle)
    private val songCount: TextView = itemView.findViewById(R.id.albumSongCount)

    fun bind(album: AlbumSummary, onClick: (AlbumSummary) -> Unit) {
        val context = itemView.context
        title.text = album.title
        subtitle.text = joinNonBlank(album.artistName ?: unknownArtist(context), album.year?.toString())
        songCount.text = context.resources.getQuantityString(R.plurals.song_count, album.songCount, album.songCount)
        cover.load(CoverArt.cover(context, album.cover), CoverLoader.get(context)) {
            error(R.drawable.cover_placeholder)
        }
        itemView.setOnClickListener { onClick(album) }
    }
}
