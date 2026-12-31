package com.opensource.i2pradio.ui.parts

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.net.ForceFlags
import com.opensource.i2pradio.net.LogoOwner
import com.opensource.i2pradio.net.RouteInputs
import com.opensource.i2pradio.ui.LocalServer
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.connection.Connections
import com.opensource.i2pradio.ui.shell.MiniActions
import com.opensource.i2pradio.ui.shell.MiniPlayerBar
import com.opensource.i2pradio.ui.state.AppRule
import com.opensource.i2pradio.ui.state.Phase
import com.opensource.i2pradio.ui.state.PlaybackUiState
import com.opensource.i2pradio.ui.state.RouteUiState
import com.opensource.i2pradio.ui.state.StripAction
import com.opensource.i2pradio.ui.state.Way
import com.opensource.i2pradio.ui.theme.Look
import com.opensource.i2pradio.ui.theme.RadioText
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.ui.theme.StationColor
import com.opensource.i2pradio.ui.writeSettings
import com.opensource.i2pradio.util.FirstLogos
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class PartsTest {
    @get:Rule
    val rule = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val station = RadioStation(id = 1, name = "Low Tide", streamUrl = "http://a.invalid/", genre = "Ambient", country = "Norway")

    @Test
    fun aRowIsOneStopWithItsButtonsAsActions() {
        var played = 0
        var liked = 0
        rule.setContent {
            RadioTheme(Look()) {
                StationRow(station, Way.DIRECT, { played++ }, now = RowNow.PLAYING, actions = listOf(RowAction("Like", null) { liked++ }))
            }
        }
        val row = rule.onNodeWithContentDescription("Low Tide, Playing, Ambient, Norway")
        row.assertHeightIsAtLeast(68.dp).performClick()
        rule.runOnIdle { assertEquals(1, played) }
        val actions = row.fetchSemanticsNode().config[SemanticsActions.CustomActions]
        rule.runOnIdle { actions.single { it.label == "Like" }.action() }
        assertEquals(1, liked)
    }

    /** The headings stay over a list while stations are being selected, so its columns stay too. */
    @Test
    fun columnsStayWhileSelecting() {
        var selecting by mutableStateOf(false)
        val buttons = listOf(RowAction("Unlike", RadioIcons.heart) {}, RowAction("More", RadioIcons.more) {})
        rule.setContent {
            RadioTheme(Look()) {
                StationRow(
                    station, Way.TOR, {}, Modifier.width(340.dp).testTag("row"), columns = "Ambient" to "Norway",
                    ticked = if (selecting) false else null, actions = if (selecting) emptyList() else buttons
                )
            }
        }
        fun withoutButtons() = rule.onNodeWithTag("row").captureToImage().asAndroidBitmap()
            .let { Bitmap.createBitmap(it, 0, 0, it.width * (340 - 8 - 96) / 340, it.height) }
        val before = withoutButtons()
        rule.runOnIdle { selecting = true }
        val after = withoutButtons()
        val moved = (0 until before.width).filter { x -> (0 until before.height).any { y -> before.getPixel(x, y) != after.getPixel(x, y) } }
        assertTrue("Of ${before.width} columns of pixels these changed: ${moved.firstOrNull()} to ${moved.lastOrNull()}", after.sameAs(before))
    }

    /** The codec comes first on the side where reading begins, whatever the script of the facts. */
    @Test
    fun factsFollowTheDirectionOfTheApp() {
        var way by mutableStateOf(LayoutDirection.Rtl)
        rule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides way) {
                RadioTheme(Look()) { RadioText(joined("MP3 128", "السعودية", "Oslo"), Modifier.testTag("facts")) }
            }
        }
        for (direction in LayoutDirection.entries) {
            rule.runOnIdle { way = direction }
            val layouts = mutableListOf<TextLayoutResult>()
            val node = rule.onNodeWithTag("facts").fetchSemanticsNode()
            rule.runOnIdle { node.config[SemanticsActions.GetTextLayoutResult].action!!(layouts) }
            val text = layouts.single().layoutInput.text.text
            val places = listOf('M', 'س', 'O').map { layouts.single().getBoundingBox(text.indexOf(it)).left }
            assertEquals("$direction", if (direction == LayoutDirection.Rtl) places.sortedDescending() else places.sorted(), places)
        }
    }

    /** The mini player and the dial keep one plate and give it the next station. */
    @Test
    fun aPlateChangesItsLettersWithTheStation() {
        val old = PlateLook("Sm", StationColor.entries[0], PlatePattern.entries[0])
        var look by mutableStateOf(old)
        rule.setContent { RadioTheme(Look()) { StationArt(null, LogoOwner(isHidden = false), look, 50.dp, Modifier.testTag("art")) } }
        fun drawn() = rule.onNodeWithTag("art").captureToImage().asAndroidBitmap()
        val before = drawn()
        rule.runOnIdle { look = old.copy(letters = "An") }
        assertTrue("The letters of the station before", !drawn().sameAs(before))
        rule.runOnIdle { look = old }
        assertTrue(drawn().sameAs(before))
    }

    @Test
    fun theFixOfABlockedStripIsReachableAtEveryTextSize() {
        val strip = RouteUiState(RouteInputs(ForceFlags(torAll = true))).strip()
        var action: StripAction? = null
        var opened = 0
        var font by mutableStateOf(1f)
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, font)) {
                RadioTheme(Look()) { RouteStripBar(strip, { opened++ }, { action = it }, Modifier.width(336.dp)) }
            }
        }
        for (scale in listOf(1f, 2f)) {
            rule.runOnIdle { font = scale; action = null }
            rule.onNodeWithText("Start Tor").assertHeightIsAtLeast(48.dp).performClick()
            rule.runOnIdle { assertEquals(StripAction.START_TOR, action) }
            rule.onNodeWithText("Tor required, streams blocked", substring = true).assertExists()
        }
        assertEquals(0, opened)
    }

    @Test
    fun choicesSayWhatIsSelected() {
        rule.setContent {
            RadioTheme(Look()) {
                Column {
                    ListChoice("One", true, {})
                    ListChoice("Two", false, {})
                    ChoiceChip("Chip", true, {})
                    SwitchLine("Switch", true, {})
                    RadioField("Port", "0", {}, error = "Too low")
                }
            }
        }
        rule.onNodeWithText("One").assertIsSelected()
        rule.onNodeWithText("Two").assertIsNotSelected()
        rule.onNodeWithText("Chip").assertIsSelected().assertHeightIsAtLeast(40.dp)
        rule.onNodeWithText("Switch").assertIsOn()
        // The label must not hide what was typed.
        val field = rule.onNodeWithText("Port").fetchSemanticsNode().config
        assertEquals("0", field[SemanticsProperties.EditableText].text)
        assertEquals(listOf("Port"), field[SemanticsProperties.Text].map { it.text })
        assertEquals("Too low", field[SemanticsProperties.Error])
        assertEquals(null, field.getOrNull(SemanticsProperties.ContentDescription))
    }

    /** They say why it can't be used. */
    @Test
    fun theWordsOfAClosedSwitchDoNotFade() {
        rule.setContent {
            RadioTheme(Look()) {
                Column(Modifier.background(RadioTheme.colors.page)) {
                    for (enabled in listOf(true, false)) SwitchLine("Switch", true, {}, detail = "The reason", enabled = enabled)
                }
            }
        }
        val reasons = rule.onAllNodesWithText("The reason", useUnmergedTree = true)
        // The darkest point is the ink itself.
        fun ink(line: Int) = reasons[line].captureToImage().toPixelMap().run { (0 until width * height).minOf { get(it % width, it / width).luminance() } }
        assertEquals(ink(0), ink(1), 0.02f)
        rule.onAllNodesWithText("Switch")[1].assertIsNotEnabled()
    }

    private fun logo(side: Int): ByteArray = ByteArrayOutputStream().also {
        Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888).apply { eraseColor(LOGO) }.compress(Bitmap.CompressFormat.PNG, 100, it)
    }.toByteArray()

    private fun show(url: String, hidden: Boolean) = rule.setContent {
        RadioTheme(Look()) {
            StationArt(url, LogoOwner(hidden), PlateLook("Lt", StationColor.TIDE, PlatePattern.DISC), 56.dp, Modifier.testTag("art"))
        }
    }

    /** Left of the letters and below the pattern. */
    private fun shown() = rule.onNodeWithTag("art", useUnmergedTree = true).captureToImage().asAndroidBitmap().let { it.getPixel(it.width / 12, it.height / 3) }

    @Test
    fun anOrdinaryLogoIsShown() = LocalServer.bytes("image/png", logo(200)).use { server ->
        show("${server.url}/logo.png", hidden = false)
        rule.waitUntil(10_000) { shown() == LOGO }
        assertEquals(1, server.visits.get())
    }

    /** A new installation has them from the start, before anybody could choose a rule. */
    @Test
    fun theFirstLogosWaitForAChoiceOrTheFirstPlaying() = LocalServer.bytes("image/png", logo(200)).use { server ->
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val rulesBefore = PreferencesHelper.getForceFlags(context)
        val station = RadioStation(id = 1, name = "Lt", streamUrl = "http://radio.invalid/", coverArtUri = "${server.url}/logo.png")
        val other = station.copy(id = 2, coverArtUri = "${server.url}/other.png")
        try {
            PreferencesHelper.setForceFlags(context, ForceFlags())
            FirstLogos.begin(context, listOf(station, other, station.copy(coverArtUri = "http://tor.invalid/", proxyType = "TOR")))
            assertEquals(setOf(station.coverArtUri, other.coverArtUri), PreferencesHelper.getWaitingLogos(context))
            rule.setContent { RadioTheme(Look()) { Column { StationArt(station, 56.dp, Modifier.testTag("art")); StationArt(other, 56.dp) } } }
            Thread.sleep(1_500)
            assertEquals(0, server.visits.get())
            rule.runOnIdle { FirstLogos.played(context, station.coverArtUri) }
            rule.waitUntil(10_000) { shown() == LOGO }
            assertEquals(listOf("/logo.png"), server.paths)
            // Also when it is the rule that was there before.
            rule.runOnIdle { Connections.choose(context, AppRule.NONE) }
            rule.waitUntil(10_000) { server.paths.size == 2 }
            assertEquals(emptySet<String>(), PreferencesHelper.getWaitingLogos(context))
            PreferencesHelper.setForceFlags(context, ForceFlags(torAll = true))
            FirstLogos.begin(context, listOf(station))
            assertEquals("the rule covers them", emptySet<String>(), PreferencesHelper.getWaitingLogos(context))
        } finally {
            PreferencesHelper.setWaitingLogos(context, emptySet())
            PreferencesHelper.setForceFlags(context, rulesBefore)
            writeSettings(context)
        }
    }

    @Test
    fun aLogoThatIsTooSmallLeavesThePlate() = LocalServer.bytes("image/png", logo(64)).use { server ->
        show("${server.url}/logo.png", hidden = false)
        rule.waitUntil(10_000) { server.visits.get() > 0 }
        Thread.sleep(1_000)
        assertEquals(PLATE, shown())
    }

    @Test
    fun theLogoOfAHiddenStationIsNeverFetchedDirectly() = LocalServer.bytes("image/png", logo(200)).use { server ->
        show("${server.url}/logo.png", hidden = true)
        Thread.sleep(3_000)
        assertEquals(0, server.visits.get())
        assertEquals(PLATE, shown())
    }

    @Test
    fun aTorRuleStopsOrdinaryLogosToo() = LocalServer.bytes("image/png", logo(200)).use { server ->
        val before = PreferencesHelper.getForceFlags(context)
        PreferencesHelper.setForceFlags(context, ForceFlags(torAll = true))
        try {
            show("${server.url}/logo.png", hidden = false)
            Thread.sleep(3_000)
            assertEquals(0, server.visits.get())
            assertTrue(shown() == PLATE)
        } finally {
            PreferencesHelper.setForceFlags(context, before)
        }
    }

    private companion object {
        const val LOGO = 0xFFD02060.toInt()
        const val PLATE = 0xFF62B1D6.toInt()
    }

    /** TalkBack stops at everything that can be touched. */
    @Test
    fun everythingToTouchInASheetHasAName() {
        for (canDismiss in listOf(true, false)) assertEquals("canDismiss = $canDismiss", emptyList<String>(), namelessIn(canDismiss))
    }

    private val sheet = mutableStateOf<Boolean?>(null)
    private var hasSheet = false

    private fun namelessIn(canDismiss: Boolean): List<String> {
        if (!hasSheet) rule.setContent { sheet.value?.let { key(it) { RadioTheme(Look()) { RadioSheet("Sort by", {}, canDismiss = it) { RadioText("Name") } } } } }
        hasSheet = true
        rule.runOnIdle { sheet.value = canDismiss }
        rule.onNodeWithText("Name").assertExists()
        return rule.onAllNodes(hasClickAction()).fetchSemanticsNodes().filter {
            it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().all(String::isBlank) && it.config.getOrNull(SemanticsProperties.Text).orEmpty().isEmpty()
        }.map { "${it.size} ${it.config}" }
    }

    @Test
    fun theLastMinuteOfTheTimerIsOne() {
        val left = mutableStateOf(50_000L)
        val actions = MiniActions({}, {}, {}, {})
        rule.setContent {
            RadioTheme(Look()) {
                MiniPlayerBar(PlaybackUiState(station, phase = Phase.PLAYING, sleepEndsAt = System.currentTimeMillis() + left.value), RouteUiState(), actions)
            }
        }
        rule.onNodeWithContentDescription("The radio stops in 1 minute").assertExists()
        rule.runOnIdle { left.value = 110_000 }
        rule.onNodeWithContentDescription("The radio stops in 2 minutes").assertExists()
    }

    @Test
    fun aChipThatDoesNothingSaysSo() {
        var taps = 0
        val on = mutableStateOf(false)
        rule.setContent { RadioTheme(Look()) { ChoiceChip("Rock", false, { taps++ }, enabled = on.value) } }
        rule.onNodeWithText("Rock").assertIsNotEnabled().performClick()
        on.value = true
        rule.onNodeWithText("Rock").assertIsEnabled().performClick()
        assertEquals(1, taps)
    }
}
