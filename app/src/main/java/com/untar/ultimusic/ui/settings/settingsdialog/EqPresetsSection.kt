package com.untar.ultimusic.ui.settings.settingsdialog

import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Spinner
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import com.untar.ultimusic.R
import com.untar.ultimusic.helpers.dialogs.ConfirmDialog
import com.untar.ultimusic.helpers.views.AccentTint
import com.untar.ultimusic.ui.EqPreset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * El desplegable de presets del ecualizador. Tocar cualquier mando de [EqualizerSection] lo cambia a
 * "Usuario"; guardar esa configuración con un nombre la añade al final, después de los predefinidos.
 */
class EqPresetsSection(fragment: Fragment) : SettingsSection(fragment) {

    private lateinit var eqPresetsSpinner: Spinner
    private lateinit var btnDeletePreset: View

    /**
     * Nombres que pinta [eqPresetsSpinner], en orden: los predefinidos, "Usuario" (una entrada fija
     * que indica que hay cambios sin guardar; elegirla a mano no hace nada, ver
     * [PlayerViewModel.applyPreset]) y al final los guardados por el usuario.
     */
    private lateinit var presetsAdapter: ArrayAdapter<String>

    /** Evita que [eqPresetsSpinner] dispare `applyPreset` al repintarse desde el propio ViewModel. */
    private var updatingPresetSpinner = false

    /**
     * Monta el desplegable de presets: los predefinidos, luego "Usuario" (el que se selecciona
     * solo al tocar cualquier control a mano, ver [EqualizerSettings][com.untar.ultimusic.playback.playbackservice.EqualizerSettings]) y al final
     * los guardados por el usuario. Elegir uno aplica sus valores; el propio ViewModel decide si
     * lo que se ha elegido es un preset de verdad o el aviso "Usuario" (que no hace nada).
     */
    override fun bind(view: View) {
        eqPresetsSpinner = view.findViewById(R.id.eqPresetsSpinner)
        btnDeletePreset = view.findViewById(R.id.btnDeletePreset)
        val btnSavePreset = view.findViewById<View>(R.id.btnSavePreset)
        presetsAdapter = ArrayAdapter(context, android.R.layout.simple_spinner_item)
        presetsAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        eqPresetsSpinner.adapter = presetsAdapter
        eqPresetsSpinner.isEnabled = playerViewModel.eqBands.isNotEmpty()
        btnSavePreset.isEnabled = playerViewModel.eqBands.isNotEmpty()

        refreshPresetSpinnerItems(playerViewModel.userPresets.value)
        selectPresetInSpinner(playerViewModel.currentPresetName.value)

        eqPresetsSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (updatingPresetSpinner) return
                presetsAdapter.getItem(position)?.let(playerViewModel::applyPreset)
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        btnSavePreset.setOnClickListener { showSavePresetDialog() }
        btnDeletePreset.setOnClickListener { showDeletePresetConfirm() }
    }

    override fun observe(scope: CoroutineScope) {
        // El desplegable de presets y la papelera de borrar siguen tanto el preset activo
        // como la lista de guardados: cualquiera de los dos puede cambiar por separado (un
        // preset nuevo guardado, o simplemente tocar una banda a mano y pasar a "Usuario").
        scope.launch {
            playerViewModel.currentPresetName.collect { name ->
                selectPresetInSpinner(name)
                updateDeletePresetButtonVisibility(name, playerViewModel.userPresets.value.map { it.name })
            }
        }
        scope.launch {
            playerViewModel.userPresets.collect { presets ->
                refreshPresetSpinnerItems(presets)
                selectPresetInSpinner(playerViewModel.currentPresetName.value)
                updateDeletePresetButtonVisibility(playerViewModel.currentPresetName.value, presets.map { it.name })
            }
        }
    }

    /** Reconstruye la lista de nombres del desplegable: predefinidos, "Usuario", guardados. */
    private fun refreshPresetSpinnerItems(userPresets: List<EqPreset>) {
        val items = mutableListOf<String>()
        items.addAll(playerViewModel.predefinedPresetNames)
        items.add(playerViewModel.userModifiedPresetName)
        items.addAll(userPresets.map { it.name })
        presetsAdapter.clear()
        presetsAdapter.addAll(items)
    }

    /** Pone [name] como seleccionado en el desplegable sin disparar `applyPreset`. */
    private fun selectPresetInSpinner(name: String) {
        val position = presetsAdapter.getPosition(name)
        if (position < 0) return
        updatingPresetSpinner = true
        eqPresetsSpinner.setSelection(position)
        updatingPresetSpinner = false
    }

    /** La papelera de borrar preset solo tiene sentido si lo seleccionado es un preset guardado. */
    private fun updateDeletePresetButtonVisibility(currentName: String, userPresetNames: List<String>) {
        btnDeletePreset.isVisible = currentName in userPresetNames
    }

    /** Pide un nombre y guarda la configuración actual (bandas + refuerzos) como preset nuevo. */
    private fun showSavePresetDialog() {
        val padding = (16 * context.resources.displayMetrics.density).toInt()
        val accent = playerViewModel.accentTarget.value
        val input = EditText(context).apply {
            hint = context.getString(R.string.settings_eq_save_preset_name)
            val current = playerViewModel.currentPresetName.value
            if (current != playerViewModel.userModifiedPresetName) setText(current)
            // Mismo tinte por estados que en PlaylistsFragment.showNameDialog para la rayita de
            // debajo del campo: sin esto se queda en el amarillo fijo de colorControlActivated.
            backgroundTintList = AccentTint.underline(context, accent)
        }
        val container = FrameLayout(context).apply {
            setPadding(padding, padding / 2, padding, 0)
            addView(input)
        }
        val dialog = AlertDialog.Builder(context)
            .setTitle(R.string.settings_eq_save_preset)
            .setView(container)
            .setNegativeButton(R.string.dialog_cancel, null)
            .setPositiveButton(R.string.dialog_ok) { _, _ ->
                val name = input.text.toString().trim()
                val reserved = playerViewModel.predefinedPresetNames + playerViewModel.userModifiedPresetName
                if (name.isEmpty() || name in reserved) {
                    toast(R.string.settings_eq_preset_name_invalid)
                } else {
                    playerViewModel.saveUserPreset(name)
                    toast(R.string.settings_eq_preset_saved)
                }
            }
            .show()
        AccentTint.buttons(dialog, playerViewModel.accentTarget.value)
    }

    /** Confirmación antes de borrar el preset guardado que esté seleccionado ahora mismo. */
    private fun showDeletePresetConfirm() {
        val name = playerViewModel.currentPresetName.value
        if (playerViewModel.userPresets.value.none { it.name == name }) return
        ConfirmDialog.show(
            context, R.string.settings_eq_delete_preset,
            ConfirmDialog.textAbout(context, R.string.settings_eq_delete_preset_confirm, name),
            playerViewModel.accentTarget.value
        ) {
            playerViewModel.deleteUserPreset(name)
            toast(R.string.settings_eq_preset_deleted)
        }
    }
}
