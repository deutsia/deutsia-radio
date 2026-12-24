package com.opensource.i2pradio.recording

import com.opensource.i2pradio.data.ScheduledRecording
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScheduleOverviewTest {

    private val hour = 3_600_000L
    /** Monday, 5 January 1970, noon */
    private val now = 4 * 24 * hour + 12 * hour

    private fun timing(weekdays: Int, from: Int, to: Int, epochDay: Long = 0) =
        ScheduleTiming(weekdays, epochDay, from * 60, to * 60, "UTC")

    private fun schedule(id: Long, timing: ScheduleTiming = timing(1, 20, 21), isEnabled: Boolean = true) =
        ScheduledRecording(id, stationId = 5, stationName = "Old name", timing = timing, isEnabled = isEnabled)

    private fun item(schedule: ScheduledRecording, conditions: ScheduleConditions = ScheduleConditions(now), names: Map<Long, String> = mapOf(5L to "Name")) =
        ScheduleOverview.of(listOf(schedule), names, conditions).single()

    @Test
    fun showsWhatComesNext() {
        val item = item(schedule(1))
        assertEquals(ScheduleState.ARMED, item.state)
        assertEquals("Name", item.stationName)
        assertEquals(now + 8 * hour, item.window!!.startMillis)
        assertNull(item.notArmed)

        val off = item(schedule(1, isEnabled = false))
        assertEquals(ScheduleState.OFF, off.state)
        assertNull(off.window)
        assertEquals(ScheduleState.FINISHED, item(schedule(1, timing(0, 20, 21, epochDay = 3))).state)
    }

    @Test
    fun saysWhyItWillNotRun() {
        fun reason(conditions: ScheduleConditions, names: Map<Long, String> = mapOf(5L to "Name")) =
            item(schedule(1), conditions, names).also { assertEquals(ScheduleState.NOT_ARMED, it.state) }.notArmed
        assertEquals(NotArmed.EXACT_ALARMS_DENIED, reason(ScheduleConditions(now, listOf(ScheduleNeed.EXACT_ALARMS))))
        assertEquals(NotArmed.STORAGE_DENIED, reason(ScheduleConditions(now, listOf(ScheduleNeed.EXACT_ALARMS, ScheduleNeed.STORAGE))))
        assertEquals(NotArmed.BACKGROUND_RESTRICTED, reason(ScheduleConditions(now, listOf(ScheduleNeed.BACKGROUND))))
        assertEquals(NotArmed.NOT_SAVED, reason(ScheduleConditions(now, isStoreCurrent = false)))
        assertEquals(NotArmed.STATION_GONE, reason(ScheduleConditions(now, isStoreCurrent = false), emptyMap()))
        // It runs, only nobody is told
        assertEquals(ScheduleState.ARMED, item(schedule(1), ScheduleConditions(now, listOf(ScheduleNeed.NOTIFICATIONS))).state)
        // Nothing is in the way of what is not planned
        val denied = ScheduleConditions(now, listOf(ScheduleNeed.EXACT_ALARMS))
        assertEquals(ScheduleState.OFF, item(schedule(1, isEnabled = false), denied).state)
    }

    @Test
    fun showsARunningAndAStoppedRecording() {
        val schedule = schedule(1, timing(1, 11, 13))
        val window = RecordingWindow(now - hour, now + hour)
        val running = item(schedule, ScheduleConditions(now, listOf(ScheduleNeed.EXACT_ALARMS), running = mapOf(1L to RunStatus(RunPhase.WAITING_FOR_ROUTE))))
        assertEquals(ScheduleState.RECORDING, running.state)
        assertEquals(RunPhase.WAITING_FOR_ROUTE, running.phase)
        assertEquals(window, running.window)

        val run = ScheduleRun(window, RunState.PARTLY, RunReason.STOPPED)
        val stopped = item(schedule, ScheduleConditions(now, histories = mapOf(1L to ScheduleHistory(run = run))))
        assertEquals(run, stopped.lastRun)
        assertEquals(window.startMillis + 7 * 24 * hour, stopped.window!!.startMillis)
    }

    @Test
    fun findsOverlaps() {
        val monday = schedule(1)
        fun overlaps(timing: ScheduleTiming, isEnabled: Boolean = true): Boolean {
            val other = schedule(2, timing, isEnabled)
            val found = ScheduleOverview.overlaps(monday, listOf(monday, other), now).isNotEmpty()
            // It does not matter which one is asked
            if (isEnabled) assertEquals(found, ScheduleOverview.overlaps(other, listOf(monday, other), now).isNotEmpty())
            return found
        }
        assertEquals(true, overlaps(timing(0b1111111, 20, 22)))
        assertEquals(true, overlaps(timing(1, 19, 23)))
        // Sunday evening until Monday, and the other way round on the next day
        assertEquals(true, overlaps(timing(0b1000000, 22, 21)))
        assertEquals(false, overlaps(timing(0b10, 20, 21)))
        assertEquals(false, overlaps(timing(1, 21, 22)))
        assertEquals(false, overlaps(timing(1, 19, 20)))
        assertEquals(false, overlaps(timing(1, 20, 21), isEnabled = false))
        // Runs once, on a Monday far away, on a Tuesday, and in the past
        assertEquals(true, overlaps(timing(0, 20, 21, epochDay = 4 + 7 * 300)))
        assertEquals(false, overlaps(timing(0, 20, 21, epochDay = 5 + 7 * 300)))
        assertEquals(false, overlaps(timing(0, 20, 21, epochDay = 4 - 7)))
    }
}
