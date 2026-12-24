package com.opensource.i2pradio.ui.shell

import android.view.View
import android.view.ViewGroup
import android.window.BackEvent
import androidx.activity.BackEventCompat
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.core.view.updateLayoutParams
import com.opensource.i2pradio.MainActivity
import com.opensource.i2pradio.R
import com.opensource.i2pradio.RadioService
import com.opensource.i2pradio.net.BlockReason
import com.opensource.i2pradio.ui.RealAppTest
import com.opensource.i2pradio.ui.ScreenSize
import com.opensource.i2pradio.ui.state.AppRule
import com.opensource.i2pradio.ui.state.Phase
import kotlin.random.Random
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The real app on phones and tablets, turned while something is going on. */
class WideScreensTest : RealAppTest() {
    private val size = ScreenSize(test)

    @After
    fun resetSize() = size.reset()

    private fun window(width: Int, height: Int) {
        size.set(width, height)
        // The bars of the system are left out, so only the width is known.
        wait("$width x $height") { screenValue { it.resources.configuration.screenWidthDp } == width }
        rule.waitForIdle()
    }

    private fun seen(id: Int) = screenValue { it.findViewById<View>(id).isShown }
    private fun field(tag: String) = hasSetTextAction() and (hasTestTag(tag) or hasAnyAncestor(hasTestTag(tag)))
    private val dial = hasTestTag("dial")
    private fun places() = rule.onAllNodes(isSelectable() and hasText(text(R.string.tab_browse))).fetchSemanticsNodes(false).size
    private fun close() = hasContentDescription(text(R.string.player_close))
    private fun strips() = states.route.value.let { it.strip() to it.stripBesidePlayer() }

    @Test
    fun theRadioKeepsPlayingWhereverItStands() {
        window(360, 800)
        play(near)
        assertFalse(seen(R.id.rail) || seen(R.id.player))
        assertEquals(1, places())
        window(800, 360)
        wait("The rail") { seen(R.id.rail) }
        assertFalse(seen(R.id.player))
        assertEquals("The places are in the rail only", 1, places())
        window(800, 1280)
        wait("The rail") { seen(R.id.rail) }
        assertFalse(seen(R.id.player))
        window(1280, 800)
        wait("The pane") { seen(R.id.player) && shown(dial) }
        assertFalse("The pane has nowhere to go", shown(close()))
        assertTrue(seen(R.id.viewPager) && seen(R.id.routeStrip))
        // The link to the player finds it open already.
        link(MainActivity.TAB_NOW_PLAYING)
        rule.waitForIdle()
        assertTrue(seen(R.id.viewPager) && seen(R.id.routeStrip))
        assertFalse("Back leaves the app", screenValue { it.onBackPressedDispatcher.hasEnabledCallbacks() })
        window(360, 800)
        wait("No pane") { !seen(R.id.player) && !shown(dial) }
        assertEquals(Phase.PLAYING, states.playback.value.phase)
        assertEquals(near.name, states.playback.value.station?.name)
    }

    @Test
    fun anOpenPlayerStaysOpenOnItsSideAndBecomesThePane() {
        window(360, 800)
        play(near)
        link(MainActivity.TAB_NOW_PLAYING)
        wait("The player") { shown(dial) && playerShown() }
        window(800, 360)
        wait("The player on its side") { shown(dial) && playerShown() }
        assertTrue(shown(close()))
        window(1280, 800)
        wait("The pane") { shown(dial) && !playerShown() }
        assertTrue(seen(R.id.viewPager))
        assertEquals(Phase.PLAYING, states.playback.value.phase)
    }

    /**
     * While the window changes its size the places can be measured without any width. A word that
     * cannot be measured then leaves the layout half done, and the next measuring ends the app with
     * "layout state is not idle before measure starts".
     */
    @Test
    fun thePlacesSurviveAMomentWithoutWidth() {
        window(360, 800)
        play(near)
        fun atTheEnd(margin: Int) = screen.onActivity {
            it.findViewById<View>(R.id.besidePane).updateLayoutParams<ViewGroup.MarginLayoutParams> { marginEnd = margin }
        }
        for (left in listOf(0, 4, 40)) {
            atTheEnd(screenValue { it.window.decorView.width } - left)
            wait("A width of $left") { screenValue { it.findViewById<View>(R.id.dock).width } == left }
            rule.waitForIdle()
        }
        atTheEnd(0)
        wait("The places again") { shown(isSelectable() and hasText(text(R.string.tab_browse))) }
        assertEquals(Phase.PLAYING, states.playback.value.phase)
    }

