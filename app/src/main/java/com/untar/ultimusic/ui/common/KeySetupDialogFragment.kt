package com.untar.ultimusic.ui.common

import android.app.Dialog
import android.content.ClipboardManager
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.IdRes
import androidx.annotation.LayoutRes
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.content.getSystemService
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.setFragmentResult
import androidx.lifecycle.lifecycleScope
import com.untar.ultimusic.R
import com.untar.ultimusic.helpers.views.AccentTint
import com.untar.ultimusic.ui.PlayerViewModel
import kotlinx.coroutines.launch

/**
 * El diálogo de "Acción requerida" con el que cada usuario pone su propia clave de una API: explica
 * los pasos, abre la web donde se saca y la recoge del portapapeles. Cada subclase pone los textos y
 * qué clave es.
 *
 * ## Por qué Custom Tab y no un WebView
 *
 * Google **bloquea** sus inicios de sesión OAuth desde WebViews embebidos (error
 * `disallowed_useragent`), y quien entra en la web con Google —que son muchos— se quedaría atascado sin
 * salida. Un [CustomTabsIntent] abre el Chrome de verdad, con la sesión que el usuario ya tenga, así que
 * ese login funciona. A cambio no se puede inyectar JavaScript para prerellenar formularios.
 *
 * ## El portapapeles
 *
 * Al volver del navegador se mira si lo copiado tiene pinta de clave y, si la tiene, se valida sin que
 * el usuario tenga que tocar nada más. Solo se lee **después** de haber mandado al usuario al navegador
 * ([openedBrowser]): desde Android 12 el sistema avisa de cada lectura del portapapeles, y hacerlo sin
 * motivo, nada más abrir el diálogo, sería tan gratuito como sospechoso.
 */
abstract class KeySetupDialogFragment : DialogFragment() {

    protected class Setup(
        @LayoutRes val layout: Int,
        @IdRes val status: Int,
        @IdRes val link: Int,
        @StringRes val title: Int,
        @StringRes val exit: Int,
        @StringRes val next: Int,
        @StringRes val loginUrl: Int,
        @StringRes val nothingCopied: Int,
        @StringRes val checking: Int,
        @StringRes val invalid: Int,
        @StringRes val accepted: Int
    )

    protected abstract val setup: Setup

    /** Clave del resultado con el que se avisa a quien abrió esto. Sale por los dos caminos
     *  —[RESULT_CONFIGURED] si puso la clave, [RESULT_DECLINED] si lo rechazó— porque en ambos hay que
     *  seguir adelante con lo que el usuario había pedido. */
    protected abstract val resultKey: String

    protected abstract fun looksValid(candidate: String): Boolean
    protected abstract suspend fun validate(candidate: String): Boolean
    protected abstract fun save(key: String)

    /** Apunta en disco que no lo quiere, para **no volver a insistir**. */
    protected abstract fun saveDeclined()

    protected open fun onContentCreated(content: View) = Unit

    private val playerViewModel: PlayerViewModel by activityViewModels()

    private lateinit var status: TextView

    /** Si ya hemos mandado al usuario al navegador. Ver la sección del portapapeles en la cabecera.
     *  Se guarda en el estado porque el sistema puede recrear la Activity de detrás mientras el
     *  Custom Tab está abierto (girar la pantalla, falta de memoria): perdiéndolo, al volver no se
     *  comprobaría el portapapeles solo, que es lo que prometen las instrucciones. */
    private var openedBrowser = false

    /** Para no lanzar dos validaciones a la vez si el usuario vuelve y toca "Continuar" enseguida. */
    private var validating = false

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        openedBrowser = savedInstanceState?.getBoolean(STATE_OPENED_BROWSER) == true
        val content = layoutInflater.inflate(setup.layout, null)
        status = content.findViewById(setup.status)

