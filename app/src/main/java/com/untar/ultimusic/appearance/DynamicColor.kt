package com.untar.ultimusic.appearance

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import androidx.core.graphics.ColorUtils
import androidx.palette.graphics.Palette
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.untar.ultimusic.covers.AudioCover
import com.untar.ultimusic.covers.CoverArt
import com.untar.ultimusic.covers.CoverLoader
import com.untar.ultimusic.covers.GroupCoverSource
import com.untar.ultimusic.data.AccentThemePreferences
import com.untar.ultimusic.data.DynamicColorPreferences
import com.untar.ultimusic.data.ThemePreferences
import com.untar.ultimusic.services.storage.SafStorage
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Saca un color de acento de una carátula para teñir con él la interfaz (pestañas, barras de
 * progreso, la rueda del iPod, la cabecera de la ficha de un álbum...). Es lo que sustituye al
 * amarillo fijo de UltiMusic cuando hay algo que suena o una ficha abierta.
 *
 * Usa **Palette**, una librería de AndroidX que analiza un `Bitmap` y devuelve un puñado de colores
 * representativos ("swatches") ya clasificados: vibrante, apagado, oscuro, claro... Nosotros
 * preferimos los vivos, porque un gris sacado de una portada oscura no se distinguiría del fondo.
 * Eso sí: un swatch "vivo" que solo cubre un puñado de píxeles (un detalle minúsculo de la
 * carátula) queda descartado a favor de uno con más peso real; ver [pickSwatch].
 *
 * El color elegido se normaliza después con [readable]: se le fuerza un mínimo de saturación y una
 * franja de luminosidad, de forma que siempre destaque sobre el fondo negro de la app y el texto
 * blanco encima siga leyéndose. Sin eso, una portada casi blanca daría un acento invisible y una
 * casi negra, uno indistinguible del fondo.
 *
 * Cada resultado se cachea (ver [cache]) con una clave que identifica la carátula concreta (ruta +
 * fecha de modificación, igual que [CoverFileKeyer]/[AudioCoverKeyer]), así que la MISMA carátula
 * da SIEMPRE el mismo acento mientras no se edite: sin la caché, `updateAccent` en
 * [com.untar.ultimusic.playback.PlaybackService] recalculaba desde cero en cada cambio de canción,
 * y una carátula con varias zonas de saturación parecida podía acabar en un swatch distinto de una
 * pasada a otra por mínimas diferencias de decodificación.
 */
object DynamicColor {

    /**
     * El color del tema elegido en Ajustes ([AccentThemePreferences], el dorado por defecto): se usa
     * mientras no hay carátula de la que sacar nada o con el color dinámico apagado.
     *
     * Se lee en cada acceso, no es una constante: cambiar el tema en Ajustes lo cambia al momento.
     * Los `@color/um_gold*` del XML siguen siendo el dorado, pero solo como valor de arranque que el
     * acento pisa en cuanto llega.
     */
    val DEFAULT: Int get() = AccentThemePreferences.color.value

    /**
     * Para una carátula sin color real (blanco y negro o casi): el mismo gris del tema "Gris",
     * válido en modo claro y oscuro y sin inventar un matiz que no está en la imagen (ver el porqué
     * en [pickSwatch], que es quien de verdad decide cuándo hace falta este recurso en vez de
     * [DEFAULT]).
     */
    private const val GRAYSCALE_FALLBACK = AccentThemePreferences.GRAY

