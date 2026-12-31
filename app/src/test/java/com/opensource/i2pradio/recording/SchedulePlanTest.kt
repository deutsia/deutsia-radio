package com.opensource.i2pradio.recording

import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.net.ProxySettings
import com.opensource.i2pradio.net.StationRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SchedulePlanTest {

    private val hour = 3_600_000L
    private val day = 24 * hour

    /** Every day from 20:00 to 21:00. */
    private val daily = ScheduleTiming(ScheduleTiming.ALL_DAYS, startMinute = 20 * 60, endMinute = 21 * 60, timeZone = "UTC")
    private val once = daily.copy(weekdays = 0, epochDay = 100)

    private fun at(dayNumber: Long, hours: Double) = dayNumber * day + (hours * hour).toLong()
    private fun window(dayNumber: Long) = RecordingWindow(at(dayNumber, 20.0), at(dayNumber, 21.0))

    private fun snapshot(timing: ScheduleTiming, id: Long = 1) = ScheduleSnapshot(
        id, 5, "Station", StationRoute("http://radio.example/", ProxyType.NONE, ProxySettings()), false, "", timing
    )

    private fun plan(
        now: Long, history: ScheduleHistory? = null, timing: ScheduleTiming = daily,
        isRunning: Boolean = false, mayStartOnTime: Boolean = true
    ) = SchedulePlan.of(
        listOf(snapshot(timing)), if (history == null) emptyMap() else mapOf(1L to history),
        if (isRunning) setOf(1L) else emptySet(), now, mayStartOnTime
    )

    @Test
    fun whatIsStoppedAfterTheAppWasKilledDoesNotBeginAgain() {
        val now = at(100, 20.5)
        val cutOff = ScheduleHistory(window(100), at(99, 0.0), ScheduleRun(window(100), recordedMillis = 5))
        assertEquals(1, plan(now, cutOff).due.size)
        val stopped = cutOff.run!!.stoppedAfterCutOff(now)!!
        assertEquals(RunState.PARTLY to RunReason.STOPPED, stopped.state to stopped.reason)
        val after = plan(now, cutOff.copy(run = stopped))
        assertTrue(after.due.isEmpty())
        // The next one is not affected.
        assertEquals(at(101, 20.0), after.wakeAt)
        assertNull(stopped.stoppedAfterCutOff(now))
        assertNull(cutOff.run!!.stoppedAfterCutOff(at(100, 21.0)))
        assertEquals(RunState.MISSED, cutOff.run!!.copy(recordedMillis = 0).stoppedAfterCutOff(now)!!.state)
    }

    @Test
    fun wakesAtTheNextStart() {
        val plan = plan(at(100, 12.0))
        assertTrue(plan.due.isEmpty())
        assertTrue(plan.lost.isEmpty())
        assertEquals(at(100, 20.0), plan.wakeAt)
        assertEquals("the time would only tell when the app was used", ScheduleHistory(window(100), 0), plan.histories[1])
        val since = at(100, 20.2)
        assertEquals("one that counts stays", since, plan(since + 1000, ScheduleHistory(window(100), since)).due.single().history.plannedAt)
    }

    @Test
    fun theEarliestOfAllSchedulesCounts() {
        val later = snapshot(daily.copy(startMinute = 1200, endMinute = 1230), id = 2)
        val sooner = snapshot(daily.copy(startMinute = 800, endMinute = 830), id = 3)
        assertEquals(at(100, 13.0) + 20 * 60_000, SchedulePlan.of(listOf(later, sooner), emptyMap(), emptySet(), at(100, 12.0), true).wakeAt)
        assertNull(SchedulePlan.of(emptyList(), emptyMap(), emptySet(), 0, true).wakeAt)
    }

    @Test
    fun runsInTheWindowAlsoFromTheMiddle() {
        for (hours in listOf(20.0, 20.5)) {
            val plan = plan(at(100, hours), ScheduleHistory(window(100), 0))
            assertEquals(window(100), plan.due.single().window)
            assertEquals(0L, plan.due.single().history.plannedAt)
            // To notice if it could not be started
            assertEquals(at(100, 21.0) + SchedulePlan.AFTER_END_MILLIS, plan.wakeAt)
        }
        assertTrue(plan(at(100, 21.0)).due.isEmpty())
    }

    @Test
    fun aRecordingThatIsOverDoesNotStartAgain() {
        for (state in listOf(RunState.SAVED, RunState.PARTLY, RunState.MISSED)) {
            val plan = plan(at(100, 20.5), ScheduleHistory(window(100), 0, ScheduleRun(window(100), state, RunReason.STOPPED)))
            assertTrue(plan.due.isEmpty())
            assertTrue(plan.lost.isEmpty())
            assertEquals(at(101, 20.0), plan.wakeAt)
            assertEquals(window(101), plan.histories[1]!!.planned)
        }
    }

    @Test
    fun oneThatEndedBecauseOfAnEditDoes() {
        val run = ScheduleRun(window(100), RunState.PARTLY, RunReason.CHANGED)
        assertEquals(window(100), plan(at(100, 20.5), ScheduleHistory(window(100), 0, run)).due.single().window)
    }

    @Test
    fun oneThatWasCutOffGoesOn() {
        val run = ScheduleRun(window(100), recordedMillis = 5)
        val due = plan(at(100, 20.5), ScheduleHistory(window(100), 0, run)).due.single()
        assertEquals(run, due.history.run)
    }

    @Test
    fun aMissedRecordingIsReportedOnce() {
        val history = ScheduleHistory(window(100), 0, ScheduleRun(window(99), RunState.SAVED))
        val plan = plan(at(101, 8.0), history)
        val missed = ScheduleRun(window(100), RunState.MISSED, RunReason.NOT_STARTED)
        assertEquals(missed, plan.lost.single().second)
        assertEquals(missed, plan.histories[1]!!.run)
        assertTrue(plan(at(101, 9.0), plan.histories[1]).lost.isEmpty())
        assertEquals(RunReason.NOT_ALLOWED, plan(at(101, 8.0), history, mayStartOnTime = false).lost.single().second.reason)
    }

    @Test
    fun afterSeveralOnlyTheLastIsReported() {
        assertEquals(window(107), plan(at(108, 8.0), ScheduleHistory(window(100), 0)).lost.single().second.window)
        // One was recorded and those after it were not
        val saved = ScheduleHistory(window(100), 0, ScheduleRun(window(100), RunState.SAVED))
        assertEquals(window(102), plan(at(103, 8.0), saved).lost.single().second.window)
        assertTrue(plan(at(101, 8.0), saved).lost.isEmpty())
    }

    @Test
    fun newTimesSayNothingAboutThePast() {
        // It was planned for 20:00 to 21:00, and then moved to 20:30 to 21:02 at 21:05.
        val moved = daily.copy(startMinute = 1230, endMinute = 1262)
        assertEquals(window(100), plan(at(100, 21.08), ScheduleHistory(window(100), 0), moved).lost.single().second.window)
        // A schedule that was made after its time today
        assertTrue(plan(at(100, 21.5)).lost.isEmpty())
    }

    @Test
    fun aRecordingThatEndedWithTheAppIsClosed() {
        fun lost(recorded: Long, isRunning: Boolean = false) =
            plan(at(100, 22.0), ScheduleHistory(window(100), 0, ScheduleRun(window(100), recordedMillis = recorded)), isRunning = isRunning).lost
        assertEquals(RunState.PARTLY to RunReason.APP_STOPPED, lost(5).single().second.let { it.state to it.reason })
        assertEquals(RunState.MISSED to RunReason.APP_STOPPED, lost(0).single().second.let { it.state to it.reason })
        // It is still closing its files
        assertTrue(lost(5, isRunning = true).isEmpty())
    }

    @Test
    fun oneThatRunsOnceIsOverAfterwards() {
        assertEquals(at(100, 20.0), plan(at(99, 0.0), timing = once).wakeAt)
        val plan = plan(at(100, 21.0), ScheduleHistory(window(100), 0), once)
        assertNull(plan.wakeAt)
        assertEquals(RunState.MISSED, plan.lost.single().second.state)
        val done = plan(at(100, 20.5), ScheduleHistory(window(100), 0, ScheduleRun(window(100), RunState.SAVED)), once)
        assertNull(done.wakeAt)
        assertNull(done.histories[1]!!.planned)
    }

    @Test
    fun oneThatIsSwitchedOffCannotBeMissed() {
        val history = ScheduleHistory(window(100), 0, ScheduleRun(window(99), RunState.SAVED))
        val off = SchedulePlan.of(emptyList(), mapOf(1L to history), emptySet(), at(100, 10.0), true)
        assertEquals(history.run, off.histories[1]!!.run)
        assertTrue(plan(at(102, 10.0), off.histories[1]).lost.isEmpty())
    }
}