        val link = content.findViewById<TextView>(setup.link)
        link.setOnClickListener { openBrowser() }
        // El enlace es amarillo en el XML y la regla del proyecto es que todo lo amarillo use el
        // color dinámico (ver AccentTint). Se tiñe aquí y no en onViewCreated porque un
        // DialogFragment que monta su vista en onCreateDialog no pasa por onCreateView, así que
        // onViewCreated no llega a ejecutarse nunca.
        link.setTextColor(playerViewModel.accentTarget.value)
        onContentCreated(content)

        val dialog = AlertDialog.Builder(requireContext())
            .setTitle(setup.title)
            .setView(content)
            .setNegativeButton(setup.exit) { _, _ -> decline() }
            .setPositiveButton(setup.next, null)
            .create()

        dialog.setOnShowListener {
            AccentTint.buttons(dialog, playerViewModel.accentTarget.value)
            // El listener se pone AQUÍ, y no en setPositiveButton, porque el de la fábrica cierra el
            // diálogo pase lo que pase: si la clave no vale, hay que quedarse abierto y decirlo.
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                checkClipboard(silentIfNothing = false)
            }
        }
        return dialog
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_OPENED_BROWSER, openedBrowser)
    }

    override fun onResume() {
        super.onResume()
        // Volvemos del navegador: si el usuario ha copiado la clave, la damos por buena sola. Si lo
        // que hay en el portapapeles es otra cosa, no se dice nada — todavía puede estar a medias.
        if (openedBrowser) checkClipboard(silentIfNothing = true)
    }

    private fun decline() {
        saveDeclined()
        setFragmentResult(resultKey, bundleOf(RESULT_DECLINED to true))
    }

    private fun openBrowser() {
        openedBrowser = true
        val intent = CustomTabsIntent.Builder().setShowTitle(true).build()
        runCatching { intent.launchUrl(requireContext(), Uri.parse(getString(setup.loginUrl))) }
            .onFailure {
                // Sin ningún navegador que soporte Custom Tabs (raro, pero posible en una ROM
                // pelada) no hay nada que hacer salvo decirlo: el proceso es en la web.
                Toast.makeText(requireContext(), R.string.genius_setup_no_browser, Toast.LENGTH_LONG).show()
            }
    }

    /**
     * Mira si el portapapeles trae algo con forma de clave y, si es así, la valida.
     *
     * [silentIfNothing] distingue las dos formas de llegar aquí: al volver del navegador (automático, y
     * callar si no hay nada es lo correcto porque el usuario puede ir por la mitad) y al pulsar
     * "Continuar" (deliberado, así que hay que explicar por qué no se sigue).
     */
    private fun checkClipboard(silentIfNothing: Boolean) {
        if (validating) return

        val candidate = requireContext().getSystemService<ClipboardManager>()?.primaryClip
            ?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)?.coerceToText(requireContext())?.toString()
            ?.trim()

        if (candidate == null || !looksValid(candidate)) {
            if (!silentIfNothing) showStatus(setup.nothingCopied, isError = true)
            return
        }

        validating = true
        showStatus(setup.checking, isError = false)

        lifecycleScope.launch {
            val valid = validate(candidate)
            validating = false
            if (valid) {
                save(candidate)
                setFragmentResult(resultKey, bundleOf(RESULT_CONFIGURED to true))
                Toast.makeText(requireContext(), setup.accepted, Toast.LENGTH_SHORT).show()
                dismiss()
            } else {
                showStatus(setup.invalid, isError = true)
            }
        }
    }

    private fun showStatus(messageRes: Int, isError: Boolean) {
        status.isVisible = true
        status.setText(messageRes)
        status.setTextColor(
            if (isError) requireContext().getColor(R.color.um_error)
            else playerViewModel.accentTarget.value
        )
    }

    companion object {
        private const val STATE_OPENED_BROWSER = "opened_browser"
        const val RESULT_CONFIGURED = "configured"
        const val RESULT_DECLINED = "declined"
    }
}