    /**
     * Carga la imagen indicada (cualquier dato que entienda Coil: un [Uri], un
     * `AudioCover`...) y devuelve su color de acento, o [DEFAULT] si no hay imagen o no se puede
     * analizar.
     *
     * Es `suspend` porque decodificar la imagen y recorrer sus píxeles es trabajo pesado que no
     * puede ir en el hilo principal; se llama desde el `viewModelScope`.
     */
    suspend fun fromCover(context: Context, data: Any): Int = withContext(Dispatchers.IO) {
        // Color dinámico apagado en Ajustes: amarillo fijo y ni se decodifica la carátula.
        if (!DynamicColorPreferences.enabled.value) return@withContext DEFAULT
        val key = cacheKey(context, data)
        key?.let { cache[it] }?.let { return@withContext it }

        val bitmap = loadBitmap(context, data) ?: return@withContext DEFAULT
        val palette = runCatching { Palette.from(bitmap).clearFilters().generate() }
            .getOrNull() ?: return@withContext DEFAULT

        // null = portada sin color real (blanco y negro o casi, ver pickSwatch): no se pasa por
        // [readable] -que inventaría un matiz arbitrario para un gris- y se usa directamente
        // [GRAYSCALE_FALLBACK].
        val color = pickSwatch(palette)?.let { readable(it.rgb) } ?: GRAYSCALE_FALLBACK
        key?.let { cache[it] = color }
        color
    }

    /**
     * Elige qué [Palette.Swatch] usar, de más a menos "vivo": vibrante, apagado, oscuro, claro...
     * El dominante (el color que más superficie ocupa) es el último recurso real.
     *
     * Antes de aceptar un candidato "vivo" se comprueba que represente al menos
     * [MIN_POPULATION_FRACTION] de los píxeles analizados: un `vibrantSwatch` sacado de un detalle
     * minúsculo de la carátula (una etiqueta, un reflejo) no es representativo y descolocaba el
     * acento respecto a lo que se ve a simple vista. Si ningún "vivo" llega a ese umbral, se cae al
     * dominante de verdad -el color que de hecho ocupa más carátula-, y solo si ni eso hay se
     * rescata el primer candidato "vivo" encontrado, por pequeño que sea, antes que rendirse.
     *
     * Todos los candidatos (incluido el dominante) pasan además por [hasColor]: un swatch casi
     * acromático -gris o negro, típico del dominante de una portada oscura- no vale como base para
     * el acento. El motivo es [readable]: fuerza la saturación de lo que le llegue pero no toca el
     * matiz, y el matiz que calcula `ColorUtils.colorToHSL` para un color sin saturación real (R≈G≈B)
     * es arbitrario -normalmente 0°, es decir, rojo-. Sin este filtro, `readable` "rescataba" un
     * negro convirtiéndolo en un rojo oscuro que no estaba en ningún sitio de la carátula. Por eso,
     * si NINGÚN candidato tiene color de verdad (portada en blanco y negro), esta función devuelve
     * `null` en vez de inventar un matiz: quien llama ([fromCover]) cae entonces a
     * [GRAYSCALE_FALLBACK], no a [DEFAULT] (el amarillo, reservado para cuando no hay carátula de la
     * que sacar nada).
     */
    private fun pickSwatch(palette: Palette): Palette.Swatch? {
        val totalPopulation = palette.swatches.sumOf { it.population }.coerceAtLeast(1)
        val vividCandidates = listOfNotNull(
            palette.vibrantSwatch,
            palette.lightVibrantSwatch,
            palette.darkVibrantSwatch,
            palette.mutedSwatch,
            palette.lightMutedSwatch,
            palette.darkMutedSwatch
        ).filter { it.hasColor() }
        val dominant = palette.dominantSwatch?.takeIf { it.hasColor() }

        return vividCandidates.firstOrNull { it.population.toFloat() / totalPopulation >= MIN_POPULATION_FRACTION }
            ?: dominant
            ?: vividCandidates.firstOrNull()
    }

    /**
     * `true` si el swatch tiene matiz de verdad -saturación nativa por encima de
     * [MIN_SOURCE_SATURATION]-, y no es un gris o negro casi puro cuyo matiz calculado sería
     * arbitrario. Ver el porqué en [pickSwatch].
     */
    private fun Palette.Swatch.hasColor(): Boolean = hsl[1] >= MIN_SOURCE_SATURATION

    /**
     * Caché en memoria de acentos ya calculados, para que la misma carátula (ver [cacheKey]) no se
     * vuelva a analizar ni pueda dar un resultado distinto de una vez a otra. Un `Map<String, Int>`
     * de miles de entradas no pesa nada, así que no hace falta límite de tamaño ni política de
     * expulsión.
     */
    private val cache = ConcurrentHashMap<String, Int>()

