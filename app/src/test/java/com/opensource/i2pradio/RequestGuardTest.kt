package com.opensource.i2pradio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RequestGuardTest {

    private val guard = RequestGuard()
    private var playing: String? = null

    private fun finish(id: Int, station: String) {
        if (guard.finish(id)) playing = station
    }

    @Test
    fun `a request that nothing replaced takes effect once`() {
        val a = guard.begin()
        assertTrue(guard.inFlight)
        finish(a, "A")
        assertEquals("A", playing)
        assertFalse(guard.inFlight)
    }

    @Test
    fun `stop while resolving starts nothing`() {
        val a = guard.begin()
        guard.cancel()
        assertFalse(guard.inFlight)
        finish(a, "A")
        assertEquals(null, playing)
    }

    @Test
    fun `slow A then fast B plays B and stays there`() {
        val a = guard.begin()
        val b = guard.begin()
        finish(b, "B")
        finish(a, "A")
        assertEquals("B", playing)
    }

    @Test
    fun `a late A does not end the wait for B`() {
        val a = guard.begin()
        val b = guard.begin()
        finish(a, "A")
        assertEquals(null, playing)
        assertTrue(guard.inFlight)
        finish(b, "B")
        assertEquals("B", playing)
    }

    @Test
    fun `B then A again plays the second request for A`() {
        val first = guard.begin()
        val b = guard.begin()
        val second = guard.begin()
        finish(first, "A, first request")
        finish(b, "B")
        finish(second, "A")
        assertEquals("A", playing)
    }

    @Test
    fun `play after stop is not affected by the stop`() {
        val a = guard.begin()
        guard.cancel()
        val b = guard.begin()
        finish(a, "A")
        finish(b, "B")
        assertEquals("B", playing)
    }

    @Test
    fun `a snapshot goes stale with every play and stop`() {
        val before = guard.snapshot()
        assertTrue(guard.isUnchangedSince(before))
        val id = guard.begin()
        assertFalse(guard.isUnchangedSince(before))
        val during = guard.snapshot()
        guard.finish(id)
        assertTrue(guard.isUnchangedSince(during))
        guard.cancel()
        assertFalse(guard.isUnchangedSince(during))
    }
}
