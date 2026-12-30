package com.untar.ultimusic.ui.settings.settingsdialog

import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import com.untar.ultimusic.R
import com.untar.ultimusic.appearance.DynamicColor
import com.untar.ultimusic.helpers.text.formatFrequency
import com.untar.ultimusic.helpers.views.AccentTint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * El ecualizador: un interruptor maestro, un slider vertical por cada banda que reporte el
 * dispositivo (ver [PlayerViewModel.eqBands]: su número y rango no son fijos de la aplicación) y una
 * ganancia maestra. Los presets son de [EqPresetsSection].
 *
 * Hay dos capas de ocultación, una dentro de la otra:
 *
 * - El interruptor maestro oculta **todo** lo demás de la sección ([eqOptionsContainer]: presets,
 *   bandas, ganancia previa, reinicio y la casilla "Opciones adicionales" con su contenido). Con
 *   el ecualizador apagado no tiene sentido enseñar controles que no van a sonar.
 * - Dentro de eso, la casilla "Opciones adicionales" oculta o enseña cuatro efectos que no son
 *   bandas del ecualizador: refuerzo de graves, sonido envolvente, reverberación y compresor de
 *   rango dinámico (los dos últimos, novedad frente al ecualizador clásico, se explican en el
 *   bloque "Ecualizador" de [PlayerViewModel]). Van agrupados y ocultos por defecto porque se
 *   tocan poco, y cada uno lleva su propio botón "(?)" —el mismo icono que la ayuda de la
 *   actividad principal— que abre un diálogo explicando qué hace y por qué no basta con los
 *   sliders verticales.
 */
class EqualizerSection(fragment: Fragment) : SettingsSection(fragment) {

    private lateinit var eqSwitch: MaterialSwitch
    private lateinit var eqOptionsContainer: View
    private lateinit var preGainSlider: Slider
    private lateinit var additionalOptionsCheck: MaterialCheckBox
    private lateinit var additionalOptionsContainer: View
    private lateinit var bassBoostSlider: Slider
    private lateinit var virtualizerSlider: Slider
    private lateinit var reverbSpinner: Spinner
    private lateinit var dynamicsSlider: Slider

    /** Un slider por banda del ecualizador, en el mismo orden que [PlayerViewModel.eqBands]. */
    private var eqBandSliders: List<Slider> = emptyList()

    /** Gris de fábrica de [eqSwitch], capturado antes de pisar su `trackTintList` la primera vez
     *  (ver [DynamicColor.switchTrackTint]). */
    private var eqSwitchDefaultTrackTint: ColorStateList? = null

    /** Si los mandos los está moviendo la app y no el usuario (ver [showing]). */
    private var updatingEqUi = false