    /**
     * Identifica de forma estable la carátula que hay detrás de [data], para cachear su acento.
     * Replica a mano la clave que ya usan [CoverFileKeyer]/[AudioCoverKeyer]/[GroupCoverKeyer] para
     * la caché de Coil (ruta + versión del contenido, ver [SafStorage.contentVersion], o revisión
     * del collage): así una edición de carátula -que reescribe el archivo y le sube la versión-
     * invalida el acento cacheado igual
     * que ya invalida la miniatura cacheada, sin tener que escuchar [CoverArt.touch] aparte.
     *
     * `null` para cualquier tipo de dato que no reconozcamos: en ese caso simplemente no se cachea,
     * en vez de arriesgarse a una clave incorrecta.
     */
    private fun cacheKey(context: Context, data: Any): String? = when (data) {
        is Uri -> "$data:${SafStorage.contentVersion(data)}"
        is AudioCover -> {
            val file = data.file
            val thumbnail = data.fallbackThumbnail
            "$file:${file?.let { SafStorage.contentVersion(it) } ?: 0}:" +
                "$thumbnail:${thumbnail?.let { SafStorage.contentVersion(it) } ?: 0}"
        }
        is GroupCoverSource -> "${data.kind}:${data.id}:${CoverArt.revision.value}"
        else -> null
    }

    /**
     * Decodifica la imagen con el mismo [ImageLoader][coil.ImageLoader] que usa toda la app, así que
     * también funciona con las carátulas embebidas en los archivos de audio.
     *
     * `allowHardware(false)` es imprescindible: por defecto Coil devuelve "hardware bitmaps", que
     * viven en la memoria de la GPU y cuyos píxeles NO se pueden leer desde la CPU; Palette
     * necesita leerlos uno a uno, así que hay que pedir un bitmap normal.
     */
    private suspend fun loadBitmap(context: Context, data: Any): Bitmap? {
        val request = ImageRequest.Builder(context)
            .data(data)
            .allowHardware(false)
            // Reducirla acelera muchísimo el análisis y no cambia los colores dominantes.
            .size(SAMPLE_SIZE)
            .build()
        val result = runCatching { CoverLoader.get(context).execute(request) }.getOrNull()
        return (result as? SuccessResult)?.drawable?.let { (it as? BitmapDrawable)?.bitmap }
    }

    /**
     * Ajusta un color para que sirva de acento sobre fondo negro: sube la saturación si es
     * demasiado apagado y mete la luminosidad en una franja media-alta (ni tan oscuro que se pierda
     * en el fondo, ni tan claro que deslumbre).
     *
     * Trabaja en HSL (tono, saturación, luminosidad) en vez de en RGB porque ahí "más vivo" y "más
     * claro" son literalmente subir un número, mientras que en RGB habría que tocar los tres
     * canales a la vez sin cambiar el tono.
     */
    private fun readable(color: Int): Int {
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(color, hsl)
        hsl[1] = hsl[1].coerceAtLeast(MIN_SATURATION)
        hsl[2] = hsl[2].coerceIn(MIN_LIGHTNESS, MAX_LIGHTNESS)
        return ColorUtils.HSLToColor(hsl)
    }

    /**
     * Un color elegido con el color picker del tema, ajustado igual que [readable] (luminosidad en
     * la franja media-alta y saturación mínima) para que no pueda quedar negro sobre negro ni tan
     * claro que rompa los tonos [dark]/[faint]. Un gris (saturación por debajo de
     * [MIN_SOURCE_SATURATION]) se queda gris en vez de recibir un matiz inventado.
     */
    fun forTheme(color: Int): Int {
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(color, hsl)
        if (hsl[1] >= MIN_SOURCE_SATURATION) hsl[1] = hsl[1].coerceAtLeast(MIN_SATURATION)
        hsl[2] = hsl[2].coerceIn(MIN_LIGHTNESS, MAX_LIGHTNESS)
        return ColorUtils.HSLToColor(hsl)
    }

