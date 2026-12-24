package com.opensource.i2pradio.ui.shell

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShellFrameTest {
    private fun frame(width: Int, height: Int, fontScale: Float = 1f) = ShellFrame(width.dp, height.dp, fontScale)

    @Test
    fun aPhoneHasABarBelow() {
        for (frame in listOf(frame(360, 736), frame(320, 500), frame(480, 900), frame(500, 400))) {
            assertFalse("$frame", frame.rail || frame.low || frame.columns || frame.halves)
            assertNull("$frame", frame.pane)
            assertEquals(frame.width, frame.place)
        }
    }

    @Test
    fun aPhoneOnItsSideHasARailButNoPaneHoweverWideItIs() {
        for (width in listOf(568, 640, 800, 915, 1000)) {
            val frame = frame(width, 336)
            assertTrue("$frame", frame.rail && frame.low)
            assertNull("$frame", frame.pane)
        }
    }

    @Test
    fun theLimitsOfTheTablets() {
        fun of(width: Int): Pair<Boolean, Dp?> = frame(width, 1000).run { rail to pane }
        assertEquals(false to null, of(599))
        assertEquals(true to null, of(600))
        assertEquals(true to null, of(839))
        assertEquals(true to 360.dp, of(840))
        assertEquals(true to 360.dp, of(959))
        assertEquals(true to 412.dp, of(960))
        assertNull(frame(1280, 599).pane)
        assertFalse(frame(1280, 480).low)
    }

    @Test
    fun theListNeverGetsLessThanAPhone() {
        for (width in 600..1600) for (height in listOf(336, 700)) frame(width, height).run { assertTrue("$this", place >= 360.dp) }
        assertTrue(ShellFrame.LEAST_PLACE < 360.dp)
    }

    @Test
    fun largeWordsNeedMoreRoomForColumns() {
        assertTrue(frame(800, 1200).columns)
        assertFalse(frame(800, 1200, 2f).columns)
        assertTrue(frame(1280, 750).columns)
        assertFalse(frame(1280, 750, 1.5f).columns)
        // Small ones do not make a narrow place wide.
        assertFalse(frame(600, 1200, 0.85f).columns)
    }

    /** Without resources for a limit Android keeps the old screen when a window crosses it. */
    @Test
    fun everyLimitHasItsFolder() {
        val folders = File("src/main/res").walk().maxDepth(2).filter { it.name == "shell_division.xml" }.map { it.parentFile.name }.toSet()
        val limits = listOf("w560dp", "w600dp", "w840dp", "w960dp", "h480dp", "h600dp")
        assertEquals(limits.map { "values-$it" }.toSet() + "values", folders)
    }
}
