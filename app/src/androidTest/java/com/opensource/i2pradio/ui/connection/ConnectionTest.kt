package com.opensource.i2pradio.ui.connection

import android.content.Intent
import android.view.View
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModelProvider
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import coil.ImageLoader
import coil.request.ImageRequest
import com.opensource.i2pradio.MainActivity
import com.opensource.i2pradio.PlayIntentFactory
import com.opensource.i2pradio.R
import com.opensource.i2pradio.RadioService
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.data.RadioRepository
import com.opensource.i2pradio.net.ForceFlags
import com.opensource.i2pradio.net.LogoOwner
import com.opensource.i2pradio.net.ProxySettings
import com.opensource.i2pradio.recording.RecordingPhase
import com.opensource.i2pradio.recording.RecordingScheduler
import com.opensource.i2pradio.tor.TorManager
import com.opensource.i2pradio.ui.FakeSocks
import com.opensource.i2pradio.ui.LocalServer
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.RealAppTest
import com.opensource.i2pradio.ui.ownPasswordFile
import com.opensource.i2pradio.ui.state.AppRule
import com.opensource.i2pradio.ui.state.Phase
import com.opensource.i2pradio.ui.state.Way
import com.opensource.i2pradio.ui.state.title
import com.opensource.i2pradio.ui.withoutReadableProxyPassword
import com.opensource.i2pradio.util.SecureImageLoader
import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The page "How the app connects" and the page of the proxy, in the real app. */
@RunWith(AndroidJUnit4::class)
class ConnectionTest : RealAppTest() {
    private val mine = ProxySettings("10.9.8.7", 1081, "SOCKS5", "me", "secret", "DIGEST", 45)
    private val stored get() = PreferencesHelper.getForceFlags(context)
    private val port get() = server.url.substringAfterLast(':').toInt()

    private fun openRules() {
        link(MainActivity.TAB_SETTINGS, MainActivity.SETTINGS_SECTION_TOR)
        see(R.string.conn_stops)
    }

    private fun openProxy() {
        link(MainActivity.TAB_SETTINGS, MainActivity.SETTINGS_SECTION_PROXY)
        see(R.string.conn_host)
    }

    /** The Keystore is back when the user saves another port. */
    @Test
    fun savingThePageOfTheProxyKeepsAPasswordThatItCouldNotShow() {
        // The keyboard moves the page after typing, and a touch can then miss the button.
        fun save() = rule.onNode(hasTestTag("save")).performSemanticsAction(SemanticsActions.OnClick)
        PreferencesHelper.setCustomProxy(context, mine.copy(password = "secret"))
        withoutReadableProxyPassword(context) {
            openProxy()
            see(R.string.proxy_password_unreadable)
        }
        type("port", "8118")
        // Typed and taken back is not typed
        type("password", "x")
        gone(R.string.proxy_password_unreadable)
        type("password", "")
        save()
        wait("The port") { PreferencesHelper.getCustomProxyPort(context) == 8118 }
        assertEquals("secret", PreferencesHelper.getCustomProxyPassword(context))
        // Otherwise the next lines could still find the page that is about to leave
        gone(R.string.conn_host)

        // A readable one that is taken away is gone.
        openProxy()
        type("password", "")
        save()
        wait("The empty password") { PreferencesHelper.getCustomProxyPassword(context).isEmpty() }
        assertEquals(8118, PreferencesHelper.getCustomProxyPort(context))
    }

    private fun answer(text: Int) = wait("The question") { runCatching { onView(withText(text)).inRoot(isDialog()).perform(click()) }.isSuccess }

