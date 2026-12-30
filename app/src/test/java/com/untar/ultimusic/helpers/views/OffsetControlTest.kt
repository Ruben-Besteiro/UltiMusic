package com.untar.ultimusic.helpers.views

import android.view.ContextThemeWrapper
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.test.core.app.ApplicationProvider
import com.untar.ultimusic.R
import com.untar.ultimusic.ui.common.ValueRuler
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class OffsetControlTest {

    private val context =
        ContextThemeWrapper(ApplicationProvider.getApplicationContext(), R.style.Theme_UltiMusic)
    private val ruler = ValueRuler(context)
    private val input = EditText(context)
    private val changes = mutableListOf<Int>()
    private val commits = mutableListOf<Int>()
    private val control = OffsetControl(ruler, input, { changes += it }, { commits += it })

    private fun leave() = input.onFocusChangeListener.onFocusChange(input, false)

    @Test
    fun `mostrar un valor mueve la regla y la caja sin avisar`() {
        control.show(-1234)
        assertEquals(Triple("-1234", -12, -1234), Triple(input.text.toString(), ruler.currentValue, control.ms))
        assertEquals(emptyList<Int>() to emptyList<Int>(), changes to commits)
    }

    @Test
    fun `arrastrar escribe la cifra y solo la da por definitiva al soltar`() {
        ruler.setValue(3)
        assertEquals("300", input.text.toString())
        assertEquals(listOf(300) to emptyList<Int>(), changes to commits)
        ruler.onReleased!!()
        assertEquals(listOf(300), commits)
    }

    @Test
    fun `escribir mueve la regla y respeta el milisegundo exacto`() {
        input.setText("1260")
        assertEquals(13 to 1260, ruler.currentValue to control.ms)
        assertEquals(listOf(1260) to emptyList<Int>(), changes to commits)
        input.onEditorAction(EditorInfo.IME_ACTION_DONE)
        assertEquals(1260, commits.first())
    }

    @Test
    fun `al salir se corrige lo que se pasa del tope`() {
        input.setText("99999")
        leave()
        assertEquals("30000", input.text.toString())
        assertEquals(listOf(30_000) to listOf(30_000), changes to commits)
    }

    @Test
    fun `vacio o a medio escribir cuenta como 0`() {
        control.show(500)
        input.setText("-")
        assertEquals(0, control.ms)
        leave()
        assertEquals("0", input.text.toString())
        assertEquals(listOf(0), commits)
    }

    @Test
    fun `con valores distintos, salir sin escribir la deja vacia`() {
        control.show(700)
        control.showMixed()
        leave()
        assertEquals("" to 0, input.text.toString() to ruler.currentValue)
        assertEquals(emptyList<Int>(), commits)
        input.setText("40")
        leave()
        assertEquals(listOf(40), commits)
    }
}
