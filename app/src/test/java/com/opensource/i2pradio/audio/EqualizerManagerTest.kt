package com.opensource.i2pradio.audio

import android.content.Context
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.Virtualizer
import android.util.Log
import com.opensource.i2pradio.ui.PreferencesHelper
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import io.mockk.verifyOrder
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class EqualizerManagerTest {

    private val context = mockk<Context>(relaxed = true)
    private lateinit var manager: EqualizerManager

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.e(any(), any(), any()) } returns 0

        mockkObject(PreferencesHelper)
        every { PreferencesHelper.isEqualizerEnabled(any()) } returns true
        every { PreferencesHelper.getBassBoostStrength(any()) } returns 0
        every { PreferencesHelper.getVirtualizerStrength(any()) } returns 0

        mockkConstructor(Equalizer::class, BassBoost::class, Virtualizer::class)
        val frequencies = EqualizerManager.FIXED_BAND_FREQUENCIES
        every { anyConstructed<Equalizer>().numberOfBands } returns 5
        every { anyConstructed<Equalizer>().bandLevelRange } returns shortArrayOf(-1500, 1500)
        every { anyConstructed<Equalizer>().numberOfPresets } returns 0
        every { anyConstructed<Equalizer>().getCenterFreq(any()) } answers {
            frequencies[firstArg<Short>().toInt()] * 1000
        }
        every { anyConstructed<Equalizer>().setBandLevel(any(), any()) } returns Unit
        every { anyConstructed<Equalizer>().setEnabled(any()) } returns 0
        every { anyConstructed<Equalizer>().release() } returns Unit

        manager = EqualizerManager(context)
    }

    @After
    fun tearDown() = unmockkAll()

    @Test
    fun `saved curve is written for every audio session`() {
        every { PreferencesHelper.getEqualizerBands(any()) } returns "100,-200,300,-400,500"

        assertTrue(manager.initialize(11))
        assertTrue(manager.initialize(22))

        val saved = listOf(100, -200, 300, -400, 500)
        saved.forEachIndexed { band, level ->
            verify(exactly = 2) {
                anyConstructed<Equalizer>().setBandLevel(band.toShort(), level.toShort())
            }
        }
        assertArrayEquals(shortArrayOf(100, -200, 300, -400, 500), manager.getAllBandLevels())
    }

    @Test
    fun `curve is written before the effect is enabled`() {
        every { PreferencesHelper.getEqualizerBands(any()) } returns "100,200,300,400,500"

        assertTrue(manager.initialize(11))

        verifyOrder {
            anyConstructed<Equalizer>().setBandLevel(4, 500)
            anyConstructed<Equalizer>().setEnabled(true)
        }
    }

    @Test
    fun `levels outside the device range are limited`() {
        every { PreferencesHelper.getEqualizerBands(any()) } returns "3000,-3000,0,0,0"

        assertTrue(manager.initialize(11))

        verify { anyConstructed<Equalizer>().setBandLevel(0, 1500) }
        verify { anyConstructed<Equalizer>().setBandLevel(1, -1500) }
    }

    @Test
    fun `effect is released when setup fails`() {
        every { PreferencesHelper.getEqualizerBands(any()) } returns null
        every { anyConstructed<Equalizer>().setEnabled(any()) } throws IllegalStateException("no control")

        assertFalse(manager.initialize(11))

        assertFalse(manager.isInitialized())
        verify(exactly = 1) { anyConstructed<Equalizer>().release() }
    }
}