    /**
     * Infla un [R.layout.item_eq_band] por cada banda que reporte [PlayerViewModel.eqBands] (su
     * número y rango dependen del dispositivo, por eso no están fijos en el XML) y cablea todos los
     * mandos del ecualizador. Si el dispositivo no tiene el efecto, la sección entera se deshabilita
     * en vez de dejar sliders que no hacen nada.
     */
    override fun bind(view: View) {
        eqSwitch = view.findViewById(R.id.eqSwitch)
        eqOptionsContainer = view.findViewById(R.id.eqOptionsContainer)
        preGainSlider = view.findViewById(R.id.preGainSlider)
        additionalOptionsCheck = view.findViewById(R.id.additionalOptionsCheck)
        additionalOptionsContainer = view.findViewById(R.id.additionalOptionsContainer)
        bassBoostSlider = view.findViewById(R.id.bassBoostSlider)
        virtualizerSlider = view.findViewById(R.id.virtualizerSlider)
        reverbSpinner = view.findViewById(R.id.reverbSpinner)
        dynamicsSlider = view.findViewById(R.id.dynamicsSlider)
        eqSwitchDefaultTrackTint = eqSwitch.trackTintList
        val bandsContainer = view.findViewById<LinearLayout>(R.id.eqBandsContainer)

        val bands = playerViewModel.eqBands
        view.findViewById<View>(R.id.eqUnavailable).isVisible = bands.isEmpty()
        eqSwitch.isEnabled = bands.isNotEmpty()

        val inflater = LayoutInflater.from(context)
        eqBandSliders = bands.map { band ->
            val row = inflater.inflate(R.layout.item_eq_band, bandsContainer, false)
            val bandSlider = row.findViewById<Slider>(R.id.eqBandSlider)
            row.findViewById<TextView>(R.id.eqBandFreq).text = formatFrequency(band.centerFreqHz)
            bandSlider.valueFrom = band.minLevelMb.toFloat()
            bandSlider.valueTo = band.maxLevelMb.toFloat()
            bandsContainer.addView(row)
            bandSlider
        }
        eqBandSliders.forEachIndexed { index, bandSlider ->
            bandSlider.addOnChangeListener { _, value, fromUser ->
                if (!fromUser || updatingEqUi) return@addOnChangeListener
                playerViewModel.setEqBandLevel(index, value.toInt())
            }
        }

        eqSwitch.setOnCheckedChangeListener { _, checked ->
            if (updatingEqUi) return@setOnCheckedChangeListener
            playerViewModel.setEqEnabled(checked)
        }

        preGainSlider.addOnChangeListener { _, value, fromUser ->
            if (!fromUser || updatingEqUi) return@addOnChangeListener
            playerViewModel.setEqPreGain(value.toInt())
        }

        view.findViewById<View>(R.id.bassBoostUnsupported).isVisible = !playerViewModel.bassBoostSupported
        bassBoostSlider.addOnChangeListener { _, value, fromUser ->
            if (!fromUser || updatingEqUi) return@addOnChangeListener
            playerViewModel.setBassBoostStrength(value.toInt())
        }

        view.findViewById<View>(R.id.virtualizerUnsupported).isVisible = !playerViewModel.virtualizerSupported
        virtualizerSlider.addOnChangeListener { _, value, fromUser ->
            if (!fromUser || updatingEqUi) return@addOnChangeListener
            playerViewModel.setVirtualizerStrength(value.toInt())
        }

        val btnResetEq = view.findViewById<View>(R.id.btnResetEq)
        btnResetEq.isEnabled = bands.isNotEmpty()
        btnResetEq.setOnClickListener { playerViewModel.resetEqualizer() }

        setupAdditionalOptions(view)
    }

    override fun observe(scope: CoroutineScope) {
        scope.launch {
            playerViewModel.eqEnabled.collect { enabled ->
                showing { eqSwitch.isChecked = enabled }
                applyEqInteractivity(enabled)
            }
        }
        scope.launch {
            playerViewModel.eqBandLevels.collect { levels ->
                showing {
                    levels.forEachIndexed { index, level ->
                        eqBandSliders.getOrNull(index)?.let { s ->
                            val clamped = level.toFloat().coerceIn(s.valueFrom, s.valueTo)
                            if (s.value != clamped) s.value = clamped
                        }
                    }
                }
            }
        }
        scope.launch { playerViewModel.bassBoostStrength.collect { showing { bassBoostSlider.value = it.toFloat() } } }
        scope.launch { playerViewModel.virtualizerStrength.collect { showing { virtualizerSlider.value = it.toFloat() } } }
        scope.launch {
            playerViewModel.reverbPreset.collect { preset ->
                showing { if (reverbSpinner.selectedItemPosition != preset) reverbSpinner.setSelection(preset) }
            }
        }
        scope.launch { playerViewModel.dynamicsStrength.collect { showing { dynamicsSlider.value = it.toFloat() } } }
        scope.launch { playerViewModel.eqPreGain.collect { showing { preGainSlider.value = it.toFloat() } } }
    }

    override fun tint(accent: Int) {
        // Solo se tiñe la pista (parte exterior) y solo en el estado encendido; el pomo se deja con el
        // tinte por defecto del tema y el estado apagado mantiene su gris de fábrica en vez del acento.
        eqSwitch.trackTintList = DynamicColor.switchTrackTint(accent, eqSwitchDefaultTrackTint)
        additionalOptionsCheck.buttonTintList = ColorStateList.valueOf(accent)
        eqBandSliders.forEach { it.tint(accent) }
        listOf(preGainSlider, bassBoostSlider, virtualizerSlider, dynamicsSlider).forEach { it.tint(accent) }
    }

