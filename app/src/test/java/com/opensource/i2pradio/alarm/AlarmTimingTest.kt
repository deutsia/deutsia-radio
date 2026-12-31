package com.opensource.i2pradio.alarm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.TimeZone

internal fun at(time: String) = OffsetDateTime.parse(time).toInstant().toEpochMilli()
internal fun day(date: String) = LocalDate.parse(date).toEpochDay()
internal val BERLIN: TimeZone = TimeZone.getTimeZone("Europe/Berlin")
internal const val EVERY_DAY = 0b1111111

class AlarmTimingTest {

    private fun weekly(days: Int, hour: Int, minute: Int = 0) = Alarm(1, hour * 60 + minute, days)
    private fun next(alarm: Alarm, now: String, zone: TimeZone = BERLIN) = AlarmTiming.next(alarm, at(now), zone)?.at

    @Test
    fun findsTheNextOfItsDays() {
        // Monday and Friday. 28 December 2026 is a Monday.
        val alarm = weekly(0b10001, 7)
        assertEquals("today, still ahead", at("2026-12-28T07:00+01:00"), next(alarm, "2026-12-28T06:59:59+01:00"))
        assertEquals("today, just over", at("2027-01-01T07:00+01:00"), next(alarm, "2026-12-28T07:00+01:00"))
        assertEquals("over the end of the week", at("2027-01-04T07:00+01:00"), next(alarm, "2027-01-01T12:00+01:00"))
    }

    @Test
    fun onceIsOnce() {
        val alarm = Alarm(1, 7 * 60, epochDay = day("2026-12-29"))
        assertEquals(at("2026-12-29T07:00+01:00"), next(alarm, "2026-12-28T12:00+01:00"))
        assertNull(next(alarm, "2026-12-29T07:00+01:00"))
    }

    @Test
    fun offIsOff() = assertNull(next(weekly(EVERY_DAY, 7).copy(isEnabled = false), "2026-12-28T06:00+01:00"))

    /** 28 March 2027, 2:00 is followed by 3:00. */
    @Test
    fun aTimeThatIsSkippedRingsAnHourLater() {
        val alarm = weekly(EVERY_DAY, 2, 30)
        assertEquals(at("2027-03-28T03:30+02:00"), next(alarm, "2027-03-28T00:00+01:00"))
        assertEquals("and the next day as usual", at("2027-03-29T02:30+02:00"), next(alarm, "2027-03-28T03:30+02:00"))
        assertEquals("the same clock time after that night", at("2027-03-28T07:00+02:00"), next(weekly(EVERY_DAY, 7), "2027-03-27T12:00+01:00"))
    }

    /** 31 October 2027, 3:00 is followed by 2:00. */
    @Test
    fun aTimeThatComesTwiceRingsTheFirstTime() {
        val alarm = weekly(EVERY_DAY, 2, 30)
        assertEquals(at("2027-10-31T02:30+02:00"), next(alarm, "2027-10-31T00:00+02:00"))
        assertEquals("not again an hour later", at("2027-11-01T02:30+01:00"), next(alarm, "2027-10-31T02:30+02:00"))
        assertEquals("the ring before is still the one", at("2027-10-31T02:30+02:00"), AlarmTiming.last(alarm, at("2027-10-31T02:45+01:00"), BERLIN)?.at)
    }

    /** In Beirut the clock goes from 0:00 to 1:00. */
    @Test
    fun aMidnightThatIsSkipped() {
        val beirut = TimeZone.getTimeZone("Asia/Beirut")
        assertEquals(at("2027-03-28T01:00+03:00"), next(weekly(EVERY_DAY, 0), "2027-03-27T12:00+02:00", beirut))
    }

    /** In Nuuk the hour before midnight is skipped, so the ring of Saturday is on Sunday. Both days ring. */
    @Test
    fun aRingThatMovesIntoTheNextDayDoesNotTakeItsPlace() {
        val nuuk = TimeZone.getTimeZone("America/Nuuk")
        val alarm = weekly(EVERY_DAY, 23, 30)
        val moved = AlarmTiming.next(alarm, at("2027-03-27T12:00-02:00"), nuuk)!!
        assertEquals(at("2027-03-28T00:30-01:00"), moved.at)
        assertEquals(day("2027-03-27"), moved.day)
        assertEquals(at("2027-03-28T23:30-01:00"), AlarmTiming.next(alarm.copy(doneDay = moved.day), moved.at, nuuk)?.at)
    }

    @Test
    fun theTimeBelongsToThePlaceWhereThePhoneIs() {
        val alarm = weekly(EVERY_DAY, 7)
        assertEquals(at("2026-12-29T07:00+01:00"), next(alarm, "2026-12-28T20:00+01:00"))
        assertEquals(at("2026-12-29T07:00-05:00"), next(alarm, "2026-12-28T20:00+01:00", TimeZone.getTimeZone("America/New_York")))
    }

    @Test
    fun aDayThatIsDoneOrSkippedDoesNotRing() {
        val alarm = weekly(EVERY_DAY, 7)
        val now = "2026-12-28T06:00+01:00"
        assertEquals(at("2026-12-29T07:00+01:00"), next(alarm.copy(doneDay = day("2026-12-28")), now))
        assertEquals(at("2026-12-30T07:00+01:00"), next(alarm.copy(doneDay = day("2026-12-28"), skippedDay = day("2026-12-29")), now))
        // Only on Mondays: a week later
        assertEquals(at("2027-01-04T07:00+01:00"), next(weekly(1, 7).copy(skippedDay = day("2026-12-28")), now))
    }

    @Test
    fun theLastRingIsNotAnEarlierOneIfItIsDone() {
        val alarm = weekly(EVERY_DAY, 7).copy(doneDay = day("2026-12-28"))
        assertNull(AlarmTiming.last(alarm, at("2026-12-28T07:10+01:00"), BERLIN))
    }

    @Test
    fun theNextDayWithATime() {
        val now = at("2026-12-28T07:00+01:00")
        assertEquals(day("2026-12-28"), AlarmTiming.nextDay(7 * 60 + 1, now, BERLIN))
        assertEquals("now is too late", day("2026-12-29"), AlarmTiming.nextDay(7 * 60, now, BERLIN))
    }
}
