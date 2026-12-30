package com.untar.ultimusic.ui.editor

import android.content.ClipData
import android.content.ClipboardManager
import android.view.View
import android.widget.Toast
import androidx.core.content.getSystemService
import com.untar.ultimusic.R
import com.untar.ultimusic.services.genius.GeniusApi
import com.untar.ultimusic.services.genius.GeniusTokenStore
import com.untar.ultimusic.ui.common.KeySetupDialogFragment

/**
 * El diálogo de "Acción requerida" que sale al tocar la varita del editor de CANCIÓN cuando todavía
 * no hay token de Genius guardado (ver [GeniusTokenStore] sobre por qué lo pone cada usuario).
 *
 * ## Por qué solo en el editor de canción
 *
 * El autorrelleno de ÁLBUM no llama a Genius en ningún momento: [MetadataSuggestionsViewModel.enrich]
 * se corta en seco si el tipo no es `SuggestionKind.SONG`, así que allí todo sale de iTunes, que no
 * pide clave ninguna. Poner esta puerta también en el editor de álbum sería pedirle al usuario que
 * configure algo que esa pantalla no va a usar.
 *
 * ## Los botones de copiar
 *
 * El formulario de Genius no se puede prerellenar desde aquí (ver [KeySetupDialogFragment]): pegar dos
 * campos cuesta un toque, y no depende de una maquetación de terceros que puede cambiar cualquier día y
 * romperse en silencio.
 *
 * ## Rechazarlo
 *
 * El autorrelleno funciona sin Genius —lo hace todo iTunes—, solo que sin productores, sin datos del
 * remix, sin videoclip y con la carátula del disco en vez de la de la canción. Poder decir que no importa
 * de verdad: el usuario puede estar baneado de Genius, en cuyo caso el proceso no lo puede completar por
 * mucho que quiera, y sin esta salida se quedaría sin autorrelleno para siempre por algo ajeno a la
 * aplicación.
 */
class GeniusTokenDialogFragment : KeySetupDialogFragment() {

    override val setup = Setup(
        layout = R.layout.dialog_genius_token,
        status = R.id.geniusSetupStatus,
        link = R.id.geniusSetupLink,
        title = R.string.genius_setup_title,
        exit = R.string.genius_setup_exit,
        next = R.string.genius_setup_continue,
        loginUrl = R.string.genius_setup_login_url,
        nothingCopied = R.string.genius_setup_no_token,
        checking = R.string.genius_setup_checking,
        invalid = R.string.genius_setup_invalid,
        accepted = R.string.genius_setup_ok
    )

    override val resultKey get() = RESULT_KEY

    override fun looksValid(candidate: String) = GeniusTokenStore.looksLikeToken(candidate)
    override suspend fun validate(candidate: String) = GeniusApi.validateToken(candidate)
    override fun save(key: String) = GeniusTokenStore.save(key)
    override fun saveDeclined() = GeniusTokenStore.decline()

    override fun onContentCreated(content: View) {
        content.findViewById<View>(R.id.geniusSetupCopyName).setOnClickListener {
            copy(getString(R.string.genius_setup_value_name))
        }
        content.findViewById<View>(R.id.geniusSetupCopyUrl).setOnClickListener {
            copy(getString(R.string.genius_setup_url))
        }
    }

    private fun copy(text: String) {
        val clipboard = requireContext().getSystemService<ClipboardManager>() ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText("UltiMusic", text))
        // Desde Android 13 el sistema ya enseña su propia confirmación al copiar; duplicarla con un
        // Toast propio se vería dos veces.
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU) {
            Toast.makeText(requireContext(), R.string.genius_setup_copied, Toast.LENGTH_SHORT).show()
        }
    }

    companion object {
        const val TAG = "genius_token_setup"

        /**
         * Aviso al editor de cómo ha acabado esto, para que abra el autorrelleno que el usuario había
         * pedido en primer lugar sin obligarle a volver a tocar la varita. Sale por los dos caminos
         * —[RESULT_CONFIGURED] si puso el token, [RESULT_DECLINED] si lo rechazó— porque en ambos hay
         * que seguir adelante; lo único que cambia es si Genius participa o lo hace todo iTunes.
         */
        const val RESULT_KEY = "genius_token_result"
        const val RESULT_CONFIGURED = KeySetupDialogFragment.RESULT_CONFIGURED
        const val RESULT_DECLINED = KeySetupDialogFragment.RESULT_DECLINED

        fun newInstance() = GeniusTokenDialogFragment()
    }
}
