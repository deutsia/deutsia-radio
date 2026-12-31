package com.opensource.i2pradio.recording

import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.data.ScheduledRecording
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.fail
import org.junit.Test

class ScheduleSnapshotTest {

    private val station = RadioStation(
        id = 7, name = "Radio \"Ü\"", streamUrl = "http://radio.example/live", useProxy = true, proxyType = "CUSTOM",
        proxyHost = "proxy.example", proxyPort = 1080, customProxyProtocol = "SOCKS5", proxyUsername = "user",
        proxyPassword = "encrypted", proxyAuthType = "DIGEST", proxyConnectionTimeout = 77, hlsHint = true, codecHint = "AAC"
    )
    private val schedule = ScheduledRecording(
        id = 3, stationId = 7, stationName = "Radio",
        timing = ScheduleTiming(weekdays = 5, startMinute = 60, endMinute = 90, timeZone = "Europe/Berlin")
    )

    private fun snapshot(station: RadioStation = this.station) = ScheduleSnapshot.of(schedule, station, "geheim")

    @Test
    fun everythingIsKept() {
        val once = snapshot().copy(timing = ScheduleTiming(epochDay = 20814, startMinute = 1, endMinute = 0, timeZone = "UTC"))
        for (snapshot in listOf(snapshot(), once)) {
            assertEquals(snapshot, ScheduleSnapshot.fromJson(snapshot.toJson()))
        }
        assertEquals("geheim", snapshot().station.proxy.password)
        assertEquals(77, snapshot().station.proxy.connectionTimeoutSeconds)
    }

    /** With an encrypted library this lies beside it. */
    @Test
    fun withoutANameOnlyTheWayIsLeft() {
        val nameless = snapshot().nameless()
        assertEquals(nameless, ScheduleSnapshot.fromJson(nameless.toJson()))
        assertFalse(nameless.toJson().contains("Ü"))
        assertEquals(0L, nameless.stationId)
        assertEquals(snapshot().station, nameless.station)
        assertEquals(snapshot().timing, nameless.timing)
    }

    /** The form gives the day on which it was set, and the start of one for every week does not need it. */
    @Test
    fun theDayOnWhichAWeeklyOneWasSetIsNotNamed() {
        val weekly = snapshot().copy(timing = snapshot().timing.copy(epochDay = 20816))
        assertEquals(0L, weekly.nameless().timing.epochDay)
        assertEquals(weekly.timing.nextWindow(5_000_000_000), weekly.nameless().timing.nextWindow(5_000_000_000))
        val once = weekly.copy(timing = weekly.timing.copy(weekdays = 0))
        assertEquals(once.timing, once.nameless().timing)
    }

    @Test
    fun onlyWhatHasNothingToDoOrToTellIsOver() {
        val once = ScheduleTiming(epochDay = 100, startMinute = 60, endMinute = 90, timeZone = "UTC")
        val window = once.nextWindow(0)!!
        val after = window.endMillis + 1
        fun isOver(history: ScheduleHistory?, timing: ScheduleTiming = once, isRunning: Boolean = false, now: Long = after) =
            ScheduleRepository.isOver(timing, history, isRunning, now)
        assertEquals(true, isOver(ScheduleHistory(null, 0, ScheduleRun(window, RunState.SAVED))))
        assertEquals(true, isOver(ScheduleHistory(window, 0, ScheduleRun(window, RunState.PARTLY))))
        assertEquals("never planned", true, isOver(null))
        assertFalse("missed, and nobody was told", isOver(ScheduleHistory(window, 0)))
        assertFalse("cut off", isOver(ScheduleHistory(window, 0, ScheduleRun(window))))
        assertFalse(isOver(ScheduleHistory(window, 0, ScheduleRun(window, RunState.SAVED)), isRunning = true))
        assertFalse(isOver(null, now = window.startMillis))
        assertEquals("stopped early", true, isOver(ScheduleHistory(null, 0, ScheduleRun(window, RunState.PARTLY, RunReason.STOPPED)), now = window.startMillis + 1))
        assertFalse("goes on with the new times", isOver(ScheduleHistory(null, 0, ScheduleRun(window, RunState.PARTLY, RunReason.CHANGED)), now = window.startMillis + 1))
        assertFalse(isOver(null, once.copy(weekdays = 1)))
    }

    /** A playlist on it can lead to an ordinary host, which must be reached through Tor too. */
    @Test
    fun aHiddenServiceStaysInItsNetwork() {
        val onion = station.copy(streamUrl = "http://abc.onion/list.pls", proxyType = "NONE")
        assertEquals(ProxyType.TOR, snapshot(onion).toSource().station.type)
    }

    @Test
    fun aProxyThatIsSwitchedOffIsNotUsed() {
        assertEquals("", snapshot(station.copy(useProxy = false)).station.proxy.host)
    }

    @Test
    fun aMissingOrUnknownValueIsAnError() {
        val json = snapshot().toJson()
        val broken = JSONObject(json).keys().asSequence().toList().map { key -> JSONObject(json).apply { remove(key) }.toString() } +
            JSONObject(json).put("proxyType", "VPN").toString() + "" + "{"
        for (text in broken) {
            try {
                ScheduleSnapshot.fromJson(text)
            } catch (expected: Exception) {
                continue
            }
            fail("Accepted: $text")
        }
    }

    @Test
    fun itsTextShowsNoSecrets() {
        val text = "${snapshot()} ${snapshot().toSource()}"
        for (secret in listOf("example", "geheim", "user", "Radio \"")) assertFalse(secret, text.contains(secret))
    }
}
