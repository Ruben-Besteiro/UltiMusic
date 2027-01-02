package com.untar.ultimusic.services.android

import android.content.Context
import android.content.Intent
import android.net.Uri

/** Abre [url] fuera de la app, en el navegador o en la app que la atienda. Si no hay ninguna, no pasa nada. */
fun Context.openLink(url: String) {
    runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
}
