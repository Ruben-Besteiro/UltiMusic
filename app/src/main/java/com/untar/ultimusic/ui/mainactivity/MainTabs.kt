package com.untar.ultimusic.ui.mainactivity

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.content.res.ColorStateList
import android.os.Looper
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.widget.ImageViewCompat
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.tabs.TabLayout
import com.untar.ultimusic.R
import com.untar.ultimusic.appearance.DynamicColor
import com.untar.ultimusic.helpers.text.TwoLineTitle

/**
 * La barra de pestañas de la pantalla principal y el paginador que mueve.
 *
 * A diferencia de una TabLayout normal, cada pestaña lleva una vista propia (ver
 * item_nav_tab.xml): así el icono puede subir solo para dejarle sitio al nombre en la pestaña
 * actual, algo que `tab.setText/setIcon` no permite. El color (acento vs. gris apagado) lo pone
 * [applyTabAppearance] al construir cada pestaña y luego en cada cambio de selección; el de la
 * pestaña actual se re-tiñe además cada vez que cambia el acento (ver [setAccent]).
 *
 * [onTabChanged] avisa de la posición de la pestaña que se acaba de elegir.
 */
class MainTabs(
    private val activity: AppCompatActivity,
    private val viewPager: ViewPager2,
    private val tabLayout: TabLayout,
    private val onTabChanged: (Int) -> Unit
) {

    /** La posición de la pestaña que se está viendo. */
    val current: Int get() = tabLayout.selectedTabPosition

    private val tabTitles: List<String> by lazy {
        listOf(
            activity.getString(R.string.tab_songs),
            activity.getString(R.string.tab_albums),
            activity.getString(R.string.tab_artists),
            activity.getString(R.string.tab_genres),
            activity.getString(R.string.tab_tags),
            activity.getString(R.string.tab_playlists)
        )
    }

    /** Un icono por pestaña, en el mismo orden que [tabTitles] y que [MainPagerAdapter]. Géneros
     *  estrena ic_radio (antes usaba ic_genre); Etiquetas hereda ese icono viejo de "etiqueta de
     *  ropa", que le pega más temáticamente. */
    private val tabIcons: List<Int> = listOf(
        R.drawable.ic_music_note,
        R.drawable.ic_album,
        R.drawable.ic_artist,
        R.drawable.ic_radio,
        R.drawable.ic_genre,
        R.drawable.ic_playlist
    )

    /** Gris de las pestañas no seleccionadas de la barra de navegación (ver applyTabAppearance). */
    private val mutedTabColor: Int by lazy { ContextCompat.getColor(activity, R.color.um_on_surface_muted) }

    /** Ancho del icono de cada pestaña (ver item_nav_tab.xml); ver redistributeTabPadding. */
    private val tabIconWidthDp = 24f

    /** Padding horizontal "de descanso" de cada pestaña y el mínimo al que se le puede bajar para
     *  hacerle sitio al nombre de la seleccionada; ver redistributeTabPadding. */
    private val tabPaddingRestDp = 16f
    private val tabPaddingMinDp = 4f

    /** Lo máximo que puede ensancharse la pestaña seleccionada respecto a su ancho en reposo
     *  (icono + padding) con el nombre en una línea; si haría falta más, se parte en dos. Está
     *  ajustado para que "Canciones" quepa en una línea con la tipografía de la app. */
    private val tabMaxGrowthFactor = 1.53f

    /** Último acento recibido (ver [setAccent]); hasta entonces, el de cuando no suena nada. */
    private var currentAccentColor: Int = DynamicColor.DEFAULT

    /**
     * [initialTab]: la pestaña en la que estaba la Activity antes de recrearse (p. ej. al cambiar
     * de idioma). ViewPager2 restaura él solo su página, pero las pestañas son vistas nuestras: si
     * se construyesen siempre con Canciones marcada, la barra quedaría a medias (icono de Listas
     * en acento, Canciones levantada sin nombre). Por eso se construyen ya con la buena marcada.
     */
    fun setup(initialTab: Int) {
        val initial = initialTab.coerceIn(0, tabTitles.size - 1)
        viewPager.adapter = MainPagerAdapter(activity, tabTitles)
        // Como Phonograph (pager.setOffscreenPageLimit(count - 1)): todas las páginas se crean de
        // entrada, así que al tocar una pestaña lejana no se infla ningún fragmento en mitad del
        // scroll suave. Con saltos > 3 páginas (Canciones -> Etiquetas) ViewPager2 encola un
        // smoothScroll; si el layout se invalidaba entonces, la página acababa siendo otra distinta
        // a la de la pestaña marcada.
        //
        // Pero no de golpe: creadas en el primer pase de maquetado, las 6 páginas se inflaban y
        // maquetaban ANTES del primer fotograma (todo el arranque en frío esperando a pestañas que no
        // se ven). Se pinta primero la actual y las demás se van creando de una en una cuando el hilo
        // principal está libre, una por fotograma (en cuanto se pide el maquetado de la anterior, se
        // espera a que acabe). En menos de un segundo están todas, como antes.
        val maxLimit = tabTitles.size - 1
        Looper.myQueue().addIdleHandler {
            if (activity.isDestroyed) return@addIdleHandler false
            // Nunca con el pager en movimiento (arrastre o salto animado de animatePagerTo): invalidar
            // su maquetado a mitad de recorrido es justo lo que lo dejaba en otra página.
            val still = viewPager.scrollState == ViewPager2.SCROLL_STATE_IDLE && !viewPager.isFakeDragging
            if (still && !viewPager.isLayoutRequested) viewPager.offscreenPageLimit = viewPager.offscreenPageLimit.coerceAtLeast(0) + 1
            viewPager.offscreenPageLimit < maxLimit
        }
        // Sin TabLayoutMediator: su clic en una pestaña llama a setCurrentItem(pos, smooth), que
        // para saltos > 3 páginas hace el truco del salto a medias + scroll encolado. Aquí el clic
        // anima con un fake drag (ver animatePagerTo) y la duración de Phonograph.
        for (position in tabTitles.indices) {
            val tab = tabLayout.newTab()
            val customView = activity.layoutInflater.inflate(R.layout.item_nav_tab, tabLayout, false)
            customView.findViewById<ImageView>(R.id.navIcon).setImageResource(tabIcons[position])
            customView.findViewById<TextView>(R.id.navLabel).text = tabTitles[position]
            tab.customView = customView
            applyTabAppearance(tab, selected = position == initial, currentAccentColor)
            tabLayout.addTab(tab, position == initial)
        }
        viewPager.setCurrentItem(initial, false)
        // Deslizar con el dedo -> marca la pestaña de la página que queda.
        viewPager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                if (tabLayout.selectedTabPosition != position && pagerAnimator == null) {
                    tabLayout.getTabAt(position)?.select()
                }
            }
        })

        redistributeTabPadding(selectedPosition = initial)

        tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                if (viewPager.currentItem != tab.position) animatePagerTo(tab.position)
                applyTabAppearance(tab, true, currentAccentColor)
                redistributeTabPadding(tab.position)
                onTabChanged(tab.position)
            }
            override fun onTabUnselected(tab: TabLayout.Tab) = applyTabAppearance(tab, false, currentAccentColor)
            override fun onTabReselected(tab: TabLayout.Tab) {}
        })
    }

    private var pagerAnimator: ValueAnimator? = null

    /**
     * Mismo scroll que el ViewPager clásico de Phonograph al tocar una pestaña: duración
     * `(páginas + 1) * 100` ms con tope de 600, e interpolador quíntico `(t-1)^5 + 1`. Se hace con
     * fake drag porque ViewPager2 no deja fijar la duración de setCurrentItem(smooth). Todas las
     * páginas existen ya (offscreenPageLimit, que se completa durante el primer segundo tras abrir,
     * ver setup), así que el recorrido no crea fragmentos.
     */
    private fun animatePagerTo(target: Int) {
        pagerAnimator?.cancel()   // su onAnimationEnd cierra el fake drag anterior
        val pages = Math.abs(target - viewPager.currentItem)
        if (pages == 0 || viewPager.width == 0 || !viewPager.beginFakeDrag()) {
            viewPager.setCurrentItem(target, false)
            return
        }
        val rtl = activity.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val sign = (if (target > viewPager.currentItem) -1f else 1f) * (if (rtl) -1f else 1f)
        val total = sign * pages * viewPager.width
        var done = 0f
        pagerAnimator = ValueAnimator.ofFloat(0f, total).apply {
            duration = minOf((pages + 1) * 100L, 600L)
            interpolator = TimeInterpolator { t -> val u = t - 1f; u * u * u * u * u + 1f }
            addUpdateListener {
                val v = it.animatedValue as Float
                viewPager.fakeDragBy(v - done)
                done = v
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (viewPager.isFakeDragging) viewPager.endFakeDrag()
                    if (pagerAnimator === animation) pagerAnimator = null
                }
            })
            start()
        }
    }

    /** Icono (y, si `selected`, nombre debajo) en gris apagado o en el color dinámico del acento. */
    private fun applyTabAppearance(tab: TabLayout.Tab, selected: Boolean, accent: Int) {
        val view = tab.customView ?: return
        val icon = view.findViewById<ImageView>(R.id.navIcon)
        val label = view.findViewById<TextView>(R.id.navLabel)
        val color = if (selected) accent else mutedTabColor
        ImageViewCompat.setImageTintList(icon, ColorStateList.valueOf(color))
        label.visibility = if (selected) View.VISIBLE else View.GONE
        label.setTextColor(color)
    }

    /**
     * Al aparecer el nombre de la pestaña seleccionada, su ancho crece (el layout de
     * item_nav_tab.xml es vertical y el texto suele ser más ancho que el icono de 24dp). Sin esto
     * esa pestaña empujaría a las demás -y, en modo scrollable, Material acabaría desplazando toda
     * la tira para dejarla visible, sacando la primera pestaña casi de la pantalla-. En su lugar,
     * le quitamos el mismo padding horizontal a cada pestaña NO seleccionada para hacerle sitio
     * exacto al texto: el ancho total de la barra no cambia, así que nada se desplaza ni hay que
     * recortar el nombre (el padding tiene un suelo en [tabPaddingMinDp] por si algún nombre fuera
     * tan largo que ni así cupiese).
     */
    private fun redistributeTabPadding(selectedPosition: Int) {
        val density = activity.resources.displayMetrics.density
        val restPaddingPx = tabPaddingRestDp * density
        val minPaddingPx = tabPaddingMinDp * density
        val iconWidthPx = tabIconWidthDp * density

        val selectedLabel = tabLayout.getTabAt(selectedPosition)?.customView
            ?.findViewById<TextView>(R.id.navLabel) ?: return
        // Si el nombre en una línea ensancharía la pestaña más de [tabMaxGrowthFactor], se parte en
        // dos (ver TwoLineTitle). El ancho de la etiqueta se fija a mano al medido, en vez de
        // dejarlo a wrap_content, para que coincida exactamente con el hueco que se le abre.
        val restTabWidthPx = iconWidthPx + 2 * restPaddingPx
        val maxSingleLinePx = tabMaxGrowthFactor * restTabWidthPx - 2 * restPaddingPx
        val title = tabTitles.getOrNull(selectedPosition) ?: selectedLabel.text.toString()
        val lines = TwoLineTitle.split(title, selectedLabel.paint, maxSingleLinePx)
        selectedLabel.text = lines.joinToString("\n")
        val labelWidthPx = Math.ceil(lines.maxOf { selectedLabel.paint.measureText(it) }.toDouble()).toInt()
        selectedLabel.layoutParams = selectedLabel.layoutParams.apply { width = labelWidthPx }
        val growthPx = (labelWidthPx - iconWidthPx).coerceAtLeast(0f)

        val othersCount = tabLayout.tabCount - 1
        val reductionPerSidePx = if (othersCount > 0) growthPx / othersCount / 2f else 0f
        val unselectedPaddingPx = (restPaddingPx - reductionPerSidePx).coerceAtLeast(minPaddingPx).toInt()
        val restPaddingIntPx = restPaddingPx.toInt()

        for (i in 0 until tabLayout.tabCount) {
            val view = tabLayout.getTabAt(i)?.customView ?: continue
            val paddingPx = if (i == selectedPosition) restPaddingIntPx else unselectedPaddingPx
            view.setPadding(paddingPx, view.paddingTop, paddingPx, view.paddingBottom)
        }
    }

    /** Tiñe la pestaña actual (y el efecto al tocar cualquiera) con el color de la canción que suena. */
    fun setAccent(accent: Int) {
        currentAccentColor = accent
        // Sin esto, el ripple al tocar una pestaña se queda con el colorPrimary del
        // tema (amarillo fijo) en vez de seguir el acento.
        tabLayout.tabRippleColor = ColorStateList.valueOf(accent)
        // Solo repintamos la pestaña actual: las demás ya están en gris y no cambian.
        tabLayout.getTabAt(tabLayout.selectedTabPosition)?.let { applyTabAppearance(it, selected = true, accent) }
    }
}
