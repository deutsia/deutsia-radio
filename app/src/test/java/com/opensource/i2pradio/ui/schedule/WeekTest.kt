package com.opensource.i2pradio.ui.schedule

import com.opensource.i2pradio.data.ScheduledRecording
import com.opensource.i2pradio.recording.ScheduleItem
import com.opensource.i2pradio.recording.ScheduleState
import com.opensource.i2pradio.recording.ScheduleTiming
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WeekTest {
    private val hour = 3_600_000L
    private val utc = TimeZone.getTimeZone("UTC")

    /** Monday, 5 January 1970, noon */
    private val now = 4 * 24 * hour + 12 * hour

    private fun item(id: Long, weekdays: Int, from: Int, to: Int, state: ScheduleState = ScheduleState.ARMED, day: Long = 0, zone: String = "UTC"): ScheduleItem {
        val timing = ScheduleTiming(weekdays, day, from * 60, to * 60, zone)
        return ScheduleItem(ScheduledRecording(id, 1, "S", timing), "S", state, window = timing.nextWindow(now))
    }

    private fun bars(vararg items: ScheduleItem) = weekOf(items.asList(), now, utc).map { it.bars }

    @Test
    fun beginsTodayAndCrossesMidnight() {
        // Monday evening until Tuesday morning
        val week = bars(item(1, 1, 18, 6))
        assertEquals(listOf(Bar(0.75f, 1f, true)), week[0])
        assertEquals(listOf(Bar(0f, 0.25f, true)), week[1])
        assertEquals(List(5) { emptyList<Bar>() }, week.drop(2))
    }

    @Test
    fun showsEachDayAndWhatWillNotStart() {
        val week = bars(item(1, ScheduleTiming.ALL_DAYS, 6, 12, ScheduleState.NOT_ARMED), item(2, 0, 12, 18, day = 6))
        // Today it is already over.
        assertEquals(emptyList<Bar>(), week[0])
        assertEquals(listOf(Bar(0.25f, 0.5f, false)), week[1])
        assertEquals(listOf(Bar(0.25f, 0.5f, false), Bar(0.5f, 0.75f, true)), week[2])
        assertEquals(listOf(0, 1, 2, 1, 1, 1, 1), week.map { it.size })
        assertEquals(List(7) { emptyList<Bar>() }, bars(item(1, ScheduleTiming.ALL_DAYS, 6, 12, ScheduleState.OFF)))
    }

    @Test
    fun aDayWithAnotherLengthIsOneRowToo() {
        val berlin = TimeZone.getTimeZone("Europe/Berlin")
        // Sunday, 29 March 2026 has 23 hours.
        val friday = 1_774_612_800_000L
        val timing = ScheduleTiming(ScheduleTiming.ALL_DAYS, 0, 12 * 60, 0, berlin.id)
        val week = weekOf(listOf(ScheduleItem(ScheduledRecording(1, 1, "S", timing), "S", ScheduleState.ARMED, window = timing.nextWindow(friday))), friday, berlin)
        assertEquals(23 * hour, week[3].startMillis - week[2].startMillis)
        assertEquals(List(7) { 1f }, week.map { it.bars.single().to })
        assertEquals(11 / 23f, week[2].bars.single().from, 0.001f)
    }

    @Test
    fun theOneThatRunsIsNamedFirst() {
        val soon = item(1, 1, 13, 14, ScheduleState.NOT_ARMED)
        val later = item(2, 1, 15, 16)
        val runs = item(3, 1, 11, 20, ScheduleState.RECORDING)
        assertEquals(soon, nextOf(listOf(later, soon)))
        assertEquals(runs, nextOf(listOf(later, soon, runs)))
        val over = item(4, 1, 13, 14, ScheduleState.FINISHED)
        assertEquals(listOf(runs, soon, later, over), inOrder(listOf(over, later, runs, soon)))
        assertNull(nextOf(listOf(item(1, 1, 13, 14, ScheduleState.OFF))))
        // One of two was just switched off and is still ending
        val ending = item(5, 1, 11, 20, ScheduleState.RECORDING).copy(window = null)
        assertEquals(listOf(ending, runs, soon), inOrder(listOf(soon, runs, ending)))
    }

    @Test
    fun monthsStandUnderTheirWeekdays() {
        // January 1970 begins with a Thursday.
        val monday = monthAround(4, 0)
        assertEquals(listOf(null, null, null, 0L), monday.take(4))
        assertEquals(31, monday.count { it != null })
        assertEquals(4, monthAround(4, 6).count { it == null })
        assertEquals(31L, monthMoved(4, 1))
        assertEquals(-31L, monthMoved(4, -1))
        assertEquals(29, monthAround(monthMoved(0, 25), 0).count { it != null })
        assertEquals(0L, dayAt(-hour, TimeZone.getTimeZone("Asia/Tokyo")))
        assertEquals(-1L, dayAt(-hour, utc))
    }
}
