package com.untar.ultimusic.ui.settings.settingsdialog

import android.Manifest
import android.content.res.ColorStateList
import android.os.Build
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.slider.Slider
import com.untar.ultimusic.R
import com.untar.ultimusic.helpers.views.IntField
import com.untar.ultimusic.services.android.Headphones
import com.untar.ultimusic.ui.BOOST_LIMIT_PERCENT
import com.untar.ultimusic.ui.BOOST_MAX_PERCENT
import com.untar.ultimusic.ui.BOOST_MIN_PERCENT
import com.untar.ultimusic.ui.common.ValueRuler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * El amplificador de volumen.
 *
 * - Con el límite puesto (lo normal) se ve un **slider** del 100 % al 150 %.
 * - Al desactivar el límite, el slider se cambia por un [ValueRuler], una cinta métrica que se
 *   arrastra. El motivo es que un slider **dibuja su recorrido**, así que necesita un máximo
 *   cercano; con el rango que se abre al quitar el límite, un píxel valdría decenas de unidades y el
 *   slider sería inservible.
 *
 * En los dos casos, el número exacto sale a la derecha en una caja de texto editable, por si se
 * quiere clavar un valor sin pelearse con el dedo.
 */
class BoostSection(fragment: Fragment) : SettingsSection(fragment) {

    private lateinit var slider: Slider
    private lateinit var ruler: ValueRuler
    private lateinit var valueInput: IntField
    private lateinit var noLimitCheck: MaterialCheckBox

    /**
     * Bandera de "lo estoy cambiando yo": el slider, la regla y la caja de texto muestran el mismo
     * número, así que al mover uno hay que actualizar los otros dos. Sin ella se entraría en bucle.
     */
    private var updatingUi = false

    override fun bind(view: View) {
        slider = view.findViewById(R.id.boostSlider)
        ruler = view.findViewById(R.id.boostRuler)
        noLimitCheck = view.findViewById(R.id.boostNoLimit)
        ruler.minValue = BOOST_MIN_PERCENT
        // El tope existe por obligación técnica, no de diseño: está tan lejos que arrastrando no se
        // llega nunca por accidente (ver la cabecera de ValueRuler).
        ruler.maxValue = BOOST_MAX_PERCENT

        // `fromUser` distingue mover el slider con el dedo de moverlo por código: solo el primero es
        // un cambio de verdad del usuario.
        slider.addOnChangeListener { _, value, fromUser ->
            if (!fromUser || updatingUi) return@addOnChangeListener
            playerViewModel.setVolumeBoost(value.toInt())
        }

        ruler.onValueChanged = { value ->
            if (!updatingUi) playerViewModel.setVolumeBoost(value)
        }

        valueInput = IntField(view.findViewById(R.id.boostValue), { playerViewModel.volumeBoost.value }) { typed ->
            // Mientras se teclea "120" se pasa por "1" y por "12": corregirlos al vuelo al mínimo
            // pelearía con el usuario, así que los valores por debajo se dejan estar y se cuadran al terminar.
            if (typed >= BOOST_MIN_PERCENT) playerViewModel.setVolumeBoost(typed)
        }

        // setOnClickListener y no setOnCheckedChangeListener: hay que poder devolver la casilla a su
        // sitio cuando se rechaza el cambio, y con el listener de "checked" eso volvería a
        // dispararlo y entraría en bucle.
        noLimitCheck.setOnClickListener { tryDisableLimit(noLimitCheck.isChecked) }
    }

    override fun observe(scope: CoroutineScope) {
        scope.launch { playerViewModel.volumeBoost.collect { percent -> showValue(percent) } }
        scope.launch {
            playerViewModel.limitDisabled.collect { disabled ->
                showMode(disabled)
                // Se vuelve a pintar el valor porque al cambiar de mando hay que pasárselo
                // al que acaba de aparecer.
                showValue(playerViewModel.volumeBoost.value)
            }
        }
        // Si se conectan auriculares con el límite quitado, el ViewModel lo repone solo; aquí
        // solo hay que contarlo, porque el cambio de la casilla ya llega por el flujo de arriba.
        scope.launch {
            playerViewModel.limitForcedByHeadphones.collect { toast(R.string.settings_boost_no_limit_headphones) }
        }
    }

