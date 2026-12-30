package com.untar.ultimusic.helpers.views

import com.untar.ultimusic.helpers.network.ApiRateLimitException
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Test

class LoadingStateTest {

    private val limited = ApiRateLimitException("iTunes", retryAfterMs = 60_000)

    @Test
    fun `el resultado de una busqueda`() {
        assertEquals(LoadingState.Success(listOf(1)), LoadingState.ofList(Result.success(listOf(1))))
        assertEquals(LoadingState.Empty, LoadingState.ofList(Result.success(emptyList<Int>())))
        assertEquals(LoadingState.Error, LoadingState.ofList<Int>(Result.failure(IOException())))
        assertEquals(LoadingState.RateLimited(60), LoadingState.ofList<Int>(Result.failure(limited)))
    }

    @Test
    fun `un fallo al cargar mas conserva lo cargado y deja reintentar`() {
        val pages = LoadedPages(listOf(1, 2), hasMore = true, loadingMore = true)
        assertEquals(LoadedPages(listOf(1, 2), hasMore = true), pages.afterFailedPage(IOException()))
    }

    @Test
    fun `si nos limitan las peticiones no se piden mas paginas`() {
        val pages = LoadedPages(listOf(1, 2), hasMore = true, loadingMore = true)
        assertEquals(LoadedPages(listOf(1, 2), hasMore = false), pages.afterFailedPage(limited))
    }
}
