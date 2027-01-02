package com.untar.ultimusic.testing

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.untar.ultimusic.R

/** Una pantalla vacía con el tema de la app, para abrir encima la ventana que se quiere probar. */
class ThemedScreen : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.Theme_UltiMusic)
        super.onCreate(savedInstanceState)
    }
}
