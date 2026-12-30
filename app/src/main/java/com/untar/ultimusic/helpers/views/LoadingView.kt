package com.untar.ultimusic.helpers.views

import android.content.res.ColorStateList
import android.view.View
import android.widget.ProgressBar
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.core.view.isVisible
import com.google.android.material.button.MaterialButton
import com.untar.ultimusic.R

/**
 * Pinta un [LoadingState]: el spinner, el mensaje con su botón de "Reintentar" o [content], nunca dos a
 * la vez. [root] tiene que incluir `view_loading_state.xml` (o vistas con sus mismos ids).
 */
class LoadingView(root: View, private val content: View, onRetry: () -> Unit) {

    private val spinner: ProgressBar = root.findViewById(R.id.loadingSpinner)
    private val messageGroup: View = root.findViewById(R.id.loadingMessageGroup)
    private val message: TextView = root.findViewById(R.id.loadingMessage)
    private val retryButton: MaterialButton = root.findViewById(R.id.loadingRetry)

    init {
        retryButton.setOnClickListener { onRetry() }
    }

    /** [idle] es lo que se lee antes de pedir nada, en las pantallas que empiezan así. */
    fun <T> show(
        state: LoadingState<T>,
        @StringRes empty: Int,
        @StringRes error: Int = R.string.suggestions_error,
        @StringRes idle: Int? = null,
        onContent: (T) -> Unit
    ) {
        spinner.isVisible = state is LoadingState.Loading
        content.isVisible = state is LoadingState.Success
        // Sin botón de reintentar con un rate limit: reintentar es justo lo que no hay que hacer, y el
        // freno lo denegaría igualmente sin llegar a salir a la red (ver RateLimitGuard).
        retryButton.isVisible = state is LoadingState.Error
        val text = when (state) {
            LoadingState.Idle -> idle?.let(message.context::getString)
            LoadingState.Empty -> message.context.getString(empty)
            LoadingState.Error -> message.context.getString(error)
            is LoadingState.RateLimited ->
                message.context.getString(R.string.suggestions_rate_limited, state.retryInSeconds)
            else -> null
        }
        messageGroup.isVisible = text != null
        if (text != null) message.text = text
        if (state is LoadingState.Success) onContent(state.content)
    }

    /** Tapa lo ya cargado con el spinner mientras se hace otra cosa, y lo vuelve a enseñar. */
    fun setBusy(busy: Boolean) {
        spinner.isVisible = busy
        content.isVisible = !busy
        messageGroup.isVisible = false
    }

    /** El spinner y el botón salen por defecto del amarillo fijo del tema. */
    fun setAccentColor(accent: Int) {
        spinner.indeterminateTintList = ColorStateList.valueOf(accent)
        AccentTint.textButton(retryButton, accent)
    }
}
