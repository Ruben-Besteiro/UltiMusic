package com.untar.ultimusic.helpers.lists

import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.google.android.material.imageview.ShapeableImageView
import com.untar.ultimusic.R
import com.untar.ultimusic.model.PersonSummary
import com.untar.ultimusic.appearance.CountryFlags
import com.untar.ultimusic.covers.CoverArt
import com.untar.ultimusic.covers.CoverLoader
import com.untar.ultimusic.helpers.songs.bindPersonSubscribers

/** Un artista en una lista (`item_person`): la pestaña Artistas y el buscador. */
class PersonRow(itemView: View) : RecyclerView.ViewHolder(itemView) {
    private val image: ShapeableImageView = itemView.findViewById(R.id.personImage)
    private val name: TextView = itemView.findViewById(R.id.personName)
    private val flag: ImageView = itemView.findViewById(R.id.personFlag)
    private val subtitle: TextView = itemView.findViewById(R.id.personSubtitle)
    private val youtubeIcon: ImageView = itemView.findViewById(R.id.personYoutubeIcon)
    private val youtubeSubscribers: TextView = itemView.findViewById(R.id.personYoutubeSubscribers)

    fun bind(person: PersonSummary, onClick: (PersonSummary) -> Unit) {
        val context = itemView.context
        name.text = person.name
        val flagRes = CountryFlags.flagFor(person.country)
        flag.isVisible = flagRes != null
        if (flagRes != null) flag.setImageResource(flagRes)

        // "3 álbumes | 27 canciones", con el plural correcto en cada mitad. Los plurales van en
        // <plurals> de strings.xml en vez de en un if: es lo que Android espera y lo que permite
        // traducir a idiomas cuyas reglas de plural no son las del español.
        val albumsText = context.resources.getQuantityString(
            R.plurals.album_count, person.albumCount, person.albumCount
        )
        val songsText = context.resources.getQuantityString(
            R.plurals.song_count, person.songCount, person.songCount
        )
        subtitle.text = context.getString(R.string.song_subtitle_format, albumsText, songsText)
        bindPersonSubscribers(person.popularity, youtubeIcon, youtubeSubscribers)

        image.load(CoverArt.cover(context, person.cover), CoverLoader.get(context)) {
            error(R.drawable.cover_placeholder)
        }

        itemView.setOnClickListener { onClick(person) }
    }
}
