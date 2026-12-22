package com.opensource.i2pradio.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QueueNavigatorTest {

    private val navigator = QueueNavigator()

    private fun startedIn(vararg queue: Long, current: Long) = navigator.remember(queue.toList(), current)
    private fun next(vararg queue: Long, current: Long) = navigator.next(queue.toList(), current, 1)
    private fun previous(vararg queue: Long, current: Long) = navigator.next(queue.toList(), current, -1)

    @Test
    fun `next and previous follow the list`() {
        assertEquals(3L, next(1, 2, 3, 4, current = 2))
        assertEquals(1L, previous(1, 2, 3, 4, current = 2))
    }

    @Test
    fun `both ends wrap around`() {
        assertEquals(1L, next(1, 2, 3, current = 3))
        assertEquals(3L, previous(1, 2, 3, current = 1))
    }

    @Test
    fun `a changed order counts at once`() {
        startedIn(1, 2, 3, 4, current = 2)
        assertEquals(1L, next(4, 2, 1, 3, current = 2))
    }

    @Test
    fun `a station removed in the middle keeps its place`() {
        startedIn(1, 2, 3, 4, current = 2)
        assertEquals(3L, next(1, 3, 4, current = 2))
        assertEquals(1L, previous(1, 3, 4, current = 2))
    }

    @Test
    fun `a station removed at an end wraps around`() {
        startedIn(1, 2, 3, current = 3)
        assertEquals(1L, next(1, 2, current = 3))
        assertEquals(2L, previous(1, 2, current = 3))
    }

    @Test
    fun `removed neighbours are passed over`() {
        startedIn(1, 2, 3, 4, 5, current = 3)
        assertEquals(5L, next(1, 5, current = 3))
        assertEquals(1L, previous(1, 5, current = 3))
        assertEquals(1L, next(1, current = 3))
    }

    @Test
    fun `starting the removed station again does not lose its place`() {
        startedIn(1, 2, 3, 4, current = 3)
        startedIn(1, 2, 4, current = 3)
        assertEquals(4L, next(1, 2, 4, current = 3))
        assertEquals(2L, previous(1, 2, 4, current = 3))
    }

    @Test
    fun `the place of an earlier station is not used for another one`() {
        startedIn(1, 2, 3, 4, current = 2)
        startedIn(1, 3, 4, current = 3)
        assertEquals(1L, previous(1, 4, current = 3))
    }

    @Test
    fun `one station left`() {
        assertNull(next(1, current = 1))
        assertNull(previous(1, current = 1))
        startedIn(1, 2, current = 2)
        assertEquals(1L, next(1, current = 2))
        assertEquals(1L, previous(1, current = 2))
    }

    @Test
    fun `an empty library leads nowhere`() {
        assertNull(next(current = 1))
        startedIn(1, 2, current = 1)
        assertNull(next(current = 1))
        assertNull(previous(current = 1))
    }

    @Test
    fun `a station that was never in the list starts at an end`() {
        assertEquals(1L, next(1, 2, 3, current = 9))
        assertEquals(3L, previous(1, 2, 3, current = 9))
    }

    @Test
    fun `only new stations are left`() {
        startedIn(1, 2, current = 1)
        assertEquals(7L, next(7, 8, current = 1))
        assertEquals(8L, previous(7, 8, current = 1))
        assertEquals(7L, next(1, 7, 8, current = 1))
    }
}
