package com.untar.ultimusic.data.libraryrepository

import com.untar.ultimusic.data.db.toDomain
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.shareIn

private val SHARING = SharingStarted.WhileSubscribed(5_000, replayExpirationMillis = 0)

/**
 * Cómo se comparten los flujos de la biblioteca entre TODOS sus consumidores.
 *
 * Antes cada flujo era frío: cada `collect` (pestaña Canciones, Artistas -que también mira
 * [LibraryFlows.songs]-, Géneros, Etiquetas x3, buscador, Recount, el servicio de reproducción, el editor...)
 * lanzaba SU PROPIA consulta `observeSongs()` -la biblioteca entera con 6 relaciones- y su propio
 * `toDomain()`, y lo repetía en cada escritura en la BD: una sola edición de metadatos disparaba
 * una decena de lecturas completas de la fonoteca a la vez, y el mapeo corría en el hilo de quien
 * colectaba (casi siempre el principal). Compartidos en [scope] (IO), hay UNA consulta y
 * UN mapeo por cambio, fuera del hilo principal, y todos reciben el mismo resultado.
 *
 * `replayExpirationMillis = 0`: cuando ya no queda nadie mirando (pasados 5 s), se tira el último
 * valor en vez de guardarlo, para que quien vuelva a suscribirse más tarde nunca reciba una lista
 * vieja de antes de una edición hecha mientras nadie miraba.
 */
internal fun <T> Flow<T>.shareInLibrary(scope: CoroutineScope): Flow<T> = shareIn(scope, SHARING, replay = 1)
