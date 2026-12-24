package com.opensource.i2pradio.recording

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.TimeZone

class ScheduleTimingTest {

    private lateinit var phoneZone: TimeZone

    @Before
    fun setUp() {
        phoneZone = TimeZone.getDefault()
    }

    @After
    fun tearDown() = TimeZone.setDefault(phoneZone)

    private fun at(time: String) = OffsetDateTime.parse(time).toInstant().toEpochMilli()
    private fun day(date: String) = LocalDate.parse(date).toEpochDay()
    private fun minute(time: String) = time.substringBefore(':').toInt() * 60 + time.substringAfter(':').toInt()
    private fun window(start: String, end: String) = RecordingWindow(at(start), at(end))

    private fun once(date: String, from: String, to: String, zone: String = BERLIN) =
        ScheduleTiming(epochDay = day(date), startMinute = minute(from), endMinute = minute(to), timeZone = zone)

    private fun weekly(days: Int, from: String, to: String, zone: String = BERLIN) =
        ScheduleTiming(weekdays = days, startMinute = minute(from), endMinute = minute(to), timeZone = zone)

    @Test
    fun onceIsTheNextUntilItHasEnded() {
        val timing = once("2026-12-27", "20:00", "21:00")
        val window = window("2026-12-27T20:00+01:00", "2026-12-27T21:00+01:00")
        assertEquals(window, timing.nextWindow(at("2026-12-01T00:00Z")))
        assertEquals("while it runs", window, timing.nextWindow(at("2026-12-27T20:59:59+01:00")))
        assertNull(timing.nextWindow(window.endMillis))
    }

    @Test
    fun weeklyFindsTheNextOfItsDays() {
        // Monday, Wednesday and Sunday. 22 December 2026 is a Tuesday.
        val timing = weekly(0b1000101, "20:00", "21:00")
        var window = timing.nextWindow(at("2026-12-22T12:00+01:00"))!!
        val starts = List(4) { window.startMillis.also { window = timing.nextWindow(window.endMillis)!! } }
        assertEquals(
            listOf("2026-12-23", "2026-12-27", "2026-12-28", "2026-12-30").map { at("${it}T20:00+01:00") },
            starts
        )
    }

    @Test
    fun everyDayAloneIsFoundWithinAWeek() {
        val now = at("2026-12-22T20:30+01:00")
        for (weekday in 0..6) {
            val window = weekly(1 shl weekday, "20:00", "20:30").nextWindow(now)!!
            assertTrue(window.startMillis > now && window.startMillis - now < 7 * DAY)
            assertEquals(weekday, ScheduleTiming.weekday(Math.floorDiv(window.startMillis, DAY)))
        }
    }

    @Test
    fun aProgrammeCanGoOnPastMidnight() {
        // Tuesday to Wednesday
        val timing = weekly(0b10, "23:30", "01:00")
        val window = window("2026-12-22T23:30+01:00", "2026-12-23T01:00+01:00")
        assertEquals(window, timing.nextWindow(at("2026-12-22T10:00+01:00")))
        assertEquals("after midnight", window, timing.nextWindow(at("2026-12-23T00:30+01:00")))
        assertEquals(window.startMillis + 7 * DAY, timing.nextWindow(window.endMillis)!!.startMillis)
    }

    @Test
    fun midnightIsAStartAndAnEnd() {
        assertEquals(
            window("2026-12-22T23:00+01:00", "2026-12-23T00:00+01:00"),
            once("2026-12-22", "23:00", "00:00").nextWindow(0)
        )
        assertEquals(
            window("2026-12-23T00:00+01:00", "2026-12-23T00:30+01:00"),
            weekly(0b100, "00:00", "00:30").nextWindow(at("2026-12-22T23:59+01:00"))
        )
    }

    // In Berlin 2:00 to 3:00 is skipped on 28 March 2027, and comes twice on 31 October 2027.

