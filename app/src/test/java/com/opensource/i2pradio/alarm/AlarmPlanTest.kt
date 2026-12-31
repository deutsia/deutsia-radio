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

    /** With an encrypted library the file must not say when the app was used. */
    @Test
    fun aQuietStateSaysNothingOfTheLastLook() {
        fun quiet(state: AlarmState, now: Long) = AlarmPlan.quiet(plan(state, now).state, now, BERLIN)
        val off = quiet(state(daily.copy(isEnabled = false, doneDay = monday, doneAt = 5, skippedDay = monday)), on("12:00"))
        assertEquals(AlarmState(listOf(daily.copy(isEnabled = false))), off)
        val morning = quiet(state(daily), on("06:00"))
        assertEquals(morning, quiet(state(daily), on("06:30")))
        assertEquals("nothing is lost", listOf(on("07:00")), plan(morning, on("09:00")).missed)
        assertTrue(plan(morning, on("07:00")).rings)
        val missed = quiet(morning, on("09:00"))
        assertEquals("only what the alarm itself says", at("2026-12-29T07:00+01:00") - 1, missed.lookedAt)
        assertEquals(missed, quiet(missed, on("11:00")))
        assertTrue("told only once", plan(missed, on("11:00")).missed.isEmpty())
        val stopped = quiet(AlarmPlan.stop(ringing(morning, on("07:00"))), on("07:05"))
        for (time in listOf("07:06", "12:00")) {
            assertFalse(plan(stopped, on(time)).rings)
            assertTrue(plan(stopped, on(time)).missed.isEmpty())
        }
        // The app dies with a ring that is due
        val due = quiet(morning, on("07:01"))
        assertEquals(listOf(on("07:00")), plan(due, on("08:00")).missed)
    }

    @Test
    fun oneThatHasRungOnceDoesNotSayWhen() {
        fun quiet(state: AlarmState, now: Long) = AlarmPlan.quiet(plan(state, now).state, now, BERLIN)
        val rung = quiet(AlarmPlan.stop(ringing(state(once), on("07:00"))), on("07:01"))
        assertEquals(once.copy(epochDay = 0, isEnabled = false), rung.alarm(2))
        assertEquals("nor when it was missed", rung.alarm(2), quiet(state(once), on("09:00")).alarm(2))
        val again = AlarmPlan.setEnabled(rung, 2, true, on("12:00"), BERLIN)
        assertEquals(at("2026-12-29T07:00+01:00"), plan(again, on("12:00")).next!!.at)
        // Its day is still to come, and counts if it is switched on again
        val off = quiet(state(once.copy(isEnabled = false)), on("06:00"))
        assertEquals(monday, off.alarm(2).epochDay)
    }

    /** The file can be read without the library, and must not tell for long that something has rung. */
    @Test
    fun aRingIsForgottenWhenItCannotComeAgain() {
        fun look(state: AlarmState, now: Long, zone: TimeZone = BERLIN) = AlarmPlan.quiet(plan(state, now, zone).state, now, zone)
        val weekly = daily.copy(weekdays = 1)
        for (alarm in listOf(daily, weekly)) {
            val next = at(if (alarm == daily) "2026-12-29T07:00+01:00" else "2027-01-04T07:00+01:00")
            val stopped = look(AlarmPlan.stop(ringing(look(state(alarm), on("06:00")), on("07:00"))), on("07:01"))
            assertEquals("it must not ring twice", monday, stopped.alarm(1).doneDay)
            val newYork = TimeZone.getTimeZone("America/New_York")
            assertEquals("nor in the west on the same day", next + 6 * 3_600_000, plan(look(stopped, on("12:00"), newYork), on("12:00"), newYork).next!!.at)
            val evening = look(stopped, on("19:30"))
            assertEquals(alarm, evening.alarm(1))
            assertEquals("nothing but what the alarm says", next - 1, evening.lookedAt)
            for (zone in listOf(BERLIN, newYork, TimeZone.getTimeZone("Asia/Tokyo"))) plan(evening, on("19:31"), zone).let {
                assertFalse(it.rings)
                assertTrue(it.missed.isEmpty())
            }
            assertEquals(evening, look(evening, on("22:00")))
            assertEquals(next, plan(evening, on("22:00")).next!!.at)
            assertEquals("the next one is still missed", listOf(next), plan(evening, next + 3_600_000).missed)
        }
        // The same for one that was left out
        val skipped = look(AlarmPlan.skipNext(state(daily), setOf(1), on("06:00"), BERLIN), on("06:00"))
        assertFalse(plan(skipped, on("07:00")).rings)
        val evening = look(look(skipped, on("07:30")), on("20:00"))
        assertEquals(daily, evening.alarm(1))
        assertTrue(plan(evening, on("20:01")).missed.isEmpty())
        // One that rings once keeps its day until it is off
        val once = look(AlarmPlan.snooze(ringing(state(once), on("07:00")), on("21:00")), on("20:00"))
        assertEquals(monday, once.alarm(2).doneDay)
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

    /** The clock was set ahead for a test of the alarm, and back again. */
    @Test
    fun aClockThatWasAheadDoesNotTakeTheRealRing() {
        val seven = at("2026-12-29T07:00+01:00")
        for (alarm in listOf(daily, daily.copy(weekdays = 2))) {
            val rang = AlarmPlan.stop(ringing(state(alarm), seven))
            val back = plan(rang, on("22:00"))
            assertEquals(seven, back.next!!.at)
            assertTrue(plan(back.state, seven).rings)
        }
    }

    /** The same for one that rings once, which is off then. */
    @Test
    fun aClockThatWasAheadDoesNotTakeTheOnlyRing() {
        val seven = at("2026-12-29T07:00+01:00")
        val alarm = once.copy(epochDay = monday + 1)
        val start = plan(state(alarm), on("22:00")).state
        val rang = AlarmPlan.stop(ringing(start, seven))
        val missed = plan(start, at("2026-12-29T08:00+01:00"))
        assertEquals(listOf(seven), missed.missed)
        // Years, and somebody looks again
        val farAhead = plan(plan(start, at("2031-05-05T07:00+02:00")).state, at("2031-05-05T07:01+02:00"))
        for (over in listOf(rang, missed.state, farAhead.state)) {
            assertFalse(over.alarm(2).isEnabled)
            val back = plan(over, on("22:01"))
            assertEquals(seven, back.next!!.at)
            assertTrue(back.missed.isEmpty())
            val stopped = AlarmPlan.stop(ringing(back.state, seven))
            assertFalse("only once", stopped.alarm(2).isEnabled)
            assertFalse(plan(stopped, at("2026-12-29T06:00+01:00")).state.alarm(2).isEnabled)
        }
        // What the user has switched off stays so
        val off = AlarmPlan.setEnabled(start, 2, false, at("2026-12-29T06:00+01:00"), BERLIN)
        assertNull(plan(off, on("22:01")).next)
        // Nor does one come back that was set while the clock was years ahead
        val far = AlarmPlan.save(AlarmState(), once.copy(epochDay = 0), at("2031-05-05T06:00+02:00"), BERLIN)
        assertNull(plan(AlarmPlan.stop(ringing(far, at("2031-05-05T07:00+02:00"))), on("22:00")).next)
        // The app has no reason to be started for ever because of it
        assertTrue(AlarmTiming.mayComeBack(plan(rang, at("2026-12-30T06:00+01:00")).state.alarm(2)))
        assertFalse(AlarmTiming.mayComeBack(plan(rang, at("2026-12-30T08:00+01:00")).state.alarm(2)))
    }

    @Test
    fun aSnoozeIsNotFurtherAwayWhenTheClockIsSetBack() {
        val snoozed = AlarmPlan.snooze(ringing(state(daily), on("07:00")), on("07:10"))
        val back = plan(snoozed, on("06:02"))
        assertEquals(on("06:12"), back.next!!.at)
        assertEquals("it does not move on", on("06:12"), plan(back.state, on("06:05")).next!!.at)
    }

    @Test
    fun aSnoozeAndARingLastAsLongAlsoIfTheClockIsSet() {
        val snoozed = AlarmPlan.snooze(ringing(state(daily), on("07:00")), on("07:10"))
        val hour = 3_600_000L
        for (moved in listOf(hour, -hour)) {
            val after = AlarmPlan.moved(snoozed, moved)
            assertFalse(plan(after, on("07:02") + moved).rings)
            assertTrue(plan(after, on("07:10") + moved).rings)
        }
        val ringing = AlarmPlan.moved(ringing(state(daily), on("07:00")), hour)
        val later = plan(ringing, on("08:05"))
        assertTrue(later.rings)
        assertNull(later.unheard)
        assertEquals("shows its time", on("07:00"), later.state.ringing!!.since)
        assertEquals(snoozed, AlarmPlan.moved(snoozed, 2_000))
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

    /** The page of the alarm says when it rings after this, see AlarmForm.next. */
    @Test
    fun savingSetsItAnew() {
        val tomorrow = at("2026-12-29T07:00+01:00")
        val snoozed = AlarmPlan.snooze(ringing(state(once), on("07:00")), on("07:10"))
        val saved = AlarmPlan.save(snoozed, once.copy(stationId = 9), on("07:05"), BERLIN)
        assertEquals("the snooze stays", on("07:10"), plan(saved, on("07:05")).next!!.at)
        val stopped = AlarmPlan.stop(ringing(saved, on("07:10")))
        assertEquals(tomorrow, plan(stopped, on("07:11")).next!!.at)
        assertEquals(9L, stopped.alarm(2).stationId)

        val whileItRings = AlarmPlan.save(ringing(state(once), on("07:00")), once, on("07:01"), BERLIN)
        assertEquals(setOf(2L), whileItRings.ringing!!.ids)
        assertEquals(tomorrow, plan(AlarmPlan.stop(whileItRings), on("07:02")).next!!.at)

        val skipped = AlarmPlan.skipNext(state(daily), setOf(1), on("06:58"), BERLIN)
        assertEquals(on("07:00"), plan(AlarmPlan.save(skipped, daily, on("06:59"), BERLIN), on("06:59")).next!!.at)
        assertFalse("not one that is over", plan(AlarmPlan.save(skipped, daily, on("07:05"), BERLIN), on("07:05")).rings)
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
