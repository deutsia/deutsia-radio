package com.opensource.i2pradio.utils

import android.content.Context
import android.content.SharedPreferences
import com.opensource.i2pradio.ui.PreferencesHelper
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/** Every piece of a stream is counted, and each write of the settings writes the whole file. */
class ByteCounterTest {
    private val stored = mutableMapOf<String, Any>(PreferencesHelper.KEY_BANDWIDTH_USAGE_TOTAL to 100L)
    private var writes = 0
    private val context = mockk<Context>()

    @Before
    fun setUp() {
        mockkObject(LibraryLock)
        every { LibraryLock.isEncrypted(any()) } returns false
        val editor = mockk<SharedPreferences.Editor>()
        every { editor.putLong(any(), any()) } answers { stored[firstArg()] = secondArg<Long>(); editor }
        every { editor.apply() } answers { writes++ }
        val preferences = mockk<SharedPreferences>()
        every { preferences.all } answers { stored.toMap() }
        every { preferences.getLong(any(), any()) } answers { stored[firstArg()] as? Long ?: secondArg() }
        every { preferences.edit() } returns editor
        every { context.applicationContext } returns context
        every { context.getSharedPreferences(any(), any()) } returns preferences
    }

    @After
    fun tearDown() {
        HiddenSettings.store(context)
        unmockkAll()
    }

    @Test
    fun `a plain library does not write the settings for every piece`() {
        repeat(1000) { PreferencesHelper.addBandwidthUsage(context, 10) }
        assertEquals(0, writes)
        assertEquals(10_100L, PreferencesHelper.getTotalBandwidthUsage(context))
        assertEquals(10_000L, PreferencesHelper.getSessionBandwidthUsage(context))

        HiddenSettings.store(context)
        assertEquals(1, writes)
        assertEquals(10_100L to 10_000L, stored[PreferencesHelper.KEY_BANDWIDTH_USAGE_TOTAL] to stored[PreferencesHelper.KEY_BANDWIDTH_USAGE_SESSION])
        assertEquals(10_100L, PreferencesHelper.getTotalBandwidthUsage(context))
    }

    @Test
    fun `a new start of the counter keeps the total`() {
        PreferencesHelper.addBandwidthUsage(context, 50)
        PreferencesHelper.resetSessionBandwidthUsage(context)
        assertEquals(0L, PreferencesHelper.getSessionBandwidthUsage(context))
        assertEquals(150L, PreferencesHelper.getTotalBandwidthUsage(context))
    }
}
