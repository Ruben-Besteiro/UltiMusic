package com.untar.ultimusic.ui.recount

import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TableLayout
import android.widget.TableRow
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnNextLayout
import androidx.core.view.updatePadding
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.appbar.MaterialToolbar
import com.untar.ultimusic.R
import com.untar.ultimusic.model.HistogramData
import com.untar.ultimusic.model.MusicalAge
import com.untar.ultimusic.model.RecountData
import com.untar.ultimusic.ui.PlayerViewModel
import com.untar.ultimusic.ui.common.FlowLayout
import com.untar.ultimusic.util.AccentTint
import kotlinx.coroutines.launch

/**
 * UltiMusic Recount: el resumen anual de lo que se ha escuchado.
 *
 * Solo existe en diciembre: se abre desde el aviso de arranque, su notificación o el
 * último ajuste de Ajustes (que solo aparece ese mes; ver
 * [com.untar.ultimusic.recount.RecountReminder]). Solo muestra el año actual. Es un diálogo a
 * pantalla completa, como el resto de pantallas de la app.
 *
 * Aquí no se calcula nada: todo llega hecho de [RecountViewModel], que a su vez cuelga de flujos de
 * Room. Eso es lo que hace que una edición de metadatos se vea al instante, incluso con la pantalla
 * abierta detrás del editor.
 *
 * Nada de esta pantalla se puede pinchar: es una foto de lo que sonó, no un atajo para volver a
 * reproducirlo. Por eso los tops no llevan `selectableItemBackground` ni listener de clic.
 */
class RecountDialogFragment : DialogFragment() {

    private val viewModel: RecountViewModel by viewModels()
    private val playerViewModel: PlayerViewModel by activityViewModels()

    private lateinit var histogramTitle: TextView
    private lateinit var topSongsTitle: TextView
    private lateinit var topArtistsTitle: TextView
    private lateinit var topCountriesTitle: TextView
    private lateinit var topGenresTitle: TextView
    private lateinit var histogram: HistogramView
    private lateinit var histogramScroll: HorizontalScrollView
    private var histogramScrolledToEnd = false
    private lateinit var histogramUnknown: TextView
    private lateinit var histogramEmpty: TextView
    private lateinit var pie: PieChartView
    private lateinit var legend: FlowLayout
    private lateinit var pieEmpty: TextView
    private lateinit var emptyView: TextView
    private lateinit var content: View

    private lateinit var musicalAgeSection: View
    private lateinit var musicalAgeTitle: TextView
    private lateinit var musicalAgeValue: TextView

