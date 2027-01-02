package com.untar.ultimusic.ui.settings.settingsdialog

import android.view.View
import android.widget.TextView
import androidx.fragment.app.Fragment
import com.untar.ultimusic.R
import com.untar.ultimusic.helpers.network.blockedByHermeticMode
import com.untar.ultimusic.services.genius.GeniusTokenStore
import com.untar.ultimusic.services.youtube.YouTubeApiKeyStore
import com.untar.ultimusic.ui.editor.GeniusTokenDialogFragment
import com.untar.ultimusic.ui.sort.YouTubeApiKeyDialogFragment

/**
 * Genius y la YouTube Data API piden un token/clave que pone cada usuario (ver [GeniusTokenStore] y
 * [YouTubeApiKeyStore]) mediante un diálogo de "Acción requerida" —[GeniusTokenDialogFragment],
 * [YouTubeApiKeyDialogFragment]— que solo sale la primera vez que hace falta: al tocar la varita del
 * editor de canción o al elegir "Popularidad" en el diálogo de ordenar. Si ahí se le da a "Salir",
 * esa entrada no vuelve a ofrecerse sola (`setupDeclined` queda fijo en disco a propósito, para no
 * insistir). Esta sección es la única puerta para volver a abrir esos diálogos después de eso —haya
 * token/clave ya puestos (para cambiarlos) o no (para configurarlos por fin)—, así que aquí se
 * llaman directamente, sin pasar por `shouldOfferSetup`: eso es solo para las ofertas automáticas de
 * los otros sitios, no para una acción que el usuario pide a propósito.
 *
 * La traducción de letras (botón "あ" del iPod) NO está aquí: no pide clave ni cuenta (ver
 * [com.untar.ultimusic.lyrics.LyricsTranslator]), así que no tiene nada que configurar.
 */
class ServicesSection(fragment: Fragment) : SettingsSection(fragment) {

    private lateinit var geniusStatus: TextView
    private lateinit var btnConfigureGenius: TextView
    private lateinit var youtubeStatus: TextView
    private lateinit var btnConfigureYoutube: TextView

    /**
     * Cablea los botones de Genius y YouTube: cada uno abre su diálogo de "Acción requerida" de
     * siempre —[GeniusTokenDialogFragment], [YouTubeApiKeyDialogFragment]— directamente, sin mirar
     * `shouldOfferSetup` (eso es solo para la oferta automática de los otros sitios). Es la única
     * forma de volver a entrar ahí si el usuario rechazó la configuración en su momento, ver la
     * cabecera de la clase.
     */
    override fun bind(view: View) {
        geniusStatus = view.findViewById(R.id.geniusStatus)
        btnConfigureGenius = view.findViewById(R.id.btnConfigureGenius)
        youtubeStatus = view.findViewById(R.id.youtubeStatus)
        btnConfigureYoutube = view.findViewById(R.id.btnConfigureYoutube)
        refreshServiceStatus()

        btnConfigureGenius.setOnClickListener {
            if (context.blockedByHermeticMode()) return@setOnClickListener
            if (fragment.childFragmentManager.findFragmentByTag(GeniusTokenDialogFragment.TAG) == null) {
                GeniusTokenDialogFragment.newInstance()
                    .show(fragment.childFragmentManager, GeniusTokenDialogFragment.TAG)
            }
        }
        btnConfigureYoutube.setOnClickListener {
            if (context.blockedByHermeticMode()) return@setOnClickListener
            if (fragment.childFragmentManager.findFragmentByTag(YouTubeApiKeyDialogFragment.TAG) == null) {
                YouTubeApiKeyDialogFragment.newInstance()
                    .show(fragment.childFragmentManager, YouTubeApiKeyDialogFragment.TAG)
            }
        }
        // Los dos diálogos avisan de cómo han acabado tanto si se configura como si se rechaza (ver
        // su RESULT_KEY); aquí interesan los dos casos por igual, porque los dos pueden cambiar lo
        // que hay que pintar (un token/clave nuevo, o un rechazo que vuelve a dejarlo en "No
        // configurado").
        fragment.childFragmentManager.setFragmentResultListener(
            GeniusTokenDialogFragment.RESULT_KEY, fragment.viewLifecycleOwner
        ) { _, _ -> refreshServiceStatus() }
        fragment.childFragmentManager.setFragmentResultListener(
            YouTubeApiKeyDialogFragment.RESULT_KEY, fragment.viewLifecycleOwner
        ) { _, _ -> refreshServiceStatus() }
    }

    /** Repinta el estado ("Configurado"/"No configurado") y el texto del botón de cada servicio.
     *  Se llama al abrir la pantalla y después de cada vuelta de sus diálogos. */
    private fun refreshServiceStatus() {
        geniusStatus.setText(
            if (GeniusTokenStore.hasUserToken) R.string.settings_service_status_configured
            else R.string.settings_service_status_not_configured
        )
        btnConfigureGenius.setText(
            if (GeniusTokenStore.hasUserToken) R.string.settings_genius_reconfigure
            else R.string.settings_genius_configure
        )
        youtubeStatus.setText(
            if (YouTubeApiKeyStore.hasUserKey) R.string.settings_service_status_configured
            else R.string.settings_service_status_not_configured
        )
        btnConfigureYoutube.setText(
            if (YouTubeApiKeyStore.hasUserKey) R.string.settings_youtube_reconfigure
            else R.string.settings_youtube_configure
        )
    }
}
