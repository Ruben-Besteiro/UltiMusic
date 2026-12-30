package com.untar.ultimusic.helpers.network

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Como `runCatching`, para peticiones que se pueden cancelar (al buscar otra cosa, por ejemplo): si han
 * cancelado a quien llama, se corta aquí en vez de dar un resultado que ya no interesa.
 *
 * `runCatching` a secas convierte la cancelación en un fallo como otro cualquiera, y la búsqueda vieja
 * acaba pintando un error encima de la nueva.
 */
suspend inline fun <T> requestResult(request: () -> T): Result<T> {
    val result = runCatching(request)
    currentCoroutineContext().ensureActive()
    return result
}
