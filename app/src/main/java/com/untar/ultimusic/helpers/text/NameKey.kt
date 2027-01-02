package com.untar.ultimusic.helpers.text

/**
 * Nombres de artista, álbum, productor y género: dos que solo se diferencian en las mayúsculas (o en
 * los espacios de alrededor) son el mismo. Las tildes y los signos sí cuentan, a diferencia de en el
 * buscador ([TextSearch]) o al reconocer canciones de una API ([TextMatch]).
 *
 * Se compara en Kotlin y no con `COLLATE NOCASE` porque SQLite solo ignora las mayúsculas de las letras
 * sin tilde: para él «É» y «é» son distintas, y lo mismo con el cirílico o el griego.
 */
fun nameKey(name: String): String = name.trim().lowercase()

fun List<String>.containsName(name: String): Boolean {
    val key = nameKey(name)
    return any { nameKey(it) == key }
}

/** El elemento que se llama [name]: el escrito exactamente igual si lo hay, y si no el primero que solo
 *  cambie en las mayúsculas. */
fun <T> List<T>.findByName(name: String, nameOf: (T) -> String): T? {
    val key = nameKey(name)
    return firstOrNull { nameOf(it) == name } ?: firstOrNull { nameKey(nameOf(it)) == key }
}
