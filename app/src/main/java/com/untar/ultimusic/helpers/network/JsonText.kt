package com.untar.ultimusic.helpers.network

import org.json.JSONObject

/**
 * El texto de [key], o null si no está, está vacío o viene como `null`. El `optString` de Android convierte
 * un `null` de JSON en el TEXTO "null", que acabaría enseñándose o guardándose como si fuera un dato.
 */
fun JSONObject.optText(key: String): String? =
    if (isNull(key)) null else optString(key).takeIf { it.isNotBlank() }