    private lateinit var topSongs: LinearLayout
    private lateinit var topArtists: LinearLayout
    private lateinit var topCountries: LinearLayout
    private lateinit var topGenres: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NO_FRAME, R.style.Theme_UltiMusic_FullScreenDialog)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.dialog_recount, container, false)

    override fun onStart() {
        super.onStart()
        val window = dialog?.window ?: return
        window.setLayout(MATCH_PARENT, MATCH_PARENT)
        WindowCompat.setDecorFitsSystemWindows(window, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val root = view.findViewById<View>(R.id.recountRoot)
        val toolbar = view.findViewById<MaterialToolbar>(R.id.recountToolbar)
        histogramTitle = view.findViewById(R.id.histogramTitle)
        topSongsTitle = view.findViewById(R.id.topSongsTitle)
        topArtistsTitle = view.findViewById(R.id.topArtistsTitle)
        topCountriesTitle = view.findViewById(R.id.topCountriesTitle)
        topGenresTitle = view.findViewById(R.id.topGenresTitle)
        histogram = view.findViewById(R.id.recountHistogram)
        histogramScroll = view.findViewById(R.id.histogramScroll)
        histogramUnknown = view.findViewById(R.id.histogramUnknown)
        histogramEmpty = view.findViewById(R.id.histogramEmpty)
        pie = view.findViewById(R.id.recountPie)
        legend = view.findViewById(R.id.recountLegend)
        pieEmpty = view.findViewById(R.id.pieEmpty)
        emptyView = view.findViewById(R.id.recountEmpty)
        content = view.findViewById(R.id.recountContent)

        // La barra de estado es transparente en este tema, así que la toolbar se aparta ella sola de
        // la hora y la batería con un padding del tamaño de ese hueco (igual que en Ajustes).
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, 0, bars.right, bars.bottom)
            toolbar.updatePadding(top = bars.top)
            insets
        }
        toolbar.setNavigationOnClickListener { dismiss() }

        musicalAgeSection = view.findViewById(R.id.musicalAgeSection)
        musicalAgeTitle = view.findViewById(R.id.musicalAgeTitle)
        musicalAgeValue = view.findViewById(R.id.musicalAgeValue)
        view.findViewById<View>(R.id.musicalAgeInfo).setOnClickListener {
            viewModel.recount.value?.musicalAge?.let { showMusicalAgeInfo(it) }
        }

        emptyView.text = getString(R.string.recount_year_empty, viewModel.year)
        topSongs = view.findViewById(R.id.topSongsList)
        topArtists = view.findViewById(R.id.topArtistsList)
        topCountries = view.findViewById(R.id.topCountriesList)
        topGenres = view.findViewById(R.id.topGenresList)
        observeState()
    }

    private fun observeState() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { viewModel.histogram.collect { data -> renderHistogram(data) } }
                launch { viewModel.recount.collect { data -> renderRecount(data) } }
                // Regla de color dinámico del proyecto: todo lo que en el XML es @color/um_gold
                // (los cuatro títulos) más los dos gráficos. Ver la cabecera de AccentTint: nadie
                // adivina qué vistas son amarillas, cada pantalla las da de alta.
                launch {
                    playerViewModel.accentColor.collect { accent ->
                        for (title in titles()) title.setTextColor(accent)
                        musicalAgeValue.setTextColor(accent)
                        histogram.accentColor = accent
                        pie.accentColor = accent
                        renderLegend(viewModel.recount.value)
                    }
                }
            }
        }
    }

    private fun titles(): List<TextView> =
        listOf(
            histogramTitle, musicalAgeTitle, topSongsTitle, topArtistsTitle, topCountriesTitle,
            topGenresTitle
        )

    private fun renderHistogram(data: HistogramData?) {
        histogram.data = data
        val empty = data == null || data.isEmpty
        // La gráfica arranca enseñando el extremo derecho, los años más recientes, que es lo que
        // interesa; los antiguos quedan a un desplazamiento hacia la izquierda. Solo la primera vez
        // que hay barras: si luego una edición de metadatos reemite, no se le quita al usuario la
        // posición a la que se hubiera desplazado.
        if (!empty && !histogramScrolledToEnd) {
            histogramScrolledToEnd = true
            histogram.doOnNextLayout { histogramScroll.scrollTo(histogram.width, 0) }
        }
        histogram.visibility = if (empty) View.GONE else View.VISIBLE
        histogramEmpty.visibility = if (empty) View.VISIBLE else View.GONE

        val unknown = data?.unknownYearCount ?: 0
        histogramUnknown.visibility = if (unknown > 0) View.VISIBLE else View.GONE
        if (unknown > 0) {
            histogramUnknown.text =
                resources.getQuantityString(R.plurals.recount_unknown_year, unknown, unknown)
        }
    }

    private fun renderRecount(data: RecountData?) {
        // Mientras el primer cálculo está en marcha (data == null) no se enseña ni el contenido ni
        // el "no escuchaste nada": un parpadeo del estado vacío antes de que llegue el dato real
        // sería mentira durante una décima de segundo.
        val loading = data == null
        val empty = data != null && data.isEmpty
        content.visibility = if (loading || empty) View.GONE else View.VISIBLE
        emptyView.visibility = if (empty) View.VISIBLE else View.GONE
        if (data == null) return

        // Sin datos suficientes (ver RecountRepository.musicalAge) la sección no se enseña, igual
        // que la de países.
        val age = data.musicalAge
        musicalAgeSection.visibility = if (age == null) View.GONE else View.VISIBLE
        if (age != null) musicalAgeValue.text = age.age.toString()

        RecountTopRows.fill(topSongs, data.topSongs)
        RecountTopRows.fill(topArtists, data.topArtists)
        RecountTopRows.fill(topCountries, data.topCountries)
        // Sin ningún artista con país conocido (p. ej. recién instalada, mientras
        // ArtistCountryFetcher aún no ha llegado a ellos) la sección no se enseña: un título sin
        // filas debajo parecería un fallo.
        val noCountries = data.topCountries.isEmpty()
        topCountriesTitle.visibility = if (noCountries) View.GONE else View.VISIBLE
        topCountries.visibility = if (noCountries) View.GONE else View.VISIBLE
        RecountTopRows.fill(topGenres, data.topGenres)

        pie.slices = data.genreSlices
        val noGenres = data.genreSlices.isEmpty()
        pie.visibility = if (noGenres) View.GONE else View.VISIBLE
        pieEmpty.visibility = if (noGenres) View.VISIBLE else View.GONE
        renderLegend(data)
    }

    /**
     * La leyenda de la tarta, inflada a mano dentro de un [FlowLayout] (mismo patrón que las
     * etiquetas mini de una fila de canción). Se repinta también al cambiar el acento, porque el
     * cuadradito de cada fila tiene que seguir casando con su sector.
     *
     * A diferencia de la tarta, aquí SÍ aparecen todos los géneros, incluido el sector agregado
     * "Otros": lo que se agrupa es el dibujo, no el dato.
     */
    private fun renderLegend(data: RecountData?) {
        legend.removeAllViews()
        val slices = data?.genreSlices ?: return
        val inflater = LayoutInflater.from(requireContext())
        for ((index, slice) in slices.withIndex()) {
            val row = inflater.inflate(R.layout.item_recount_legend, legend, false)
            AccentTint.background(row, R.id.legendSwatch, pie.colorAt(index))
            row.findViewById<TextView>(R.id.legendLabel).text = getString(
                R.string.recount_legend_entry,
                if (slice.isOther) getString(R.string.recount_other_genres) else slice.label,
                Math.round(slice.fraction * 100f)
            )
            legend.addView(row)
        }
    }

    /**
     * "Cómo se calcula la edad musical": la explicación y la tabla por décadas con los números
     * reales de este año, para que se vea de dónde sale la cifra. Columnas: década, canciones de la
     * fonoteca, reproducciones del año, reproducciones esperadas (canciones × media), peso en la
     * media y años que aporta a la edad; la fila de total suma la edad sin redondear.
     */
    private fun showMusicalAgeInfo(age: MusicalAge) {
        val context = requireContext()
        val locale = resources.configuration.locales[0]
        fun decimal(value: Double, digits: Int = 1) = String.format(locale, "%.${digits}f", value)
        fun percent(value: Double) = "${Math.round(value * 100)}%"

        val density = resources.displayMetrics.density
        val padding = (20 * density).toInt()
        val muted = ContextCompat.getColor(context, R.color.um_on_surface_muted)
        val onSurface = ContextCompat.getColor(context, R.color.um_on_background)

        fun paragraph(text: CharSequence, topDp: Int, sizeSp: Float = 14f, color: Int = onSurface) =
            TextView(context).apply {
                this.text = text
                textSize = sizeSp
                setTextColor(color)
                layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
                    .apply { topMargin = (topDp * density).toInt() }
            }

        val table = TableLayout(context).apply {
            isStretchAllColumns = true
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
                .apply { topMargin = (16 * density).toInt() }
        }
        fun row(cells: List<String>, bold: Boolean) {
            val tableRow = TableRow(context)
            for ((index, cell) in cells.withIndex()) {
                tableRow.addView(TextView(context).apply {
                    text = cell
                    textSize = 12f
                    setTextColor(onSurface)
                    if (bold) setTypeface(typeface, Typeface.BOLD)
                    // La década a la izquierda; las cifras a la derecha para que se alineen.
                    gravity = if (index == 0) Gravity.START else Gravity.END
                    setPadding((4 * density).toInt(), (3 * density).toInt(), (4 * density).toInt(), (3 * density).toInt())
                })
            }
            table.addView(tableRow)
        }
        row(
            listOf(
                getString(R.string.recount_musical_age_col_decade),
                getString(R.string.recount_musical_age_col_songs),
                getString(R.string.recount_musical_age_col_plays),
                getString(R.string.recount_musical_age_col_expected),
                getString(R.string.recount_musical_age_col_weight),
                getString(R.string.recount_musical_age_col_years)
            ),
            bold = true
        )
        for (decade in age.decades) {
            row(
                listOf(
                    decade.decade.toString(),
                    decade.songs.toString(),
                    decade.plays.toString(),
                    decimal(decade.expected),
                    percent(decade.weight),
                    decimal(decade.yearsContributed)
                ),
                bold = false
            )
        }
        row(
            listOf(
                getString(R.string.recount_musical_age_total),
                age.decades.sumOf { it.songs }.toString(),
                age.decades.sumOf { it.plays }.toString(),
                decimal(age.decades.sumOf { it.expected }),
                percent(1.0),
                decimal(age.exactAge)
            ),
            bold = true
        )

        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding / 2, padding, padding / 2)
            addView(paragraph(getString(R.string.recount_musical_age_dialog_text), 0))
            addView(paragraph(getString(R.string.recount_musical_age_dialog_detail), 12))
            addView(table)
            addView(
                paragraph(
                    getString(R.string.recount_musical_age_ratio, decimal(age.averageRatio, 2)),
                    12, 12f, muted
                )
            )
            if (age.playsWithoutYear > 0) {
                addView(
                    paragraph(
                        resources.getQuantityString(
                            R.plurals.recount_musical_age_without_year,
                            age.playsWithoutYear, age.playsWithoutYear
                        ),
                        4, 12f, muted
                    )
                )
            }
        }

        val dialog = AlertDialog.Builder(context)
            .setTitle(R.string.recount_musical_age_dialog_title)
            .setView(ScrollView(context).apply { addView(content) })
            .setPositiveButton(R.string.dialog_ok, null)
            .create()
        dialog.setOnShowListener { AccentTint.buttons(dialog, playerViewModel.accentColor.value) }
        dialog.show()
    }

    companion object {
        private const val TAG = "recount"

        /**
         * Abre la pantalla si no está ya abierta. La guarda del TAG evita apilar dos copias por un
         * doble toque, igual que en el resto de diálogos de la app.
         */
        fun show(manager: FragmentManager) {
            if (manager.findFragmentByTag(TAG) != null) return
            RecountDialogFragment().show(manager, TAG)
        }
    }
}
