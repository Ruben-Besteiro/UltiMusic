package com.untar.ultimusic.ui.mainactivity

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.install.model.UpdateAvailability
import com.untar.ultimusic.R
import com.untar.ultimusic.data.HermeticModePreferences
import com.untar.ultimusic.helpers.dialogs.ConfirmDialog
import com.untar.ultimusic.helpers.views.AccentTint
import com.untar.ultimusic.recount.RecountReminder
import com.untar.ultimusic.ui.PlayerViewModel
import com.untar.ultimusic.ui.recount.RecountDialogFragment
import java.util.Calendar
import kotlin.coroutines.resume
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine

/** Los avisos que la app enseña por su cuenta al abrirse: Recount, actualización y valoración. */
class StartupNotices(private val activity: AppCompatActivity, private val playerViewModel: PlayerViewModel) {

    /**
     * Enseña, si toca, el aviso de este arranque. Ni el de actualización ni el de valoración se
     * repiten al recrear la actividad (girar la pantalla...): con [firstCreate] a false no se miran.
     */
    fun offer(firstCreate: Boolean) {
        // Corrutina porque saber si hay Recount exige mirar el historial en la BD.
        activity.lifecycleScope.launch {
            ReviewPrompt.recordFirstOpen(activity.applicationContext)   /** Para las 24 h de la valoración **/
            offerFirst(
                firstCreate,
                recount = ::offerRecountIfDue,       /** Diciembre con escuchas: se ofrece solo **/
                update = ::offerUpdateIfAvailable,   /** Hay una versión más nueva en la Play Store **/
                review = ::offerReviewIfDue          /** 24 h desde la primera apertura y ya escuchada: valoración **/
            )
        }
    }

    /**
     * Le pregunta a la Play Store (Play In-App Updates) si hay una versión más nueva que la
     * instalada y, si la hay, lo avisa con un diálogo propio. La librería solo se usa para SABER si
     * hay actualización; "Ir a la Play Store" abre la ficha de la app y el usuario actualiza desde
     * allí.
     *
     * Solo funciona con la app instalada desde Play: con una instalada por adb o de otra tienda, la
     * consulta falla o dice que no hay nada, y no se enseña ningún diálogo. "Ahora no" no guarda
     * nada: el aviso vuelve a salir en el siguiente arranque mientras siga habiendo actualización.
     *
     * Devuelve si hay actualización, para que, si no la hay o la consulta falla, pueda salir en este
     * arranque el siguiente aviso.
     */
    private suspend fun offerUpdateIfAvailable(): Boolean {
        if (HermeticModePreferences.isOn) return false
        val available = suspendCancellableCoroutine { result ->
            AppUpdateManagerFactory.create(activity).appUpdateInfo
                .addOnSuccessListener { result.resume(it.updateAvailability() == UpdateAvailability.UPDATE_AVAILABLE) }
                // Sin Play Store, sin red o instalada fuera de Play: no se avisa de nada.
                .addOnFailureListener { result.resume(false) }
        }
        // Mientras contestaba se ha podido cerrar la app: ni este aviso ni los siguientes.
        if (activity.isFinishing || activity.isDestroyed) return true
        if (available) showUpdateDialog()
        return available
    }

    /** El diálogo nativo de valoración de la Play Store, si toca (ver [ReviewPrompt]). */
    private suspend fun offerReviewIfDue() {
        if (HermeticModePreferences.isOn) return
        if (ReviewPrompt.isDue(activity.applicationContext)) ReviewPrompt.launch(activity)
    }

    private fun showUpdateDialog() {
        val dialog = ConfirmDialog.show(
            activity, R.string.update_available_title, activity.getString(R.string.update_available_text),
            playerViewModel.accentColor.value,
            positive = R.string.update_available_go, negative = R.string.update_available_later
        ) { openPlayStoreListing() }
        followAccent(dialog)
    }

    /** La ficha de UltiMusic en la app de Play Store o, si no está, en el navegador. */
    private fun openPlayStoreListing() {
        val market = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=${activity.packageName}"))
            .setPackage("com.android.vending")
        try {
            activity.startActivity(market)
        } catch (_: ActivityNotFoundException) {
            activity.startActivity(
                Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("https://play.google.com/store/apps/details?id=${activity.packageName}")
                )
            )
        }
    }

    /**
     * El aviso de arranque de diciembre. Es la otra mitad del recordatorio, y
     * existe además de la notificación porque no depende de ningún permiso: si el usuario denegó
     * `POST_NOTIFICATIONS`, esta es la única forma de que se entere.
     *
     * Lo apagan -las dos vías a la vez, hasta el año siguiente- ENTRAR ([openRecount]) y "No me
     * interesa", que marca el año como visto sin abrir nada: si se pulsa sin querer, el Recount
     * sigue a mano en Ajustes todo diciembre. Cerrar el diálogo con atrás o tocando fuera no marca
     * nada, y el aviso vuelve a salir en el siguiente arranque.
     *
     * Devuelve si ha enseñado el diálogo, para no apilarle encima el de actualización.
     */
    private suspend fun offerRecountIfDue(): Boolean {
        if (!RecountReminder.shouldRemind(activity.applicationContext)) return false
        if (activity.isFinishing || activity.isDestroyed) return false
        val year = Calendar.getInstance().get(Calendar.YEAR)
        val dialog = AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.recount_reminder_title, year))
            .setMessage(R.string.recount_reminder_text)
            .setPositiveButton(R.string.recount_reminder_see) { _, _ -> openRecount() }
            .setNegativeButton(R.string.recount_reminder_not_interested) { _, _ ->
                RecountReminder.markSeen(activity)
            }
            .show()
        followAccent(dialog)
        return true
    }

    /**
     * Abre UltiMusic Recount y da por visto el aviso de este año, que es lo que hace desaparecer a la
     * vez la notificación y el diálogo de arranque. Entrar desde Ajustes pasa por
     * [SettingsDialogFragment][com.untar.ultimusic.ui.settings.settingsdialog.SettingsDialogFragment] y no por aquí,
     * pero también marca el año como visto por su cuenta.
     */
    fun openRecount() {
        RecountReminder.markSeen(activity)
        RecountDialogFragment.show(activity.supportFragmentManager)
    }

    /**
     * Tiñe los botones de [dialog] con el acento, en vivo mientras esté en pantalla. Estos avisos
     * salen en el arranque, ANTES de que el servicio se enlace (ver PlayerViewModel.accentColor y
     * bindService en el propio ViewModel): una sola lectura de accentColor.value casi siempre
     * pillaría el valor por defecto (el amarillo fijo), aunque hubiera una canción sonando de fondo.
     */
    private fun followAccent(dialog: AlertDialog) {
        val accentJob = activity.lifecycleScope.launch {
            playerViewModel.accentColor.collect { accent -> AccentTint.buttons(dialog, accent) }
        }
        dialog.setOnDismissListener { accentJob.cancel() }
    }

    companion object {
        /**
         * Solo un aviso por arranque, por orden de prioridad: Recount > actualización > valoración.
         * Si sale uno (devuelve true), los siguientes ni se miran y esperan al próximo arranque.
         */
        suspend fun offerFirst(
            firstCreate: Boolean,
            recount: suspend () -> Boolean,
            update: suspend () -> Boolean,
            review: suspend () -> Unit
        ) {
            if (recount() || !firstCreate) return
            if (!update()) review()
        }
    }
}
