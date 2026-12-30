package com.untar.ultimusic.helpers.lists

import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/** Filas antes del final desde las que ya se pide la página siguiente, para que llegue a tiempo antes de
 *  que el usuario alcance el final de verdad y vea un hueco en blanco. */
private const val LOAD_MORE_THRESHOLD = 5

/**
 * Scroll infinito: llama a [loadMore] al acercarse, bajando, a las últimas filas. Puede llamar muchas
 * veces seguidas: [loadMore] tiene que ignorarlo si ya hay una página pidiéndose o no quedan más.
 */
fun RecyclerView.loadMoreOnScroll(loadMore: () -> Unit) {
    addOnScrollListener(object : RecyclerView.OnScrollListener() {
        override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
            if (dy <= 0) return
            val layoutManager = recyclerView.layoutManager as? LinearLayoutManager ?: return
            val itemCount = recyclerView.adapter?.itemCount ?: 0
            if (layoutManager.findLastVisibleItemPosition() >= itemCount - LOAD_MORE_THRESHOLD) loadMore()
        }
    })
}
