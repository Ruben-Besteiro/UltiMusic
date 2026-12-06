package com.untar.ultimusic.ui.library

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.google.android.material.imageview.ShapeableImageView
import com.untar.ultimusic.R
import com.untar.ultimusic.model.PersonSummary
import com.untar.ultimusic.ui.common.DiffedList
import com.untar.ultimusic.util.CoverArt
import com.untar.ultimusic.util.CoverLoader

/**
 * Carrusel horizontal de artistas de la ficha de un país (ver [DetailViewModel.artists]): la misma
 * tarjeta pequeña que el de álbumes ([DetailAlbumsAdapter]), con el número de canciones debajo del
 * nombre.
 */
class DetailArtistsAdapter(
    private val onArtistClick: (PersonSummary) -> Unit
) : RecyclerView.Adapter<DetailArtistsAdapter.ArtistViewHolder>() {

    /** Ver [DiffedList]: solo se repintan las filas que cambian de verdad. */
    private val artists = DiffedList<PersonSummary>(this) { it.id }

    fun submit(list: List<PersonSummary>) = artists.submit(list)

    fun artistAt(position: Int): PersonSummary? = if (position in 0 until artists.size) artists[position] else null

    override fun getItemCount(): Int = artists.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ArtistViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return ArtistViewHolder(inflater.inflate(R.layout.item_detail_album_card, parent, false))
    }

    override fun onBindViewHolder(holder: ArtistViewHolder, position: Int) {
        holder.bind(artists[position], onArtistClick)
    }

    class ArtistViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val image: ShapeableImageView = itemView.findViewById(R.id.albumCover)
        private val name: TextView = itemView.findViewById(R.id.albumTitle)
        private val subtitle: TextView = itemView.findViewById(R.id.albumSubtitleYear)

        init {
            image.contentDescription = itemView.context.getString(R.string.person_image_desc)
        }

        fun bind(artist: PersonSummary, onArtistClick: (PersonSummary) -> Unit) {
            val context = itemView.context
            name.text = artist.name
            subtitle.text = context.resources.getQuantityString(R.plurals.song_count, artist.songCount, artist.songCount)
            image.load(CoverArt.cover(context, artist.cover), CoverLoader.get(context)) {
                error(R.drawable.cover_placeholder)
            }
            itemView.setOnClickListener { onArtistClick(artist) }
        }
    }
}
