package com.opensource.i2pradio.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Test

class EqualizerBandsParserTest {

    private fun assertLevels(saved: String?, vararg expected: Int) {
        assertArrayEquals(
            ShortArray(expected.size) { expected[it].toShort() },
            EqualizerManager.parseBandLevels(saved)
        )
    }

    @Test
    fun `reads five levels`() = assertLevels("300,-150,0,1500,-1500", 300, -150, 0, 1500, -1500)

    @Test
    fun `accepts spaces around values`() = assertLevels(" 300, -150 ,0,1 , 2", 300, -150, 0, 1, 2)

    @Test
    fun `a bad entry does not shift the bands after it`() {
        assertLevels("300,oops,100,200,400", 300, 0, 100, 200, 400)
        assertLevels("300,,100,200,400", 300, 0, 100, 200, 400)
        assertLevels("300,1.5,100,200,400", 300, 0, 100, 200, 400)
    }

    @Test
    fun `a value outside the short range is treated as bad`() =
        assertLevels("99999,1,2,3,-40000", 0, 1, 2, 3, 0)

    @Test
    fun `missing entries are flat`() {
        assertLevels("300,200", 300, 200, 0, 0, 0)
        assertLevels("", 0, 0, 0, 0, 0)
        assertLevels(null, 0, 0, 0, 0, 0)
    }

    @Test
    fun `extra entries are ignored`() = assertLevels("1,2,3,4,5,6,7", 1, 2, 3, 4, 5)
}