    @Test
    fun theSameTimeOfDayBeforeAndAfterAClockChange() {
        val timing = weekly(ScheduleTiming.ALL_DAYS, "20:00", "21:00")
        val before = timing.nextWindow(at("2027-03-27T12:00+01:00"))!!
        assertEquals(at("2027-03-27T20:00+01:00"), before.startMillis)
        assertEquals(at("2027-03-28T20:00+02:00"), timing.nextWindow(before.endMillis)!!.startMillis)
    }

    @Test
    fun aSkippedStartMovesByTheSkippedHour() {
        assertEquals(
            window("2027-03-28T03:30+02:00", "2027-03-28T04:30+02:00"),
            once("2027-03-28", "02:30", "04:30").nextWindow(0)
        )
    }

    @Test
    fun aProgrammeInTheSkippedHourKeepsItsLength() {
        assertEquals(
            window("2027-03-28T03:15+02:00", "2027-03-28T03:45+02:00"),
            once("2027-03-28", "02:15", "02:45").nextWindow(0)
        )
        // It would end before it begins
        assertEquals(
            window("2027-03-28T03:45+02:00", "2027-03-28T04:15+02:00"),
            once("2027-03-28", "02:45", "03:15").nextWindow(0)
        )
    }

    @Test
    fun theHourThatComesTwiceIsRecordedTwice() {
        assertEquals(
            window("2027-10-31T02:15+02:00", "2027-10-31T02:45+01:00"),
            once("2027-10-31", "02:15", "02:45").nextWindow(0)
        )
        assertEquals(
            window("2027-10-31T01:00+02:00", "2027-10-31T04:00+01:00"),
            once("2027-10-31", "01:00", "04:00").nextWindow(0)
        )
    }

    @Test
    fun aClockChangeAtMidnight() {
        // In Beirut Sunday 28 March 2027 begins at 1:00
        assertEquals(
            window("2027-03-28T01:00+03:00", "2027-03-28T02:00+03:00"),
            weekly(0b1000000, "00:00", "02:00", "Asia/Beirut").nextWindow(at("2027-03-27T12:00+02:00"))
        )
    }

    @Test
    fun aJourneyDoesNotMoveTheProgramme() {
        val timing = weekly(0b1000000, "20:00", "21:00")
        val now = at("2026-12-22T12:00Z")
        val expected = window("2026-12-27T20:00+01:00", "2026-12-27T21:00+01:00")
        for (zone in listOf(BERLIN, "Pacific/Auckland", "America/Los_Angeles")) {
            TimeZone.setDefault(TimeZone.getTimeZone(zone))
            assertEquals(zone, expected, timing.nextWindow(now))
        }
    }

    @Test
    fun theDayIsTheOneOfItsOwnZone() {
        // Monday morning in Auckland is still Sunday in Berlin
        assertEquals(
            window("2026-12-28T07:00+13:00", "2026-12-28T08:00+13:00"),
            weekly(1, "07:00", "08:00", "Pacific/Auckland").nextWindow(at("2026-12-27T12:00+01:00"))
        )
    }

    @Test
    fun anUnknownZoneIsNotTakenForGmt() {
        TimeZone.setDefault(TimeZone.getTimeZone(BERLIN))
        assertEquals(
            at("2026-12-27T20:00+01:00"),
            once("2026-12-27", "20:00", "21:00", "Mars/Olympus").nextWindow(0)!!.startMillis
        )
    }

    @Test
    fun impossibleTimesNeverRun() {
        val valid = weekly(1, "20:00", "21:00")
        val invalid = listOf(
            valid.copy(endMinute = valid.startMinute), valid.copy(startMinute = -1), valid.copy(endMinute = 1440),
            valid.copy(weekdays = 128), valid.copy(weekdays = -1), valid.copy(epochDay = Long.MAX_VALUE)
        )
        assertTrue(valid.isValid)
        for (timing in invalid) {
            assertFalse("$timing", timing.isValid)
            assertNull("$timing", timing.nextWindow(0))
        }
    }

    private companion object {
        const val BERLIN = "Europe/Berlin"
        const val DAY = 24 * 60 * 60 * 1000L
    }
}