    /** The phone has lost the key of the old passwords. Without a way out no proxy could ever have a password again. */
    @Test
    fun aNewPasswordCanReplaceOnesThatNobodyCanRead() {
        fun saveNew() {
            openProxy()
            see(R.string.proxy_password_unreadable)
            type("password", "new")
            rule.onNode(hasTestTag("save")).performSemanticsAction(SemanticsActions.OnClick)
        }
        PreferencesHelper.setCustomProxy(context, mine)
        withoutReadableProxyPassword(context) {
            saveNew()
            answer(android.R.string.cancel)
            gone(R.string.conn_host)
            assertNull(ownPasswordFile(context))
            assertNull(PreferencesHelper.getCustomProxyPasswordOrNull(context))

            saveNew()
            // Turned or left, it still waits for the answer
            screen.recreate()
            answer(R.string.proxy_passwords_replace)
            wait("The new password") { PreferencesHelper.getCustomProxy(context) == mine.copy(password = "new") }
            assertNotNull(ownPasswordFile(context))
        }
        assertEquals("secret", PreferencesHelper.getCustomProxyPassword(context))
    }

    private fun line(rule: AppRule) = hasText(text(rule.title)) and isSelectable()
    private fun choose(rule: AppRule) { this.rule.onNode(line(rule)).performScrollTo().performClick() }
    private fun chosen(rule: AppRule) = wait("$rule is chosen") { shown(line(rule) and isSelected()) }
    private fun type(tag: String, words: String) = rule.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag(tag))).performScrollTo().performTextReplacement(words)
    private fun press(tag: String) = rule.onNode(hasTestTag(tag)).performScrollTo().performClick()
    private fun pageShown() = screenValue { it.findViewById<View>(R.id.connectionPages)?.isShown == true }

    @Test
    fun everyRuleIsStoredAsItsFlagAndNeitherItNorTorTouchesTheProxy() {
        torRuns()
        PreferencesHelper.setCustomProxy(context, mine)
        openRules()
        chosen(AppRule.NONE)
        for (next in listOf(
            AppRule.TOR, AppRule.PROXY, AppRule.TOR_AND_I2P, AppRule.PROXY_TOR_AND_I2P, AppRule.TOR, AppRule.NONE, AppRule.PROXY_TOR_AND_I2P, AppRule.PROXY, AppRule.NONE
        )) {
            choose(next)
            chosen(next)
            assertEquals(next.flags, stored)
            assertEquals(mine, PreferencesHelper.getCustomProxy(context))
            assertTrue("$next leaves Tor on", TorManager.isConnected() && PreferencesHelper.isEmbeddedTorEnabled(context))
        }

        // Tor off and on again under a rule: neither the rule nor the proxy changes.
        choose(AppRule.TOR)
        see(R.string.conn_tor_stops_all)
        rule.onNode(hasText(text(R.string.cd_stop)) and isButton()).performScrollTo().performClick()
        see(R.string.sheet_stop_title)
        assertTrue(TorManager.isConnected())
        tap(R.string.sheet_stop_tor)
        wait("Tor stopped") { !TorManager.isConnected() }
        gone(R.string.sheet_stop_title)
        assertEquals(AppRule.TOR.flags, stored)
        assertEquals(mine, PreferencesHelper.getCustomProxy(context))
        see(R.string.sheet_tor_not_connected)
        play(far, until = Phase.BLOCKED)
        screen.onActivity { it.doAboutTor(com.opensource.i2pradio.ui.state.SheetAction.START_TOR) }
        wait("Tor again") { TorManager.isConnected() }
        assertEquals(AppRule.TOR.flags, stored)
        assertEquals(mine, PreferencesHelper.getCustomProxy(context))
    }

    /** Old versions could store more than one flag. Looking at the page must not change them. */
    @Test
    fun contradictingFlagsShowTheRuleInForceAndStayUntilItIsChosen() {
        torRuns()
        PreferencesHelper.setCustomProxy(context, mine)
        openRules()
        for (bits in 0..15) {
            val flags = ForceFlags(bits and 1 != 0, bits and 2 != 0, bits and 4 != 0, bits and 8 != 0)
            PreferencesHelper.setForceFlags(context, flags)
            chosen(AppRule.of(flags))
            assertEquals(flags, stored)
        }
        play(far)
        val visits = server.visits.get()
        choose(AppRule.TOR)
        wait("One flag") { stored == AppRule.TOR.flags }
        Thread.sleep(1_000)
        assertEquals("Nothing changed for what plays", Phase.PLAYING, states.playback.value.phase)
        assertEquals(visits, server.visits.get())
    }

    @Test
    fun aNewRuleStopsPlaybackAndItsRecordingAndTellsTheSchedules() {
        torRuns()
        play(near)
        main {
            context.startService(
                Intent(context, RadioService::class.java).setAction(RadioService.ACTION_START_RECORDING).putExtra(PlayIntentFactory.STATION_NAME, near.name)
            )
        }
        wait("Recording") { states.playback.value.recording?.phase == RecordingPhase.RECORDING }
        openRules()
        val told = RecordingScheduler.changes.value
        choose(AppRule.TOR)
        phase(Phase.STOPPED)
        wait("Saved") { states.playback.value.lastRecording?.files?.isNotEmpty() == true }
        states.playback.value.lastRecording!!.files.forEach {
            context.contentResolver.delete(
                android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, "_display_name = ?", arrayOf(it.path.substringAfterLast('/'))
            )
        }
        wait("The schedules") { RecordingScheduler.changes.value > told }
        play(far)
        assertEquals(Way.TOR, states.playback.value.way)
        assertTrue("radio.invalid" in tor!!.asked)
    }

    @Test
    fun aTorRuleWithoutTorIsStoredBlocksAndShowsWhatHelps() {
        openRules()
        choose(AppRule.TOR)
        wait("One flag") { stored == AppRule.TOR.flags }
        see(R.string.sheet_change)
        see(R.string.sheet_no_fallback)
        val visits = server.visits.get()
        play(near, until = Phase.BLOCKED)
        assertEquals(visits, server.visits.get())
    }

    @Test
    fun aProxyRuleWithoutAProxyOpensItsPageAndBlocksUntilThereIsOne() {
        openRules()
        choose(AppRule.PROXY)
        see(R.string.conn_host)
        see(R.string.conn_proxy_blocks, text(R.string.route_all_proxy))
        assertEquals(AppRule.PROXY.flags, stored)
        val visits = server.visits.get()
        play(near, until = Phase.BLOCKED)
        assertEquals(visits, server.visits.get())

        // Without an address nothing is saved.
        press("save")
        see(R.string.error_proxy_host_required)
        assertEquals("", PreferencesHelper.getCustomProxyHost(context))

        FakeSocks(0, port).use { proxy ->
            rule.onNode(hasText("SOCKS5") and isSelectable()).performScrollTo().performClick()
            type("host", "127.0.0.1")
            type("port", "${proxy.port}")
            press("test")
            see(R.string.conn_test_works)
            assertTrue(ProxyCheck.HOST in proxy.asked)
            assertEquals("A test saves nothing", "", PreferencesHelper.getCustomProxyHost(context))
            press("save")
            see(R.string.conn_stops)
            assertEquals(ProxySettings("127.0.0.1", proxy.port, "SOCKS5", connectionTimeoutSeconds = 30), PreferencesHelper.getCustomProxy(context))
            play(far)
            assertEquals(Way.PROXY, states.playback.value.way)
            assertTrue("radio.invalid" in proxy.asked)

            // Cleared, the rule stays and nothing falls back.
            openProxy()
            rule.onNode(hasText(text(R.string.conn_clear)) and isButton()).performScrollTo().performClick()
            see(R.string.conn_clear_title)
            assertEquals(Phase.PLAYING, states.playback.value.phase)
            rule.onNode(hasText(text(R.string.conn_clear)) and isButton() and hasAnyAncestorSheet()).performClick()
            phase(Phase.STOPPED)
            assertEquals(NO_PROXY, PreferencesHelper.getCustomProxy(context))
            assertEquals(AppRule.PROXY.flags, stored)
            see(R.string.conn_proxy_blocks, text(R.string.route_all_proxy))
            val before = server.visits.get()
            play(near, until = Phase.BLOCKED)
            assertEquals(before, server.visits.get())
        }
    }

    @Test
    fun savingAProxyThatNoRuleUsesSwitchesNothing() {
        torRuns()
        PreferencesHelper.setEmbeddedTorEnabled(context, true)
        play(near)
        openProxy()
        see(R.string.conn_saving)
        type("host", "10.9.8.7")
        type("user", "me")
        type("password", "secret")
        press("save")
        see(R.string.conn_stops)
        assertEquals(ProxySettings("10.9.8.7", 8080, "HTTP", "me", "secret", "NONE", 30), PreferencesHelper.getCustomProxy(context))
        assertEquals(ForceFlags(), stored)
        assertTrue(PreferencesHelper.isEmbeddedTorEnabled(context) && TorManager.isConnected())
        Thread.sleep(500)
        assertEquals(Phase.PLAYING, states.playback.value.phase)
    }

    @Test
    fun underATorRuleTheProxyIsNotTested() {
        torRuns()
        FakeSocks(0, port).use { proxy ->
            PreferencesHelper.setCustomProxy(context, ProxySettings("127.0.0.1", proxy.port, "SOCKS5"))
            rule(AppRule.TOR_AND_I2P)
            openProxy()
            see(R.string.conn_test_not_now, text(R.string.conn_tor_i2p))
            assertFalse(shown(hasTestTag("test")))
            // Also not by a touch that came just before the rule.
            screen.onActivity { ViewModelProvider(it)[ConnectionModel::class.java].check() }
            Thread.sleep(1_500)
            assertEquals(emptyList<String>(), proxy.asked.toList())
        }
    }

    /** The password is stored apart from the rest, and nothing else changes here. */
    @Test
    fun aNewPasswordAloneIsKnownToTheRulesPage() {
        FakeSocks(0, port).use { proxy ->
            PreferencesHelper.setCustomProxy(context, ProxySettings("127.0.0.1", proxy.port, "SOCKS5", "me", "wrong", "NONE", 30))
            openRules()
            wait("Not tested") { shown(hasText(text(R.string.conn_not_tested), substring = true)) }
            openProxy()
            type("password", "right")
            press("test")
            see(R.string.conn_test_works)
            press("save")
            see(R.string.conn_stops)
            wait("Tested") { !shown(hasText(text(R.string.conn_not_tested), substring = true)) }
            assertTrue(shown(hasText(text(R.string.conn_worked, "").trim(), substring = true)))
        }
    }

    /** A logo can wait for the disk or a thread while the rule changes. */
    @Test
    fun aLogoThatWaitedIsNotSentThroughTheProxyOfAnOldRule() = LocalServer.status(404).use { site ->
        val port = site.url.substringAfterLast(':').toInt()
        FakeSocks(0, port).use { old ->
            FakeSocks(0, port).use { new ->
                val proxy = ProxySettings("127.0.0.1", old.port, "SOCKS5")
                fun url() = "http://logo.invalid/${System.nanoTime()}.png"
                fun loader(hidden: Boolean = false) = SecureImageLoader.getImageLoader(context, url(), LogoOwner(hidden))
                fun load(loader: ImageLoader) {
                    runBlocking { loader.execute(ImageRequest.Builder(context).data(url()).build()) }
                }
                fun begin(rule: AppRule = AppRule.PROXY) {
                    PreferencesHelper.setCustomProxy(context, proxy)
                    rule(rule)
                }

                begin()
                load(loader())
                assertEquals("The rule that holds lets it through", listOf("logo.invalid"), old.asked.toList())
                old.asked.clear()

                for (next in AppRule.entries - AppRule.PROXY) for (hidden in listOf(false, true)) {
                    begin()
                    val waiting = loader(hidden)
                    rule(next)
                    load(waiting)
                    assertEquals("$next, $hidden", emptyList<String>(), old.asked.toList())
                }
                for (other in listOf(proxy.copy(port = new.port), proxy.copy(password = "new"), NO_PROXY)) {
                    begin()
                    val waiting = loader()
                    PreferencesHelper.setCustomProxy(context, other)
                    load(waiting)
                    assertEquals("$other", emptyList<String>(), old.asked.toList() + new.asked)
                }
                // And from no rule to one: neither directly nor through the usual port of Tor.
                rule(AppRule.NONE)
                val visits = site.visits.get()
                val direct = SecureImageLoader.getImageLoader(context, site.url, LogoOwner(isHidden = false))
                begin()
                runBlocking { direct.execute(ImageRequest.Builder(context).data("${site.url}/${System.nanoTime()}.png").build()) }
                assertEquals(visits, site.visits.get())
            }
        }
    }

    @Test
    fun theWayToSignInIsOnlyAskedWhereItCounts() {
        val signIn = hasText(text(R.string.conn_sign_in))
        PreferencesHelper.setCustomProxy(context, ProxySettings("10.9.8.7", 8080, "HTTP", "me", "secret", "NONE", 30))
        openProxy()
        wait("The way that is in effect") { shown(signIn and hasText(text(R.string.default_auth_basic))) }
        rule.onNode(signIn).performScrollTo().performClick()
        wait("Its choice") { shown(hasText(text(R.string.default_auth_basic)) and isSelectable() and isSelected()) }
        rule.onNode(hasText(text(R.string.default_auth_digest)) and isSelectable()).performClick()
        wait("Digest") { shown(signIn and hasText(text(R.string.default_auth_digest))) }
        rule.onNode(hasText("SOCKS5") and isSelectable()).performScrollTo().performClick()
        wait("SOCKS has its own way") { !shown(signIn) }
        rule.onNode(hasText("HTTP") and isSelectable()).performScrollTo().performClick()
        wait("HTTP") { shown(signIn) }
        type("user", "")
        type("password", "")
        wait("No login") { !shown(signIn) }
    }

    @Test
    fun anotherLookForI2pIsShownAlsoWhenNothingChanged() {
        openRules()
        rule.onNode(hasText(text(R.string.way_i2p)) and isButton()).performScrollTo().performClick()
        val state = hasAnyAncestorSheet() and SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion)
        val off = state and hasText(text(R.string.i2p_status_unavailable))
        wait("Not running") { shown(off) }
        rule.mainClock.autoAdvance = false
        try {
            rule.onNode(hasText(text(R.string.conn_i2p_check)) and isButton()).performClick()
            rule.mainClock.advanceTimeBy(300)
            assertTrue("It looks", shown(state and hasText(text(R.string.i2p_status_checking))))
        } finally {
            rule.mainClock.autoAdvance = true
        }
        wait("Still not running") { shown(off) }
    }

    @Test
    fun theQuestionOfThePageSurvivesANewScreenAndEndsWithItsAnswer() {
        torRuns()
        rule(AppRule.TOR)
        askToStop()
        screen.recreate()
        see(R.string.sheet_stop_title)
        tap(R.string.sheet_keep_tor)
        gone(R.string.sheet_stop_title)
        assertFalse(shown(hasText(text(R.string.sheet_change))))
        assertTrue(TorManager.isConnected())
    }

    @Test
    fun aQuestionThatWasLeftIsNotAskedByTheStrip() {
        torRuns()
        rule(AppRule.TOR)
        // Tor drops while it is open, and the sheet that is left leads to the rules.
        askToStop()
        torDies()
        gone(R.string.sheet_stop_title)
        tap(R.string.sheet_change)
        gone(R.string.sheet_change)
        torRuns()
        see(R.string.route_all_tor)
        openSheet()
        assertFalse(shown(hasText(text(R.string.sheet_stop_title))))
        // A link comes while it is open.
        link(MainActivity.TAB_LIBRARY)
        gone(R.string.sheet_change)
        askToStop()
        link(MainActivity.TAB_LIBRARY)
        gone(R.string.sheet_stop_title)
        openSheet()
        assertFalse(shown(hasText(text(R.string.sheet_stop_title))))
    }

    private fun askToStop() {
        openRules()
        see(R.string.conn_tor_stops_all)
        rule.onNode(hasText(text(R.string.cd_stop)) and isButton()).performScrollTo().performClick()
        see(R.string.sheet_stop_title)
    }

    @Test
    fun whatIsTypedIsOnlyThrownAwayAfterAQuestion() {
        PreferencesHelper.setCustomProxy(context, mine)
        openProxy()
        type("host", "10.1.1.1")
        screen.recreate()
        wait("What was typed") { shown(hasText("10.1.1.1")) }
        back()
        see(R.string.edit_discard_title)
        tap(R.string.edit_keep)
        gone(R.string.edit_discard_title)
        // A link leads away, and what was typed waits.
        link(MainActivity.TAB_LIBRARY)
        openProxy()
        wait("What was typed") { shown(hasText("10.1.1.1")) }
        back()
        see(R.string.edit_discard_title)
        tap(R.string.edit_discard)
        see(R.string.conn_stops)
        assertEquals(mine, PreferencesHelper.getCustomProxy(context))
        openProxy()
        wait("What is stored") { shown(hasText("10.9.8.7")) }
    }

    @Test
    fun backGoesFromTheProxyToTheRulesToTheListToTheLibrary() {
        link(MainActivity.TAB_SETTINGS)
        wait("The list") { shown(hasText(text(R.string.button_change)) and isButton()) }
        rule.onNode(hasText(text(R.string.button_change)) and isButton()).performClick()
        see(R.string.conn_stops)
        assertEquals("No bar under a page", View.GONE, screenValue { it.findViewById<View>(R.id.dock).visibility })
        rule.onNode(hasText(text(R.string.conn_my_proxy)) and isButton()).performScrollTo().performClick()
        see(R.string.conn_host)
        back()
        see(R.string.conn_stops)
        assertTrue(pageShown())
        back()
        wait("The list") { !pageShown() }
        onTab(R.string.tab_settings)
        assertEquals(View.VISIBLE, screenValue { it.findViewById<View>(R.id.dock).visibility })
        back()
        onTab(R.string.tab_radios)
    }

    @Test
    fun theRuleForTorCountsTheI2pStationsThatCannotPlay() {
        torRuns()
        val library = RadioRepository(context)
        val before = runBlocking { library.getAllStationsSync() }
        val added = runBlocking {
            listOf("http://aaa.b32.i2p/", "http://bbb.i2p:8000/live").map {
                library.insertStation(far.copy(id = 0, name = it, streamUrl = it, proxyType = ProxyType.I2P.name, useProxy = true, proxyHost = "127.0.0.1", proxyPort = 4444))
            }
        }
        try {
            fun warning(count: Int) = String.format(Locale.ROOT, context.resources.getQuantityString(R.plurals.conn_i2p_lost, count), "$count")
            val count = before.count { ".i2p" in it.streamUrl.lowercase() } + 2
            openRules()
            assertFalse(shown(hasText(".i2p station", substring = true) and isSelected()))
            choose(AppRule.TOR)
            wait(warning(count)) { shown(hasText(warning(count)) and line(AppRule.TOR)) }
            choose(AppRule.TOR_AND_I2P)
            wait("No warning") { !shown(hasText(warning(count))) }
        } finally {
            runBlocking { added.forEach { library.deleteStation(library.getStationById(it)!!) } }
        }
    }

    @Test
    fun theCounterIsOnlyResetAfterAQuestion() {
        PreferencesHelper.addBandwidthUsage(context, 5L * 1024 * 1024)
        openRules()
        fun session() = PreferencesHelper.getSessionBandwidthUsage(context)
        assertTrue(session() > 0)
        val total = PreferencesHelper.getTotalBandwidthUsage(context)
        rule.onNode(hasText(text(R.string.conn_data)) and isButton()).performScrollTo().performClick()
        tap(R.string.dialog_reset_session_bandwidth)
        see(R.string.reset_bandwidth_message)
        assertTrue(session() > 0)
        tap(R.string.button_reset)
        wait("Zero") { shown(hasText("0 B", substring = true) and hasAnyAncestorSheet()) }
        assertEquals(0, session())
        assertEquals(total, PreferencesHelper.getTotalBandwidthUsage(context))
    }
}
