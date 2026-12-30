package com.untar.ultimusic.ui.collection

import android.graphics.Canvas
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import com.untar.ultimusic.helpers.lists.SwipeToQueueGesture

/**
 * Los dos gestos de la ficha de una lista en un solo [ItemTouchHelper], porque un RecyclerView solo admite
 * uno: arrastrar en vertical desde el manejador de cada fila para reordenar, y hacia la derecha para añadir
 * a la cola (ver SwipeToQueue.kt).
 */
internal fun attachPlaylistReorder(
    recycler: RecyclerView,
    adapter: CollectionSongsAdapter,
    accentColor: () -> Int,
    onAddToQueue: (position: Int) -> Unit
): ItemTouchHelper {
    val queueGesture = SwipeToQueueGesture(recycler.context, accentColor)
    val callback = object : ItemTouchHelper.SimpleCallback(
        ItemTouchHelper.UP or ItemTouchHelper.DOWN, ItemTouchHelper.END
    ) {
        override fun isLongPressDragEnabled() = false
        override fun onMove(
            rv: RecyclerView,
            vh: RecyclerView.ViewHolder,
            target: RecyclerView.ViewHolder
        ): Boolean {
            adapter.moveItem(vh.bindingAdapterPosition, target.bindingAdapterPosition)
            return true
        }
        override fun getSwipeThreshold(vh: RecyclerView.ViewHolder): Float = queueGesture.swipeThreshold
        override fun getSwipeEscapeVelocity(defaultValue: Float): Float = queueGesture.swipeEscapeVelocity
        override fun onSwiped(vh: RecyclerView.ViewHolder, direction: Int) {}
        override fun clearView(rv: RecyclerView, vh: RecyclerView.ViewHolder) {
            super.clearView(rv, vh)
            adapter.commitReorder()
            queueGesture.reset()
        }
        override fun onChildDraw(
            c: Canvas,
            rv: RecyclerView,
            vh: RecyclerView.ViewHolder,
            dX: Float,
            dY: Float,
            actionState: Int,
            isCurrentlyActive: Boolean
        ) {
            if (queueGesture.isQueueSwipe(actionState, vh, dX)) {
                queueGesture.onChildDraw(c, vh, dX, onAddToQueue)
            } else {
                super.onChildDraw(c, rv, vh, dX, dY, actionState, isCurrentlyActive)
            }
        }
    }
    return ItemTouchHelper(callback).also { it.attachToRecyclerView(recycler) }
}
