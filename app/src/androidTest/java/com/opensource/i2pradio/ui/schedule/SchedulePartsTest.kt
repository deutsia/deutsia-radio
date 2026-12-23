package com.opensource.i2pradio.ui.schedule

import android.accessibilityservice.AccessibilityService
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.data.ScheduledRecording
import com.opensource.i2pradio.recording.RunPhase
import com.opensource.i2pradio.recording.RunStatus
import com.opensource.i2pradio.recording.ScheduleItem
import com.opensource.i2pradio.recording.ScheduleNeed
import com.opensource.i2pradio.recording.ScheduleState
import com.opensource.i2pradio.recording.ScheduleTiming
import com.opensource.i2pradio.ui.theme.Look
import com.opensource.i2pradio.ui.theme.RadioTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class SchedulePartsTest {
    @get:Rule
    val rule = createComposeRule()
    private val test = InstrumentationRegistry.getInstrumentation()

    /** As the app says it in its own language, which the test follows. */
    private fun text(id: Int) = test.targetContext.getString(id)

    @Test
    fun theNextQuestionIsSeenAfterOneWasClosed() {
        var asks by mutableStateOf(listOf(ScheduleNeed.EXACT_ALARMS, ScheduleNeed.NOTIFICATIONS))
        var touched = 0
        rule.setContent {
            RadioTheme(Look()) {
                Box(Modifier.fillMaxSize().testTag("behind").clickable { touched++ })
                ScheduleQuestion(asks.firstOrNull(), { asks = asks.drop(1) }) {}
            }
        }
        rule.onNodeWithText(text(R.string.sch_allow_alarms)).assertIsDisplayed()
        test.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        rule.waitUntil(5_000) { asks.size == 1 }
        rule.onNodeWithText(text(R.string.sch_allow_notifications)).assertIsDisplayed()
        rule.onNodeWithText(text(R.string.sch_not_now)).assertIsDisplayed()
        test.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        rule.waitUntil(5_000) { asks.isEmpty() }
        rule.onNodeWithTag("behind").performClick()
        rule.runOnIdle { assertEquals(1, touched) }
    }

    @Test
    fun onlyWhatIsRecordedGoesThroughTor() {
        val schedule = ScheduledRecording(7, 1, "Pier nine", ScheduleTiming(0b1111111, 0, 0, 60, "UTC"), true)
        val ways = mutableMapOf<Pair<RunPhase, ProxyType>, String>()
        rule.setContent {
            RadioTheme(Look()) {
                for (phase in RunPhase.entries) for (network in ProxyType.entries)
                    ways[phase to network] = told(ScheduleItem(schedule, "Pier nine", ScheduleState.RECORDING, status = RunStatus(phase, network))).text.substringAfter('\n', "")
            }
        }
        rule.waitForIdle()
        for (phase in listOf(RunPhase.CONNECTING, RunPhase.WAITING_FOR_STATION)) {
            assertEquals(text(R.string.player_will_tor), ways[phase to ProxyType.TOR])
            assertEquals(text(R.string.player_will_i2p), ways[phase to ProxyType.I2P])
            assertEquals(text(R.string.player_will_proxy), ways[phase to ProxyType.CUSTOM])
            assertEquals(text(R.string.route_direct), ways[phase to ProxyType.NONE])
        }
        assertEquals(text(R.string.sheet_through_tor), ways[RunPhase.RECORDING to ProxyType.TOR])
        assertEquals(text(R.string.sheet_through_i2p), ways[RunPhase.RECORDING to ProxyType.I2P])
        assertEquals(text(R.string.sheet_through_proxy), ways[RunPhase.RECORDING to ProxyType.CUSTOM])
        assertEquals("", ways[RunPhase.WAITING_FOR_ROUTE to ProxyType.TOR])
    }
}
