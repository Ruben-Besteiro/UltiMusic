package com.untar.ultimusic.recount

import com.untar.ultimusic.data.db.entities.PlayEventEntity
import com.untar.ultimusic.testing.TestLibrary
import com.untar.ultimusic.testing.dbTest
import java.util.Calendar
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Cuándo se ofrece el Recount. Cada test usa años distintos: el último año visto se recuerda mientras dure
 * el proceso.
 */
@RunWith(RobolectricTestRunner::class)
class RecountReminderTest {

    @get:Rule val library = TestLibrary()

    @Before
    fun setUp() {
        RecountReminder.init(library.context)
        installedOn(day(2020, Calendar.MARCH, 1))
    }

    private fun installedOn(time: Long) = RecountReminder.javaClass.getDeclaredField("firstInstallTime")
        .apply { isAccessible = true }.setLong(RecountReminder, time)

    private fun day(year: Int, month: Int, day: Int, hour: Int = 12): Long =
        Calendar.getInstance().apply { clear(); set(year, month, day, hour, 0) }.timeInMillis

    private suspend fun playedIn(year: Int, songId: Long = 1) {
        library.dao.insertPlayEvent(PlayEventEntity(songId = songId, startedAt = 0, playedMs = 1, year = year))
    }

    private suspend fun reminds(now: Long) = RecountReminder.shouldRemind(library.context, now)

    @Test
    fun `se ofrece todo diciembre y solo en diciembre`() {
        assertFalse(RecountReminder.isInRecountWindow(day(2030, Calendar.NOVEMBER, 30, hour = 23)))
        assertTrue(RecountReminder.isInRecountWindow(day(2030, Calendar.DECEMBER, 1, hour = 0)))
        assertTrue(RecountReminder.isInRecountWindow(day(2030, Calendar.DECEMBER, 31, hour = 23)))
        assertFalse(RecountReminder.isInRecountWindow(day(2031, Calendar.JANUARY, 1, hour = 0)))
    }

    @Test
    fun `quien instala la app en diciembre se salta el de ese ano`() {
        installedOn(day(2031, Calendar.DECEMBER, 1))
        assertFalse(RecountReminder.isInRecountWindow(day(2031, Calendar.DECEMBER, 25)))
        assertTrue(RecountReminder.isInRecountWindow(day(2032, Calendar.DECEMBER, 25)))
        installedOn(day(2031, Calendar.NOVEMBER, 30))
        assertTrue(RecountReminder.isInRecountWindow(day(2031, Calendar.DECEMBER, 25)))
    }

    @Test
    fun `sin escuchas de ese ano no se avisa`() = dbTest {
        val december = day(2033, Calendar.DECEMBER, 5)
        playedIn(2032)
        assertFalse(reminds(december))
        playedIn(2033)
        assertTrue(reminds(december))
    }

    @Test
    fun `si solo hay escuchas de canciones ocultas tampoco`() = dbTest {
        library.put("Music/a.mp3")
        library.scan()
        library.dao.updateSong(library.song("Music/a.mp3").copy(hiddenByGreylist = true))
        playedIn(2034, library.id("Music/a.mp3"))
        assertFalse(reminds(day(2034, Calendar.DECEMBER, 5)))
    }

    @Test
    fun `al entrar se deja de avisar hasta el ano que viene, pero se puede volver a abrir`() = dbTest {
        playedIn(2035)
        playedIn(2036)
        val december = day(2035, Calendar.DECEMBER, 5)
        assertTrue(reminds(december))

        RecountReminder.markSeen(library.context, december)

        assertFalse(reminds(day(2035, Calendar.DECEMBER, 31)))
        assertTrue(RecountReminder.isAvailable(library.context, december))
        assertTrue(reminds(day(2036, Calendar.DECEMBER, 1)))
    }
}
