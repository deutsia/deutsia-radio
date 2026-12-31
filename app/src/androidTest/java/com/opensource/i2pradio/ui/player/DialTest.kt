package com.opensource.i2pradio.ui.player

import androidx.compose.ui.text.TextLayoutResult
import com.opensource.i2pradio.ui.shell.clock
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.ui.theme.Look
import com.opensource.i2pradio.ui.state.StripLook
import com.opensource.i2pradio.ui.state.Say
import com.opensource.i2pradio.ui.state.RouteStrip
import com.opensource.i2pradio.ui.state.RecordLook
import com.opensource.i2pradio.ui.state.PlayerUi
import com.opensource.i2pradio.ui.state.PlayerLook
import com.opensource.i2pradio.R
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.hasScrollAction
import android.view.View
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.AccessibilityManager
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.LayoutDirection
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.then
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.opensource.i2pradio.ui.state.Way
import com.opensource.i2pradio.ui.theme.Mode
import com.opensource.i2pradio.ui.theme.RadioColors
import com.opensource.i2pradio.ui.theme.Scheme
import com.opensource.i2pradio.ui.trial.TrialPhase
import com.opensource.i2pradio.ui.trial.TrialPlayer
import com.opensource.i2pradio.ui.trial.TrialScreen
import java.util.Calendar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** The dial in the player, touched the way a finger would. The stations are the invented ones of the trial. */
@OptIn(ExperimentalTestApi::class)
class DialTest {
    @get:Rule
    val rule = createComposeRule()

    private var player by mutableStateOf(TrialPlayer())
    private val dial get() = rule.onNodeWithTag("dial")

    private fun show(count: Int = 38, index: Int = 1, phase: TrialPhase = TrialPhase.PLAYING) {
        player = TrialPlayer(count, index, phase)
        rule.setContent { TrialScreen(player, dark = false, hint = false, onTurned = {}, onDark = {}, onClose = {}) }
    }

    /** Turns by [by] degrees clockwise. [r] is the distance from the middle as a part of the radius. */
    private fun turn(by: Int, r: Float = 0.73f, begin: Int = 200, lift: Boolean = true) {
        dial.performTouchInput {
            fun at(degrees: Int): Offset {
                val a = (degrees - 90) * PI / 180
                return center + Offset(cos(a).toFloat(), sin(a).toFloat()) * (width / 2f * r)
            }
            down(at(begin))
            for (i in 1..abs(by) / 3) moveTo(at(begin + i * 3 * if (by < 0) -1 else 1))
            if (lift) up()
        }
        rule.waitForIdle()
    }

    private fun assertUntouched(index: Int = 1) {
        assertEquals(index, player.index)
        assertEquals(TrialPhase.PLAYING, player.phase)
        assertNull(player.pending)
        assertEquals(0, player.stops)
        assertEquals(0, player.plays)
    }

    @Test
    fun tapOnTheCentreStopsAndPlays() {
        show()
        dial.performTouchInput { click(center) }
        rule.runOnIdle { assertEquals(TrialPhase.STOPPED, player.phase) }
        dial.performTouchInput { click(center) }
        rule.runOnIdle { assertEquals(TrialPhase.CONNECTING, player.phase) }
        assertEquals(1, player.index)
    }

    @Test
    fun shakyTapOnTheCentreStillStops() {
        show()
        dial.performTouchInput {
            down(center)
            moveBy(Offset(viewConfiguration.touchSlop * 0.4f, viewConfiguration.touchSlop * 0.4f))
            up()
        }
        rule.runOnIdle { assertEquals(1, player.stops) }
    }

    @Test
    fun tapOnTheRingDoesNothing() {
        show()
        dial.performTouchInput { click(Offset(width * 0.86f, height / 2f)) }
        rule.waitForIdle()
        assertUntouched()
    }

