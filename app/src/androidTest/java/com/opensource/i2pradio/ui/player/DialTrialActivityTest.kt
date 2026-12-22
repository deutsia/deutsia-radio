package com.opensource.i2pradio.ui.player

import android.content.pm.ActivityInfo
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import com.opensource.i2pradio.ui.trial.DialTrialActivity
import org.junit.Assert.assertEquals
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
        rule.activityRule.scenario.onActivity {
            assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, it.requestedOrientation)
        }
    }
}
