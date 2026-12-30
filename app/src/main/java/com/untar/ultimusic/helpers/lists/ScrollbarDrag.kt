package com.untar.ultimusic.helpers.lists

import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.untar.ultimusic.ui.common.ItemCardDecoration
import com.untar.ultimusic.covers.CoverLoader
import com.untar.ultimusic.appearance.DynamicColor

private fun Int.dpToPx(density: Float): Int = (this * density).toInt()

/** Mismo grosor que la pista del SeekBar de las canciones (`res/drawable/seekbar_line.xml`). */
private const val THUMB_WIDTH_DP = 8
private const val THUMB_HEIGHT_DP = 48
private const val DEFAULT_HITBOX_WIDTH_DP = 24
private const val BUBBLE_MARGIN_DP = 12
private const val BUBBLE_SIZE_DP = 80
/** La mitad del lado: con la vista cuadrada, esto es lo que la convierte en un círculo. */
private const val BUBBLE_CORNER_RADIUS_DP = BUBBLE_SIZE_DP / 2f
private const val BUBBLE_TEXT_SIZE_SP = 32f
private const val AUTO_HIDE_DELAY_MS = 1000L
private const val FADE_DURATION_MS = 200L

/**
 * Deja en `#` lo que no empiece por una letra/número reconocible, igual que hacen los "fast
 * scrollers": mejor un cajón fijo para "sin título" que un cajón vacío.
 */
fun sectionLetter(text: String?): String {
    val first = text?.trim()?.firstOrNull() ?: return "#"
    return first.uppercaseChar().toString()
}

/**
 * Deja cambiar el color de la barra después de pegarla, para seguir el acento dinámico de la app.
 *
 * [bubble] es nulo cuando la barra se pegó sin burbuja de letra (ver [attachScrollbarDrag]).
 */
class ScrollbarController internal constructor(
    private val thumb: View,
    private val bubble: TextView?,
    private val recycler: RecyclerView,
    private val cards: ItemCardDecoration
) {
    /** Ver [highlightNowPlaying]. */
    fun setHighlight(predicate: ((Int) -> Boolean)?) {
        cards.highlight = predicate
        recycler.invalidate()
    }

    fun refreshHighlight() = recycler.invalidate()

    fun setAccentColor(color: Int) {
        cards.setAccentColor(color, recycler)
        (thumb.background as GradientDrawable).setColor(color)
        bubble?.let {
            (it.background as GradientDrawable).setColor(color)
            it.setTextColor(DynamicColor.onColor(color))
        }
    }
}

/** A partir de cuántas alturas de lista de distancia un arrastre salta por posición (ver `dragTo`). */
private const val FAR_JUMP_SCREENS = 2

/** Filas por tipo que guarda el pool de reciclado de una lista con barra (ver el listener de hijos). */
private const val POOL_PER_TYPE = 24

/**
 * Coloca la lista en el desplazamiento estimado [targetOffset] SIN pasar por las filas de en medio.
 *
 * Usa la misma estimación que `computeVerticalScrollOffset/Range` de `LinearLayoutManager` con
 * `smoothScrollbarEnabled` (la de por defecto): alto medio por fila = rango / nº de filas. Así la
 * lista acaba donde dice el pulgar. En una rejilla las "filas" son filas de la rejilla (es lo que
 * cuenta GridLayoutManager para esas mismas cifras).
 *
 * Devuelve false si no sabe hacerlo (otro LayoutManager): entonces se usa `scrollBy`.
 */