    @Test
    fun turningNeverStopsWhereverItStarts() {
        show()
        for (r in listOf(0.3f, 0.4f, 0.5f, 0.73f, 0.95f)) for (begin in listOf(0, 90, 180, 270)) for (by in listOf(-120, -30, -12, 12, 30, 120)) {
            // On the centre 12 degrees are 5 to 7 dp. That is a shaky tap, and it has to stop.
            if (abs(by) == 12 && r < 0.45f) continue
            turn(by, r, begin)
            assertEquals("r=$r begin=$begin by=$by", 0, player.stops)
            rule.runOnIdle { player.connected(); player.dropPending() }
        }
    }

    @Test
    fun turningPreviewsAndLettingGoPlays() {
        show()
        turn(33, lift = false)
        rule.onNodeWithTag("position").assertTextEquals("4 of 38")
        rule.onNodeWithTag("preview").assertTextEquals("Nachtmusik aus der Alten Spinnerei")
        rule.onNodeWithTag("live").assertTextEquals("Release to play")
        // The rest of the radio stays with the station that plays, and cannot be touched.
        rule.onNodeWithText("Low Tide Radio").assertExists()
        rule.onNodeWithTag("next").assertIsNotEnabled()
        rule.onNodeWithText("Record").assertIsNotEnabled()
        assertUntouched()
        dial.performTouchInput { up() }
        rule.runOnIdle {
            assertEquals(3, player.index)
            assertEquals(TrialPhase.CONNECTING, player.phase)
            assertEquals(0, player.stops)
        }
    }

    @Test
    fun aDragThatStartsOnTheCentreTurns() {
        show()
        turn(57, r = 0.35f, begin = 180)
        rule.runOnIdle {
            assertEquals(4, player.index)
            assertEquals(0, player.stops)
            assertEquals(1, player.plays)
        }
    }

    @Test
    fun turningBackAndSlidingOffKeepTheStation() {
        show()
        dial.performTouchInput {
            val r = width * 0.36f
            fun at(d: Int) = center + Offset(cos(d * PI / 180).toFloat(), sin(d * PI / 180).toFloat()) * r
            down(at(0))
            for (d in 0..60 step 3) moveTo(at(d))
            for (d in 60 downTo 0 step 3) moveTo(at(d))
        }
        rule.onNodeWithTag("live").assertTextEquals("Release to cancel")
        dial.performTouchInput { up() }
        rule.waitForIdle()
        assertUntouched()

        turn(60, lift = false)
        dial.performTouchInput { moveTo(center - Offset(0f, height * 1.2f)) }
        rule.onNodeWithTag("live").assertTextEquals("Release to cancel")
        dial.performTouchInput { up() }
        rule.waitForIdle()
        assertUntouched()
    }

    @Test
    fun aTurnTakenAwayBySystemChangesNothing() {
        show()
        turn(60, lift = false)
        dial.performTouchInput { cancel() }
        rule.waitForIdle()
        assertUntouched()
        rule.onNodeWithTag("position").assertTextEquals("MP3 128")
    }

    @Test
    fun aStationChangeFromElsewhereEndsTheTurn() {
        show()
        turn(60, lift = false)
        rule.runOnIdle { player.skip(1) }
        rule.waitForIdle()
        dial.performTouchInput { up() }
        rule.runOnIdle {
            assertEquals(2, player.index)
            assertEquals(1, player.plays)
        }
    }

    @Test
    fun aLessProtectedStationWaitsForTheCentre() {
        show()
        turn(24)
        rule.runOnIdle {
            assertEquals(Way.DIRECT, player.stations[2].route)
            assertEquals(2, player.pending)
            assertEquals(1, player.index)
            assertEquals(TrialPhase.PLAYING, player.phase)
        }
        rule.onNodeWithTag("live").assertTextEquals("Tap the center to play")
        rule.onNodeWithTag("route").assertTextEquals("The station can see your IP address")
        dial.assertContentDescriptionEquals("Play, Harbour FM 88.2, The station can see your IP address, station 3 of 38")
        dial.performTouchInput { click(center) }
        rule.runOnIdle {
            assertEquals(2, player.index)
            assertEquals(0, player.stops)
        }
    }

