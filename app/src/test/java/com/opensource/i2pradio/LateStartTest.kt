package com.opensource.i2pradio

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LateStartTest {
    private var music = false
    private var headphones = setOf<Int>()
    private fun begin() = LateStart({ music }, { headphones })

    @Test
    fun `nothing changed`() {
        headphones = setOf(8)
        val start = begin()
        assertFalse(start.otherMusicBegan() || start.headphonesGone())
    }

    @Test
    fun `music that began while waiting is not cut off`() {
        val start = begin()
        music = true
        assertTrue(start.otherMusicBegan())
    }

    @Test
    fun `the station replaces music that the user already heard`() {
        music = true
        assertFalse(begin().otherMusicBegan())
    }

    @Test
    fun `only headphones that are gone count`() {
        headphones = setOf(4)
        val start = begin()
        headphones = setOf(4, 8)
        assertFalse(start.headphonesGone())
        headphones = setOf(8)
        assertTrue(start.headphonesGone())
        assertFalse("There were none", LateStart({ false }, { emptySet() }).headphonesGone())
    }
}
