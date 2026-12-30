package com.untar.ultimusic.model

import com.untar.ultimusic.covers.CoverRef

/**
 * Modelos de DOMINIO de UltiMusic Recount. Ninguno de ellos se guarda: todos se CALCULAN al abrir la
 * pantalla, a partir de las escuchas crudas
 * ([com.untar.ultimusic.data.db.entities.PlayEventEntity]) cruzadas con la fonoteca tal y como está
 * en ese momento (ver [com.untar.ultimusic.data.RecountRepository]).
 *
 * Esa es la razón de que aquí no haya ids de artista ni de género y sí un [RecountEntry.label] de
 * texto: lo que se pinta es el resultado de una agregación, no una entidad. La única entrada que
 * conserva su id es la de una canción viva, y solo para poder resolver su carátula.
 */

/**
 * Una fila de cualquiera de los tres tops (canciones, artistas, géneros): quién es, cuántas veces
 * sonó y cuánto tiempo en total.
 *
 * [cover] es null en los géneros (no tienen imagen, ni ficha, ni id — ver [GenreSummary]).
 *
 * [share] es qué parte del año se llevó esta fila, en reproducciones y NO en tiempo: dos canciones
 * con las mismas escuchas pesan lo mismo aunque una dure el triple que la otra. Se reparte siempre
 * sobre [RecountData.totalPlays], el total de verdad del año, así que en el top de canciones las
 * fracciones suman como mucho 100%, pero en los de artistas y géneros pueden pasarse: una canción
 * con tres artistas suma su reproducción entera a los tres. No es un error de cuentas, es lo que
 * significa la cifra — "de todo lo que escuché este año, un 40% llevaba a este artista".
 */
data class RecountEntry(
    val label: String,
    val plays: Int,
    val playedMs: Long,
    val share: Float = 0f,
    val songId: Long? = null,
    val cover: CoverRef? = null,
    /** Solo en el top de países: el código del país (entonces [label] es ese mismo código y el
     *  nombre se resuelve al pintar, en el idioma de la app) y cuántos artistas distintos de ese
     *  país sonaron en el año. */
    val country: String? = null,
    val artistCount: Int = 0,
    /** Solo en el top de artistas: el país del artista, para pintar su bandera junto al nombre
     *  como en el resto de la app. Null si no se conoce. */
    val artistCountry: String? = null
)

/** Un sector de la tarta de géneros: qué género, qué fracción del total de reproducciones se lleva
 *  ([fraction], entre 0 y 1) y si es el sector agregado "Otros" (ver [RecountData.genreSlices]). */
data class GenreSlice(
    val label: String,
    val plays: Int,
    val playedMs: Long,
    val fraction: Float,
    val isOther: Boolean = false
)

/**
 * Todo lo que se pinta de un año concreto. [totalPlays]/[totalMs] son el total del año contando solo
 * canciones que siguen en la fonoteca: las escuchas de canciones borradas u ocultas no cuentan para
 * nada (ver [com.untar.ultimusic.data.RecountRepository]).
 *
 * [isEmpty] distingue "todavía no hay nada de este año" de "hay datos pero todo son ceros", para que
 * la pantalla pueda enseñar su estado vacío en vez de cuatro listas en blanco.
 */
data class RecountData(
    val year: Int,
    val totalPlays: Int,
    val totalMs: Long,
    val topSongs: List<RecountEntry>,
    val topArtists: List<RecountEntry>,
    val topCountries: List<RecountEntry>,
    val topGenres: List<RecountEntry>,
    val genreSlices: List<GenreSlice>,
    /** Null si no hay datos suficientes para calcularla (ver [MusicalAge]): entonces la sección no
     *  se enseña. */
    val musicalAge: MusicalAge? = null
) {
    val isEmpty: Boolean get() = totalPlays == 0
}

/**
 * La edad musical del año: a qué edad "suena" lo que más se escucha, comparado con lo que hay en la
 * fonoteca. Idea copiada del "pico de reminiscencia" de Spotify (la música que más nos marca es la
 * de los 16-21 años), pero sin servidor: en lugar de compararse con otros oyentes, cada época se
 * compara con lo que pesa en la propia fonoteca. Ver [com.untar.ultimusic.data.RecountRepository]
 * para el cálculo.
 *
 * [exactAge] es la media ponderada sin redondear (la suma de [MusicalAgeDecade.yearsContributed]);
 * [age] es la que se pinta. [averageRatio] es el ratio medio de la fonoteca (reproducciones por
 * canción) que sirve de "esperado", y [playsWithoutYear] las reproducciones del año que no han
 * podido contar por no tener año (o tenerlo antes de 1950 o en el futuro).
 */
data class MusicalAge(
    val age: Int,
    val exactAge: Double,
    val averageRatio: Double,
    val playsWithoutYear: Int,
    val decades: List<MusicalAgeDecade>
)

/**
 * Una fila de la tabla de "Cómo se calcula la edad musical". [plays] y [expected] son los totales
 * de la década (lo esperado es canciones × ratio medio); [weight] (0-1) y [yearsContributed] son
 * el peso que las ventanas de 5 años repartieron a los años en positivo de esta década, que no
 * tiene por qué coincidir en signo con plays − expected: una década escuchada por debajo de la
 * media puede tener un año suelto que sí cuenta.
 */
data class MusicalAgeDecade(
    val decade: Int,
    val songs: Int,
    val plays: Int,
    val expected: Double,
    val weight: Double,
    val yearsContributed: Double
)

/**
 * Una columna del histograma de la fonoteca. [year] es el año de publicación
 * ([Song.year]) y [songCount] cuántas canciones de la fonoteca lo llevan.
 *
 * [isGapEdge] marca las dos columnas vacías que hacen de borde de un hueco largo (ver
 * [HistogramData.bars]): se dibujan a cero, y entre ellas va la raya vertical que resume todos los
 * años que se han ocultado.
 */
data class HistogramBar(
    val year: Int,
    val songCount: Int,
    val isGapEdge: Boolean = false
)

/**
 * El histograma entero de la fonoteca: cuántas canciones hay de cada año de publicación.
 *
 * [bars] NO es el rango de años completo. Cuando hay una cadena de 3 o más años seguidos sin ninguna
 * canción, solo sobreviven el primero y el último de esa cadena (ambos con [HistogramBar.isGapEdge]
 * a true) y los de en medio desaparecen; la UI dibuja una raya vertical entre esos dos bordes para
 * indicar el salto. Sin esto, una fonoteca con un disco de 1968 y el resto a partir de 2015 se
 * pintaría como 45 columnas vacías y un puñado de barras aplastadas en el borde derecho.
 *
 * [unknownYearCount] son las canciones sin año, que no pueden colocarse en ningún punto del eje X y
 * por eso se cuentan aparte, como nota bajo el gráfico, en vez de inventarles una columna.
 */
data class HistogramData(
    val bars: List<HistogramBar>,
    val unknownYearCount: Int
) {
    val maxCount: Int get() = bars.maxOfOrNull { it.songCount } ?: 0
    val isEmpty: Boolean get() = bars.none { it.songCount > 0 }
}