    @Test
    fun aTapElsewhereDropsTheQuestion() {
        show()
        turn(24)
        rule.onNodeWithTag("preview").performTouchInput { click() }
        rule.waitForIdle()
        assertUntouched()
    }

    @Test
    fun turningOnFromAQuestionGoesOnFromThere() {
        show()
        turn(24)
        turn(24)
        rule.runOnIdle { assertEquals(3, player.index) }
    }

    @Test
    fun noTurnEverLandsOnALessProtectedRouteUnasked() {
        for (count in listOf(5, 38, 200)) {
            if (count == 5) show(count) else rule.runOnIdle { player = TrialPlayer(count, 1) }
            for (by in 20..360 step 25) {
                rule.runOnIdle { player.show(TrialPhase.PLAYING) }
                turn(by)
                rule.runOnIdle {
                    val route = player.station.route
                    assertEquals("$count by $by: $route", true, route == Way.TOR || route == Way.I2P)
                }
            }
        }
    }

    @Test
    fun aListOfFiveNeedsAShortWay() {
        show(5)
        turn(-60)
        rule.runOnIdle { assertEquals(0, player.index) }
    }

    @Test
    fun aListOfTwoHundredMovesOnePerStep() {
        show(200)
        turn(-13 - 9 * 5)
        // Five to the left of station 2.
        rule.runOnIdle { assertEquals(196, player.pending ?: player.index) }
    }

    @Test
    fun theRouteIsNeverCutFromThePreview() {
        player = TrialPlayer(38, 1)
        val shape = mutableStateOf(Triple(360, 640, 1f))
        rule.setContent {
            DeviceConfigurationOverride(
                DeviceConfigurationOverride.ForcedSize(DpSize(shape.value.first.dp, shape.value.second.dp)) then
                    DeviceConfigurationOverride.FontScale(shape.value.third)
            ) { TrialScreen(player, dark = false, hint = false, onTurned = {}, onDark = {}, onClose = {}) }
        }
        for (size in listOf(360 to 640, 360 to 800, 412 to 732, 412 to 800)) for (scale in listOf(1f, 1.3f, 2f)) {
            rule.runOnIdle { shape.value = Triple(size.first, size.second, scale); player.show(TrialPhase.PLAYING) }
            // Station 7 has a long name and a direct route.
            turn(14 + 48)
            val area = rule.onNodeWithTag("tuning").fetchSemanticsNode().boundsInRoot
            val route = rule.onNodeWithTag("route").fetchSemanticsNode()
            assertEquals(6, player.pending)
            // boundsInRoot is clipped, size is not.
            assertEquals("$size at $scale", route.size.height.toFloat(), route.boundsInRoot.height, 1f)
            assertTrue("$size at $scale", route.boundsInRoot.bottom <= area.bottom + 1)
        }
    }

    @Test
    fun blockedDoesNotTurnAndTheCentreHoldsTheFix() {
        show(phase = TrialPhase.BLOCKED)
        turn(90)
        rule.runOnIdle {
            assertEquals(1, player.index)
            assertEquals(TrialPhase.BLOCKED, player.phase)
        }
        dial.assertContentDescriptionEquals("Start Tor, Low Tide Radio, Will use Tor, station 2 of 38")
        dial.performTouchInput { click(center) }
        rule.runOnIdle { assertEquals(1, player.plays) }
    }

    @Test
    fun nothingChosenCannotBePressed() {
        show(phase = TrialPhase.NOTHING)
        dial.assertIsNotEnabled()
        dial.performTouchInput { click(center) }
        rule.runOnIdle { assertEquals(0, player.plays) }
    }

