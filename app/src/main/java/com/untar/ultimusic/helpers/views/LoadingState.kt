package com.untar.ultimusic.helpers.views

import com.untar.ultimusic.helpers.network.ApiRateLimitException
import com.untar.ultimusic.helpers.network.retryInSeconds

/** En qué punto está algo que se pide a internet. Lo pinta [LoadingView]. */
sealed interface LoadingState<out T> {
    /** Todavía no se ha pedido nada. */
    data object Idle : LoadingState<Nothing>
    data object Loading : LoadingState<Nothing>
    data class Success<out T>(val content: T) : LoadingState<T>

    /** Ha ido bien, pero no hay nada que enseñar. */
    data object Empty : LoadingState<Nothing>
    data object Error : LoadingState<Nothing>

    /** Nos han limitado las peticiones. Se separa de [Error] porque "espera un minuto" y "comprueba
     *  tu conexión" piden cosas distintas al usuario: con el mensaje genérico se pondría a darle a
     *  Reintentar, que es justo lo que NO ayuda. [retryInSeconds] es cuánto queda. */
    data class RateLimited(val retryInSeconds: Long) : LoadingState<Nothing>

    companion object {
        fun failed(error: Throwable): LoadingState<Nothing> =
            if (error is ApiRateLimitException) RateLimited(error.retryInSeconds()) else Error

        fun <T> ofList(result: Result<List<T>>): LoadingState<List<T>> = result.fold(
            onSuccess = { list -> if (list.isEmpty()) Empty else Success(list) },
            onFailure = ::failed
        )
    }
}

/** Lo ya cargado de una lista con scroll infinito. [loadingMore]: la página siguiente se está pidiendo
 *  de fondo, mientras estas se siguen viendo. */
data class LoadedPages<T>(val items: List<T>, val hasMore: Boolean, val loadingMore: Boolean = false) {

    /**
     * Un fallo al cargar MÁS no tira la lista que ya se veía: [hasMore] sigue igual y basta con volver
     * a acercarse al final para reintentarlo. Con un rate limit, en cambio, se corta el scroll
     * infinito: si no, cada acercamiento volvería a pedir la página que acaban de denegar.
     */
    fun afterFailedPage(error: Throwable): LoadedPages<T> =
        copy(loadingMore = false, hasMore = hasMore && error !is ApiRateLimitException)
}