    /**
     * El color **oscuro**: el matiz y la saturación del color dado con una luminosidad FIJA
     * ([DARK_LIGHTNESS]), y la opacidad intacta. Es lo que sustituye a `@color/um_gold_dark`.
     *
     * Antes dividía los canales RGB entre 5, que en HSL equivale a dividir la luminosidad entre 5:
     * como el acento llega con luminosidad 0.45–0.72, el oscuro variaba de 0.09 a 0.14 según la
     * canción. Con luminosidad fija todas las canciones tienen el mismo "peso" de fondo y solo cambia
     * el matiz. Cuidado con no confundirlo con [asBackground], que además desatura (ver ahí).
     */
    fun dark(color: Int): Int = withLightness(color, themed(DARK_LIGHTNESS))

    /**
     * El color **débil** (faint): el [dark] con la mitad de su luminosidad ([FAINT_LIGHTNESS]).
     * Casi negro, pero con el matiz y la saturación del color dado para que al cambiar de canción
     * se siga notando. Pensado para fondos donde las filas coloreadas no deben desentonar.
     */
    fun faint(color: Int): Int = withLightness(color, themed(FAINT_LIGHTNESS))

    /**
     * El color **claro**: el inverso del [dark], es decir, el mismo matiz y saturación con una
     * luminosidad FIJA alta ([LIGHT_LIGHTNESS]). Cercano al blanco pero todavía reconocible como
     * del color de la canción. Para textos y botones que antes eran grises claros o blancos.
     */
    fun light(color: Int): Int = withLightness(color, themed(LIGHT_LIGHTNESS))

    /**
     * En el tema claro los tonos [dark], [faint] y [light] son "el opuesto" en luminosidad (1 - L):
     * el oscuro pasa a ser un tono muy claro para los fondos y el claro uno oscuro para los textos.
     * El color base del acento no cambia. Los equivalentes estáticos están en
     * `values-notnight/colors.xml`.
     */
    private fun themed(lightness: Float): Float =
        if (ThemePreferences.isLight()) 1f - lightness else lightness

    /** Mismo matiz y saturación que [color], con luminosidad [lightness] y la opacidad original. */
    private fun withLightness(color: Int, lightness: Float): Int {
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(color, hsl)
        hsl[2] = lightness
        return ColorUtils.setAlphaComponent(ColorUtils.HSLToColor(hsl), Color.alpha(color))
    }

    /**
     * Versión apagada y oscura del acento, para usarla de FONDO (la cabecera de la ficha de un
     * álbum). Un acento a plena intensidad detrás de un texto sería ilegible.
     *
     * No es lo mismo que [dark]: aquí además se **desatura**, para que el resultado sea un fondo
     * neutro sobre el que se lea el texto, salga de donde salga el acento. [dark] conserva el tono y
     * la viveza; solo fija la luz.
     */
    fun asBackground(color: Int): Int {
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(color, hsl)
        hsl[1] = hsl[1] * BACKGROUND_SATURATION_FACTOR
        hsl[2] = BACKGROUND_LIGHTNESS
        return ColorUtils.HSLToColor(hsl)
    }

    /**
     * El fondo de la tarjeta de lo que suena en las listas, que lleva encima el texto normal de la fila.
     * Es [asBackground], y en el tema claro lo mismo con la luminosidad opuesta (ver [themed]). Al ser
     * fija, el salto de luz con las demás tarjetas ([dark]) es igual con cualquier acento, también con
     * un gris, que no tiene color que lo distinga.
     */
    fun nowPlaying(accent: Int): Int = withLightness(asBackground(accent), themed(BACKGROUND_LIGHTNESS))

