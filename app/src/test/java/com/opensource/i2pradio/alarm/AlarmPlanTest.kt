package com.opensource.i2pradio.alarm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class AlarmPlanTest {

    private val monday = day("2026-12-28")
    private val daily = Alarm(1, 7 * 60, EVERY_DAY, stationId = 5)
    private val once = Alarm(2, 7 * 60, epochDay = monday, stationId = 6)

    /** Somebody looked the evening before. */
    private fun state(vararg alarms: Alarm) = AlarmState(alarms.toList(), lookedAt = at("2026-12-27T20:00+01:00"))
    private fun on(time: String) = at("2026-12-28T$time+01:00")
    private fun plan(state: AlarmState, now: Long, zone: TimeZone = BERLIN) = AlarmPlan.of(state, now, zone)
    private fun ringing(state: AlarmState, now: Long) = AlarmPlan.begin(plan(state, now), now)
    private fun AlarmState.alarm(id: Long) = alarms.first { it.id == id }

    @Test
    fun nothingSet() {
        val plan = plan(state(), on("07:00"))
        assertNull(plan.next)
        assertFalse(plan.rings)
        assertEquals("nothing to write down", AlarmState(), plan.state)
        assertNull(plan(state(daily.copy(isEnabled = false)), on("07:00")).next)
    }

    @Test
    fun theNextOfSeveral() {
        val later = Alarm(3, 8 * 60, EVERY_DAY)
        val plan = plan(state(later, daily, once), on("06:00"))
        assertEquals(AlarmPlan.Next(on("07:00"), setOf(1, 2)), plan.next)
        assertEquals(on("06:57"), plan.prepareAt)
        assertFalse(plan.rings)
    }

    @Test
    fun ringsOnceADay() {
        val before = plan(state(daily), on("06:59:59")).state
        assertTrue(plan(before, on("07:00")).rings)
        val ringing = ringing(before, on("07:00"))
        assertEquals(Ringing(setOf(1), on("07:00"), on("07:00")), ringing.ringing)
        val stopped = AlarmPlan.stop(ringing)
        assertNull(stopped.ringing)
        for (time in listOf("07:00:01", "07:29", "12:00")) {
            val plan = plan(stopped, on(time))
            assertFalse(time, plan.rings)
            assertTrue(time, plan.missed.isEmpty())
            assertEquals(time, at("2026-12-29T07:00+01:00"), plan.next!!.at)
        }
    }

    @Test
    fun onceIsOffAfterwards() {
        val stopped = AlarmPlan.stop(ringing(state(once), on("07:00")))
        assertFalse(stopped.alarm(2).isEnabled)
        assertNull(plan(stopped, on("07:01")).next)
    }

    @Test
    fun lateIsBetterThanNever() {
        assertTrue(plan(state(daily), on("07:29:59")).rings)
        val tooLate = plan(state(daily, once), on("07:31"))
        assertFalse(tooLate.rings)
        assertEquals(listOf(on("07:00")), tooLate.missed)
        assertFalse(tooLate.state.alarm(2).isEnabled)
        assertTrue("told only once", plan(tooLate.state, on("07:32")).missed.isEmpty())
    }

    /** The clock goes back during that half hour. */
    @Test
    fun itIsDueForHalfAnHourInTheLongNight() {
        val alarm = Alarm(1, 2 * 60 + 45, EVERY_DAY)
        val state = AlarmState(listOf(alarm), lookedAt = at("2027-10-31T00:00+02:00"))
        assertTrue(plan(state, at("2027-10-31T02:14:59+01:00")).rings)
        assertFalse(plan(state, at("2027-10-31T02:15+01:00")).rings)
        val stopped = AlarmPlan.stop(ringing(state, at("2027-10-31T02:45+02:00")))
        assertFalse("not the second time", plan(stopped, at("2027-10-31T02:45+01:00")).rings)
    }

    /** It was due, but the app never came to ring. */
    @Test
    fun whatWasSeenDueAndNotRungIsMissed() {
        val seen = plan(state(daily), on("07:05")).state
        assertEquals(listOf(on("07:00")), plan(seen, on("08:00")).missed)
    }

    @Test
    fun snoozeRingsAgain() {
        val snoozed = AlarmPlan.snooze(ringing(state(daily, once), on("07:00")), on("07:12"))
        assertNull(snoozed.ringing)
        assertTrue("still on", snoozed.alarm(2).isEnabled)
        val waits = plan(snoozed, on("07:05"))
        assertFalse(waits.rings)
        assertEquals(AlarmPlan.Next(on("07:12"), setOf(1, 2)), waits.next)
        // The phone was started again meanwhile, so it is a little late.
        val again = ringing(AlarmState.fromJson(waits.state.toJson()), on("07:20"))
        assertEquals("shows the time it was set to", Ringing(setOf(1, 2), on("07:12"), on("07:20")), again.ringing)
        val stopped = AlarmPlan.stop(again)
        assertNull(stopped.alarm(1).snoozedUntil)
        assertFalse(stopped.alarm(2).isEnabled)
        assertEquals(at("2026-12-29T07:00+01:00"), plan(stopped, on("07:21")).next!!.at)
    }

    @Test
    fun aSnoozeDoesNotMoveWithTheTimeZone() {
        val snoozed = AlarmPlan.snooze(ringing(state(daily), on("07:00")), on("07:12"))
        assertEquals(on("07:12"), plan(snoozed, on("07:05"), TimeZone.getTimeZone("Asia/Tokyo")).next!!.at)
    }

    @Test
    fun aSnoozeCanBeMissed() {
        val snoozed = AlarmPlan.snooze(ringing(state(once), on("07:00")), on("07:10"))
        val plan = plan(snoozed, on("07:40"))
        assertEquals(listOf(on("07:10")), plan.missed)
        assertFalse(plan.rings)
        assertFalse(plan.state.alarm(2).isEnabled)
    }

    @Test
    fun aSecondAlarmJoins() {
        val second = Alarm(3, 7 * 60 + 5, EVERY_DAY)
        val first = ringing(state(daily, second), on("07:00"))
        assertEquals("it is next while the first rings", on("07:05"), plan(first, on("07:01")).next!!.at)
        val both = ringing(first, on("07:05"))
        assertEquals(Ringing(setOf(1, 3), on("07:00"), on("07:05")), both.ringing)
        assertTrue("the time runs anew", plan(both, on("07:34")).rings)
        assertNull(AlarmPlan.stop(both).ringing)
    }

    @Test
    fun oneIsSnoozedAndAnotherIsDue() {
        val second = Alarm(3, 7 * 60 + 5, EVERY_DAY)
        val snoozed = AlarmPlan.snooze(ringing(state(daily, second), on("07:00")), on("07:10"))
        val rings = ringing(snoozed, on("07:05"))
        assertEquals(setOf(3L), rings.ringing!!.ids)
        val stopped = AlarmPlan.stop(rings)
        assertEquals("the snooze stays", on("07:10"), plan(stopped, on("07:06")).next!!.at)
    }

    @Test
    fun itEndsIfNobodyReacts() {
        val ringing = ringing(state(daily, once), on("07:00"))
        assertTrue(plan(ringing, on("07:29:59")).rings)
        val over = plan(ringing, on("07:30"))
        assertFalse(over.rings)
        assertEquals(on("07:00"), over.unheard)
        assertTrue(over.missed.isEmpty())
        assertFalse(over.state.alarm(2).isEnabled)
        assertTrue(over.state.alarm(1).isEnabled)
    }

    @Test
    fun aClockThatIsSetBackDoesNotRingTwice() {
        val stopped = AlarmPlan.stop(ringing(state(daily), on("07:00")))
        val back = plan(stopped, on("06:30"))
        assertEquals(at("2026-12-29T07:00+01:00"), back.next!!.at)
        assertFalse(plan(back.state, on("07:00")).rings)
    }

    /** A phone whose clock was wrong for a while, as after an empty battery. */
    @Test
    fun aWrongDateDoesNotKeepItSilentLater() {
        val rang = AlarmPlan.stop(ringing(state(daily), at("2031-05-05T07:00+02:00")))
        assertTrue(plan(rang, on("07:00")).rings)
        val past = plan(state(once), at("1970-01-02T00:00Z"))
        assertTrue(plan(past.state, on("07:00")).rings)
    }

    @Test
    fun anotherTimeZone() {
        val newYork = TimeZone.getTimeZone("America/New_York")
        assertEquals(at("2026-12-28T07:00-05:00"), plan(state(daily), on("06:00"), newYork).next!!.at)
        // It rang in Berlin. The same day comes again at the other side of the sea.
        val stopped = AlarmPlan.stop(ringing(state(daily), on("07:00")))
        assertEquals(at("2026-12-29T07:00-05:00"), plan(stopped, on("12:00"), newYork).next!!.at)
    }

    @Test
    fun aNewAlarmDoesNotRingForATimeThatIsOver() {
        val saved = AlarmPlan.save(AlarmState(), daily.copy(id = 0), on("07:10"), BERLIN)
        assertEquals(1L, saved.alarms.single().id)
        val plan = plan(saved, on("07:10"))
        assertFalse(plan.rings)
        assertEquals(at("2026-12-29T07:00+01:00"), plan.next!!.at)
        val savedOnce = AlarmPlan.save(saved, once.copy(id = 0, epochDay = 0), on("07:10"), BERLIN)
        assertEquals(day("2026-12-29"), savedOnce.alarm(2).epochDay)
    }

    @Test
    fun switchingOnAgainIsForTheNextTime() {
        val off = AlarmPlan.setEnabled(state(daily, once), 1, false, on("06:00"), BERLIN).let { AlarmPlan.setEnabled(it, 2, false, on("06:00"), BERLIN) }
        val on = AlarmPlan.setEnabled(off, 1, true, on("07:10"), BERLIN).let { AlarmPlan.setEnabled(it, 2, true, on("07:10"), BERLIN) }
        val plan = plan(on, on("07:10"))
        assertFalse(plan.rings)
        assertEquals(AlarmPlan.Next(at("2026-12-29T07:00+01:00"), setOf(1, 2)), plan.next)
    }

    @Test
    fun editingWhileItRings() {
        val ringing = ringing(state(daily, once), on("07:00"))
        val station = AlarmPlan.save(ringing, daily.copy(stationId = 9), on("07:01"), BERLIN)
        assertEquals("another station goes on ringing", setOf(1L, 2L), station.ringing!!.ids)
        assertEquals(9L, station.alarm(1).stationId)
        val time = AlarmPlan.save(ringing, daily.copy(minute = 8 * 60), on("07:01"), BERLIN)
        assertEquals("another time ends it", setOf(2L), time.ringing!!.ids)
        assertEquals(on("08:00"), plan(time, on("07:01")).next!!.at)
        assertNull(AlarmPlan.delete(AlarmPlan.delete(ringing, 1), 2).ringing)
    }

    @Test
    fun skippingLeavesOutOneRing() {
        val skipped = AlarmPlan.skipNext(state(daily), setOf(1), on("06:00"), BERLIN)
        assertEquals(at("2026-12-29T07:00+01:00"), plan(skipped, on("06:00")).next!!.at)
        assertEquals("a second time changes nothing", skipped, AlarmPlan.skipNext(skipped, setOf(1), on("06:01"), BERLIN))
        assertEquals(on("07:00"), plan(AlarmPlan.undoSkip(skipped, 1), on("06:00")).next!!.at)
        assertFalse(plan(skipped, on("07:00")).rings)
        assertTrue(plan(skipped, on("08:00")).missed.isEmpty())
        // The next one is skipped while the first could still ring late.
        val twice = AlarmPlan.skipNext(skipped, setOf(1), on("07:10"), BERLIN)
        assertFalse(plan(twice, on("07:10")).rings)
        assertEquals(at("2026-12-30T07:00+01:00"), plan(twice, on("07:10")).next!!.at)
    }

    /** Skipped, rung the next day, skipped again: the ring in between is still done. */
    @Test
    fun anOldSkipDoesNotUndoALaterRing() {
        val skipped = AlarmPlan.skipNext(state(daily), setOf(1), on("06:00"), BERLIN)
        val seven = at("2026-12-29T07:00+01:00")
        val ringing = ringing(skipped, seven)
        assertEquals(setOf(1L), ringing.ringing!!.ids)
        val afterwards = AlarmPlan.skipNext(AlarmPlan.stop(ringing), setOf(1), seven + 5 * 60_000, BERLIN)
        val whileItRings = AlarmPlan.stop(AlarmPlan.skipNext(ringing, setOf(1), seven + 60_000, BERLIN))
        for (state in listOf(afterwards, whileItRings)) {
            val plan = plan(state, seven + 5 * 60_000 + 1_000)
            assertFalse(plan.rings)
            assertTrue(plan.missed.isEmpty())
            assertEquals(at("2026-12-31T07:00+01:00"), plan.next!!.at)
        }
    }

    /** The clock was once far ahead when it rang. The skipped ring must still not come back. */
    @Test
    fun aSkipCountsMoreThanADayFarAhead() {
        val rang = AlarmPlan.stop(ringing(state(daily), at("2031-05-05T07:00+02:00")))
        val skipped = AlarmPlan.skipNext(rang, setOf(1), on("06:00"), BERLIN)
        assertFalse(plan(AlarmPlan.skipNext(skipped, setOf(1), on("07:10"), BERLIN), on("07:10")).rings)
    }

    /** It rang on the 28th in Auckland. In Honolulu the 28th begins hours later. */
    @Test
    fun theSameDayAgainBehindTheDateLine() {
        val auckland = TimeZone.getTimeZone("Pacific/Auckland")
        val honolulu = TimeZone.getTimeZone("Pacific/Honolulu")
        val monday = daily.copy(weekdays = 1)
        for (alarm in listOf(daily, monday)) {
            val start = AlarmState(listOf(alarm), lookedAt = at("2026-12-27T20:00+13:00"))
            val rang = at("2026-12-28T07:00+13:00")
            val stopped = AlarmPlan.stop(AlarmPlan.begin(plan(start, rang, auckland), rang))
            assertFalse(plan(stopped, rang + 60_000, auckland).rings)
            val again = at("2026-12-28T07:00-10:00")
            val landed = plan(stopped, at("2026-12-27T20:00-10:00"), honolulu)
            assertEquals(again, landed.next!!.at)
            assertTrue(landed.missed.isEmpty())
            assertTrue(plan(landed.state, again, honolulu).rings)
        }
    }

    @Test
    fun whatTheAppWasKilledWithIsNotRingingForEver() {
        val ringing = ringing(state(daily), on("07:00"))
        assertEquals(ringing.ringing, ringing.ringingAt(on("07:29")))
        assertNull(ringing.ringingAt(on("07:30")))
    }

    @Test
    fun skippingEndsASnoozeAndSwitchesOffWhatRingsOnce() {
        val snoozed = AlarmPlan.snooze(ringing(state(daily, once), on("07:00")), on("07:10"))
        val skipped = AlarmPlan.skipAt(snoozed, on("07:10"), on("07:05"), BERLIN)
        assertEquals(at("2026-12-29T07:00+01:00"), plan(skipped, on("07:05")).next!!.at)
        assertFalse(skipped.alarm(2).isEnabled)
        assertFalse(AlarmPlan.skipNext(state(once), setOf(2), on("06:00"), BERLIN).alarm(2).isEnabled)
    }

    /** The button was touched as it began to ring. It must not take away tomorrow's. */
    @Test
    fun skippingARingThatHasBegunChangesNothing() {
        val ringing = ringing(state(daily), on("07:00"))
        assertEquals(ringing, AlarmPlan.skipAt(ringing, on("07:00"), on("07:00"), BERLIN))
    }

    @Test
    fun everythingIsStored() {
        val state = AlarmState(
            listOf(Alarm(3, 5, 0b11, 0, 8, true, 20_000, 20_001, 77, 78), Alarm(4, 1439, 0, 20_002, 0, false)),
            Ringing(setOf(3, 4), 5, 6, 2), 9
        )
        assertEquals(state, AlarmState.fromJson(state.toJson()))
        assertEquals(AlarmState(), AlarmState.fromJson(AlarmState().toJson()))
    }
}