    /** Mueve los mandos con [update] sin que parezca que los ha tocado el usuario. */
    private fun showing(update: () -> Unit) {
        updatingEqUi = true
        update()
        updatingEqUi = false
    }

    /**
     * Refuerzo de graves, sonido envolvente, reverberación y compresor de rango dinámico: los
     * cuatro efectos que no son bandas del ecualizador (ver el bloque "Ecualizador" de
     * [PlayerViewModel]). Van tras la casilla "Opciones adicionales", ocultos hasta que se marca, y
     * cada uno lleva un botón de ayuda que explica qué hace y por qué no basta con los sliders
     * verticales.
     */
    private fun setupAdditionalOptions(root: View) {
        additionalOptionsContainer.isVisible = additionalOptionsCheck.isChecked
        additionalOptionsCheck.setOnCheckedChangeListener { _, checked ->
            additionalOptionsContainer.isVisible = checked
        }

        root.findViewById<View>(R.id.btnHelpBassBoost).setOnClickListener {
            showHelpDialog(R.string.settings_eq_bass_boost_help_title, R.string.settings_eq_bass_boost_help_body)
        }
        root.findViewById<View>(R.id.btnHelpVirtualizer).setOnClickListener {
            showHelpDialog(R.string.settings_eq_virtualizer_help_title, R.string.settings_eq_virtualizer_help_body)
        }
        root.findViewById<View>(R.id.btnHelpReverb).setOnClickListener {
            showHelpDialog(R.string.settings_eq_reverb_help_title, R.string.settings_eq_reverb_help_body)
        }
        root.findViewById<View>(R.id.btnHelpDynamics).setOnClickListener {
            showHelpDialog(R.string.settings_eq_dynamics_help_title, R.string.settings_eq_dynamics_help_body)
        }

        val reverbAdapter = ArrayAdapter(
            context, android.R.layout.simple_spinner_item, playerViewModel.reverbPresetNames
        )
        reverbAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        reverbSpinner.adapter = reverbAdapter
        reverbSpinner.isEnabled = playerViewModel.reverbSupported
        root.findViewById<View>(R.id.reverbUnsupported).isVisible = !playerViewModel.reverbSupported
        reverbSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (updatingEqUi) return
                playerViewModel.setReverbPreset(position)
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        root.findViewById<View>(R.id.dynamicsUnsupported).isVisible = !playerViewModel.dynamicsProcessingSupported
        dynamicsSlider.addOnChangeListener { _, value, fromUser ->
            if (!fromUser || updatingEqUi) return@addOnChangeListener
            playerViewModel.setDynamicsStrength(value.toInt())
        }
    }

    /** Diálogo de ayuda de un control del ecualizador: qué hace y por qué está ahí. */
    private fun showHelpDialog(titleRes: Int, bodyRes: Int) {
        val dialog = AlertDialog.Builder(context)
            .setTitle(titleRes)
            .setMessage(bodyRes)
            .setPositiveButton(R.string.dialog_ok, null)
            .show()
        AccentTint.buttons(dialog, playerViewModel.accentTarget.value)
    }

    /**
     * Con el interruptor apagado, [eqOptionsContainer] entero se oculta (presets, bandas, ganancia
     * previa, reinicio y "Opciones adicionales"): es la primera de las dos capas de ocultación de
     * la sección. La segunda es [additionalOptionsContainer], que depende de
     * [additionalOptionsCheck] y no de este interruptor.
     *
     * Los refuerzos (graves, envolvente, reverberación, dinámica) además se deshabilitan si el
     * dispositivo no los soporta, aunque el interruptor esté encendido: eso es independiente de la
     * visibilidad y ya se anuncia con el texto "no disponible" de cada uno.
     */
    private fun applyEqInteractivity(enabled: Boolean) {
        eqOptionsContainer.isVisible = enabled
        bassBoostSlider.isEnabled = enabled && playerViewModel.bassBoostSupported
        virtualizerSlider.isEnabled = enabled && playerViewModel.virtualizerSupported
        reverbSpinner.isEnabled = enabled && playerViewModel.reverbSupported
        dynamicsSlider.isEnabled = enabled && playerViewModel.dynamicsProcessingSupported
    }
}
