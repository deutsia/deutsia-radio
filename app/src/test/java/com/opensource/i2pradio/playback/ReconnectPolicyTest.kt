package com.opensource.i2pradio.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReconnectPolicyTest {

    @Test
    fun `a stalled stream gets 30 seconds, through a proxy 90`() {
        assertEquals(30_000L, ReconnectPolicy.stallTimeoutMillis(false, 30, networkChanged = false))
        assertEquals(90_000L, ReconnectPolicy.stallTimeoutMillis(true, 60, networkChanged = false))
    }

    @Test
    fun `a stream is never cut off before the station's own connect timeout`() {
        assertEquals(300_000L, ReconnectPolicy.stallTimeoutMillis(true, 300, networkChanged = false))
        assertEquals(90_000L, ReconnectPolicy.stallTimeoutMillis(true, 5, networkChanged = false))
        assertEquals(45_000L, ReconnectPolicy.stallTimeoutMillis(false, 45, networkChanged = false))
    }

    @Test
    fun `a connection from before the network changed is given up sooner`() {
        assertEquals(5_000L, ReconnectPolicy.stallTimeoutMillis(false, 30, networkChanged = true))
        assertEquals(20_000L, ReconnectPolicy.stallTimeoutMillis(true, 300, networkChanged = true))
    }

    @Test
    fun `only a first attempt may load for as long as it takes`() {
        assertFalse(ReconnectPolicy.watchesForStall(hasPlayed = false, reconnecting = false))
        assertTrue(ReconnectPolicy.watchesForStall(hasPlayed = true, reconnecting = false))
        assertTrue(ReconnectPolicy.watchesForStall(hasPlayed = false, reconnecting = true))
    }

    @Test
    fun `a network revives only what was given up without one`() {
        assertTrue(ReconnectPolicy.revives(0L, otherAudio = false))
        assertTrue(ReconnectPolicy.revives(ReconnectPolicy.REVIVE_WITHIN_MILLIS, otherAudio = false))
        assertFalse(ReconnectPolicy.revives(null, otherAudio = false))
    }

    @Test
    fun `nothing starts by itself hours later or over another player`() {
        assertFalse(ReconnectPolicy.revives(ReconnectPolicy.REVIVE_WITHIN_MILLIS + 1, otherAudio = false))
        assertFalse(ReconnectPolicy.revives(1000L, otherAudio = true))
    }

    @Test
    fun `swiping the app away ends the service only if there is nothing to go on with`() {
        assertFalse(ReconnectPolicy.outlivesTask(recording = false, tryingToPlay = false, resumesAfterInterruption = false))
        assertTrue(ReconnectPolicy.outlivesTask(recording = true, tryingToPlay = false, resumesAfterInterruption = false))
        assertTrue(ReconnectPolicy.outlivesTask(recording = false, tryingToPlay = true, resumesAfterInterruption = false))
        assertTrue(ReconnectPolicy.outlivesTask(recording = false, tryingToPlay = false, resumesAfterInterruption = true))
    }
}
