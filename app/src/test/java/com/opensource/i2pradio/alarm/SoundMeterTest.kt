package com.opensource.i2pradio.alarm

import androidx.media3.common.C
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class SoundMeterTest {
    private val meter = SoundMeter { 42 }

    private fun hears(encoding: Int, fill: (ByteBuffer) -> Unit): Long? {
        val data = ByteBuffer.allocateDirect(1024).order(ByteOrder.nativeOrder())
        fill(data)
        data.clear()
        meter.flush(44_100, 2, encoding)
        meter.handleBuffer(data)
        assertEquals("the player still needs it", 1024, data.remaining())
        return meter.lastSound
    }

    @Test
    fun silence() = assertNull(hears(C.ENCODING_PCM_16BIT) {})

    @Test
    fun theNoiseOfAnEmptyLine() = assertNull(hears(C.ENCODING_PCM_16BIT) { for (i in 0 until 512) it.putShort(i * 2, (i % 7 - 3).toShort()) })

    @Test
    fun sound() = assertEquals(42L, hears(C.ENCODING_PCM_16BIT) { it.putShort(1000, -3000) })

    @Test
    fun otherKinds() {
        assertNull(hears(C.ENCODING_PCM_FLOAT) {})
        assertEquals(42L, hears(C.ENCODING_PCM_FLOAT) { it.putFloat(400, 0.1f) })
    }

    @Test
    fun theBeepIsLoudAndHasAPause() {
        val beep = beepSamples()
        assertTrue(beep.maxOrNull()!! > 20_000)
        assertTrue(beep.takeLast(beep.size / 3).all { it == 0.toShort() })
    }
}
