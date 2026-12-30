package com.untar.ultimusic.ui.recount

import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import coil.load
import com.google.android.material.imageview.ShapeableImageView
import com.untar.ultimusic.R
import com.untar.ultimusic.helpers.text.TimeFormat
import com.untar.ultimusic.model.RecountEntry
import com.untar.ultimusic.appearance.CountryFlags
import com.untar.ultimusic.covers.CoverArt
import com.untar.ultimusic.covers.CoverLoader

/**
 * Pinta los tres tops de UltiMusic Recount (canciones, artistas y géneros): las tres listas son lo
 * mismo -puesto, nombre, cuántas veces sonó y cuánto tiempo-, y lo único que cambia es si el
 * elemento tiene carátula. La imagen se oculta sola cuando [RecountEntry.cover] es null, que pasa en
 * el top de géneros (un género no tiene imagen ni ficha, ver [com.untar.ultimusic.model.GenreSummary]).
 *
 * Las filas se inflan a mano dentro de un [LinearLayout] y NO con un RecyclerView, a propósito: son
 * diez como mucho, y un RecyclerView metido en el ScrollView de la pantalla medía mal su altura y
 * cortaba el top en el puesto 7. Mismo patrón que la leyenda de la tarta.
 */
object RecountTopRows {

    fun fill(container: LinearLayout, entries: List<RecountEntry>) {
        container.removeAllViews()
        val inflater = LayoutInflater.from(container.context)
        for ((index, entry) in entries.withIndex()) {
            val row = inflater.inflate(R.layout.item_recount_top, container, false)
            bind(row, index + 1, entry)
            container.addView(row)
        }
    }

    private fun bind(row: View, position: Int, entry: RecountEntry) {
        val context = row.context
        row.findViewById<TextView>(R.id.recountRank).text = position.toString()
        val country = entry.country
        row.findViewById<TextView>(R.id.recountLabel).text = when {
            country != null -> CountryFlags.displayName(context, country)
            // Artistas: la bandera dentro del texto, a la altura de la de la lista de Artistas.
            else -> CountryFlags.withFlag(
                context, entry.label, entry.artistCountry,
                heightPx = (12 * context.resources.displayMetrics.density).toInt()
            )
        }
        val plays = context.resources.getQuantityString(
            R.plurals.recount_play_count, entry.plays, entry.plays
        )
        // hhmmss y no mmss: aquí son tiempos ACUMULADOS de todo un año, donde pasar de la hora
        // es lo normal y "184:22" no se entendería de un vistazo.
        val time = TimeFormat.hhmmss(entry.playedMs)
        // Qué parte del año se llevó esta fila, en reproducciones y no en tiempo (ver
        // RecountEntry.share). Se redondea al entero: décimas de porcentaje no dicen nada en una
        // lista de diez elementos.
        val percent = Math.round(entry.share * 100f)
        row.findViewById<TextView>(R.id.recountStats).text = if (country != null) {
            // Los países llevan un dato más: cuántos artistas distintos de ese país sonaron.
            val artists = context.resources.getQuantityString(
                R.plurals.recount_artist_count, entry.artistCount, entry.artistCount
            )
            context.getString(R.string.recount_country_stats, plays, artists, time, percent)
        } else {
            context.getString(R.string.recount_entry_stats, plays, time, percent)
        }

        val cover = row.findViewById<ShapeableImageView>(R.id.recountCover)
        val ref = entry.cover
        val flag = CountryFlags.flagFor(country)
        if (flag != null) {
            // La bandera entera, sin recortar, centrada en el hueco cuadrado de la carátula y sin
            // el fondo de carátula vacía detrás.
            cover.visibility = View.VISIBLE
            cover.background = null
            cover.scaleType = ImageView.ScaleType.FIT_CENTER
            cover.setImageResource(flag)
        } else if (country != null) {
            // País sin bandera: se deja el hueco para que el nombre siga alineado con los demás.
            cover.visibility = View.INVISIBLE
        } else if (ref == null) {
            cover.visibility = View.GONE
        } else {
            cover.visibility = View.VISIBLE
            cover.load(CoverArt.cover(context, ref), CoverLoader.get(context)) {
                error(R.drawable.cover_placeholder)
            }
        }
    }
}