    /**
     * Una paleta de [count] colores distinguibles entre sí, construida A PARTIR del acento: se parte
     * de su tono y se va girando la rueda de color en pasos iguales. Es lo que pinta los sectores de
     * la tarta de géneros de UltiMusic Recount (ver
     * [com.untar.ultimusic.ui.recount.PieChartView]).
     *
     * Se genera en vez de sacarla de `colors.xml` para cumplir la regla de la app: nada de colores
     * fijos donde debería haber color dinámico. Girar el TONO y dejar quietas saturación y
     * luminosidad es lo que hace que los sectores se distingan bien entre ellos sin que ninguno se
     * vaya a un gris apagado o a un blanco que deslumbre; son los mismos límites que aplica
     * [readable] al acento, así que la tarta entera pertenece visualmente a la misma familia que el
     * resto de la pantalla.
     *
     * El primer color es SIEMPRE el acento normalizado, así que el sector mayoritario —el primero,
     * porque los sectores llegan ya ordenados— se ve del color de la canción que suena.
     */
    fun palette(accent: Int, count: Int): List<Int> {
        if (count <= 0) return emptyList()
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(accent, hsl)
        val saturation = hsl[1].coerceAtLeast(MIN_SATURATION)
        val lightness = hsl[2].coerceIn(MIN_LIGHTNESS, MAX_LIGHTNESS)
        val step = 360f / count
        return List(count) { index ->
            ColorUtils.HSLToColor(
                floatArrayOf((hsl[0] + step * index) % 360f, saturation, lightness)
            )
        }
    }

    /**
     * Color de texto que se lee sobre [background]: blanco sobre fondos oscuros, negro sobre claros.
     * La "luminancia" no es la media de los canales, sino una media ponderada que imita cómo de
     * brillante percibe el ojo cada color (el verde pesa mucho más que el azul).
     */
    fun onColor(background: Int): Int =
        if (ColorUtils.calculateLuminance(background) > 0.5) Color.BLACK
        else Color.WHITE

    /**
     * `ColorStateList` para la pista de un `MaterialSwitch`: [accent] cuando está encendido, gris
     * (el que traiga [defaultTrackTint] de fábrica, o [Color.GRAY] si no hay ninguno) cuando está
     * apagado.
     *
     * Antes se aplicaba [accent] a los dos estados a la vez, así que el interruptor apagado también
     * se veía teñido del color de la carátula en vez de gris neutro. [defaultTrackTint] hay que
     * capturarlo del propio switch ANTES de tocar su `trackTintList` por primera vez, porque una vez
     * pisado ya no se puede recuperar el gris original del tema.
     *
     * El "pulsa en amarillo al tocarlo" que esto parece que debería arreglar en realidad **no** está
     * aquí: el `trackTint` es el relleno sólido de la pista, y el halo que se ve al tocar el switch
     * es un `android:background` aparte que `MaterialSwitch` hereda de AppCompat, ajeno del todo a
     * `trackTint`/`thumbTint`. Ver `ThemeOverlay.UltiMusic.SwitchRippleWhite` en `styles.xml`, que es
     * donde se corrige de verdad.
     */
    fun switchTrackTint(accent: Int, defaultTrackTint: ColorStateList?): ColorStateList {
        val uncheckedColor = defaultTrackTint
            ?.getColorForState(intArrayOf(-android.R.attr.state_checked), Color.GRAY)
            ?: Color.GRAY
        return ColorStateList(
            arrayOf(
                intArrayOf(android.R.attr.state_checked),
                intArrayOf(-android.R.attr.state_checked)
            ),
            intArrayOf(accent, uncheckedColor)
        )
    }

    private const val SAMPLE_SIZE = 128
    private const val MIN_POPULATION_FRACTION = 0.08f
    private const val MIN_SOURCE_SATURATION = 0.12f
    private const val MIN_SATURATION = 0.35f
    private const val MIN_LIGHTNESS = 0.45f
    private const val MAX_LIGHTNESS = 0.72f
    private const val DARK_LIGHTNESS = 0.115f
    private const val FAINT_LIGHTNESS = DARK_LIGHTNESS / 2
    private const val LIGHT_LIGHTNESS = 0.82f
    private const val BACKGROUND_SATURATION_FACTOR = 0.55f
    private const val BACKGROUND_LIGHTNESS = 0.40f
}
