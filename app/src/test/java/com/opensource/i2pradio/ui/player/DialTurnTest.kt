package com.opensource.i2pradio.ui.player

import com.opensource.i2pradio.ui.state.Way
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** The feel of the dial in numbers, in dp, on the 180 dp dial of a 360 dp wide phone. */
class DialTurnTest {
    private val sizes = DialSizes(radius = 90f, centre = 42f, dead = 16f, margin = 24f, slop = 8f)

    private fun at(degrees: Double, r: Double) =
        Pair((r * sin(degrees * PI / 180)).toFloat(), (-r * cos(degrees * PI / 180)).toFloat())

    /** Turns from [begin] by [by] degrees, clockwise from the top, in steps of three degrees. */
    private fun turn(stations: Int, by: Int, start: Int = 1, r: Double = 66.0, begin: Int = 200): DialTurn {
        val (x, y) = at(begin.toDouble(), r)
        return DialTurn(stations, start, sizes, x, y).apply { go(begin, begin + by, r) }
    }

    private fun DialTurn.go(from: Int, to: Int, r: Double = 66.0) {
        for (a in from..to step 3) at(a.toDouble(), r).let { moveTo(it.first, it.second) }
        at(to.toDouble(), r).let { moveTo(it.first, it.second) }
    }

    @Test
    fun `the first neighbour comes after two steps in either direction`() {
        for (stations in listOf(20, 38, 40, 41, 200)) {
            val step = DialScale.step(stations)
            val short = (minOf(step * 1.5f, 18f) + step * 0.4f).toInt()
            val enough = (minOf(step * 1.5f, 18f) + step * 0.6f).toInt() + 1
            assertEquals("$stations", 0, turn(stations, short).steps)
            assertEquals("$stations", 1, turn(stations, enough).steps)
            assertEquals("$stations", -1, turnBack(stations, enough).steps)
        }
    }

    private fun turnBack(stations: Int, by: Int): DialTurn {
        val (x, y) = at(200.0, 66.0)
        val turn = DialTurn(stations, 1, sizes, x, y)
        for (a in 0..by) at(200.0 - a, 66.0).let { turn.moveTo(it.first, it.second) }
        return turn
    }

    @Test
    fun `every station comes up once on the way`() {
        for (stations in listOf(5, 38, 200)) {
            val (x, y) = at(0.0, 66.0)
            val turn = DialTurn(stations, 0, sizes, x, y)
            val seen = mutableListOf(0)
            for (a in 0..720) {
                at(a.toDouble(), 66.0).let { turn.moveTo(it.first, it.second) }
                if (turn.steps != seen.last()) seen += turn.steps
            }
            assertEquals("$stations", seen.indices.toList(), seen)
        }
    }

    @Test
    fun `one round passes the whole short list and forty of a long one`() {
        // The rest at the start is lost, so a little more than one round is needed.
        assertEquals(38, turn(38, 360 + 14).steps)
        assertEquals(40, turn(200, 360 + 14).steps)
        assertEquals(5, turn(5, 360 + 14).steps)
    }

    @Test
    fun `the list goes round`() {
        val back = turnBack(38, 33)
        assertEquals(-2, back.steps)
        assertEquals(37, back.index)
        assertEquals(1, turn(38, 360 + 18).index)
    }

    @Test
    fun `turning back keeps the station and still is no tap`() {
        val turn = turn(38, 60)
        assertTrue(turn.steps > 0)
        for (a in 260 downTo 200) at(a.toDouble(), 66.0).let { turn.moveTo(it.first, it.second) }
        assertTrue(turn.turning)
        assertEquals(1, turn.index)
    }

    @Test
    fun `sliding off keeps the station and coming back goes on`() {
        val turn = turn(38, 60)
        val chosen = turn.index
        at(260.0, 116.0).let { turn.moveTo(it.first, it.second) }
        assertTrue(turn.off)
        assertEquals(1, turn.index)
        assertEquals(0f, turn.handle)
        at(260.0, 66.0).let { turn.moveTo(it.first, it.second) }
        assertEquals(chosen, turn.index)
    }

    @Test
    fun `a thumb a little outside the edge still turns`() {
        assertEquals(turn(38, 60).index, turn(38, 60, r = 110.0).index)
    }

    @Test
    fun `a shaky tap on the centre is a tap`() {
        val turn = DialTurn(38, 1, sizes, 20f, 5f)
        turn.moveTo(24f, 2f)
        turn.moveTo(18f, 9f)
        assertTrue(turn.downOnCentre)
        assertFalse(turn.moved)
        assertFalse(turn.turning)
    }

    @Test
    fun `movement near the middle neither turns nor taps`() {
        val turn = DialTurn(38, 1, sizes, 0f, -12f)
        turn.moveTo(12f, 0f)
        turn.moveTo(0f, 12f)
        turn.moveTo(-12f, 0f)
        assertTrue(turn.moved)
        assertFalse(turn.turning)
    }

    @Test
    fun `a stroke through the middle does not spin the dial`() {
        // Sampled finely and as one jump over the dead zone, which is what a slow phone reports.
        for (samples in listOf(1, 40)) {
            val turn = DialTurn(38, 1, sizes, 2f, -60f)
            for (i in 1..samples) turn.moveTo(2f, -60f + 120f * i / samples)
            assertEquals("$samples", 0, turn.steps)
        }
    }

    @Test
    fun `a drag that starts on the centre turns, but calmer than on the ring`() {
        val onCentre = turn(38, 90, r = 25.0)
        assertTrue(onCentre.downOnCentre)
        assertTrue(onCentre.steps in 1 until turn(38, 90).steps)
    }

    @Test
    fun `one station has nowhere to turn`() {
        assertFalse(turn(1, 300, start = 0).turning)
        assertFalse(turn(0, 300, start = 0).turning)
    }

    @Test
    fun `the handle stays near the chosen tick`() {
        val (x, y) = at(0.0, 66.0)
        val turn = DialTurn(5, 0, sizes, x, y)
        for (a in 0..300) {
            at(a.toDouble(), 66.0).let { turn.moveTo(it.first, it.second) }
            assertEquals(turn.steps * 72f, turn.handle, 72 * 0.18f)
        }
    }

    @Test
    fun `only the ticks between are lit`() {
        val lit = (0 until 38).filter { passed(360f * it / 38, 360f / 38, 360f / 38 * 7) }
        assertEquals((2..8).toList(), lit)
        val back = (0 until 38).filter { passed(360f * it / 38, 360f / 38, -360f / 38 * 3) }
        assertEquals(listOf(0, 36, 37), back)
        assertTrue((0 until 38).none { passed(360f * it / 38, 0f, 0f) })
    }

    @Test
    fun `letting go never drops to a less protected route by itself`() {
        val rank = mapOf(Way.TOR to 2, Way.I2P to 2, Way.BLOCKED to 2, Way.NEEDS_I2P to 2, Way.PROXY to 1, Way.DIRECT to 0)
        for (playing in Way.entries) for (chosen in Way.entries) {
            val expected = if (rank.getValue(chosen) < rank.getValue(playing)) DialRelease.ASK else DialRelease.PLAY
            assertEquals("$playing to $chosen", expected, releaseOf(false, playing, chosen))
            assertEquals(DialRelease.KEEP, releaseOf(true, playing, chosen))
        }
    }
}