    @Test
    fun talkBackHasOneButtonWithTwoActions() {
        show()
        dial.assertContentDescriptionEquals("Stop, Low Tide Radio, Through Tor, station 2 of 38")
        val node = dial.fetchSemanticsNode()
        assertEquals(0, node.children.size)
        val actions = node.config[SemanticsActions.CustomActions]
        // The route is said before the choice, because this way there is no second question.
        assertEquals(
            listOf("Next station, Harbour FM 88.2, Normal connection", "Previous station, Kanal 16, Will use Tor"),
            actions.map { it.label }
        )
        rule.runOnUiThread { actions[1].action() }
        rule.runOnIdle { assertEquals(0, player.index) }
        dial.performSemanticsAction(SemanticsActions.OnClick)
        rule.runOnIdle { assertEquals(TrialPhase.STOPPED, player.phase) }
        dial.assert(SemanticsMatcher("is polite") { it.config.getOrNull(SemanticsProperties.LiveRegion) != null })
    }

    @Test
    fun keysPlayAndChangeStation() {
        show()
        dial.requestFocus()
        dial.performKeyInput { pressKey(Key.DirectionRight) }
        rule.runOnIdle { assertEquals(2, player.index) }
        dial.performKeyInput { pressKey(Key.DirectionLeft) }
        rule.runOnIdle { assertEquals(1, player.index) }
        dial.performKeyInput { pressKey(Key.Spacebar) }
        rule.runOnIdle { assertEquals(1, player.stops) }
    }

    @Test
    fun previousAndNextDoWithoutTheDial() {
        show()
        rule.onNodeWithContentDescription("Previous station, Kanal 16, Will use Tor").performClick()
        rule.runOnIdle { assertEquals(0, player.index) }
        rule.onNodeWithTag("next").performClick()
        rule.runOnIdle { assertEquals(1, player.index) }
    }

    @Test
    fun aFlickBetweenTwoFramesLeavesTheHandleAtRest() {
        show(5)
        val before = dial.captureToImage().toPixelMap().buffer
        dial.performTouchInput {
            fun at(degrees: Int) = center + Offset(sin(degrees * PI / 180).toFloat(), -cos(degrees * PI / 180).toFloat()) * (width * 0.36f)
            down(at(200))
            // Past the rest zone, but not half way to the neighbour, and lifted before the next frame.
            moveTo(at(220), delayMillis = 0)
            moveTo(at(245), delayMillis = 0)
            up()
        }
        rule.waitForIdle()
        assertUntouched()
        assertEquals(1, player.kept)
        assertTrue(before.contentEquals(dial.captureToImage().toPixelMap().buffer))
    }

    @Test
    fun aQuickStartTicksForTheFirstStationToo() {
        var ticks = 0
        rule.setContent {
            val context = LocalContext.current
            val view = remember {
                object : View(context) {
                    override fun performHapticFeedback(feedbackConstant: Int) = true.also { ticks++ }
                }
            }
            CompositionLocalProvider(LocalView provides view) {
                Dial(
                    38, 1, DialFace.Stop, DialWords("dial", "Stop", null, null),
                    DialColors(Color.White, Color.Black, Color.Yellow, Color.Red), 180.dp, TextStyle.Default,
                    {}, {}, {}, {}, Modifier.testTag("dial")
                )
            }
        }
        dial.performTouchInput {
            fun at(degrees: Int) = center + Offset(sin(degrees * PI / 180).toFloat(), -cos(degrees * PI / 180).toFloat()) * (width * 0.36f)
            down(at(200))
            moveTo(at(222))
        }
        assertEquals(1, ticks)
        dial.performTouchInput {
            moveBy(Offset(-1f, 0f))
            up()
        }
        assertEquals(1, ticks)
    }

    @Test
    fun aQuestionEndsAfterTenSeconds() {
        show()
        turn(24)
        assertEquals(2, player.pending)
        rule.mainClock.advanceTimeBy(QUESTION_MS - 1000)
        assertEquals(2, player.pending)
        rule.mainClock.advanceTimeBy(1100)
        rule.waitForIdle()
        assertUntouched()
    }