private fun RecyclerView.jumpTo(targetOffset: Int, maxOffset: Int, scrollRange: Int, itemCount: Int): Boolean {
    val lm = layoutManager as? androidx.recyclerview.widget.LinearLayoutManager ?: return false
    if (lm.orientation != RecyclerView.VERTICAL || lm.reverseLayout || scrollRange <= 0) return false
    val grid = lm as? androidx.recyclerview.widget.GridLayoutManager
    val spanCount = grid?.spanCount ?: 1
    val defaultSpans = grid == null || grid.spanSizeLookup is androidx.recyclerview.widget.GridLayoutManager.DefaultSpanSizeLookup
    if (!defaultSpans) return false
    val rowCount = (itemCount + spanCount - 1) / spanCount
    val rowHeight = scrollRange.toFloat() / rowCount
    if (rowHeight <= 0f) return false
    val exactRow = targetOffset.coerceIn(0, maxOffset) / rowHeight
    val row = exactRow.toInt().coerceIn(0, rowCount - 1)
    val intoRowPx = ((exactRow - row) * rowHeight).toInt()
    lm.scrollToPositionWithOffset(row * spanCount, -intoRowPx)
    return true
}

/**
 * Barra de scroll propia para [this], calcada de la de ~/Phonograph: a diferencia de la nativa de
 * Android (que solo se deja agarrar si la lista ya estaba en movimiento, y cuyo grosor depende de
 * cuánto ocupe lo visible sobre el total), aquí el "pulgar" es una vista nuestra de tamaño FIJO que:
 *  - Está siempre lista para ser arrastrada, se vea o no en ese instante.
 *  - Se oculta sola al cabo de un segundo sin uso (con `fadeScrollbars` nativo esto no se controla
 *    a mano; aquí sí, porque quien la dibuja somos nosotros).
 *  - Al arrastrarla, muestra al lado una burbuja con la letra de la sección en la que estamos,
 *    calculada con [sectionFor] a partir de la posición a la que se saltaría.
 *
 * Por eso los layouts que la usan llevan `android:scrollbars="none"`: la nativa ya no se dibuja,
 * la sustituye por completo esta.
 *
 * [sectionFor] es **opcional**: si se omite (o se pasa `null`) la burbuja ni siquiera se crea y
 * queda solo el pulgar arrastrable. Eso es lo que quiere el buscador, donde los resultados no están
 * ordenados alfabéticamente sino agrupados por secciones (canciones, álbumes, artistas), así que
 * una letra ahí no significaría nada.
 *
 * [hitboxWidthDp] es la franja del lado final (derecha, o izquierda en RTL) donde se detecta el toque; a propósito bastante más
 * ancha que el pulgar visible ([THUMB_WIDTH_DP]), para que sea fácil agarrarla sin apuntar con
 * precisión de píxel.
 *
 * Sirve igual para una lista ([androidx.recyclerview.widget.LinearLayoutManager]) que para una
 * rejilla ([androidx.recyclerview.widget.GridLayoutManager], que es subclase de aquel): la posición
 * de scroll se calcula por fracción sobre el total de contenido, no por filas.
 */
