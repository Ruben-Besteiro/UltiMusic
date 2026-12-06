package com.untar.ultimusic.ui.library

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.google.android.material.imageview.ShapeableImageView
import com.untar.ultimusic.ui.common.DiffedList
import com.untar.ultimusic.R
import com.untar.ultimusic.model.PersonSummary
import com.untar.ultimusic.util.CoverArt
import com.untar.ultimusic.util.CoverLoader
import androidx.core.view.isVisible
import com.untar.ultimusic.util.CountryFlags
import com.untar.ultimusic.util.bindPersonSubscribers

/**
 * Lista de la pestaña de Artistas: una imagen circular con el nombre y, debajo, cuántos álbumes y
 * canciones tiene.
 */
class PeopleAdapter(
    private val onPersonClick: (PersonSummary) -> Unit
) : RecyclerView.Adapter<PeopleAdapter.PersonViewHolder>() {

    /** Ver [DiffedList]: solo se repintan las filas que cambian de verdad. */
    private val people = DiffedList<PersonSummary>(this) { it.id }

    fun submit(list: List<PersonSummary>) = people.submit(list)

    fun personAt(position: Int): PersonSummary? = if (position in 0 until people.size) people[position] else null

    override fun getItemCount(): Int = people.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PersonViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return PersonViewHolder(inflater.inflate(R.layout.item_person, parent, false))
    }

    override fun onBindViewHolder(holder: PersonViewHolder, position: Int) {
        holder.bind(people[position], onPersonClick)
    }

    class PersonViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val image: ShapeableImageView = itemView.findViewById(R.id.personImage)
        private val name: TextView = itemView.findViewById(R.id.personName)
        private val flag: ImageView = itemView.findViewById(R.id.personFlag)
        private val subtitle: TextView = itemView.findViewById(R.id.personSubtitle)
        private val youtubeIcon: ImageView = itemView.findViewById(R.id.personYoutubeIcon)
        private val youtubeSubscribers: TextView = itemView.findViewById(R.id.personYoutubeSubscribers)

        fun bind(person: PersonSummary, onPersonClick: (PersonSummary) -> Unit) {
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

            itemView.setOnClickListener { onPersonClick(person) }
        }
    }
}
