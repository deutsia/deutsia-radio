package com.opensource.i2pradio.ui.shell

import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.lifecycle.ViewModelProvider
import com.opensource.i2pradio.net.ProxySettings
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.Parcel
import android.provider.MediaStore
import android.view.View
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import com.opensource.i2pradio.MainActivity
import com.opensource.i2pradio.PlayIntentFactory
import com.opensource.i2pradio.R
import com.opensource.i2pradio.RadioService
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.data.RadioRepository
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.recording.RecordingPhase
import com.opensource.i2pradio.tor.TorManager
import com.opensource.i2pradio.tor.TorManager.TorState
import com.opensource.i2pradio.ui.FakeSocks
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.RealAppTest
import com.opensource.i2pradio.ui.settings.SettingsModel
import com.opensource.i2pradio.ui.state.AppRule
import com.opensource.i2pradio.ui.state.Phase
import com.opensource.i2pradio.ui.state.StripLook
import com.opensource.i2pradio.ui.state.Way
import com.opensource.i2pradio.ui.theme.Look
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShellTest : RealAppTest() {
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

    /** Nobody who only wants to listen is told about routes. */
    private fun noStrip() = wait("No strip") { !states.route.value.needsStrip && !shown(SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion) and hasText(strip().title)) }

    @Test
    fun filledGreenNeverAppearsWithoutARuleThatProtects() {
        noStrip()
        play(near)
        noStrip()

        rule(AppRule.TOR)
        see(R.string.route_tor_required_others)
        filledGreen("A rule while something plays directly and Tor is down", false)
        torRuns()
        wait("The rule") { states.route.value.directory == Way.TOR }
        see(R.string.route_now_direct)
        filledGreen("Tor runs, but the station still plays directly", false)

        // Played again it goes through Tor.
        play(far)
        see(R.string.route_all_tor)
        filledGreen("Everything through Tor", true)
        assertTrue("radio.invalid" in tor!!.asked)

        rule(AppRule.NONE)
        noStrip()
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
            PreferencesHelper.setCustomProxy(context, ProxySettings("127.0.0.1", proxy.port, "SOCKS5"))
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
        see(R.string.route_now_direct)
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
        // By itself, as from the player.
        phase(Phase.PLAYING)
        assertTrue("radio.invalid" in tor!!.asked)
        rule.onNode(hasContentDescription(text(R.string.cd_stop)) and isButton()).performClick()
        phase(Phase.STOPPED)
        // It stays, to be played again, until it is pulled down.
        rule.onNode(hasContentDescription(far.name, substring = true) and isButton()).performTouchInput { swipeDown(durationMillis = 200) }
        phase(Phase.NOTHING)
        wait("No mini player") { !shown(hasContentDescription(far.name, substring = true)) }
    }

    /** What another app can put in, whose class is not known here. */
    @Test
    fun anExtraThatCannotBeReadDoesNotEndTheApp() {
        val parcel = Parcel.obtain()
        val foreign = try {
            // As a Bundle is written: its length, a mark, the number of its values, a name, and the mark of a Parcelable with its class.
            parcel.writeInt(0)
            parcel.writeInt(0x4C444E42)
            val start = parcel.dataPosition()
            parcel.writeInt(1)
            parcel.writeString("x")
            parcel.writeInt(4)
            // Since Android 13 the length of the value stands before it.
            val length = parcel.dataPosition()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) parcel.writeInt(0)
            val value = parcel.dataPosition()
            parcel.writeString("evil.app.Poison")
            val end = parcel.dataPosition()
            if (value > length) {
                parcel.setDataPosition(length)
                parcel.writeInt(end - value)
            }
            parcel.setDataPosition(0)
            parcel.writeInt(end - start)
            parcel.setDataPosition(0)
            parcel.readBundle(null)!!
        } finally {
            parcel.recycle()
        }
        var own: Intent? = null
        screen.onActivity {
            own = it.intent
            test.callActivityOnNewIntent(it, Intent(it, MainActivity::class.java).replaceExtras(foreign))
        }
        link(MainActivity.TAB_SETTINGS, MainActivity.SETTINGS_SECTION_TOR)
        onTab()
        // By this one the test finds its screen again.
        screen.onActivity { it.intent = own }
    }

    @Test
    fun startTorOnTheStripPlaysTheStationThatWasRefused() {
        rule(AppRule.TOR)
        play(far, until = Phase.BLOCKED)
        see(R.string.route_start_tor)
        tor = FakeSocks(9050, server.url.substringAfterLast(':').toInt())
        rule.onAllNodes(hasText(text(R.string.route_start_tor)) and isButton()).onFirst().performClick()
        phase(Phase.PLAYING)
        assertTrue("radio.invalid" in tor!!.asked)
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

    /** The page about the connection is open, and shows Tor as it is. */
    private fun thePageShowsTor(on: Boolean) {
        onTab()
        see(R.string.conn_title)
        see(if (on) R.string.conn_tor_stops_all else R.string.sheet_tor_not_connected)
        gone(if (on) R.string.sheet_tor_not_connected else R.string.conn_tor_stops_all)
    }

    private fun onTab() = wait("The settings") { screenValue { it.findViewById<View>(R.id.connectionPages)?.isShown == true } }

    @Test
    fun anOpenedSettingsPageFollowsTheSheetAndTouchesNothingWhenItComesBack() {
        torRuns()
        PreferencesHelper.setEmbeddedTorEnabled(context, true)
        PreferencesHelper.setCustomProxy(context, ProxySettings("10.9.8.7", 1081))
        rule(AppRule.TOR)
        see(R.string.route_all_tor)
        link(MainActivity.TAB_SETTINGS, MainActivity.SETTINGS_SECTION_TOR)
        thePageShowsTor(true)

        // Stopped from another place, the page is still there.
        link(MainActivity.TAB_LIBRARY)
        openSheet()
        tap(R.string.cd_stop)
        tap(R.string.sheet_stop_tor)
        wait("Tor stopped") { !TorManager.isConnected() }
        screen.recreate()
        theSettingsAreUntouched(torOn = false)
        link(MainActivity.TAB_SETTINGS)
        thePageShowsTor(false)
        theSettingsAreUntouched(torOn = false)

        link(MainActivity.TAB_LIBRARY)
        openBlockedSheet()
        rule.onNode(hasText(text(R.string.route_start_tor)) and hasAnyAncestorSheet()).performClick()
        wait("Tor again") { TorManager.isConnected() }
        // Without making the screen again.
        link(MainActivity.TAB_SETTINGS)
        thePageShowsTor(true)
        theSettingsAreUntouched(torOn = true)

        link(MainActivity.TAB_LIBRARY)
        openSheet()
        tap(R.string.cd_stop)
        tap(R.string.sheet_stop_tor)
        wait("Tor stopped") { !TorManager.isConnected() }
        link(MainActivity.TAB_SETTINGS)
        thePageShowsTor(false)
        // Started on the page itself, below the button of the strip.
        rule.onAllNodes(hasText(text(R.string.route_start_tor)) and isButton()).onLast().performClick()
        wait("Tor again") { TorManager.isConnected() }
        thePageShowsTor(true)
        screen.recreate()
        thePageShowsTor(true)
        theSettingsAreUntouched(torOn = true)
    }

    private fun openBlockedSheet() {
        screen.onActivity { it.openRoute() }
        see(R.string.sheet_change)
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
        val chip = hasContentDescription(context.resources.getQuantityString(R.plurals.mini_timer_said, 30, "30")) and isButton()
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
        val broken = near.copy(name = "Broken", proxyType = ProxyType.CUSTOM.name, useProxy = true, proxyHost = "", proxyPort = 0)
        // Only what is in the library can be edited.
        val library = RadioRepository(context)
        runBlocking { library.restoreStation(broken) }
        try {
            brokenIsRefusedAndEdited(broken, visits)
        } finally {
            runBlocking { library.deleteStation(broken) }
        }
    }

    private fun brokenIsRefusedAndEdited(broken: RadioStation, visits: Int) {
        play(broken, until = Phase.BLOCKED)
        see(R.string.route_station_invalid)
        assertEquals(StripLook.BLOCKED, strip().look)
        assertEquals(visits, server.visits.get())
        openSheet()
        see(R.string.sheet_station_invalid, "Broken")
        tap(R.string.sheet_edit_station)
        see(R.string.edit_title)
        wait("Its proxy") { shown(hasTestTag("host")) }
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
        for ((section, title) in listOf(MainActivity.SETTINGS_SECTION_TOR to R.string.conn_title, MainActivity.SETTINGS_SECTION_PROXY to R.string.conn_my_proxy)) {
            link(MainActivity.TAB_SETTINGS, section)
            wait(section) { shown(hasText(text(title)) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)) }
            onTab()
            assertFalse(playerShown())
            // The list under the page can neither be seen nor read aloud.
            assertFalse(screenValue { it.findViewById<View>(R.id.settingsPages).isShown })
        }
        // The page also closes for a link to one of the settings.
        val pages = listOf(MainActivity.SETTINGS_SECTION_ANDROID_AUTO to R.string.set_auto_title, MainActivity.SETTINGS_SECTION_PRIVACY to R.string.set_privacy)
        for ((section, title) in pages) {
            link(MainActivity.TAB_SETTINGS, section)
            onTab(R.string.tab_settings)
            assertFalse(playerShown())
            wait(section) { shown(hasText(text(title)) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)) }
            assertFalse(screenValue { it.findViewById<View>(R.id.connectionPages).isShown })
            assertTrue(screenValue { it.findViewById<View>(R.id.settingsPages).isShown })
        }
        // Scrolled to the part that the link is for
        for ((section, title) in listOf(MainActivity.SETTINGS_SECTION_PRIVACY to R.string.prv_contact, MainActivity.SETTINGS_SECTION_HISTORY to R.string.prv_stays)) {
            link(MainActivity.TAB_SETTINGS, section)
            fun scroll() = screenValue { ViewModelProvider(it)[SettingsModel::class.java].scroll }
            wait("Scrolled to $section") {
                val at = rule.onAllNodes(hasText(text(title))).fetchSemanticsNodes(false).singleOrNull()?.positionInRoot?.y
                val header = rule.onAllNodes(hasText(text(R.string.set_privacy)) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)).fetchSemanticsNodes(false).singleOrNull()
                at != null && header != null && scroll().value > 0 && (at < header.boundsInRoot.bottom + 200 || !scroll().canScrollForward)
            }
            rule.onNode(hasText(text(title))).assertIsDisplayed()
        }
        link(MainActivity.TAB_LIBRARY)
        onTab(R.string.tab_radios)
    }

    @Test
    fun aTorStationNamesTorWithoutARule() {
        torRuns()
        play(hidden)
        assertEquals(Way.TOR, states.playback.value.way)
        noStrip()
        openSheet()
        see(R.string.sheet_through_tor)
    }
}
