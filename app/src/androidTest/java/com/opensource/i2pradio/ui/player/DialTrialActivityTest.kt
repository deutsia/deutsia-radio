package com.opensource.i2pradio.ui.player

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import com.opensource.i2pradio.ui.trial.DialTrialActivity
import org.junit.Rule
import org.junit.Test

class DialTrialActivityTest {
    @get:Rule
    val rule = createAndroidComposeRule<DialTrialActivity>()

    @Test
    fun theCountsOutliveANewActivity() {
        rule.onNodeWithTag("dial").performTouchInput { click(center) }
        rule.waitForIdle()
        rule.activityRule.scenario.recreate()
        rule.onNodeWithTag("dial").assertContentDescriptionEquals("Play, Low Tide Radio, Will use Tor, station 2 of 38")
        rule.onNodeWithTag("menu").performClick()
        rule.onNodeWithText("Counted: 1 stops, 0 plays, 0 questions, 0 turns kept the station").assertExists()
    }

    @Test
    fun itTurnsWithThePhone() {
        rule.onNodeWithTag("dial").performTouchInput { click(center) }
        rule.waitForIdle()
        rule.activityRule.scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        rule.waitUntil(10_000) {
            var landscape = false
            rule.activityRule.scenario.onActivity { landscape = it.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE }
            landscape && rule.onAllNodesWithTag("dial").fetchSemanticsNodes(false).isNotEmpty()
        }
        rule.onNodeWithTag("dial").assertIsDisplayed().assertContentDescriptionEquals("Play, Low Tide Radio, Will use Tor, station 2 of 38")
        rule.onNodeWithTag("next").assertIsDisplayed()
    }
}
