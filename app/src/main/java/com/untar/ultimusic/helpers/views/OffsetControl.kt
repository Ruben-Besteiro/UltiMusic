package com.untar.ultimusic.helpers.views

import android.widget.EditText
import androidx.core.widget.doAfterTextChanged
import com.untar.ultimusic.ui.common.ValueRuler

/**
 * Un desplazamiento en milisegundos (vídeo o letra respecto al audio) que se elige con una regla o
 * escribiendo la cifra exacta: mantiene las dos de acuerdo y dentro de ±[MAX_MS].
 *
 * La regla trabaja en "muescas" de [STEP_MS]: cada unidad suya son 100 ms de desplazamiento real, no
 * 1 ms. Con 1 ms por unidad, la separación fija entre marcas de [ValueRuler] (ver su cabecera)
 * obligaría a arrastrar metros para cambios de unos pocos cientos de milisegundos, que es el caso
 * normal de una desincronización.
 *
 * [onChange] avisa en caliente, en cada muesca arrastrada o tecla pulsada, y [onCommit] solo del valor
 * definitivo: al soltar la regla, con la tecla "hecho" o al salir de la caja.
 */
class OffsetControl(
    private val ruler: ValueRuler,
    val input: EditText,
    private val onChange: (Int) -> Unit = {},
    private val onCommit: (Int) -> Unit = {}
) {

    /** Para que sincronizar la regla y la cifra entre sí no se confunda con un cambio del usuario. */
    private var updating = false

    /** Ver [showMixed]. */
    private var mixed = false

    /** El valor elegido; 0 si la caja está vacía o a medio escribir. */
    val ms: Int get() = input.text.toString().toIntOrNull()?.coerceIn(-MAX_MS, MAX_MS) ?: 0

    init {
        ruler.minValue = -MAX_MS / STEP_MS
        ruler.maxValue = MAX_MS / STEP_MS
        ruler.onValueChanged = { notch ->
            if (!updating) {
                show(notch * STEP_MS)
                onChange(ms)
            }
        }
        ruler.onReleased = { onCommit(ruler.currentValue * STEP_MS) }
        // La caja admite cualquier milisegundo exacto escrito a mano; se refleja en la regla
        // cuadrando a la muesca más cercana (ver [show] para el camino contrario).
        input.doAfterTextChanged { text ->
            if (updating) return@doAfterTextChanged
            mixed = false
            val typed = text?.toString()?.toIntOrNull() ?: return@doAfterTextChanged
            updating = true
            moveRuler(typed)
            updating = false
            onChange(ms)
        }
        input.setOnEditorActionListener { _, _, _ ->
            commit()
            Keyboard.hide(input)
            input.clearFocus()
            true
        }
        input.setOnFocusChangeListener { _, hasFocus -> if (!hasFocus) commit() }
    }

    /** Pone [ms] en la regla y en la caja a la vez, sin avisar a nadie. */
    fun show(ms: Int) {
        updating = true
        mixed = false
        moveRuler(ms)
        if (input.text.toString() != ms.toString()) {
            input.setText(ms.toString())
            input.setSelection(input.text.length)
        }
        updating = false
    }

    /**
     * Para varios desplazamientos distintos a la vez: la regla a 0 y la caja vacía. Pasar por la caja
     * sin escribir la deja vacía, en vez de tomarlo por un 0.
     */
    fun showMixed() {
        show(0)
        updating = true
        input.setText("")
        updating = false
        mixed = true
    }

    fun tint(accent: Int) { ruler.accentColor = accent }

    /** Cuadra la caja dentro del rango, por si quedó a medio escribir un "-" o se pasó del tope. */
    private fun commit() {
        if (mixed) return
        val value = ms
        show(value)
        onCommit(value)
    }

    private fun moveRuler(ms: Int) {
        val notch = Math.round(ms / STEP_MS.toFloat())
        if (ruler.currentValue != notch) ruler.setValue(notch, notify = false)
    }

    companion object {
        /**
         * Tope en cada sentido. Como el del amplificador de volumen sin límite, no está para proteger al
         * usuario sino porque [ValueRuler] necesita un máximo (ver su cabecera): 30 segundos son
         * muchísimo más que cualquier desincronización real, así que arrastrando no se llega nunca por
         * accidente.
         */
        const val MAX_MS = 30_000

        /** Lo que avanza la regla por cada muesca. */
        const val STEP_MS = 100
    }
}
