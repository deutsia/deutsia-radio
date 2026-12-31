package com.opensource.i2pradio.alarm

import com.opensource.i2pradio.alarm.StationSound.CONNECTING
import com.opensource.i2pradio.alarm.StationSound.HEARD
import com.opensource.i2pradio.alarm.StationSound.MISSING
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RingSoundTest {

    private val ringAt = 1_000_000L
    private val sound = RingSound()

    private fun look(after: Long, station: StationSound, lasted: Long = 60_000, began: Long = -180_000, call: Boolean = false, avoids: Boolean = false) =
        sound.next(RingMoment(ringAt + after, ringAt, station, ringAt + after - lasted, ringAt + began, call, avoids))

    @Test
    fun nothingBeforeTheTime() {
        for (station in StationSound.values()) assertEquals(Sound.NOTHING, look(-1, station))
    }

    @Test
    fun aStationThatIsReadyIsTurnedUp() = assertEquals(Sound.STATION, look(0, HEARD, lasted = 100))

    @Test
    fun withoutAStationThePhoneSoundsAtOnce() = assertEquals(Sound.PHONE, look(0, MISSING, lasted = 0))

    @Test
    fun aStationThatHadItsTimeIsNotWaitedFor() = assertEquals(Sound.PHONE, look(0, CONNECTING))

    @Test
    fun aLateStartGetsTwentySecondsAndNoMore() {
        assertEquals(Sound.NOTHING, look(0, CONNECTING, began = 0))
        assertEquals(Sound.NOTHING, look(19_999, CONNECTING, began = 0))
        assertEquals(Sound.PHONE, look(20_000, CONNECTING, began = 0))
    }

    @Test
    fun aVeryLateStartGetsNone() = assertEquals(Sound.PHONE, look(60_000, CONNECTING, lasted = 0, began = 60_000))

    @Test
    fun aStationThatFailsWhileItIsWaitedFor() {
        look(0, CONNECTING, began = 0)
        assertEquals(Sound.PHONE, look(4_000, MISSING, lasted = 0, began = 0))
    }

    @Test
    fun theStationTakesOverWhenItHasProvenItself() {
        look(0, MISSING)
        assertEquals(Sound.PHONE, look(10_000, HEARD, lasted = 2_999))
        assertEquals(Sound.STATION, look(10_001, HEARD, lasted = 3_000))
    }

    @Test
    fun aGapIsFilled() {
        look(0, HEARD)
        assertEquals(Sound.STATION, look(30_000, CONNECTING, lasted = 7_999))
        assertEquals(Sound.PHONE, look(30_001, CONNECTING, lasted = 8_000))
    }

    @Test
    fun aStationThatIsCutIsReplacedAtOnce() {
        look(0, HEARD)
        assertEquals(Sound.PHONE, look(30_000, MISSING, lasted = 0))
    }

    @Test
    fun afterThreeLossesItStaysWithThePhone() {
        repeat(3) {
            assertEquals(Sound.STATION, look(it * 60_000L, HEARD))
            assertEquals(Sound.PHONE, look(it * 60_000L + 30_000, MISSING))
        }
        assertEquals(Sound.PHONE, look(300_000, HEARD))
    }

    @Test
    fun softlyDuringACall() {
        assertEquals(Sound.PHONE_QUIET, look(0, HEARD, call = true))
        assertEquals(Sound.PHONE_QUIET, look(10_000, MISSING, call = true))
        assertEquals("when it is over", Sound.STATION, look(20_000, HEARD))
        look(30_000, HEARD, call = true)
        assertEquals(Sound.PHONE, look(40_000, MISSING))
    }

    /** The user has fallen asleep with it, or the app has not ended it. */
    @Test
    fun anInternetCallKeepsItSoftOnlyForAMinute() {
        fun look(after: Long, station: StationSound, call: Boolean = true) =
            sound.next(RingMoment(ringAt + after, ringAt, station, ringAt, ringAt - 180_000, isInternetCall = call))
        assertEquals(Sound.PHONE_QUIET, look(0, HEARD))
        assertEquals(Sound.PHONE_QUIET, look(59_999, MISSING))
        assertEquals(Sound.PHONE, look(60_000, MISSING))
        assertEquals(Sound.STATION, look(70_000, HEARD))
        // One that begins while it rings has its minute, too.
        look(300_000, HEARD, call = false)
        assertEquals(Sound.PHONE_QUIET, look(301_000, HEARD))
        assertNotEquals(Sound.PHONE_QUIET, look(361_000, HEARD))
    }

    @Test
    fun aStationThatMayEndTheAppIsLeftAlone() = assertEquals(Sound.PHONE, look(0, HEARD, avoids = true))

    /** Every way through three moments, whatever happened before. */
    @Test
    fun neverSilentFromTwentySecondsOn() {
        val moments = sequence {
            for (station in StationSound.values()) for (lasted in listOf(0L, 5_000L, 60_000L)) for (began in listOf(-180_000L, 0L, 30_000L))
                for (call in listOf(false, true)) for (avoids in listOf(false, true)) {
                    yield { at: Long -> RingMoment(ringAt + at, ringAt, station, ringAt + at - lasted, ringAt + began, call, avoids) }
                }
        }.toList()
        for (first in moments) for (second in moments) for (third in moments) {
            val sound = RingSound()
            sound.next(first(-5_000))
            sound.next(second(1_000))
            assertNotEquals(Sound.NOTHING, sound.next(third(20_000)))
            assertNotEquals(Sound.NOTHING, sound.next(first(60_000)))
        }
    }

    @Test
    fun getsLouder() {
        val volume = RingVolume()
        volume.step(Sound.NOTHING, 0)
        assertEquals(0f, volume.station + volume.phone, 0f)
        volume.step(Sound.STATION, 10_000)
        assertEquals("heard at once", 0.2f, volume.station, 0.001f)
        for (now in 10_100L..25_000L step 100) volume.step(Sound.STATION, now)
        assertEquals(1f, volume.station, 0.001f)
        assertEquals(0f, volume.phone, 0f)
    }

    @Test
    fun oneFadesIntoTheOther() {
        val volume = RingVolume()
        for (now in 0L..20_000L step 100) volume.step(Sound.PHONE, now)
        for (now in 20_100L..21_000L step 100) volume.step(Sound.STATION, now)
        assertEquals(0.5f, volume.station, 0.01f)
        assertEquals(0.5f, volume.phone, 0.01f)
        for (now in 21_100L..22_100L step 100) volume.step(Sound.STATION, now)
        assertEquals(1f, volume.station, 0f)
        assertEquals(0f, volume.phone, 0f)
        for (now in 22_200L..25_000L step 100) volume.step(Sound.PHONE_QUIET, now)
        assertTrue(volume.phone == RingVolume.QUIET && volume.station == 0f)
    }
}
