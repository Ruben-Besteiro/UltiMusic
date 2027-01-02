package com.untar.ultimusic.covers

import android.content.Context
import android.net.Uri
import coil.ImageLoader
import coil.key.Keyer
import coil.request.CachePolicy
import coil.request.Options
import com.untar.ultimusic.data.HermeticModePreferences
import com.untar.ultimusic.services.storage.SafStorage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

/** Provee un [ImageLoader] compartido con soporte para carátulas embebidas de audio. */
object CoverLoader {
    @Volatile
    private var instance: ImageLoader? = null

    /**
     * Mientras es true (se está arrastrando una barra de scroll, ver `attachScrollbarDrag`) ninguna
     * carátula se empieza a cargar: cada salto de la barra enlaza una pantalla entera de filas que
     * solo se ven un fotograma, y cada una lanzaba su extracción de arte (MediaMetadataRetriever,
     * collages...) compitiendo por la CPU con el propio arrastre. Retenidas aquí, Coil las cancela
     * solo en cuanto la fila se vuelve a enlazar; al soltar, se cargan las que siguen en pantalla.
     */
    private val paused = MutableStateFlow(false)

    fun setPaused(value: Boolean) {
        paused.value = value
    }

    private val pauseInterceptor = coil.intercept.Interceptor { chain ->
        if (paused.value) paused.first { !it }
        chain.proceed(chain.request)
    }

    /** Con el modo hermético, las imágenes de internet solo salen si ya están guardadas en el móvil. */
    private val hermeticInterceptor = coil.intercept.Interceptor { chain ->
        val request = chain.request
        chain.proceed(
            if (HermeticModePreferences.isOn) request.newBuilder().networkCachePolicy(CachePolicy.DISABLED).build()
            else request
        )
    }

    fun get(context: Context): ImageLoader =
        instance ?: synchronized(this) {
            instance ?: ImageLoader.Builder(context.applicationContext)
                .components {
                    add(pauseInterceptor)
                    add(hermeticInterceptor)
                    add(AudioCoverFetcher.Factory())
                    add(GroupCoverFetcher.Factory())
                    add(CoverFileKeyer())
                    add(AudioCoverKeyer())
                    add(GroupCoverKeyer())
                }
                .build()
                .also { instance = it }
        }
}

/**
 * Claves de caché de Coil que incluyen la versión del contenido del archivo (ver
 * [SafStorage.contentVersion]; antes era su fecha de modificación, que costaba una consulta IPC en el
 * hilo principal por cada bind).
 *
 * El editor de metadatos reutiliza el MISMO nombre de archivo al reemplazar una carátula (ver
 * [LibraryRepository.importCoverImage][com.untar.ultimusic.data.libraryrepository.LibraryRepository.importCoverImage]):
 * si el título no cambia, el archivo viejo se borra y el nuevo se importa con el mismo nombre. Sin
 * esto, la clave de caché de Coil (por defecto, la ruta del archivo) sería idéntica antes y después,
 * así que la caché en memoria seguiría devolviendo el bitmap viejo en todos los sitios menos en la
 * vista previa del propio editor (que carga el URI recién elegido directamente, sin pasar por Coil).
 */
class CoverFileKeyer : Keyer<Uri> {
    override fun key(data: Uri, options: Options): String =
        "$data:${SafStorage.contentVersion(data)}"
}
