package com.opensource.i2pradio.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtworkSlotTest {

    private val slot = ArtworkSlot<String, String>()

    @Test
    fun `a loaded logo is shown and not loaded again for the next song`() {
        val load = slot.request("a.png")!!
        assertNull(slot.artwork)
        assertTrue(slot.finish(load, "A"))
        assertNull(slot.request("a.png"))
        assertEquals("A", slot.artwork)
    }

    @Test
    fun `a new song does not start a slow load again`() {
        val load = slot.request("a.png")!!
        assertNull(slot.request("a.png"))
        assertTrue(slot.finish(load, "A"))
    }

    @Test
    fun `the late logo of the previous station is refused`() {
        val a = slot.request("a.png")!!
        val b = slot.request("b.png")!!
        assertFalse(slot.finish(a, "A"))
        assertNull(slot.artwork)
        assertTrue(slot.finish(b, "B"))
        assertFalse(slot.finish(a, "A"))
        assertEquals("B", slot.artwork)
    }

    @Test
    fun `the old logo is gone at once when the station changes`() {
        slot.finish(slot.request("a.png")!!, "A")
        assertNotNull(slot.request("b.png"))
        assertNull(slot.artwork)
        slot.finish(slot.request("a.png")!!, "A")
        assertNull(slot.request(null))
        assertNull(slot.artwork)
    }

    @Test
    fun `a logo that arrives after stop is refused`() {
        val load = slot.request("a.png")!!
        slot.clear()
        assertFalse(slot.finish(load, "A"))
        assertNull(slot.artwork)
    }

    @Test
    fun `a late logo is refused although the same station was started again`() {
        val first = slot.request("a.png")!!
        slot.clear()
        val second = slot.request("a.png")!!
        assertFalse(slot.finish(first, "A"))
        assertTrue(slot.finish(second, "A"))
    }

    @Test
    fun `a failed load is tried again later`() {
        assertFalse(slot.finish(slot.request("a.png")!!, null))
        assertNotNull(slot.request("a.png"))
    }
}
