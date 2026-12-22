package com.opensource.i2pradio.ui.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.then
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.ui.trial.TrialPhase
import com.opensource.i2pradio.ui.trial.TrialPlayer
import com.opensource.i2pradio.ui.trial.TrialScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
        rule.onNodeWithTag("live").assertTextEquals("Let go to play")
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
        rule.onNodeWithTag("live").assertTextEquals("Let go to change nothing")
        dial.performTouchInput { up() }
        rule.waitForIdle()
        assertUntouched()

        turn(60, lift = false)
        dial.performTouchInput { moveTo(center - Offset(0f, height * 1.2f)) }
        rule.onNodeWithTag("live").assertTextEquals("Let go to change nothing")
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
            assertEquals(ProxyType.NONE, player.stations[2].route)
            assertEquals(2, player.pending)
            assertEquals(1, player.index)
            assertEquals(TrialPhase.PLAYING, player.phase)
        }
        rule.onNodeWithTag("live").assertTextEquals("Tap the centre to play")
        rule.onNodeWithTag("route").assertTextEquals("Direct, your IP is visible")
        dial.assertContentDescriptionEquals("Play, Harbour FM 88.2, Direct, your IP is visible, station 3 of 38")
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
                    assertEquals("$count by $by: $route", true, route == ProxyType.TOR || route == ProxyType.I2P)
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
            listOf("Next station, Harbour FM 88.2, Direct, your IP is visible", "Previous station, Kanal 16, Will use Tor"),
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
}
