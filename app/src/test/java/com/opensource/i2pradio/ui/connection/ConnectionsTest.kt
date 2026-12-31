package com.opensource.i2pradio.ui.connection

import android.content.Context
import android.content.SharedPreferences
import com.opensource.i2pradio.alarm.AlarmScheduler
import com.opensource.i2pradio.auto.AndroidAutoComponentManager
import com.opensource.i2pradio.net.ForceFlags
import com.opensource.i2pradio.net.RuleGuard
import com.opensource.i2pradio.recording.RecordingScheduler
import com.opensource.i2pradio.tor.TorManager
import com.opensource.i2pradio.tor.TorManager.TorState
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.state.AppRule
import com.opensource.i2pradio.util.FirstLogos
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkObject
import io.mockk.unmockkAll
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/** A rule that needs Tor turns the integration on, and takes back only what it did itself. */
class ConnectionsTest {
    private val context = mockk<Context>(relaxed = true)
    private var flags = ForceFlags()
    private var torOn = false
    private var state = TorState.STOPPED

    @Before
    fun setUp() {
        mockkObject(PreferencesHelper, TorManager, FirstLogos, RuleGuard, AndroidAutoComponentManager, RecordingScheduler, AlarmScheduler)
        mockkConstructor(android.content.Intent::class)
        every { anyConstructed<android.content.Intent>().setAction(any()) } returns mockk()
        every { PreferencesHelper.getForceFlags(any()) } answers { flags }
        every { PreferencesHelper.setForceFlags(any(), any()) } answers { flags = secondArg() }
        every { PreferencesHelper.isEmbeddedTorEnabled(any()) } answers { torOn }
        every { PreferencesHelper.setEmbeddedTorEnabled(any(), any()) } answers { torOn = secondArg() }
        every { TorManager.state } answers { state }
        justRun { TorManager.initialize(any()) }
        justRun { FirstLogos.chosen(any()) }
        every { RuleGuard.rulesChanged() } returns mockk(relaxed = true)
        every { AndroidAutoComponentManager.applyStoredPreference(any()) } returns mockk(relaxed = true)
        every { RecordingScheduler.refresh(any()) } returns mockk(relaxed = true)
        every { AlarmScheduler.refresh(any()) } returns mockk(relaxed = true)

        val stored = mutableMapOf<String, Boolean>()
        val editor = mockk<SharedPreferences.Editor>()
        every { editor.putBoolean(any(), any()) } answers { stored[firstArg()] = secondArg(); editor }
        every { editor.remove(any()) } answers { stored.remove(firstArg<String>()); editor }
        justRun { editor.apply() }
        val preferences = mockk<SharedPreferences>()
        every { preferences.edit() } returns editor
        every { preferences.getBoolean(any(), any()) } answers { stored[firstArg()] ?: secondArg() }
        every { context.applicationContext } returns context
        every { context.getSharedPreferences(any(), any()) } returns preferences
    }

    @After
    fun tearDown() = unmockkAll()

    private fun leave(before: Boolean, now: TorState, meanwhile: () -> Unit = {}): Boolean {
        torOn = before
        state = TorState.STOPPED
        Connections.choose(context, AppRule.TOR)
        assertEquals(true, torOn)
        meanwhile()
        state = now
        Connections.choose(context, AppRule.NONE)
        return torOn
    }

    @Test
    fun `what the rule turned on goes with it`() {
        for (now in TorState.values()) {
            assertEquals("$now", now == TorState.CONNECTED || now == TorState.STARTING, leave(before = false, now = now))
        }
    }

    @Test
    fun `what the user starts under the rule stays`() {
        for (now in TorState.values()) {
            assertEquals("$now", true, leave(before = false, now = now) { Connections.chooseTor(context, on = true) })
            assertEquals("Stopped first, $now", true, leave(before = false, now = now) {
                Connections.chooseTor(context, on = false)
                Connections.chooseTor(context, on = true)
            })
        }
    }

    @Test
    fun `what the user stops under the rule stays off`() {
        for (now in TorState.values()) {
            assertEquals("$now", false, leave(before = false, now = now) { Connections.chooseTor(context, on = false) })
        }
    }

    @Test
    fun `what the user had turned on stays`() {
        for (now in TorState.values()) assertEquals("$now", true, leave(before = true, now = now))
    }

    @Test
    fun `from one tor rule to another`() {
        Connections.choose(context, AppRule.TOR)
        Connections.choose(context, AppRule.TOR_AND_I2P)
        assertEquals(true, torOn)
        Connections.choose(context, AppRule.PROXY)
        assertEquals(false, torOn)
    }
}
