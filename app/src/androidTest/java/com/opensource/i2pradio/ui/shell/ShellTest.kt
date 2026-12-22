package com.opensource.i2pradio.ui.shell

import android.content.Intent
import android.graphics.Bitmap
import android.provider.MediaStore
import android.view.View
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.materialswitch.MaterialSwitch
import com.opensource.i2pradio.MainActivity
import com.opensource.i2pradio.PlayIntentFactory
import com.opensource.i2pradio.R
import com.opensource.i2pradio.RadioService
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.recording.RecordingPhase
import com.opensource.i2pradio.tor.TorManager
import com.opensource.i2pradio.tor.TorManager.TorState
import com.opensource.i2pradio.tor.TorService
import com.opensource.i2pradio.ui.FakeSocks
import com.opensource.i2pradio.ui.LocalServer
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.state.AppRule
import com.opensource.i2pradio.ui.state.Phase
import com.opensource.i2pradio.ui.state.RadioStates
import com.opensource.i2pradio.ui.state.StripLook
import com.opensource.i2pradio.ui.state.Way
import com.opensource.i2pradio.ui.theme.Look
import java.net.InetSocketAddress
import java.net.Socket
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * The real activity, the real service and the real TorManager. Tor is a SOCKS proxy at the port
 * where the app looks for it, so nothing else on the device may listen there, adb included.
 */
class ShellTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val test = InstrumentationRegistry.getInstrumentation()
    private val context = test.targetContext
    private val states = RadioStates.get(context)
    private val server = LocalServer.radio()

    // The name does not exist, so it can only be reached through a proxy.
    private val far = RadioStation(id = 4711, name = "Far away", streamUrl = "http://radio.invalid/live.wav")
    private val near = RadioStation(id = 4712, name = "Next door", streamUrl = "${server.url}/live.wav")
    private val hidden = far.copy(id = 4713, name = "Hidden", proxyType = ProxyType.TOR.name, useProxy = true, proxyHost = "127.0.0.1", proxyPort = 9050)
    private val before = PreferencesHelper.getCurrentStation(context)
    private var tor: FakeSocks? = null
    private lateinit var screen: ActivityScenario<MainActivity>

    @Before
    fun setUp() {
        assumeTrue("Something listens at port 9050", runCatching { Socket().use { it.connect(InetSocketAddress("127.0.0.1", 9050), 300) } }.isFailure)
        clean()
        // The debug build asks for notifications at the first start, over everything else.
        test.uiAutomation.executeShellCommand("pm grant ${context.packageName} android.permission.POST_NOTIFICATIONS").close()
        PreferencesHelper.saveCurrentStation(context, null)
        screen = ActivityScenario.launch(MainActivity::class.java)
    }

    @After
    fun tearDown() {
        if (!::screen.isInitialized) return
        tell(RadioService.ACTION_STOP)
        clean()
        main { TorManager.stop() }
        screen.close()
        tor?.close()
        server.close()
        PreferencesHelper.saveCurrentStation(context, before)
    }

    private fun clean() {
        rule(AppRule.NONE)
        PreferencesHelper.setEmbeddedTorEnabled(context, false)
        PreferencesHelper.setCustomProxyHost(context, "")
        PreferencesHelper.setCustomProxyPort(context, 8080)
    }

    private fun rule(rule: AppRule) {
        PreferencesHelper.setForceTorAll(context, rule == AppRule.TOR)
        PreferencesHelper.setForceTorExceptI2P(context, rule == AppRule.TOR_AND_I2P)
        PreferencesHelper.setForceCustomProxy(context, rule == AppRule.PROXY)
        PreferencesHelper.setForceCustomProxyExceptTorI2P(context, rule == AppRule.PROXY_TOR_AND_I2P)
    }

    private fun main(what: () -> Unit) = test.runOnMainSync(what)
    private fun tell(action: String) = main { context.startService(Intent(context, RadioService::class.java).setAction(action)) }
    private fun text(id: Int, vararg args: Any) = context.getString(id, *args)

    private fun torRuns() {
        tor = FakeSocks(9050, server.url.substringAfterLast(':').toInt())
        main { TorService.start(context) }
        wait("Tor") { TorManager.state == TorState.CONNECTED }
    }

    private fun torDies() {
        tor?.close()
        tor = null
        main { TorManager.requestTorStatus(context) }
        wait("No Tor") { TorManager.state != TorState.CONNECTED }
    }

    private fun play(station: RadioStation, until: Phase = Phase.PLAYING) {
        PreferencesHelper.saveCurrentStation(context, station)
        main { ContextCompat.startForegroundService(context, PlayIntentFactory.play(context, station)) }
        phase(until)
    }

    private fun phase(phase: Phase) = wait("$phase") { states.playback.value.phase == phase }

    private fun wait(what: String, done: () -> Boolean) = try {
        rule.waitUntil(20_000) { done() }
    } catch (e: Throwable) {
        throw AssertionError("$what never came: ${states.playback.value.phase}, ${states.route.value}, ${TorManager.state}", e)
    }

    private fun shown(matcher: SemanticsMatcher) = rule.onAllNodes(matcher).fetchSemanticsNodes(false).isNotEmpty()
    private fun see(id: Int, vararg args: Any) = wait(text(id, *args)) { shown(hasText(text(id, *args))) }
    private fun gone(id: Int) = wait("The end of " + text(id)) { !shown(hasText(text(id))) }
    private fun tap(id: Int) = rule.onNode(hasText(text(id)) and SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick)).performClick()
    private fun openSheet() {
        // Beside the button that a blocked strip has.
        rule.onNode(hasText(strip().title) and SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion))
            .performTouchInput { down(Offset(20f, height / 2f)); up() }
        see(R.string.sheet_change)
    }

    private class Shown(val title: String, val look: StripLook)
    private fun strip() = states.route.value.strip().let { Shown(text(it.title.id, *it.title.args.toTypedArray()), it.look) }

    /** How much of the strip has the green of the colour table. The sign alone is a few per cent. */
    private fun green(): Float {
        rule.waitForIdle()
        test.waitForIdleSync()
        Thread.sleep(400)
        val at = IntArray(4)
        var safe = 0
        screen.onActivity {
            val view = it.findViewById<View>(R.id.routeStrip)
            view.getLocationOnScreen(at)
            at[2] = view.width
            at[3] = view.height
            safe = Look.stored(it).colors(it, false).safe.toArgb()
        }
        val whole = test.uiAutomation.takeScreenshot().copy(Bitmap.Config.ARGB_8888, false)
        val pixels = IntArray(at[2] * at[3])
        whole.getPixels(pixels, 0, at[2], at[0], at[1], at[2], at[3])
        return pixels.count { it == safe } / pixels.size.toFloat()
    }

    private fun filledGreen(what: String, expected: Boolean) {
        val share = green()
        if (expected) assertTrue("$what: only $share is green", share > 0.5f) else assertTrue("$what: $share is green", share < 0.1f)
    }

    @Test
    fun filledGreenNeverAppearsWithoutARuleThatProtects() {
        see(R.string.route_own)
        filledGreen("No rule", false)
        play(near)
        see(R.string.route_direct)
        filledGreen("Direct", false)

        rule(AppRule.TOR)
        see(R.string.route_tor_required_others)
        filledGreen("A rule while something plays directly and Tor is down", false)
        torRuns()
        wait("The rule") { states.route.value.directory == Way.TOR }
        see(R.string.route_direct)
        filledGreen("Tor runs, but the station still plays directly", false)

        // Played again it goes through Tor.
        play(far)
        see(R.string.route_all_tor)
        filledGreen("Everything through Tor", true)
        assertTrue("radio.invalid" in tor!!.asked)

        rule(AppRule.NONE)
        see(R.string.route_now_tor)
        filledGreen("One station through Tor", false)
        rule(AppRule.TOR_AND_I2P)
        see(R.string.route_all_tor_i2p)
        filledGreen("Tor and I2P", true)

        torDies()
        wait("Refused") { strip().look == StripLook.BLOCKED }
        filledGreen("Tor died under the rule", false)
    }

    @Test
    fun aProxyRuleIsNeverGreen() {
        rule(AppRule.PROXY)
        see(R.string.route_proxy_required)
        filledGreen("No proxy", false)
        FakeSocks(0, server.url.substringAfterLast(':').toInt()).use { proxy ->
            PreferencesHelper.setCustomProxyProtocol(context, "SOCKS5")
            PreferencesHelper.setCustomProxyPort(context, proxy.port)
            PreferencesHelper.setCustomProxyHost(context, "127.0.0.1")
            see(R.string.route_all_proxy)
            play(far)
            assertTrue("radio.invalid" in proxy.asked)
            assertEquals(Way.PROXY, states.playback.value.way)
            filledGreen("Everything through a proxy", false)
        }
    }

    @Test
    fun aDirectRecordingKeepsTheStripFromGreen() {
        torRuns()
        play(near)
        main {
            context.startService(
                Intent(context, RadioService::class.java).setAction(RadioService.ACTION_START_RECORDING)
                    .putExtra(PlayIntentFactory.STATION_NAME, near.name)
            )
        }
        wait("Recording") { states.playback.value.recording?.phase == RecordingPhase.RECORDING }
        rule(AppRule.TOR)
        see(R.string.route_direct)
        filledGreen("Playing and recording directly under a rule", false)
        openSheet()
        see(R.string.route_recording_direct)
        tell(RadioService.ACTION_STOP)
        wait("Saved") { states.playback.value.lastRecording?.files?.isNotEmpty() == true }
        states.playback.value.lastRecording!!.files.forEach {
            context.contentResolver.delete(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, "_display_name = ?", arrayOf(it.path.substringAfterLast('/'))
            )
        }
    }

    @Test
    fun stoppingTorUnderARuleAsksAndThenStopsThePlaybackToo() {
        torRuns()
        rule(AppRule.TOR)
        play(far)
        see(R.string.route_all_tor)
        openSheet()
        see(R.string.sheet_tor_running, "127.0.0.1:9050")
        tap(R.string.cd_stop)
        see(R.string.sheet_stop_title)
        assertEquals(TorState.CONNECTED, TorManager.state)
        tap(R.string.sheet_keep_tor)
        gone(R.string.sheet_stop_title)
        assertEquals(Phase.PLAYING, states.playback.value.phase)

        tap(R.string.cd_stop)
        see(R.string.sheet_stop_title)
        tap(R.string.sheet_stop_tor_and_playback)
        phase(Phase.STOPPED)
        wait("Tor stopped") { TorManager.state != TorState.CONNECTED }
        see(R.string.sheet_no_fallback)
        // The proxy still answers, as InviZible would. It must not come back by itself.
        Thread.sleep(5_000)
        assertFalse(TorManager.isConnected())
        see(R.string.route_tor_required)

        val visits = server.visits.get()
        play(far, until = Phase.BLOCKED)
        assertEquals(visits, server.visits.get())
        // The way out of the sheet.
        rule.onNode(hasText(text(R.string.route_start_tor)) and hasAnyAncestorSheet()).performClick()
        wait("Tor again") { TorManager.isConnected() }
        see(R.string.route_all_tor)
    }

    private fun hasAnyAncestorSheet() = hasAnyAncestor(SemanticsMatcher.keyIsDefined(SemanticsProperties.PaneTitle))

    @Test
    fun withoutARuleTorStopsWithoutAQuestion() {
        torRuns()
        play(near)
        openSheet()
        tap(R.string.cd_stop)
        wait("Tor stopped") { !TorManager.isConnected() }
        assertFalse(shown(hasText(text(R.string.sheet_stop_title))))
        assertEquals(Phase.PLAYING, states.playback.value.phase)
    }

    @Test
    fun theMiniPlayerStartsTorForABlockedStationAndStopsAndPlays() {
        rule(AppRule.TOR)
        play(far, until = Phase.BLOCKED)
        wait("Tor required") { shown(hasContentDescription(text(R.string.mini_tor_required), substring = true)) }
        tor = FakeSocks(9050, server.url.substringAfterLast(':').toInt())
        rule.onNode(hasContentDescription(text(R.string.route_start_tor))).performClick()
        see(R.string.route_all_tor)
        rule.onNode(hasContentDescription(text(R.string.notification_action_play)) and isButton()).performClick()
        phase(Phase.PLAYING)
        rule.onNode(hasContentDescription(text(R.string.cd_stop)) and isButton()).performClick()
        phase(Phase.STOPPED)
        // It stays, to be played again, until it is pulled down.
        rule.onNode(hasContentDescription(far.name, substring = true) and isButton()).performTouchInput { swipeDown(durationMillis = 200) }
        phase(Phase.NOTHING)
        wait("No mini player") { !shown(hasContentDescription(far.name, substring = true)) }
    }

    private fun go(tab: Int) {
        rule.onNode(hasText(text(tab)) and isSelectable()).performClick()
        onTab(tab)
    }

    private fun theSettingsAreUntouched(torOn: Boolean) {
        test.waitForIdleSync()
        // A switch that acts does it at once, but its service answers later.
        Thread.sleep(1_000)
        assertTrue(PreferencesHelper.isForceTorAll(context))
        assertEquals("10.9.8.7", PreferencesHelper.getCustomProxyHost(context))
        assertEquals(1081, PreferencesHelper.getCustomProxyPort(context))
        assertEquals(torOn, PreferencesHelper.isEmbeddedTorEnabled(context))
        assertEquals(torOn, TorManager.isConnected())
    }

    private fun torSwitch() = screenValue { it.findViewById<MaterialSwitch>(R.id.embeddedTorSwitch).isChecked }

    @Test
    fun anOpenedSettingsPageFollowsTheSheetAndTouchesNothingWhenItComesBack() {
        torRuns()
        PreferencesHelper.setEmbeddedTorEnabled(context, true)
        PreferencesHelper.setCustomProxyHost(context, "10.9.8.7")
        PreferencesHelper.setCustomProxyPort(context, 1081)
        rule(AppRule.TOR)
        see(R.string.route_all_tor)
        go(R.string.tab_settings)
        assertTrue(torSwitch())

        // Stopped from another place, the page still has the old switch.
        go(R.string.tab_radios)
        openSheet()
        tap(R.string.cd_stop)
        tap(R.string.sheet_stop_tor)
        wait("Tor stopped") { !TorManager.isConnected() }
        screen.recreate()
        theSettingsAreUntouched(torOn = false)
        go(R.string.tab_settings)
        assertFalse(torSwitch())
        theSettingsAreUntouched(torOn = false)

        // The sheet is still open after the screen was made again.
        go(R.string.tab_radios)
        rule.onNode(hasText(text(R.string.route_start_tor)) and hasAnyAncestorSheet()).performClick()
        wait("Tor again") { TorManager.isConnected() }
        // Without making the screen again.
        go(R.string.tab_settings)
        assertTrue(torSwitch())
        theSettingsAreUntouched(torOn = true)

        go(R.string.tab_radios)
        tap(R.string.cd_stop)
        tap(R.string.sheet_stop_tor)
        wait("Tor stopped") { !TorManager.isConnected() }
        go(R.string.tab_settings)
        assertFalse(torSwitch())
        go(R.string.tab_radios)
        rule.onNode(hasText(text(R.string.route_start_tor)) and hasAnyAncestorSheet()).performClick()
        wait("Tor again") { TorManager.isConnected() }
        screen.recreate()
        theSettingsAreUntouched(torOn = true)
    }

    @Test
    fun aQuestionThatLostItsTorIsNotAskedAgain() {
        torRuns()
        rule(AppRule.TOR)
        see(R.string.route_all_tor)
        openSheet()
        tap(R.string.cd_stop)
        see(R.string.sheet_stop_title)
        torDies()
        gone(R.string.sheet_stop_title)
        torRuns()
        see(R.string.sheet_all_tor)
        assertFalse(shown(hasText(text(R.string.sheet_stop_title))))
    }

    @Test
    fun theTimerSheetSurvivesANewScreenButNotItsTimer() {
        fun timer() = main {
            context.startService(
                Intent(context, RadioService::class.java).setAction(RadioService.ACTION_SET_SLEEP_TIMER)
                    .putExtra(RadioService.EXTRA_SLEEP_TIMER_MINUTES, 30)
            )
        }
        play(near)
        timer()
        val chip = hasContentDescription(text(R.string.mini_timer_said, "30")) and isButton()
        wait("The timer") { shown(chip) }
        rule.onNode(chip).performClick()
        see(R.string.timer_cancel)
        screen.recreate()
        see(R.string.timer_cancel)
        // It ends while its sheet is open, as if the time had run out.
        tell(RadioService.ACTION_CANCEL_SLEEP_TIMER)
        gone(R.string.timer_cancel)
        timer()
        wait("The next timer") { shown(chip) }
        assertFalse(shown(hasText(text(R.string.timer_cancel))))
        tell(RadioService.ACTION_CANCEL_SLEEP_TIMER)
    }

    @Test
    fun aLogoThatWaitedForTorIsAskedForWhenTorRuns() {
        rule(AppRule.TOR)
        val visits = server.visits.get()
        play(far.copy(coverArtUri = "http://logo.invalid/${System.nanoTime()}.png"), until = Phase.BLOCKED)
        see(R.string.route_tor_required)
        torRuns()
        see(R.string.route_all_tor)
        wait("The logo") { "logo.invalid" in tor!!.asked }
        assertTrue(server.visits.get() > visits)
    }

    @Test
    fun aStationWithABrokenProxyIsRefusedAndCanBeEdited() {
        val visits = server.visits.get()
        play(near.copy(name = "Broken", proxyType = ProxyType.CUSTOM.name, useProxy = true, proxyHost = "", proxyPort = 0), until = Phase.BLOCKED)
        see(R.string.route_station_invalid)
        assertEquals(StripLook.BLOCKED, strip().look)
        assertEquals(visits, server.visits.get())
        openSheet()
        see(R.string.sheet_station_invalid, "Broken")
        tap(R.string.sheet_edit_station)
        wait("The editor") { screenValue { it.supportFragmentManager.findFragmentByTag("AddEditRadioDialog")?.isResumed == true } }
        gone(R.string.sheet_change)
    }

    @Test
    fun anI2PStationUnderTheTorRuleIsNotOfferedTor() {
        rule(AppRule.TOR)
        play(far.copy(name = "Garlic", streamUrl = "http://garlic.i2p/live"), until = Phase.BLOCKED)
        see(R.string.route_tor_required)
        wait("Needs I2P") { shown(hasContentDescription(text(R.string.way_needs_i2p), substring = true)) }
        assertFalse(shown(hasContentDescription(text(R.string.mini_tor_required), substring = true)))
        assertFalse(shown(hasContentDescription(text(R.string.route_start_tor))))
    }

    private fun isButton() = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)

    private fun onTab(id: Int) = wait(text(id)) { shown(hasText(text(id)) and isSelectable() and isSelected()) }
    private fun back() = screen.onActivity { it.onBackPressedDispatcher.onBackPressed() }
    private fun playerShown() = screenValue { it.findViewById<View>(R.id.places).visibility != View.VISIBLE }
    private fun <T> screenValue(read: (MainActivity) -> T): T {
        var value: T? = null
        screen.onActivity { value = read(it) }
        @Suppress("UNCHECKED_CAST") return value as T
    }

    private fun link(tab: Int, section: String? = null) = screen.onActivity {
        it.startActivity(
            // The scenario knows its activity by the intent, which a link replaces.
            Intent(it.intent).setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MainActivity.EXTRA_SCROLL_TO_TAB, tab).putExtra(MainActivity.EXTRA_SETTINGS_SECTION, section)
        )
    }

    @Test
    fun backGoesFromThePlayerToTheLibraryAndOut() {
        play(near)
        rule.onNode(hasText(text(R.string.tab_settings)) and isSelectable()).performClick()
        onTab(R.string.tab_settings)
        rule.onNode(hasContentDescription(near.name, substring = true) and isButton()).performTouchInput { swipeUp(durationMillis = 200) }
        wait("The player") { playerShown() }
        back()
        assertFalse(playerShown())
        onTab(R.string.tab_settings)
        back()
        onTab(R.string.tab_radios)
        assertFalse(screenValue { it.onBackPressedDispatcher.hasEnabledCallbacks() })
        assertEquals(Phase.PLAYING, states.playback.value.phase)
    }

    @Test
    fun linksOpenTheirPlaces() {
        play(near)
        link(MainActivity.TAB_BROWSE)
        onTab(R.string.tab_browse)
        link(MainActivity.TAB_NOW_PLAYING)
        wait("The player") { playerShown() }
        // Turning the screen keeps the player open and does not go to the place of the link again.
        screen.recreate()
        wait("The player again") { playerShown() }
        for (section in listOf(MainActivity.SETTINGS_SECTION_TOR, MainActivity.SETTINGS_SECTION_ANDROID_AUTO, MainActivity.SETTINGS_SECTION_PROXY)) {
            link(MainActivity.TAB_SETTINGS, section)
            onTab(R.string.tab_settings)
            assertFalse(playerShown())
            wait("$section, scrolled") { screenValue { it.findViewById<View>(R.id.settingsScrollView)?.scrollY ?: 0 } > 0 }
            screen.onActivity { it.findViewById<View>(R.id.settingsScrollView).scrollTo(0, 0) }
        }
        link(MainActivity.TAB_LIBRARY)
        onTab(R.string.tab_radios)
    }

    @Test
    fun aTorStationNamesTorWithoutARule() {
        torRuns()
        play(hidden)
        assertEquals(Way.TOR, states.playback.value.way)
        see(R.string.route_now_tor)
        filledGreen("A Tor station", false)
        rule.onNode(hasText(text(R.string.tab_browse)) and isSelectable()).performClick()
        see(R.string.route_searches_direct)
    }
}
