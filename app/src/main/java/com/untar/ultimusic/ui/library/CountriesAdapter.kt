package com.untar.ultimusic.ui.library

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.untar.ultimusic.R
import com.untar.ultimusic.helpers.lists.DiffedList
import com.untar.ultimusic.model.CountrySummary
import com.untar.ultimusic.appearance.CountryFlags

/**
 * Lista de la pestaña de Artistas con "Ver países" marcado (ver [LibraryViewModel.showCountries]):
 * la misma fila que un artista (item_person.xml), con la bandera entera en el hueco de la imagen y
 * debajo "N artistas | N álbumes | N canciones".
 */
class CountriesAdapter(
    private val onCountryClick: (CountrySummary) -> Unit
) : RecyclerView.Adapter<CountriesAdapter.CountryViewHolder>() {

    private val countries = DiffedList<CountrySummary>(this) { it.code }

    fun submit(list: List<CountrySummary>) = countries.submit(list)

    fun countryAt(position: Int): CountrySummary? =
        if (position in 0 until countries.size) countries[position] else null

    override fun getItemCount(): Int = countries.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): CountryViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return CountryViewHolder(inflater.inflate(R.layout.item_person, parent, false))
    }

    override fun onBindViewHolder(holder: CountryViewHolder, position: Int) {
        holder.bind(countries[position], onCountryClick)
    }

    class CountryViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val image: ImageView = itemView.findViewById(R.id.personImage)
        private val name: TextView = itemView.findViewById(R.id.personName)
        private val subtitle: TextView = itemView.findViewById(R.id.personSubtitle)

        init {
            // La bandera entera, sin recortar ni fondo de carátula vacía detrás (como en el Recount).
            image.background = null
            image.scaleType = ImageView.ScaleType.FIT_CENTER
            image.contentDescription = null
            itemView.findViewById<View>(R.id.personFlag).visibility = View.GONE
            itemView.findViewById<View>(R.id.personYoutubeIcon).visibility = View.GONE
            itemView.findViewById<View>(R.id.personYoutubeSubscribers).visibility = View.GONE
        }

        fun bind(country: CountrySummary, onCountryClick: (CountrySummary) -> Unit) {
            val context = itemView.context
            name.text = CountryFlags.displayName(context, country.code)
            val flag = CountryFlags.flagFor(country.code)
            if (flag != null) image.setImageResource(flag) else image.setImageDrawable(null)

            val res = context.resources
            val artists = res.getQuantityString(R.plurals.recount_artist_count, country.artistCount, country.artistCount)
            val albums = res.getQuantityString(R.plurals.album_count, country.albumCount, country.albumCount)
            val songs = res.getQuantityString(R.plurals.song_count, country.songCount, country.songCount)
            // Dos song_subtitle_format anidados ("%1$s | %2$s") = "artistas | álbumes | canciones".
            subtitle.text = context.getString(
                R.string.song_subtitle_format, artists,
                context.getString(R.string.song_subtitle_format, albums, songs)
            )

            itemView.setOnClickListener { onCountryClick(country) }
        }
    }
}