    @Test
    fun aQuestionWaitsForTheFingerThatTurnsOn() {
        show()
        turn(24)
        rule.mainClock.advanceTimeBy(QUESTION_MS - 500)
        // Down, but not yet turning, when the time would have ended.
        dial.performTouchInput { down(center + Offset(0f, height * 0.36f)) }
        rule.mainClock.advanceTimeBy(3000)
        assertEquals(2, player.pending)
        dial.performTouchInput { for (d in 0..24 step 3) moveTo(center + Offset(-sin(d * PI / 180).toFloat(), cos(d * PI / 180).toFloat()) * (height * 0.36f)) }
        rule.mainClock.advanceTimeBy(QUESTION_MS * 2)
        rule.onNodeWithTag("position").assertTextEquals("4 of 38")
        dial.performTouchInput { up() }
        rule.runOnIdle { assertEquals(3, player.index) }
    }

    @Test
    fun aCancelledTurnGivesTheQuestionItsTimeAgain() {
        show()
        turn(24)
        turn(60, lift = false)
        rule.mainClock.advanceTimeBy(QUESTION_MS * 2)
        dial.performTouchInput { cancel() }
        rule.waitForIdle()
        assertEquals(2, player.pending)
        rule.mainClock.advanceTimeBy(QUESTION_MS + 100)
        rule.waitForIdle()
        assertUntouched()
    }

    @Test
    fun aQuestionLastsLongerForPeopleWhoAskedForIt() {
        val slow = object : AccessibilityManager {
            override fun calculateRecommendedTimeoutMillis(
                originalTimeoutMillis: Long, containsIcons: Boolean, containsText: Boolean, containsControls: Boolean
            ) = 60_000L
        }
        rule.setContent {
            CompositionLocalProvider(LocalAccessibilityManager provides slow) {
                TrialScreen(player, dark = false, hint = false, onTurned = {}, onDark = {}, onClose = {})
            }
        }
        turn(24)
        rule.mainClock.advanceTimeBy(50_000)
        assertEquals(2, player.pending)
        rule.mainClock.advanceTimeBy(11_000)
        rule.waitForIdle()
        assertUntouched()
    }

    /** Shows the player on a screen of its own size. The returned function changes it. */
    private fun showSized(onClose: () -> Unit = {}): (Int, Int, Float) -> Unit {
        val shape = mutableStateOf(Triple(360, 800, 1f))
        rule.setContent {
            DeviceConfigurationOverride(
                DeviceConfigurationOverride.ForcedSize(DpSize(shape.value.first.dp, shape.value.second.dp)) then
                    DeviceConfigurationOverride.FontScale(shape.value.third)
            ) { TrialScreen(player, dark = false, hint = false, onTurned = {}, onDark = {}, onClose = onClose) }
        }
        return { width, height, scale -> rule.runOnIdle { shape.value = Triple(width, height, scale) }; rule.waitForIdle() }
    }

    @Test
    fun largeTextNeverClaimsARouteThatIsNotUp() {
        val resize = showSized()
        val green = RadioColors.of(Scheme.CREAM, Mode.LIGHT).safeText
        val says = mapOf(
            TrialPhase.PLAYING to ("Through Tor" to "The station cannot see your IP address"),
            TrialPhase.CONNECTING to ("Connecting" to "Nothing plays yet"),
            TrialPhase.STOPPED to ("Will use Tor" to "Nothing is connected now"),
            TrialPhase.BLOCKED to ("Tor required, stream blocked" to "Nothing was sent"),
            TrialPhase.I2P_DOWN to ("Needs I2P" to "Nothing was sent")
        )
        for (scale in listOf(1f, 1.3f, 1.5f, 2f)) for ((phase, words) in says) {
            resize(360, 800, scale)
            rule.runOnIdle { player.show(phase) }
            val at = "$phase at $scale"
            val header = hasAnyAncestor(hasTestTag("strip") or hasTestTag("header"))
            rule.onNode(hasText(words.first) and header).assertExists(at)
            rule.onNode(hasText(words.second) and header).assertExists(at)
            if (phase != TrialPhase.PLAYING) for (claim in listOf("Through", "cannot see")) {
                assertEquals(at, 0, rule.onAllNodesWithText(claim, substring = true).fetchSemanticsNodes().size)
            }
            if (scale >= 1.5f) {
                val map = rule.onNodeWithTag("strip").captureToImage().toPixelMap()
                val painted = (0 until map.width).any { x -> (0 until map.height).any { y -> map[x, y] == green } }
                assertEquals(at, phase == TrialPhase.PLAYING, painted)
            }
        }
    }