fun RecyclerView.attachScrollbarDrag(
    hitboxWidthDp: Int = DEFAULT_HITBOX_WIDTH_DP,
    sectionFor: ((Int) -> String)? = null
): ScrollbarController {
    val density = resources.displayMetrics.density
    val hitboxWidthPx = hitboxWidthDp.dpToPx(density)
    val thumbWidthPx = THUMB_WIDTH_DP.dpToPx(density)
    val thumbHeightPx = THUMB_HEIGHT_DP.dpToPx(density)
    val bubbleMarginPx = BUBBLE_MARGIN_DP.dpToPx(density)
    val bubbleSizePx = BUBBLE_SIZE_DP.dpToPx(density)

    // Fondo de tarjeta de cada elemento (ver ItemCardDecoration); su color lo actualiza
    // ScrollbarController.setAccentColor junto con el de la barra.
    val cards = ItemCardDecoration(density)
    addItemDecoration(cards)

    val parentView = parent as ViewGroup

    val thumb = View(context).apply {
        background = GradientDrawable().apply {
            cornerRadius = thumbWidthPx / 2f
            setColor(DynamicColor.DEFAULT)
        }
        alpha = 0f
    }
    parentView.addView(
        thumb,
        FrameLayout.LayoutParams(thumbWidthPx, thumbHeightPx, Gravity.TOP or Gravity.END).apply {
            // Centrado dentro de la franja del hitbox, no pegado al borde.
            marginEnd = (hitboxWidthPx - thumbWidthPx) / 2
        }
    )

    // Sin `sectionFor` no hay nada que escribir dentro, así que la burbuja no se crea siquiera.
    val bubble = if (sectionFor == null) null else TextView(context).apply {
        background = GradientDrawable().apply {
            cornerRadius = BUBBLE_CORNER_RADIUS_DP * density
            setColor(DynamicColor.DEFAULT)
        }
        setTextColor(DynamicColor.onColor(DynamicColor.DEFAULT))
        textSize = BUBBLE_TEXT_SIZE_SP
        gravity = Gravity.CENTER
        elevation = 6f * density
        alpha = 0f
    }
    if (bubble != null) {
        parentView.addView(
            bubble,
            // Tamaño FIJO y cuadrado (no `WRAP_CONTENT`): así el radio de esquina de media anchura da
            // un círculo perfecto siempre, y la altura no baila según qué letra toque mostrar — que es
            // lo que permite alinearla con el pulgar sin sorpresas.
            FrameLayout.LayoutParams(bubbleSizePx, bubbleSizePx, Gravity.TOP or Gravity.END)
                .apply { marginEnd = hitboxWidthPx + bubbleMarginPx }
        )
    }

    val hideHandler = Handler(Looper.getMainLooper())
    val hideThumbRunnable = Runnable { thumb.animate().alpha(0f).setDuration(FADE_DURATION_MS).start() }

    /**
     * Media altura del más alto de los dos (pulgar y burbuja), que es el margen que hay que dejar
     * arriba y abajo para que **ninguno** se salga de la lista. Sin burbuja manda el pulgar y el
     * margen se queda en la mitad, así que la barra recorre más pantalla.
     */
    val halfTallestPx = maxOf(thumbHeightPx, bubble?.let { bubbleSizePx } ?: 0) / 2f

    /**
     * Recorrido del **centro** de la barra: en vez de mover cada vista por su borde superior (que
     * es lo que descuadraba la burbuja en los extremos, porque miden distinto), las dos cuelgan de
     * un único centro compartido. Así el círculo está *siempre* centrado con el pulgar, arriba,
     * abajo y en medio.
     */
    fun trackHeightPx() = (height - 2 * halfTallestPx).coerceAtLeast(0f)

    fun showThumb() {
        hideHandler.removeCallbacks(hideThumbRunnable)
        thumb.animate().cancel()
        thumb.alpha = 1f
    }

    fun scheduleHide() {
        hideHandler.removeCallbacks(hideThumbRunnable)
        hideHandler.postDelayed(hideThumbRunnable, AUTO_HIDE_DELAY_MS)
    }

    /** Coloca pulgar y burbuja compartiendo centro, a [fraction] (0 = arriba del todo, 1 = abajo). */
    fun moveThumbTo(fraction: Float) {
        val center = halfTallestPx + trackHeightPx() * fraction.coerceIn(0f, 1f)
        thumb.translationY = center - thumbHeightPx / 2f
        bubble?.translationY = center - bubbleSizePx / 2f
    }

    fun isScrollable(): Boolean = computeVerticalScrollRange() > computeVerticalScrollExtent()

    // Mientras arrastramos la barra ya hemos colocado el pulgar con la fracción EXACTA del dedo (en
    // `dragTo`); si dejamos que este listener lo reposicione a la vez con su propia lectura de
    // `computeVerticalScrollOffset()/Range()`, es trabajo redundante en el mejor de los casos. Se
    // ignora aquí con [ignoreScrollSync] durante todo el gesto (se apaga en `endDrag`, no en cada
    // `dragTo`, para no dejar huecos entre pasadas de layout consecutivas).
    var ignoreScrollSync = false
    addOnScrollListener(object : RecyclerView.OnScrollListener() {
        override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
            if (ignoreScrollSync) return
            if (!isScrollable()) return
            val range = (computeVerticalScrollRange() - computeVerticalScrollExtent()).coerceAtLeast(1)
            moveThumbTo(computeVerticalScrollOffset().toFloat() / range)
            showThumb()
            scheduleHide()
        }
    })

    var isDraggingScrollbar = false

    /** Dedo de un arrastre que no se pudo aplicar porque el salto anterior aún no se había maquetado. */
    var deferredY: Float? = null

    /**
     * Salta al punto de la lista que corresponde a la altura [touchY] del dedo.
     *
     * El destino se calcula en PÍXELES con la misma estimación (`computeVerticalScrollRange/Offset/
     * Extent`) que usa el pulgar para su posición, así que los dos coinciden por construcción.
     *
     * - Distancias cortas: [RecyclerView.scrollBy], el mismo camino que un scroll con el dedo y que
     *   el `FastScroller` de androidx.
     * - Distancias de más de [FAR_JUMP_SCREENS] pantallas: [jumpTo], por posición. `scrollBy` maqueta
     *   y enlaza cada fila del camino: de arriba abajo con 2.000 canciones eran ~2 s congelada.
     *
     * Historia: antes se saltaba SIEMPRE con `scrollToPositionWithOffset`, y en la rejilla de Álbumes
     * la lista se recolocaba sola justo después de soltar, por encadenar muchos saltos ("ancla
     * pendiente" de `LinearLayoutManager`) antes de que se maquetara el anterior. Por eso ahora
     * nunca hay dos pendientes: si el anterior no se ha maquetado aún (`isLayoutRequested`), este
     * dedo se guarda en [deferredY] y se aplica después.
     */
    fun dragTo(touchY: Float) {
        val itemCount = adapter?.itemCount ?: 0
        if (itemCount == 0) return
        // Ver CoverLoader.setPaused: las filas que solo se ven un fotograma no piden carátula.
        CoverLoader.setPaused(true)
        val fraction = (touchY / height).coerceIn(0f, 1f)
        // Un salto por posición sigue pendiente de maquetar: las cifras de scroll aún son las de
        // antes. No se encadena otro (ver jumpTo); se guarda el dedo y se aplica al acabar.
        if (isLayoutRequested) {
            deferredY = touchY
            moveThumbTo(fraction)
            return
        }
        deferredY = null
        val scrollRange = computeVerticalScrollRange()
        val range = (scrollRange - computeVerticalScrollExtent()).coerceAtLeast(1)
        val targetOffset = (fraction * range).toInt()
        val delta = targetOffset - computeVerticalScrollOffset()
        // `scrollBy` maqueta y enlaza TODAS las filas que hay por el camino (carátula, etiquetas,
        // medida...): arrastrar de arriba abajo con miles de canciones eran miles de filas en un solo
        // fotograma. Un salto lejano se hace por posición, que solo enlaza las filas visibles.
        if (kotlin.math.abs(delta) > height * FAR_JUMP_SCREENS && jumpTo(targetOffset, range, scrollRange, itemCount)) {
            // nada más: la lista se coloca en el próximo pase de maquetado
        } else {
            scrollBy(0, delta)
        }
        // Mueve las dos vistas a la vez: la burbuja ya no se coloca a la altura del dedo por su
        // cuenta, va pegada al pulgar.
        moveThumbTo(fraction)
        if (bubble != null && sectionFor != null) {
            val targetPosition = (itemCount * fraction).toInt().coerceIn(0, itemCount - 1)
            bubble.text = sectionFor(targetPosition)
        }
    }

    fun endDrag() {
        if (!isDraggingScrollbar) return
        // El último dedo no llegó a aplicarse (salto pendiente): se aplica tras el maquetado, para
        // que la lista acabe justo donde se soltó.
        deferredY?.let { y ->
            deferredY = null
            fun applyWhenLaidOut() {
                if (isDraggingScrollbar) return // ha empezado otro arrastre: manda ese
                if (isLayoutRequested) { post { applyWhenLaidOut() }; return }
                ignoreScrollSync = true
                dragTo(y)
                ignoreScrollSync = false
            }
            post { applyWhenLaidOut() }
        }
        isDraggingScrollbar = false
        stopScroll()
        bubble?.animate()?.alpha(0f)?.setDuration(FADE_DURATION_MS)?.start()
        scheduleHide()
        ignoreScrollSync = false
        CoverLoader.setPaused(false)
    }

    // Si la lista desaparece en mitad de un arrastre (se cierra la ficha, cambia de pestaña) no
    // llega el UP: sin esto las carátulas de TODA la app se quedarían en pausa.
    addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) = Unit
        override fun onViewDetachedFromWindow(v: View) {
            if (isDraggingScrollbar) endDrag()
        }
    })

    // Un salto lejano descarta todas las filas visibles y necesita otras tantas: con el pool por
    // defecto (5 por tipo) se tiraban las sobrantes y en el siguiente salto había que inflar otras
    // nuevas (~19 ms por salto medidos en el emulador). Con sitio para un par de pantallas, tras el
    // primer salto ya no se infla ninguna.
    val pooledTypes = HashSet<Int>()
    addOnChildAttachStateChangeListener(object : RecyclerView.OnChildAttachStateChangeListener {
        override fun onChildViewAttachedToWindow(view: View) {
            val type = getChildViewHolder(view)?.itemViewType ?: return
            if (pooledTypes.add(type)) recycledViewPool.setMaxRecycledViews(type, POOL_PER_TYPE)
        }

        override fun onChildViewDetachedFromWindow(view: View) = Unit
    })

    // OJO: esto NO puede ser un `setOnTouchListener`. Un RecyclerView es un ViewGroup, y un
    // ViewGroup reparte el toque a sus hijos ANTES de mirar su propio `OnTouchListener`; como las
    // filas son clicables (tocar una canción la reproduce), la fila se quedaba el ACTION_DOWN y la
    // barra no se enteraba nunca de que empezaba un arrastre. Sólo funcionaba si la lista ya venía
    // moviéndose, porque entonces el RecyclerView intercepta el toque de entrada (para frenar el
    // scroll) y ahí sí llegaba al listener: exactamente el fallo que se veía.
    //
    // Un `OnItemTouchListener` es la vía que ofrece el propio RecyclerView para mirar el toque
    // ANTES que los hijos: se consulta dentro de su `onInterceptTouchEvent`. Si devolvemos `true`
    // en el DOWN, el RecyclerView nos "adjudica" el gesto (manda un CANCEL a la fila que lo
    // estuviera recibiendo) y a partir de ahí todo el gesto nos llega por `onTouchEvent`.
    addOnItemTouchListener(object : RecyclerView.OnItemTouchListener {
        override fun onInterceptTouchEvent(rv: RecyclerView, event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                // La barra va pegada al lado END (Gravity.END): a la izquierda en idiomas RTL, así
                // que la franja que se escucha tiene que cambiar de lado con ella.
                val isOnScrollbar =
                    if (layoutDirection == View.LAYOUT_DIRECTION_RTL) event.x <= hitboxWidthPx
                    else event.x >= width - hitboxWidthPx
                if (isOnScrollbar && isScrollable()) {
                    isDraggingScrollbar = true
                    ignoreScrollSync = true
                    showThumb()
                    bubble?.animate()?.cancel()
                    bubble?.alpha = 1f
                    // El fragmento vive dentro de un ViewPager2: sin esto, un temblor horizontal
                    // del dedo mientras arrastramos le haría cambiar de pestaña.
                    parent?.requestDisallowInterceptTouchEvent(true)
                    // No se salta ya en el DOWN a propósito: un toque suelto en la franja no debe
                    // teletransportar la lista, sólo el arrastre.
                    return true
                }
            }
            return false
        }

        override fun onTouchEvent(rv: RecyclerView, event: MotionEvent) {
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> if (isDraggingScrollbar) dragTo(event.y)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> endDrag()
            }
        }

        override fun onRequestDisallowInterceptTouchEvent(disallowIntercept: Boolean) = Unit
    })

    return ScrollbarController(thumb, bubble, this, cards)
}
