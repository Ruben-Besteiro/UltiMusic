package com.untar.ultimusic.ui.songs

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.recyclerview.widget.AsyncDifferConfig
import androidx.recyclerview.widget.AsyncListDiffer
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListUpdateCallback
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.google.android.material.imageview.ShapeableImageView
import com.untar.ultimusic.R
import com.untar.ultimusic.helpers.views.AccentTint
import com.untar.ultimusic.model.Song
import com.untar.ultimusic.model.TagSummary
import com.untar.ultimusic.ui.common.FlowLayout
import com.untar.ultimusic.covers.CoverArt
import com.untar.ultimusic.covers.CoverLoader
import com.untar.ultimusic.appearance.DynamicColor
import com.untar.ultimusic.helpers.songs.bindSongSubtitle

/**
 * Lista de canciones simple.
 *
 * El menú de 3 puntos ofrece encolar, **añadir a lista**, ir al álbum/artista (los que tenga la
 * canción) y editar metadatos, para ESA canción sola; sigue ahí y funciona igual
 * aunque haya una selección múltiple en marcha (ver [selectedIds]), que tiene su propio menú de
 * 3 puntos en la toolbar para actuar sobre TODAS las marcadas a la vez (ver
 * [com.untar.ultimusic.ui.MainActivity]).
 *
 * Selección múltiple: mantener pulsada una fila la marca (y a partir de ahí, tocar cualquier fila
 * alterna su marca en vez de reproducir; ver [SongsFragment]). Se pinta con un velo y un check
 * sobre la carátula (ver item_song.xml), tiñendo el círculo del check con el acento dinámico como
 * manda el proyecto para todo lo amarillo (ver [AccentTint]).
 *
 * [setTags] añade una tercera línea con las etiquetas de cada canción en miniatura, siempre visible.
 *
 * La fila 0 es siempre la cabecera de resumen (ver [setSummary] e item_songs_header.xml): va
 * dentro de la lista -no como vista fija en fragment_songs.xml- para que haga scroll con el resto
 * en vez de quedarse flotando arriba. El resto de posiciones son canciones, desplazadas 1 respecto
 * a [songs].
 *
 * Rendimiento: la lista se compara con [DiffUtil] en segundo plano ([submit]) y los cambios que no
 * alteran QUÉ canciones hay (selección, etiquetas, acento, carátulas) se repintan con un payload
 * sobre lo ya visible en vez de con `notifyDataSetChanged`, que tiraba todas las filas a la
 * papelera de reciclaje y las volvía a crear y enlazar enteras (carátula incluida) en cada cambio.
 */
