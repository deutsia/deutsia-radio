package com.opensource.i2pradio.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class RecordingSizeTest {
    @Test
    fun `sizes have the digits 0 to 9`() {
        assertEquals("500 كيلوبايت", withUsualDigits("٥٠٠ كيلوبايت"))
        assertEquals("1.23 م.ب", withUsualDigits("١٫٢٣ م.ب"))
        assertEquals("500 kB", withUsualDigits("၅၀၀ kB"))
        assertEquals("1,2 Mo", withUsualDigits("1,2 Mo"))
    }
}