    override fun tint(accent: Int) {
        slider.tint(accent)
        ruler.accentColor = accent
        noLimitCheck.buttonTintList = ColorStateList.valueOf(accent)
    }

    /**
     * Pide al ViewModel quitar (o reponer) el tope y reacciona a lo que conteste.
     *
     * Reponerlo siempre se puede. Quitarlo depende de por dónde esté saliendo el sonido:
     *
     * - **Nada en la oreja** (altavoz del móvil, altavoz Bluetooth, coche…) — se aplica.
     * - **Auriculares** — se rechaza y se explica.
     * - **Bluetooth sin identificar** — no se rechaza del todo: falta el permiso para preguntarle al
     *   aparato qué es, así que se le pide al usuario y, si lo concede, se vuelve a intentar. Es
     *   mejor que dar un «no» sin explicación cuando lo conectado es un altavoz.
     */
    private fun tryDisableLimit(wanted: Boolean) {
        when (playerViewModel.setLimitDisabled(wanted)) {
            Headphones.Check.NONE -> Unit  // Aplicado; la casilla ya está donde toca.

            Headphones.Check.CONNECTED -> {
                noLimitCheck.isChecked = false
                toast(R.string.settings_boost_no_limit_headphones)
            }

            Headphones.Check.UNKNOWN_BLUETOOTH -> {
                noLimitCheck.isChecked = false
                // Antes de Android 12 no hay ningún permiso que pedir: si aun así no se ha podido
                // identificar el aparato, no hay nada más que hacer que explicarlo.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    requestBluetoothPermission.launch(Manifest.permission.BLUETOOTH_CONNECT)
                } else {
                    toast(R.string.settings_boost_device_unknown)
                }
            }
        }
    }

    /**
     * Petición del permiso de Bluetooth. Se registra como campo porque `registerForActivityResult`
     * exige hacerlo **antes** de que el fragmento llegue a STARTED: si se llamara desde el clic de
     * la casilla, ya sería tarde y reventaría.
     *
     * Si el usuario concede, se reintenta quitar el tope: ahora la comprobación ya sabrá si el
     * aparato es un altavoz (y entonces se aplica) o unos auriculares (y entonces se rechaza con su
     * aviso). Si no concede, se explica por qué se queda el tope.
     */
    private val requestBluetoothPermission =
        fragment.registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                // Si sale bien, la casilla se marca sola: el cambio llega por el flujo
                // `limitDisabled` y lo pinta showMode().
                tryDisableLimit(true)
            } else {
                toast(R.string.settings_boost_bluetooth_denied)
            }
        }

    /** Enseña el mando que toca: slider con límite, regla sin él. */
    private fun showMode(limitDisabled: Boolean) {
        updatingUi = true
        noLimitCheck.isChecked = limitDisabled
        slider.isVisible = !limitDisabled
        ruler.isVisible = limitDisabled
        updatingUi = false
    }

    /** Pone [percent] en los tres controles sin que se avisen entre ellos. */
    private fun showValue(percent: Int) {
        updatingUi = true
        // El slider revienta si se le da un valor fuera de su rango, así que se recorta: con el
        // límite quitado el valor puede pasar de 150 mientras el slider sigue existiendo (oculto).
        slider.value = percent.coerceIn(BOOST_MIN_PERCENT, BOOST_LIMIT_PERCENT).toFloat()
        if (ruler.currentValue != percent) ruler.setValue(percent, notify = false)
        valueInput.show(percent)
        updatingUi = false
    }
}
