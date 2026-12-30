package com.untar.ultimusic.helpers.views

import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class IntFieldTest {

    /** Lo guardado de verdad: un ajuste que, como los de la app, no pasa de 100. */
    private var stored = 30
    private val saves = mutableListOf<Int>()

    private val text = EditText(ApplicationProvider.getApplicationContext())
    private val field = IntField(text, { stored }) { saves += it; stored = it.coerceIn(0, 100) }

    private fun type(value: String) = text.setText(value)
    private fun done() = text.onEditorAction(EditorInfo.IME_ACTION_DONE)

    @Test
    fun `lo escrito se guarda sin tener que confirmar`() {
        type("45")
        assertEquals(45, stored)
        done()
        assertEquals("45", text.text.toString())
    }

    @Test
    fun `vacio o a medio escribir no guarda nada y al terminar vuelve lo que habia`() {
        for (typed in listOf("", "-", "99999999999")) {
            type(typed)
            assertEquals(typed, emptyList<Int>(), saves)
            done()
            assertEquals(typed, "30", text.text.toString())
        }
    }

    @Test
    fun `fuera de rango se cuadra al terminar con lo que se ha guardado`() {
        type("250")
        assertEquals("250", text.text.toString())
        done()
        assertEquals("100", text.text.toString())
    }

    @Test
    fun `perder el foco cuadra igual que terminar`() {
        type("")
        text.onFocusChangeListener.onFocusChange(text, false)
        assertEquals("30", text.text.toString())
    }

    @Test
    fun `lo que pone la app no se toma por algo escrito y deja el cursor al final`() {
        field.show(75)
        assertEquals("75", text.text.toString())
        assertEquals(emptyList<Int>(), saves)
        assertEquals(2, text.selectionStart)
    }

    @Test
    fun `si ya dice lo mismo el cursor no se mueve`() {
        type("75")
        text.setSelection(1)
        field.show(75)
        assertEquals(1, text.selectionStart)
    }
}