class SongsAdapter(
    private val onSongClick: (Song) -> Unit,
    private val onSongLongClick: (Song) -> Unit,
    private val onMenu: (anchor: View, song: Song) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    companion object {
        private const val VIEW_TYPE_HEADER = 0
        private const val VIEW_TYPE_SONG = 1

        /** Solo cambia el estado de la fila (selección, acento, etiquetas): no se recarga la carátula. */
        private val PAYLOAD_STATE = Any()

        /** Ver [refreshCovers]. */
        private val PAYLOAD_COVER = Any()

        private val DIFF = object : DiffUtil.ItemCallback<Song>() {
            override fun areItemsTheSame(oldItem: Song, newItem: Song) = oldItem.id == newItem.id
            override fun areContentsTheSame(oldItem: Song, newItem: Song) = oldItem == newItem
        }
    }

    /** Traslada las posiciones del diff (que solo conoce las canciones) +1, por la cabecera. */
    private val offsetCallback = object : ListUpdateCallback {
        override fun onInserted(position: Int, count: Int) = notifyItemRangeInserted(position + 1, count)
        override fun onRemoved(position: Int, count: Int) = notifyItemRangeRemoved(position + 1, count)
        override fun onMoved(fromPosition: Int, toPosition: Int) = notifyItemMoved(fromPosition + 1, toPosition + 1)
        override fun onChanged(position: Int, count: Int, payload: Any?) =
            notifyItemRangeChanged(position + 1, count, payload)
    }

    private val differ = AsyncListDiffer(offsetCallback, AsyncDifferConfig.Builder(DIFF).build())

    private val songs: List<Song> get() = differ.currentList

    /** Ids de las canciones marcadas; no vacío = selección múltiple activa (ver [SongsFragment]). */
    private var selectedIds: Set<Long> = emptySet()

    private var accentColor: Int = com.untar.ultimusic.appearance.DynamicColor.DEFAULT

    /** Ver [setTags]: de dónde sacar las etiquetas de la tercera línea de cada fila. */
    private var tagsById: Map<Long, List<TagSummary>> = emptyMap()

    private var summaryText: String = ""
    private var summaryColor: Int? = null

    fun submit(list: List<Song>) {
        differ.submitList(list)
    }

    /** La canción de la posición [position] del RecyclerView (la 0 es la cabecera), tal cual se está
     *  pintando ahora mismo; para la barra de scroll y el gesto de arrastrar a la cola. */
    fun songAt(position: Int): Song? = songs.getOrNull(position - 1)

    /** Texto de la fila 0 (nº de canciones + duración total), ver SongsFragment. */
    fun setSummary(text: String) {
        if (summaryText == text) return
        summaryText = text
        notifyItemChanged(0)
    }

    /** Blanco o negro según la imagen de fondo (ver `BlurredBackground.textColor`), o null si aún no
     *  se sabe: entonces manda el color del XML. */
    fun setSummaryColor(color: Int?) {
        if (summaryColor == color) return
        summaryColor = color
        notifyItemChanged(0)
    }

    /** Etiquetas de TODA la biblioteca de golpe (ver `LibraryRepository.songTagsById`), indexadas por
     *  id de canción: de ahí sale la tercera línea de cada fila, siempre visible. */
    fun setTags(byId: Map<Long, List<TagSummary>>) {
        if (tagsById == byId) return
        tagsById = byId
        notifySongsChanged(PAYLOAD_STATE)
    }

    fun setSelection(ids: Set<Long>) {
        if (selectedIds == ids) return
        selectedIds = ids
        notifySongsChanged(PAYLOAD_STATE)
    }

    fun setAccentColor(color: Int) {
        if (accentColor == color) return
        accentColor = color
        // Siempre, no solo con selección: el título de cada fila va en el color claro (ver bindState).
        notifySongsChanged(PAYLOAD_STATE)
    }

    /** Ver [com.untar.ultimusic.covers.CoverArt.revision]: vuelve a pedir la carátula de lo visible,
     *  para recoger una imagen que ha cambiado de contenido sin cambiar de nombre (el diff no lo ve). */
    fun refreshCovers() = notifySongsChanged(PAYLOAD_COVER)

    private fun notifySongsChanged(payload: Any) {
        if (songs.isNotEmpty()) notifyItemRangeChanged(1, songs.size, payload)
    }

    // +1 por la cabecera de resumen, que va siempre en la posición 0 (ver comentario de la clase).
    override fun getItemCount(): Int = songs.size + 1

    override fun getItemViewType(position: Int): Int =
        if (position == 0) VIEW_TYPE_HEADER else VIEW_TYPE_SONG

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == VIEW_TYPE_HEADER) {
            HeaderViewHolder(inflater.inflate(R.layout.item_songs_header, parent, false))
        } else {
            SongViewHolder(
                inflater.inflate(R.layout.item_song, parent, false),
                onSongClick, onSongLongClick, onMenu
            )
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        if (holder is HeaderViewHolder) {
            holder.bind(summaryText, summaryColor)
            return
        }
        val song = songs[position - 1]
        (holder as SongViewHolder).bind(song)
        holder.bindState(song.id in selectedIds, accentColor, tagsById[song.id].orEmpty())
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.isEmpty() || holder !is SongViewHolder) {
            onBindViewHolder(holder, position)
            return
        }
        val song = songs[position - 1]
        if (PAYLOAD_COVER in payloads) holder.bindCover(song)
        holder.bindState(song.id in selectedIds, accentColor, tagsById[song.id].orEmpty())
    }

    class HeaderViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val summary: TextView = itemView.findViewById(R.id.songsSummary)
        fun bind(text: String, color: Int?) {
            summary.text = text
            color?.let(summary::setTextColor)
        }
    }

    class SongViewHolder(
        itemView: View,
        onSongClick: (Song) -> Unit,
        onSongLongClick: (Song) -> Unit,
        onMenu: (anchor: View, song: Song) -> Unit
    ) : RecyclerView.ViewHolder(itemView) {
        private val cover: ShapeableImageView = itemView.findViewById(R.id.cover)
        private val selectionScrim: View = itemView.findViewById(R.id.selectionScrim)
        private val selectionCheck: ImageView = itemView.findViewById(R.id.selectionCheck)
        private val title: TextView = itemView.findViewById(R.id.songTitle)
        private val subtitleArtist: TextView = itemView.findViewById(R.id.songSubtitleArtist)
        private val subtitleRest: TextView = itemView.findViewById(R.id.songSubtitleRest)
        private val youtubeIcon: ImageView = itemView.findViewById(R.id.songYoutubeIcon)
        private val youtubeViews: TextView = itemView.findViewById(R.id.songYoutubeViews)
        private val tagsContainer: FlowLayout = itemView.findViewById(R.id.songTagsContainer)
        private val more: ImageButton = itemView.findViewById(R.id.btnSongMore)

        /** La canción que pinta esta fila ahora mismo. Los listeners se crean UNA vez (aquí, al
         *  crear la fila) y leen de aquí, en vez de crear lambdas nuevas en cada bind al hacer scroll. */
        private var song: Song? = null

        /** Etiquetas ya infladas en [tagsContainer]: si la fila reciclada vuelve a necesitar las
         *  mismas, no se tiran y se reinflan. */
        private var boundTags: List<TagSummary>? = null

        init {
            itemView.setOnClickListener { song?.let(onSongClick) }
            itemView.setOnLongClickListener { song?.let(onSongLongClick); true }
            // El menú de 3 puntos de la fila se queda tal cual, seleccionando o no: sigue actuando
            // sobre ESTA canción sola (ver la cabecera de la clase).
            more.setOnClickListener { anchor ->
                song?.let { onMenu(anchor, it) }
            }
        }

        fun bind(song: Song) {
            this.song = song
            title.text = song.title
            bindSongSubtitle(song, subtitleArtist, subtitleRest, youtubeIcon, youtubeViews)
            bindCover(song)
        }

        fun bindCover(song: Song) {
            cover.load(CoverArt.cover(itemView.context, song), CoverLoader.get(itemView.context))
        }

        fun bindState(selected: Boolean, accentColor: Int, tags: List<TagSummary>) {
            selectionScrim.visibility = if (selected) View.VISIBLE else View.GONE
            selectionCheck.visibility = if (selected) View.VISIBLE else View.GONE
            if (selected) AccentTint.fill(itemView, R.id.selectionCheck, accentColor)
            bindTags(tags)
        }

        /** Tercera línea de la fila (ver item_song.xml/setTags): una "salchicha" en miniatura por
         *  etiqueta (item_tag_chip_mini.xml) dentro de un [FlowLayout] que las desborda a una línea
         *  nueva en vez de recortarlas si no caben todas. Solo se reinflan si cambian respecto a lo
         *  que ya tenía esta fila. Oculta entera si la canción no tiene ninguna. */
        private fun bindTags(tags: List<TagSummary>) {
            if (tags == boundTags) return
            boundTags = tags
            tagsContainer.isVisible = tags.isNotEmpty()
            tagsContainer.removeAllViews()
            if (tags.isEmpty()) return
            val inflater = LayoutInflater.from(itemView.context)
            for (tag in tags) {
                val chip = inflater.inflate(R.layout.item_tag_chip_mini, tagsContainer, false) as TextView
                chip.text = tag.name
                // Colores FIJOS por etiqueta, no el acento dinámico: igual que en TagsAdapter, cada
                // etiqueta tiene su propio color de verdad, no le aplica la regla de amarillo dinámico.
                AccentTint.fill(chip, R.id.tagChipMini, DynamicColor.dark(tag.colorArgb))
                AccentTint.stroke(chip, R.id.tagChipMini, tag.colorArgb, R.dimen.tag_chip_stroke_width)
                tagsContainer.addView(chip)
            }
        }
    }
}