    /** The pane is made for a wide window, and can be measured in a narrow one before the activity is made anew. */
    @Test
    fun thePlacesAreNotPressedTogetherByThePane() {
        window(1280, 800)
        wait("The pane") { seen(R.id.player) && shown(dial) }
        val least = screenValue { (320 * it.resources.displayMetrics.density).toInt() }
        assertTrue(screenValue { it.findViewById<View>(R.id.placesColumn).width } > least)
        fun wide(width: Int) = screen.onActivity { it.findViewById<View>(R.id.besidePane).updateLayoutParams { this.width = width } }
        for (width in listOf(0, 300)) {
            wide(width)
            wait("A width of $width") { screenValue { it.findViewById<View>(R.id.besidePane).width } == width }
            rule.waitForIdle()
            assertEquals(least, screenValue { it.findViewById<View>(R.id.placesColumn).width })
            assertEquals(least, screenValue { it.findViewById<View>(R.id.viewPager).width })
        }
        wide(ViewGroup.LayoutParams.MATCH_PARENT)
        wait("The whole width") { screenValue { it.findViewById<View>(R.id.placesColumn).width } > least }
    }

    /** As fast as they come, so that one begins before the last has ended. */
    @Test
    fun theRadioPlaysOnThroughManyQuickChanges() {
        window(360, 800)
        play(near)
        link(MainActivity.TAB_NOW_PLAYING)
        wait("The player") { shown(dial) && playerShown() }
        val sizes = listOf(360 to 800, 800 to 360, 1280 to 800, 800 to 1280, 900 to 1200, 1000 to 1200, 700 to 1200)
        val chance = Random(7)
        repeat(40) {
            sizes.random(chance).let { (width, height) -> size.set(width, height) }
            Thread.sleep(listOf(20L, 100, 300, 500).random(chance))
        }
        window(360, 800)
        // A pane that goes away does not leave the player open.
        wait("The places") { !playerShown() && !shown(dial) && places() == 1 }
        assertEquals(Phase.PLAYING, states.playback.value.phase)
    }

    @Test
    fun whatIsTypedSurvivesEveryTurn() {
        window(360, 800)
        rule.onNode(hasContentDescription(text(R.string.lib_add))).performClick()
        see(R.string.lib_by_address)
        rule.onNode(hasText(text(R.string.lib_by_address), substring = true) and hasAnyAncestorSheet()).performClick()
        see(R.string.edit_add_title)
        rule.onNode(field("name")).performTextInput("Garlic")
        for ((width, height) in listOf(800 to 360, 1280 to 800, 800 to 1280, 360 to 800)) {
            window(width, height)
            wait("What was typed at $width x $height") { shown(field("name") and hasText("Garlic", substring = true)) }
        }
        back()
        see(R.string.edit_discard_title)
        tap(R.string.edit_discard)
        gone(R.string.edit_add_title)
    }

    /** Beside the pane the strip leaves out the station, but never that it is refused. */
    @Test
    fun aRefusedStationIsSaidOnTheStripBesideThePane() {
        window(1280, 800)
        play(near)
        assertEquals(R.string.route_own, strips().second.title.id)
        assertFalse(shown(hasText(text(R.string.route_own))))
        assertFalse(shown(hasText(text(R.string.route_nothing_playing))))
        tell(RadioService.ACTION_STOP)
        phase(Phase.STOPPED)
        rule(AppRule.TOR)
        play(far, until = Phase.BLOCKED)
        assertEquals(BlockReason.TOR_NOT_CONNECTED, states.route.value.now?.refusal)
        assertEquals(strips().first, strips().second)
        val title = strip().title
        wait(title) { shown(hasText(title) and SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion)) }
    }

    /** The finger lets the places be seen behind the player, and can change its mind. */
    @Test
    fun theBackGestureCanBeTakenBack() {
        window(360, 800)
        play(near)
        link(MainActivity.TAB_NOW_PLAYING)
        wait("The player alone") { shown(dial) && playerShown() }
        fun finger(at: Float) = BackEventCompat(10f, 900f, at, BackEvent.EDGE_LEFT)
        screen.onActivity { it.onBackPressedDispatcher.run { dispatchOnBackStarted(finger(0f)); dispatchOnBackProgressed(finger(0.6f)) } }
        wait("The places behind it") { !playerShown() }
        assertTrue(shown(dial))
        screen.onActivity { it.onBackPressedDispatcher.dispatchOnBackCancelled() }
        wait("The player alone again") { shown(dial) && playerShown() }
        screen.onActivity { it.onBackPressedDispatcher.run { dispatchOnBackStarted(finger(0f)); dispatchOnBackProgressed(finger(0.9f)); onBackPressed() } }
        wait("Only the places") { !shown(dial) && !playerShown() }
        assertEquals(Phase.PLAYING, states.playback.value.phase)
    }
}
