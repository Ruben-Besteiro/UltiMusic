package com.untar.ultimusic.ui.settings.settingsdialog

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.appbar.MaterialToolbar
import com.untar.ultimusic.R
import com.untar.ultimusic.data.SleepTimerPreferences
import com.untar.ultimusic.helpers.dialogs.FullScreenDialog
import com.untar.ultimusic.helpers.views.IntField
import com.untar.ultimusic.recount.RecountReminder
import com.untar.ultimusic.ui.PlayerViewModel
import com.untar.ultimusic.ui.recount.RecountDialogFragment
import kotlinx.coroutines.launch

/**
 * Pantalla de ajustes, la del engranaje de la barra superior. Es un [DialogFragment] a pantalla
 * completa, como el buscador o el editor de metadatos: se abre encima de la principal sin cambiar de
 * Activity, así que la música no se corta y el botón "atrás" devuelve a la pestaña en la que se estaba.
 *
 * Cada grupo de mandos es una [SettingsSection] con sus vistas y su estado. Aquí solo quedan la
 * ventana, los títulos y lo que es demasiado pequeño para una sección: el temporizador y el acceso al
 * Recount.
 *
 * Aquí **no** viven los datos: la amplificación, el ecualizador y el límite los guarda
 * [PlayerViewModel], que es quien tiene el reproductor y aplica de verdad los efectos, y el resto las
 * preferencias y el [SettingsViewModel][com.untar.ultimusic.ui.settings.SettingsViewModel]. Esta
 * pantalla solo pinta ese estado y manda los cambios.
 */
class SettingsDialogFragment : DialogFragment() {

    private val playerViewModel: PlayerViewModel by activityViewModels()

    private val sections: List<SettingsSection> = listOf(
        BoostSection(this),
        EqualizerSection(this),
        EqPresetsSection(this),
        LanguageSection(this),
        AppearanceSection(this),
        LibrarySection(this),
        ServicesSection(this),
        BackupSection(this),
        PrivacySection(this)
    )

    private lateinit var sleepTimer: IntField

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        FullScreenDialog.setStyle(this)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.dialog_settings, container, false)

    override fun onStart() {
        super.onStart()
        FullScreenDialog.expand(dialog)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val toolbar = view.findViewById<MaterialToolbar>(R.id.settingsToolbar)
        // La barra de estado es transparente en este tema, así que la toolbar se aparta ella sola
        // de la hora y la batería con un padding del tamaño de ese hueco.
        FullScreenDialog.avoidSystemBars(view.findViewById(R.id.settingsRoot), toolbar, keyboard = true)
        toolbar.setNavigationOnClickListener { dismiss() }

        sections.forEach { it.bind(view) }
        sleepTimer = IntField(
            view.findViewById(R.id.sleepTimerValue), { SleepTimerPreferences.minutes.value }, SleepTimerPreferences::set
        )
        setupRecount(view.findViewById(R.id.btnOpenRecount))
        observeState(TITLES.map { view.findViewById(it) })
    }

    /**
     * Pone a todas las secciones a escuchar sus datos y sigue el color de la canción que suena.
     *
     * `repeatOnLifecycle(STARTED)` hace que la escucha se pare al irse la pantalla a segundo plano y
     * se reanude al volver, en vez de quedarse recibiendo cambios para una vista que no se ve.
     */
    private fun observeState(titles: List<TextView>) {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                sections.forEach { it.observe(this) }
                launch { SleepTimerPreferences.minutes.collect(sleepTimer::show) }
                launch {
                    playerViewModel.accentColor.collect { accent ->
                        titles.forEach { it.setTextColor(accent) }
                        sections.forEach { it.tint(accent) }
                    }
                }
            }
        }
    }

    /**
     * El acceso a UltiMusic Recount, el último de la pantalla. No tiene estado que refrescar (a
     * diferencia de Genius/YouTube, que enseñan si están configurados): es solo una puerta.
     *
     * Se abre sobre el `childFragmentManager` y no sobre el de la actividad porque este diálogo ya
     * está a pantalla completa y el Recount se muestra ENCIMA, dentro de él: el mismo criterio que
     * sigue el selector de carpetas de [LibrarySection]. Al cerrarlo se vuelve a Ajustes, no a la
     * biblioteca.
     */
    private fun setupRecount(openButton: TextView) {
        // Solo existe cuando hay Recount: en diciembre y con escuchas este año, igual que la
        // notificación y el aviso de arranque (ver RecountReminder.isAvailable). Se decide al abrir
        // Ajustes; arranca oculto hasta que responde la BD para que no aparezca y desaparezca.
        val recountGroup = requireView().findViewById<View>(R.id.recountGroup)
        recountGroup.visibility = View.GONE
        viewLifecycleOwner.lifecycleScope.launch {
            val available = RecountReminder.isAvailable(requireContext().applicationContext)
            recountGroup.visibility = if (available) View.VISIBLE else View.GONE
        }
        openButton.setOnClickListener {
            // Entrar desde aquí también apaga el aviso de este año (ver RecountReminder.markSeen).
            RecountReminder.markSeen(requireContext())
            RecountDialogFragment.show(childFragmentManager)
        }
    }

    companion object {
        const val TAG = "settings"

        /** Los títulos de grupo y de cada ajuste, que van con el color de la canción que suena. */
        private val TITLES = listOf(
            R.id.audioSectionTitle, R.id.visualSectionTitle, R.id.languageTitle, R.id.boostTitle,
            R.id.libraryRootsTitle, R.id.greylistTitle, R.id.addAllLyricsTitle, R.id.eqTitle,
            R.id.servicesSectionTitle, R.id.backupSectionTitle, R.id.geniusTitle, R.id.youtubeTitle,
            R.id.recountSectionTitle, R.id.sleepTimerTitle, R.id.backgroundTitle, R.id.themeTitle,
            R.id.dynamicColorTitle, R.id.accentThemeTitle, R.id.privacySectionTitle, R.id.hermeticModeTitle
        )
    }
}
