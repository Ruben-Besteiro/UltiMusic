package com.untar.ultimusic.helpers.text

import java.util.Locale

/** "230" -> "230 Hz", "1200" -> "1.2 kHz". Con Locale.ROOT para que el punto no cambie con el idioma. */
fun formatFrequency(hz: Int): String =
    if (hz >= 1000) String.format(Locale.ROOT, "%.1f kHz", hz / 1000f) else "$hz Hz"
