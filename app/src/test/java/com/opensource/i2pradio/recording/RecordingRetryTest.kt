package com.opensource.i2pradio.recording

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class RecordingRetryTest {

    private var now = 0L
    private var settings = RetrySettings(enabled = true, windowMillis = 60_000, intervalMillis = 10_000)
    private val retry = RecordingRetry({ settings }, { now })

    private fun record(millis: Long = 20_000) {
        retry.connected()
        now += millis
        retry.received()
    }

    @Test
    fun `three attempts if nothing was ever recorded, whatever the settings`() {
        settings = settings.copy(enabled = false)
        assertEquals(listOf(1000L, 2000L, null), List(3) { retry.afterFailure() })
    }

    @Test
    fun `waits grow up to the user's interval`() {
        record()
        assertEquals(listOf(1000L, 2000L, 4000L, 8000L, 10_000L, 10_000L), List(6) { retry.afterFailure() })
    }

    @Test
    fun `gives up when the user's window is over`() {
        record()
        assertNotNull(retry.afterFailure())
        now += 59_500
        assertEquals("not beyond the window", 500L, retry.afterFailure())
        now += 500
        assertNull(retry.afterFailure())
    }

    @Test
    fun `does not reconnect if the user turned that off, also in between`() {
        record()
        assertNotNull(retry.afterFailure())
        settings = settings.copy(enabled = false)
        assertNull(retry.afterFailure())
    }

    @Test
    fun `a stream made of many requests gets over a few failures whatever the settings`() {
        settings = settings.copy(enabled = false)
        record()
        assertEquals(listOf(1000L, 2000L, 4000L, 8000L, null), List(5) { retry.afterFailure(segmented = true) })
        record()
        assertEquals("only in a row", 1000L, retry.afterFailure(segmented = true))
    }

    @Test
    fun `one missing segment is a gap, many are an outage`() {
        retry.refused()
        assertEquals("nothing recorded yet", true, retry.isRefusedForGood)
        record()
        repeat(4) { retry.refused() }
        assertEquals(false, retry.isRefusedForGood)
        retry.refused()
        assertEquals(true, retry.isRefusedForGood)
    }

    @Test
    fun `an outage is over when audio kept coming for a while`() {
        record()
        repeat(4) { retry.afterFailure() }
        now += 50_000
        record()
        assertEquals(1000L, retry.afterFailure())
        now += 59_000
        assertNotNull("a new window", retry.afterFailure())
    }

    @Test
    fun `a server that hangs up after a few bytes is not asked for ever`() {
        record()
        var attempts = 0
        while (retry.afterFailure()?.also { now += it } != null) {
            record(millis = 100)
            attempts++
        }
        assertEquals(9, attempts)
    }
}
