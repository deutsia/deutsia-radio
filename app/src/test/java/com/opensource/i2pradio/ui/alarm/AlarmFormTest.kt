package com.opensource.i2pradio.ui.alarm

import com.opensource.i2pradio.alarm.Alarm
import java.util.Calendar
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlarmFormTest {
    private val zone = TimeZone.getTimeZone("Europe/Berlin")

    /** Monday, 28 December 2026, 21:47 */
    private val now = at(28, 21, 47)
    private fun at(day: Int, hour: Int, minute: Int) = Calendar.getInstance(zone).apply {
        clear()
        set(2026, Calendar.DECEMBER, day, hour, minute)
    }.timeInMillis

    @Test
    fun onceIsTheNextDayWithThatTime() {
        assertEquals(at(29, 7, 0), AlarmForm().next(now, zone))
        assertEquals(at(28, 22, 0), AlarmForm(minute = 22 * 60).next(now, zone))
        // This minute has begun.
        assertEquals(at(29, 21, 47), AlarmForm(minute = 21 * 60 + 47).next(now + 1, zone))
    }

    @Test
    fun weeklyIsTheNextOfItsDays() {
        assertEquals(at(29, 7, 0), AlarmForm().weekly(true).next(now, zone))
        assertEquals(at(31, 7, 0), AlarmForm(weekly = true, weekdays = 0b0001001).next(now, zone))
        assertNull(AlarmForm(weekly = true).next(now, zone))
    }

    @Test
    fun workdaysAreOnlyOfferedWithoutDays() {
        assertEquals(0b0011111, AlarmForm().weekly(true).weekdays)
        assertEquals(0b1000000, AlarmForm(weekdays = 0b1000000).weekly(true).weekdays)
        assertTrue(AlarmForm(weekly = true, weekdays = 1).toggled(0).lacksDays)
        // What was chosen is kept, but not saved.
        val once = AlarmForm(weekly = true, weekdays = 5).weekly(false)
        assertEquals(5, once.weekdays)
        assertEquals(0, once.alarm().weekdays)
    }

    @Test
    fun anotherTimeForgetsTheDay() {
        val form = AlarmForm.of(Alarm(id = 3, minute = 420, epochDay = 20_000, stationId = 9))
        assertEquals(form, form.at(420))
        assertEquals(0, form.at(421).epochDay)
        // One that has rung is set for the next day with its time.
        assertEquals(at(29, 7, 0), form.next(now, zone))
    }

    @Test
    fun itIsTheSameAfterTheAppWasEnded() {
        val form = AlarmForm(4, 61, true, 0b1010101, 0, 12)
        assertEquals(form, AlarmForm.restored(form.saved()))
        assertNull(AlarmForm.restored(emptyList()))
        assertNull(AlarmForm.restored(listOf("x", "1", "true", "1", "0", "1")))
    }
}
