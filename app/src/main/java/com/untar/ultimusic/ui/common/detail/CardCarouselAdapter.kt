package com.untar.ultimusic.ui.common.detail

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.google.android.material.imageview.ShapeableImageView
import com.untar.ultimusic.R
import com.untar.ultimusic.helpers.lists.DiffedList
import com.untar.ultimusic.model.AlbumSummary
import com.untar.ultimusic.model.PersonSummary
import com.untar.ultimusic.model.Song
import com.untar.ultimusic.covers.CoverArt
import com.untar.ultimusic.covers.CoverLoader
import com.untar.ultimusic.covers.CoverRef

/** Una tarjeta del carrusel de una ficha: un álbum (con su año debajo) o un artista (con sus canciones). */
sealed interface Card {
    val id: Long

    data class Album(override val id: Long, val title: String, val year: Int?, val cover: CoverRef) : Card
    data class Artist(override val id: Long, val name: String, val songCount: Int, val cover: CoverRef) : Card

    /** ¿Es el álbum que contiene [song], o uno de los artistas que la cantan? */
    fun isOf(song: Song): Boolean = when (this) {
        is Album -> song.albums.any { it.album.id == id }
        is Artist -> song.artists.any { it.id == id }
    }
}

fun AlbumSummary.toCard(): Card = Card.Album(id, title, year, cover)

fun PersonSummary.toCard(): Card = Card.Artist(id, name, songCount, cover)

/** Carrusel horizontal de tarjetas pequeñas de una ficha: los álbumes de un artista o género, o los
 *  artistas de un país. */
class CardCarouselAdapter(private val onClick: (Card) -> Unit) : RecyclerView.Adapter<CardCarouselAdapter.CardViewHolder>() {

    /** Ver [DiffedList]: solo se repintan las tarjetas que cambian de verdad. */
    private val cards = DiffedList<Card>(this) { it.id }

    fun submit(list: List<Card>) = cards.submit(list)

    fun cardAt(position: Int): Card? = cards.items.getOrNull(position)

    override fun getItemCount(): Int = cards.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): CardViewHolder =
        CardViewHolder(LayoutInflater.from(parent.context).inflate(R.layout.item_detail_album_card, parent, false))

    override fun onBindViewHolder(holder: CardViewHolder, position: Int) = holder.bind(cards[position], onClick)

    class CardViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val image: ShapeableImageView = itemView.findViewById(R.id.albumCover)
        private val title: TextView = itemView.findViewById(R.id.albumTitle)
        private val subtitle: TextView = itemView.findViewById(R.id.albumSubtitleYear)

        fun bind(card: Card, onClick: (Card) -> Unit) {
            val context = itemView.context
            val cover = when (card) {
                is Card.Album -> {
                    title.text = card.title
                    subtitle.text = card.year?.toString().orEmpty()
                    image.contentDescription = context.getString(R.string.album_cover_desc)
                    card.cover
                }
                is Card.Artist -> {
                    title.text = card.name
                    subtitle.text =
                        context.resources.getQuantityString(R.plurals.song_count, card.songCount, card.songCount)
                    image.contentDescription = context.getString(R.string.person_image_desc)
                    card.cover
                }
            }
            image.load(CoverArt.cover(context, cover), CoverLoader.get(context)) {
                error(R.drawable.cover_placeholder)
            }
            itemView.setOnClickListener { onClick(card) }
        }
    }
}
