package com.opensource.i2pradio.ui.schedule

import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.RadioStation
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScheduleFormTest {
    private val hour = 3_600_000L
    private val utc = TimeZone.getTimeZone("UTC")

    /** Monday, 5 January 1970, 12:20 */
    private val now = 4 * 24 * hour + 12 * hour + 20 * 60_000
    private val station = RadioStation(id = 7, name = "Harbour", streamUrl = "https://radio.invalid/")
    private val form = ScheduleForm.new(now, station, utc)

    @Test
    fun beginsWithTheNextFullHour() {
        assertEquals(ScheduleForm(0, 7, "Harbour", false, 0, 4, 13 * 60, 14 * 60, "UTC", true), form)
        assertEquals(emptyMap<ScheduleField, Int>(), form.errors(now))
        // Late in the evening it is on the next day.
        val late = ScheduleForm.new(now + 11 * hour, null, utc)
        assertEquals(listOf<Any>(5L, 0, 60), listOf<Any>(late.epochDay, late.startMinute, late.endMinute))
        assertEquals(mapOf(ScheduleField.STATION to R.string.sch_no_station), late.errors(now))
        // The clock of the phone counts, not UTC.
        val tokyo = ScheduleForm.new(now, null, TimeZone.getTimeZone("Asia/Tokyo"))
        assertEquals(listOf<Any>(4L, 22 * 60, 23 * 60), listOf<Any>(tokyo.epochDay, tokyo.startMinute, tokyo.endMinute))
        val india = ScheduleForm.new(now, null, TimeZone.getTimeZone("Asia/Kolkata"))
        assertEquals(18 * 60, india.startMinute)
    }

    @Test
    fun saysWhatIsWrong() {
        assertEquals(mapOf(ScheduleField.TIME to R.string.sch_same_time), form.copy(endMinute = form.startMinute).errors(now))
        assertEquals(mapOf(ScheduleField.TIME to R.string.sch_over), form.copy(epochDay = 3).errors(now))
        val none = form.weekly(true).toggled(0)
        assertEquals(mapOf(ScheduleField.DAYS to R.string.sch_no_days), none.errors(now))
        assertNull(none.next(now))
        // One that has begun can still be recorded to its end.
        assertEquals(emptyMap<ScheduleField, Int>(), form.copy(startMinute = 12 * 60).errors(now))
    }

    @Test
    fun everyWeekBeginsWithTheChosenDay() {
        val weekly = form.copy(epochDay = 6).weekly(true)
        assertEquals(0b100, weekly.weekdays)
        assertEquals(6 * 24 * hour + 13 * hour, weekly.next(now)!!.startMillis)
        assertEquals(0b101, weekly.toggled(0).weekdays)
        // Back and forth keeps the days.
        assertEquals(weekly.toggled(0), weekly.toggled(0).weekly(false).weekly(true))
        assertFalse(weekly.weekly(false).timing.isWeekly)
    }

    @Test
    fun aLaterStartKeepsTheLength() {
        assertEquals(21 * 60 + 30, form.startingAt(20 * 60 + 30).endMinute)
        val night = form.startingAt(23 * 60 + 30)
        assertEquals(30, night.endMinute)
        assertTrue(night.endsNextDay)
        assertEquals(hour, night.next(now)!!.run { endMillis - startMillis })
        assertEquals(14 * 60, night.startingAt(13 * 60).endMinute)
    }

    @Test
    fun isTheSameAfterItWasKept() {
        val weekly = form.weekly(true).copy(id = 3, stationName = "Ночь, 夜", isEnabled = false)
        assertEquals(weekly, ScheduleForm.restored(weekly.saved()))
        assertNull(ScheduleForm.restored(listOf("1", "x")))
        assertEquals(weekly.copy(stationName = "New", epochDay = 9), ScheduleForm.of(weekly.recording(), "New", today = 9))
        assertEquals(form.copy(id = 5), ScheduleForm.of(form.copy(id = 5).recording(), "Harbour", today = 9))
    }
}