    @Test
    fun largeTextKeepsTheWayBackAndTheFix() {
        var closed = 0
        val resize = showSized { closed++ }
        for (scale in listOf(1f, 1.3f, 1.5f, 2f)) for (phase in TrialPhase.entries) {
            resize(360, 640, scale)
            rule.runOnIdle { player.show(phase) }
            val before = closed
            rule.onNodeWithContentDescription("Close player").assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp).performClick()
            assertEquals("$phase at $scale", before + 1, closed)
        }
        resize(360, 640, 2f)
        for ((phase, fix) in listOf(TrialPhase.BLOCKED to "Start Tor", TrialPhase.I2P_DOWN to "Try again")) {
            rule.runOnIdle { player.show(phase) }
            rule.onNodeWithText(fix).performClick()
            rule.runOnIdle { assertEquals(TrialPhase.CONNECTING, player.phase) }
        }
        rule.runOnIdle { player.show(TrialPhase.NOTHING) }
        rule.onNodeWithText("Find a station").performScrollTo().performClick()
        rule.runOnIdle { assertEquals(TrialPhase.PLAYING, player.phase) }
    }

    @Test
    fun theHeaderIsNeverCoveredByTheRadio() {
        val resize = showSized()
        for (size in listOf(360 to 640, 360 to 800, 412 to 732, 412 to 915)) for (scale in listOf(1f, 1.15f, 1.3f, 1.35f)) {
            // On a low screen the strip comes earlier.
            if (size.second < 720 && scale > 1.2f) continue
            resize(size.first, size.second, scale)
            val artist = rule.onNodeWithText("Maren Holt & the Quiet Engines").fetchSemanticsNode()
            assertEquals("artist, $size at $scale", artist.size.height.toFloat(), artist.boundsInRoot.height, 1f)
            assertTrue("artist, $size at $scale", artist.size.height >= with(rule.density) { (15 * scale).dp.toPx() } * 0.99f)
            // Tor, direct, I2P and a proxy.
            for (steps in listOf(0, 1, 2, 1)) {
                rule.runOnIdle { repeat(steps) { player.skip(1) }; player.connected() }
                val words = rule.onNodeWithTag("header", useUnmergedTree = true).fetchSemanticsNode()
                val radio = rule.onNodeWithTag("radio", useUnmergedTree = true).fetchSemanticsNode()
                assertEquals(words.size.height.toFloat(), words.boundsInRoot.height, 1f)
                val at = "$size at $scale, ${player.station.route}"
                assertTrue(at, words.boundsInRoot.bottom <= radio.boundsInRoot.top + 1)
            }
            rule.runOnIdle { player.show(TrialPhase.PLAYING) }
        }
    }

    @Test
    fun everythingToPressSaysWhatItIs() {
        show()
        val button = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        for (name in listOf("Close player", "More")) rule.onNodeWithContentDescription(name).assert(button)
        for (name in listOf("Record", "Sleep", "Sound")) rule.onNodeWithText(name).assert(button)
        for (tag in listOf("previous", "next", "dial")) rule.onNodeWithTag(tag).assert(button)
        rule.onNodeWithContentDescription("Liked").assertIsOn().performClick().assertIsOff()
        rule.runOnIdle { player.show(TrialPhase.BLOCKED) }
        rule.onNodeWithText("Start Tor").assert(button)
        rule.runOnIdle { player.show(TrialPhase.NOTHING) }
        rule.onNodeWithText("Find a station").assert(button)
    }

    @Test
    fun previousStaysOnTheLeftInRightToLeft() {
        val scale = mutableStateOf(1f)
        rule.setContent {
            DeviceConfigurationOverride(
                DeviceConfigurationOverride.LayoutDirection(LayoutDirection.Rtl) then
                    DeviceConfigurationOverride.FontScale(scale.value)
            ) { TrialScreen(player, dark = false, hint = false, onTurned = {}, onDark = {}, onClose = {}) }
        }
        for (z in listOf(1f, 2f)) {
            rule.runOnIdle { scale.value = z }
            fun left(tag: String) = rule.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot.left
            assertTrue("at $z", left("previous") < left("next"))
        }
    }

    @Test
    fun aListThatGetsShorterUnderTheFingerEndsTheTurn() {
        show(count = 200, index = 100)
        turn(60, lift = false)
        rule.runOnIdle { player.show(TrialPhase.PLAYING, 5) }
        rule.waitForIdle()
        dial.performTouchInput { up() }
        rule.onNodeWithTag("title", useUnmergedTree = true).assertExists()
        rule.runOnIdle { assertEquals(1, player.index) }
    }

    @Test
    fun aLowWindowKeepsEverythingInReach() {
        val resize = showSized()
        val sizes = listOf(360 to 380, 320 to 533, 440 to 412, 360 to 560, 360 to 640, 640 to 320, 800 to 360)
        for (size in sizes) for (scale in listOf(1f, 1.3f)) for (phase in listOf(TrialPhase.PLAYING, TrialPhase.BLOCKED, TrialPhase.I2P_DOWN)) {
            resize(size.first, size.second, scale)
            rule.runOnIdle { player.show(phase) }
            rule.waitForIdle()
            val at = "$phase on $size at $scale"
            fun whole(tag: String) = rule.onAllNodesWithTag(tag).fetchSemanticsNodes().onEach {
                assertEquals("$tag, $at", it.size.height.toFloat(), it.boundsInRoot.height, 1f)
                assertEquals("$tag, $at", it.size.width.toFloat(), it.boundsInRoot.width, 1f)
            }
            for (tag in listOf("previous", "next")) {
                val button = whole(tag).single()
                // Compared with the arrow beside it, because the density is that of the override.
                val finger = rule.onNodeWithContentDescription("Close player").fetchSemanticsNode().size.height
                assertTrue("$tag, $at", button.size.height >= finger)
            }
            whole("dial").forEach { assertEquals(at, it.size.width.toFloat(), it.size.height.toFloat(), 1f) }
            // Without a dial the strip has the button.
            if (phase != TrialPhase.PLAYING) assertTrue(at, rule.onAllNodesWithTag("dial").fetchSemanticsNodes().isNotEmpty() ||
                rule.onAllNodesWithText(if (phase == TrialPhase.BLOCKED) "Start Tor" else "Try again").fetchSemanticsNodes().isNotEmpty())
            else rule.onNodeWithTag("dial").assertExists(at)
            val title = when (phase) {
                TrialPhase.BLOCKED -> "Tor is not running"
                TrialPhase.I2P_DOWN -> "I2P is not running"
                else -> "Slow Light Over the Harbour"
            }
            val words = rule.onNodeWithText(title)
            // It scrolls where it does not fit.
            if (rule.onAllNodes(hasScrollAction()).fetchSemanticsNodes().isNotEmpty()) words.performScrollTo()
            words.fetchSemanticsNode().let { assertEquals("title, $at", it.size.height.toFloat(), it.boundsInRoot.height, 1f) }
        }
    }

    /** Two apps above each other on a phone that lies on its side. */
    @Test
    fun aVeryLowWindowHasNoRoomForWordsInTheDial() {
        val resize = showSized()
        for (height in listOf(300, 230, 206, 150, 100)) for (phase in listOf(TrialPhase.BLOCKED, TrialPhase.I2P_DOWN, TrialPhase.PLAYING)) {
            resize(640, height, 1f)
            rule.runOnIdle { player.show(phase) }
            rule.waitForIdle()
        }
    }

    @Test
    fun theTimeOfTheAlarmReadsTheSameInRightToLeft() {
        val at = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 7); set(Calendar.MINUTE, 0) }.timeInMillis
        val name = Say(R.string.sheet_name, "Low Tide")
        val ui = PlayerUi(PlayerLook.OFF, RouteStrip(StripLook.QUIET, RouteSign.TOR, name), way = Way.TOR, title = name, named = true)
        var time = ""
        rule.setContent {
            time = clock(LocalContext.current, at)
            DeviceConfigurationOverride(DeviceConfigurationOverride.LayoutDirection(LayoutDirection.Rtl)) {
                RadioTheme(Look()) {
                    PlayerScreen(PlayerView(ui, listOf(DialStation("Low Tide", Way.TOR)), 0, wakesAt = at), PlayerActions({}, {}, {}, {}, {}, {}, {}))
                }
            }
        }
        assumeTrue(time, time.endsWith("AM"))
        val node = rule.onNodeWithText(time, substring = true, useUnmergedTree = true).fetchSemanticsNode()
        val layouts = mutableListOf<TextLayoutResult>()
        rule.runOnUiThread { node.config[SemanticsActions.GetTextLayoutResult].action!!(layouts) }
        val text = layouts.single().layoutInput.text.text
        fun left(char: Char) = layouts.single().getBoundingBox(text.indexOf(char)).left
        assertTrue(text, left('7') < left('A'))
    }

    @Test
    fun theProxyIsSaidToSeeTheAddressInEveryLayout() {
        val resize = showSized()
        rule.runOnIdle { player.show(TrialPhase.PLAYING); player.skip(1); player.skip(1); player.skip(1); player.skip(1); player.connected() }
        assertEquals(Way.PROXY, player.station.route)
        for (size in listOf(360 to 380, 360 to 640, 360 to 800, 800 to 360, 915 to 412)) for (scale in listOf(1f, 1.3f, 2f)) {
            resize(size.first, size.second, scale)
            rule.onNodeWithText("The proxy can see your IP address").assertExists("$size at $scale")
        }
    }

    @Test
    fun theWideHeartSaysWhatItDoes() {
        val resize = showSized()
        resize(360, 800, 2f)
        val heart = rule.onNodeWithContentDescription("Liked").performScrollTo().assertIsOn().assertTextEquals("Liked")
        heart.performClick().assertIsOff().assertTextEquals("Like")
    }

    @Test
    fun inLandscapeTheRoundButtonsKeepAwayFromTheDial() {
        val resize = showSized()
        for (size in listOf(800 to 360, 915 to 412)) for (scale in listOf(1.3f, 2f)) {
            resize(size.first, size.second, scale)
            fun bounds(tag: String) = rule.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
            // The buttons are 56 dp wide.
            val gap = bounds("previous").width / 56 * 11
            assertTrue("$size at $scale", bounds("dial").left - bounds("previous").right >= gap)
            assertTrue("$size at $scale", bounds("next").left - bounds("dial").right >= gap)
        }
    }

    @Test
    fun theRecordBarSaysWhatATapDoes() {
        val look = mutableStateOf(RecordLook.WAITING)
        rule.setContent {
            RadioTheme(Look()) {
                PlayerScreen(
                    PlayerView(
                        PlayerUi(
                            PlayerLook.ON_AIR, RouteStrip(StripLook.QUIET, RouteSign.TOR, Say(R.string.sheet_through_tor)), way = Way.TOR,
                            title = Say(R.string.player_live), stops = true, record = look.value
                        ),
                        listOf(DialStation("One", Way.TOR)), 0
                    ),
                    PlayerActions({}, {}, {}, {}, {}, {}, {})
                )
            }
        }
        fun does(said: String) = rule.onNodeWithContentDescription(said, substring = true).fetchSemanticsNode().config[SemanticsActions.OnClick].label
        assertEquals("Stop and save", does("Recording paused"))
        look.value = RecordLook.RUNNING
        rule.waitForIdle()
        assertEquals("Stop and save", does("Recording"))
    }
}
