package com.opensource.i2pradio.ui.alarm

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.test.platform.app.InstrumentationRegistry
import com.opensource.i2pradio.R
import com.opensource.i2pradio.alarm.AlarmRing
import com.opensource.i2pradio.alarm.AlarmTrouble
import com.opensource.i2pradio.alarm.Sound
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.ui.theme.Look
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.ui.theme.Scheme
import java.io.File
import java.util.Calendar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class RingScreenTest {
    @get:Rule
    val rule = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    /** Monday 28 December, 22:28 or 10:28 PM */
    private val at = Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 28, 22, 28, 0) }.timeInMillis
    private val plays = AlarmRing(
        setOf(1), true, at, Sound.STATION, "Hvalur Late Night Radio", ProxyType.TOR, null, "7", "Ambient", "Warm Concrete", "Sella Marin"
    )
    private val failed = AlarmRing(setOf(1), true, at, Sound.PHONE, "Hvalur Late Night Radio", ProxyType.TOR, AlarmTrouble.TOR_MISSING, "7")
    private val normal = plays.copy(stationName = "MANGORADIO", network = ProxyType.NONE, plateId = "12", genre = "Music")
    private val hidden = AlarmRing(setOf(1), true, at, Sound.STATION)
    private val connecting = AlarmRing(setOf(1), true, at, Sound.NOTHING, "Hvalur Late Night Radio", ProxyType.I2P, null, "7")

    private class Case(
        val name: String, val ring: AlarmRing?, val dark: Boolean = false, val width: Int = 392, val height: Int = 800, val font: Float = 1f,
        val rtl: Boolean = false, val hours24: Boolean = true, val look: Look = Look(),
        /** Tags that must be seen, and those that must not. */
        val shows: List<String> = emptyList(), val lacks: List<String> = emptyList()
    )

    private val names = listOf("name", "way", "about", "song", "artist", "reason", "phone")
    private val all = listOf("name", "way", "about", "song", "artist")
    private val wrong = listOf("name", "reason", "phone")
    private val cases = listOf(
        Case("plays", normal, shows = all, lacks = listOf("reason", "phone")),
        Case("plays-dark", normal, dark = true, shows = all),
        Case("tor", plays, shows = all),
        Case("i2p", plays.copy(network = ProxyType.I2P), shows = all),
        Case("proxy", plays.copy(network = ProxyType.CUSTOM, genre = null, artist = null), shows = listOf("name", "way", "song"), lacks = listOf("about", "artist")),
        Case("no-song", plays.copy(song = null, artist = null), shows = listOf("name", "way", "about"), lacks = listOf("song", "artist")),
        Case("long-words", plays.copy(stationName = "The Very Long Name of a Station ".repeat(4), song = "A song without an end ".repeat(8), artist = "Somebody ".repeat(20), genre = "Everything ".repeat(9)), shows = all),
        Case("failed", failed, shows = wrong, lacks = all - "name"),
        Case("failed-dark", failed, dark = true, shows = wrong),
        Case("deleted", AlarmRing(setOf(1), true, at, Sound.PHONE, trouble = AlarmTrouble.STATION_GONE), shows = listOf("reason", "phone"), lacks = listOf("name")),
        Case("no-station", AlarmRing(setOf(1), true, at, Sound.PHONE, trouble = AlarmTrouble.NO_STATION), shows = listOf("phone"), lacks = names - "phone"),
        Case("unknown", null, lacks = names),
        Case("hidden", hidden, lacks = names),
        Case("hidden-dark", hidden, dark = true, lacks = names),
        Case("hidden-phone", hidden.copy(sound = Sound.PHONE), shows = listOf("phone"), lacks = names - "phone"),
        Case("connecting", connecting, shows = listOf("name", "way", "about"), lacks = listOf("song", "reason", "phone")),
        Case("connecting-phone", connecting.copy(sound = Sound.PHONE), shows = listOf("name", "way", "about", "phone"), lacks = listOf("reason")),
        Case("12-hours", plays, hours24 = false, shows = all),
        Case("12-hours-failed", failed, hours24 = false, shows = wrong),
        Case("360x640", plays, width = 360, height = 640, shows = listOf("name", "way")),
        Case("small", plays, width = 320, height = 480, hours24 = false, shows = listOf("name", "way"), lacks = listOf("song")),
        Case("small-failed", failed, width = 320, height = 480, shows = wrong),
        Case("small-hidden", hidden, width = 320, height = 480, lacks = names),
        Case("small-large-text", plays, width = 320, height = 480, font = 2f, hours24 = false),
        Case("small-large-text-failed", failed, width = 320, height = 480, font = 2f, shows = listOf("reason")),
        Case("large-text", plays, font = 2f, hours24 = false, shows = listOf("name", "way")),
        Case("large-text-failed", failed, font = 2f, shows = wrong),
        Case("landscape", plays, width = 800, height = 360, hours24 = false, shows = listOf("name", "way")),
        Case("landscape-failed", failed, width = 800, height = 360, shows = listOf("name", "reason")),
        Case("landscape-hidden", hidden, width = 800, height = 360, lacks = names),
        Case("landscape-small", plays, width = 480, height = 320, shows = listOf("name", "way")),
        Case("landscape-large-text", failed, width = 640, height = 360, font = 2f, shows = listOf("reason")),
        Case("tablet", plays, width = 800, height = 1280, shows = all),
        Case("tablet-failed", failed, width = 800, height = 1280, shows = wrong),
        Case("tablet-landscape", plays, width = 1280, height = 800, shows = all),
        Case("rtl", plays.copy(song = "What Now?"), rtl = true, shows = all),
        Case("rtl-failed", failed, rtl = true, shows = wrong),
        Case("rtl-landscape", plays, rtl = true, width = 800, height = 360, shows = listOf("name", "way")),
        Case("peach", plays, look = Look(Scheme.PEACH), shows = all),
        Case("green-dark", plays, dark = true, look = Look(Scheme.GREEN), shows = all)
    )

    private fun shell(command: String) = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
        .let { android.os.ParcelFileDescriptor.AutoCloseInputStream(it) }.readBytes().decodeToString().trim()

    @Test
    fun bothButtonsAreThereInEveryCase() {
        val before = shell("settings get system time_12_24")
        shell("settings put system time_12_24 24")
        var case by mutableStateOf(cases.first())
        var stopped = 0
        var snoozed = 0
        rule.setContent {
            // Smaller pixels, so that every size fits on the screen of the test.
            CompositionLocalProvider(
                LocalDensity provides Density(if (maxOf(case.width, case.height) > 1000) 0.75f else 1.25f, case.font),
                LocalLayoutDirection provides if (case.rtl) LayoutDirection.Rtl else LayoutDirection.Ltr
            ) {
                key(case.name) {
                    RadioTheme(case.look, case.dark) {
                        Box(Modifier.requiredSize(case.width.dp, case.height.dp).testTag("screen")) { RingScreen(at, case.ring, { stopped++ }, { snoozed++ }) }
                    }
                }
            }
        }
        val folder = File(context.getExternalFilesDir(null), "ring").apply { deleteRecursively(); mkdirs() }
        try {
            cases.forEachIndexed { index, it ->
                shell("settings put system time_12_24 ${if (it.hours24) 24 else 12}")
                case = it
                rule.mainClock.advanceTimeBy(2_000)
                rule.waitForIdle()
                rule.onNodeWithTag("screen").captureToImage().asAndroidBitmap().let { shot ->
                    File(folder, "${it.name}.png").outputStream().use { out -> shot.compress(Bitmap.CompressFormat.PNG, 100, out) }
                }
                // Not only a part of them: nothing here scrolls
                val radio = rule.onNodeWithTag("radio").fetchSemanticsNode().boundsInRoot
                for (tag in listOf("time", "date", "snooze", "stop") + it.shows) {
                    val node = rule.onNodeWithTag(tag, useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode()
                    val box = Rect(node.positionInRoot, node.size.toSize())
                    assertTrue("${it.name}: $tag $box in $radio", radio.contains(box.topLeft) && box.right <= radio.right && box.bottom <= radio.bottom)
                }
                for (tag in it.lacks) rule.onNodeWithTag(tag, useUnmergedTree = true).assertIsNotDisplayed()
                assertTrue("${it.name}: the buttons are apart", rule.onNodeWithTag("snooze").fetchSemanticsNode().boundsInRoot.bottom <= rule.onNodeWithTag("stop").fetchSemanticsNode().boundsInRoot.top)
                val time = layout("time")
                assertEquals("${it.name}: one line", 1, time.lineCount)
                assertFalse("${it.name}: the time is cut", time.hasVisualOverflow)
                assertTrue(time.layoutInput.text.text.contains(if (it.hours24) "22:28" else "10:28 PM"))
                assertFalse("${it.name}: the date is cut", layout("date").hasVisualOverflow)
                rule.onNodeWithTag("snooze").performClick()
                rule.onNodeWithTag("stop").performClick()
                assertEquals(it.name, listOf(index + 1, index + 1), listOf(stopped, snoozed))
            }
        } finally {
            if (before == "null") shell("settings delete system time_12_24") else shell("settings put system time_12_24 $before")
        }
        case = cases.first { it.name == "failed" }
        rule.onNodeWithText(context.getString(R.string.alarm_tor_missing)).assertIsDisplayed()
        rule.onNodeWithText(context.getString(R.string.alarm_your_sound)).assertIsDisplayed()
    }

    private fun layout(tag: String): TextLayoutResult = mutableListOf<TextLayoutResult>().also {
        rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(it)
    }.single()

    /** The circle comes up from below once, and does not begin again when the station changes something. */
    @Test
    fun theCircleRisesOnce() {
        val scale = shell("settings get global animator_duration_scale")
        try {
            shell("settings put global animator_duration_scale 1")
            var ring by mutableStateOf(plays)
            var isThere by mutableStateOf(true)
            rule.mainClock.autoAdvance = false
            rule.setContent { if (isThere) RadioTheme(Look(), false) { RingScreen(at, ring, {}, {}) } }
            fun top() = rule.onNodeWithTag("time", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.top
            rule.mainClock.advanceTimeByFrame()
            val first = top()
            rule.mainClock.advanceTimeBy(2_000)
            val last = top()
            assertTrue("$first, then $last", first > last + 100)
            ring = plays.copy(song = "Another")
            repeat(3) {
                rule.mainClock.advanceTimeByFrame()
                assertEquals(last, top(), 1f)
            }
            isThere = false
            rule.mainClock.advanceTimeByFrame()
            shell("settings put global animator_duration_scale 0")
            isThere = true
            repeat(2) { rule.mainClock.advanceTimeByFrame() }
            assertEquals("animations are switched off", last, top(), 1f)
        } finally {
            if (scale == "null") shell("settings delete global animator_duration_scale") else shell("settings put global animator_duration_scale $scale")
        }
    }
}
