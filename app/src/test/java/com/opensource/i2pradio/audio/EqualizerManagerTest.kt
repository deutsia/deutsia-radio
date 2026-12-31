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
import org.junit.Assert.assertEquals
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
        every { PreferencesHelper.getEqualizerPreset(any()) } returns 0
        every { PreferencesHelper.setEqualizerPreset(any(), any()) } returns Unit
        every { PreferencesHelper.setEqualizerBands(any(), any()) } returns Unit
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
    fun `reset does not fail when another app has the equalizer`() {
        every { PreferencesHelper.getEqualizerBands(any()) } returns "100,200,300,400,500"
        every { PreferencesHelper.setBassBoostStrength(any(), any()) } returns Unit
        every { PreferencesHelper.setVirtualizerStrength(any(), any()) } returns Unit
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.d(any(), any()) } returns 0
        assertTrue(manager.initialize(11))
        every { anyConstructed<Equalizer>().setBandLevel(any(), any()) } throws UnsupportedOperationException()

        manager.resetToFlat()

        assertArrayEquals(ShortArray(5), manager.getAllBandLevels())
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

    @Test
    fun `every band starts flat when nothing was saved`() {
        every { PreferencesHelper.getEqualizerBands(any()) } returns null

        assertTrue(manager.initialize(11))

        for (band in 0 until 5) verify(exactly = 1) { anyConstructed<Equalizer>().setBandLevel(band.toShort(), 0) }
    }

    /** An effect with the presets Normal and Rock, where Rock gives [rock]. */
    private fun withPresets(rock: List<Int>) {
        every { anyConstructed<Equalizer>().numberOfPresets } returns 2
        every { anyConstructed<Equalizer>().getPresetName(any()) } answers {
            if (firstArg<Short>().toInt() == 1) "Rock" else "Normal"
        }
        every { anyConstructed<Equalizer>().usePreset(any()) } returns Unit
        every { anyConstructed<Equalizer>().getBandLevel(any()) } answers { rock[firstArg<Short>().toInt()].toShort() }
    }

    @Test
    fun `saved preset is chosen again for a new audio session`() {
        withPresets(listOf(500, 300, -100, 300, 500))
        every { PreferencesHelper.getEqualizerBands(any()) } returns "500,300,-100,300,500"
        every { PreferencesHelper.getEqualizerPreset(any()) } returns 1

        assertTrue(manager.initialize(11))

        verify(exactly = 1) { anyConstructed<Equalizer>().usePreset(1) }
        // Writing a band would turn the preset into a custom curve
        verify(exactly = 0) { anyConstructed<Equalizer>().setBandLevel(any(), any()) }
        assertArrayEquals(shortArrayOf(500, 300, -100, 300, 500), manager.getAllBandLevels())
    }

    @Test
    fun `own curve wins over an old saved preset`() {
        withPresets(listOf(500, 300, -100, 300, 500))
        every { PreferencesHelper.getEqualizerBands(any()) } returns "500,300,700,300,500"
        every { PreferencesHelper.getEqualizerPreset(any()) } returns 1

        assertTrue(manager.initialize(11))

        verifyOrder {
            anyConstructed<Equalizer>().usePreset(1)
            anyConstructed<Equalizer>().setBandLevel(2, 700)
        }
        assertArrayEquals(shortArrayOf(500, 300, 700, 300, 500), manager.getAllBandLevels())
    }

    @Test
    fun `moving a band or resetting forgets the preset`() {
        every { PreferencesHelper.setBassBoostStrength(any(), any()) } returns Unit
        every { PreferencesHelper.setVirtualizerStrength(any(), any()) } returns Unit

        manager.setBandLevel(1, 200)
        verify(exactly = 1) { PreferencesHelper.setEqualizerPreset(any(), -1) }

        manager.resetToFlat()
        verify(exactly = 2) { PreferencesHelper.setEqualizerPreset(any(), -1) }
    }

    @Test
    fun `with more bands than sliders a moved slider sounds the same in the next session`() {
        val frequencies = listOf(30, 60, 120, 230, 500, 910, 1800, 3600, 7000, 14000)
        val levels = ShortArray(10)
        var preset = -1
        var bands: String? = "0,0,0,0,0"
        every { PreferencesHelper.getEqualizerPreset(any()) } answers { preset }
        every { PreferencesHelper.setEqualizerPreset(any(), any()) } answers { preset = secondArg() }
        every { PreferencesHelper.getEqualizerBands(any()) } answers { bands }
        every { PreferencesHelper.setEqualizerBands(any(), any()) } answers { bands = secondArg() }
        withPresets(List(10) { 0 })
        every { anyConstructed<Equalizer>().numberOfBands } returns 10
        every { anyConstructed<Equalizer>().getCenterFreq(any()) } answers { frequencies[firstArg<Short>().toInt()] * 1000 }
        every { anyConstructed<Equalizer>().usePreset(any()) } answers { levels.fill(400) }
        every { anyConstructed<Equalizer>().getBandLevel(any()) } answers { levels[firstArg<Short>().toInt()] }
        every { anyConstructed<Equalizer>().setBandLevel(any(), any()) } answers { levels[firstArg<Short>().toInt()] = secondArg() }

        assertTrue(manager.initialize(11))
        manager.usePreset(1)
        manager.setBandLevel(1, 200)
        val heard = levels.copyOf()
        levels.fill(700)
        assertTrue(manager.initialize(22))

        assertArrayEquals(shortArrayOf(0, 400, 0, 200, 0, 400, 0, 400, 0, 400), heard)
        assertArrayEquals(heard, levels)
    }

    @Test
    fun `bass and surround that are off show no strength`() {
        every { PreferencesHelper.getEqualizerBands(any()) } returns null
        every { anyConstructed<BassBoost>().roundedStrength } returns 800
        every { anyConstructed<Virtualizer>().roundedStrength } returns 800

        assertTrue(manager.initialize(11))

        assertEquals(0.toShort(), manager.getBassBoostStrength())
        assertEquals(0.toShort(), manager.getVirtualizerStrength())
    }
}
