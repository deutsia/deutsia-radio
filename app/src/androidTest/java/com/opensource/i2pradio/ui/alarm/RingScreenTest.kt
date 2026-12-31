package com.opensource.i2pradio.ui.alarm

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.opensource.i2pradio.R
import com.opensource.i2pradio.alarm.AlarmRing
import com.opensource.i2pradio.alarm.AlarmTrouble
import com.opensource.i2pradio.alarm.Sound
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.ui.theme.Look
import com.opensource.i2pradio.ui.theme.RadioTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class RingScreenTest {
    @get:Rule
    val rule = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val at = System.currentTimeMillis()
    private val plays = AlarmRing(setOf(1), true, at, Sound.STATION, "Hvalur Late Night Radio", ProxyType.TOR, null, 7)
    private val failed = plays.copy(sound = Sound.PHONE, trouble = AlarmTrouble.TOR_MISSING)

    private class Case(val name: String, val ring: AlarmRing?, val dark: Boolean = false, val width: Int = 392, val height: Int = 800, val font: Float = 1f, val rtl: Boolean = false)

    @Test
    fun bothButtonsAreThereInEveryCase() {
        val cases = listOf(
            Case("plays", plays), Case("dark", plays, dark = true), Case("failed", failed), Case("failed-dark", failed, dark = true),
            Case("unknown", null), Case("small", failed, width = 320, height = 480), Case("large-text", failed, width = 360, height = 640, font = 2f),
            Case("landscape", plays, width = 800, height = 360), Case("rtl", plays, rtl = true)
        )
        var case by mutableStateOf(cases.first())
        var stopped = 0
        var snoozed = 0
        rule.setContent {
            // Smaller pixels, so that every size fits on the screen of the test.
            CompositionLocalProvider(
                LocalDensity provides Density(1.25f, case.font), LocalLayoutDirection provides if (case.rtl) LayoutDirection.Rtl else LayoutDirection.Ltr
            ) {
                RadioTheme(Look(), case.dark) {
                    Box(Modifier.requiredSize(case.width.dp, case.height.dp).testTag("screen")) { RingScreen(at, case.ring, { stopped++ }, { snoozed++ }) }
                }
            }
        }
        val folder = File(context.getExternalFilesDir(null), "ring").apply { mkdirs() }
        cases.forEachIndexed { index, it ->
            case = it
            rule.mainClock.advanceTimeBy(2_000)
            rule.waitForIdle()
            rule.onNodeWithTag("screen").captureToImage().asAndroidBitmap().let { shot ->
                File(folder, "${it.name}.png").outputStream().use { out -> shot.compress(Bitmap.CompressFormat.PNG, 100, out) }
            }
            rule.onNodeWithTag("snooze").assertIsDisplayed().performClick()
            rule.onNodeWithTag("stop").assertIsDisplayed().performClick()
            assertEquals(it.name, listOf(index + 1, index + 1), listOf(stopped, snoozed))
        }
        case = Case("failed", failed)
        rule.onNodeWithText(context.getString(R.string.alarm_tor_missing)).assertExists()
        rule.onNodeWithText(context.getString(R.string.alarm_sound_plays)).assertExists()
    }
}
