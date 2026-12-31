package com.opensource.i2pradio.ui

import com.opensource.i2pradio.net.ProxySettings
import android.content.Context
import android.content.Intent
import android.view.View
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.opensource.i2pradio.MainActivity
import com.opensource.i2pradio.PlayIntentFactory
import com.opensource.i2pradio.R
import com.opensource.i2pradio.RadioService
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.tor.TorManager
import com.opensource.i2pradio.tor.TorManager.TorState
import com.opensource.i2pradio.tor.TorService
import com.opensource.i2pradio.ui.state.AppRule
import com.opensource.i2pradio.ui.state.Phase
import com.opensource.i2pradio.ui.state.RadioStates
import com.opensource.i2pradio.ui.state.StripLook
import java.net.InetSocketAddress
import java.net.Socket
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule

/**
 * The settings are written a moment after they change. The last test of a run ends the app before
 * that, and what it had put back would be lost for every run after it.
 */
fun writeSettings(context: Context) {
    check(context.getSharedPreferences("DeutsiaRadioPrefs", Context.MODE_PRIVATE).edit().commit())
}

/**
 * The real activity, the real service and the real TorManager. Tor is a SOCKS proxy at the port
 * where the app looks for it, so nothing else on the device may listen there, adb included.
 */
abstract class RealAppTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    protected val test = InstrumentationRegistry.getInstrumentation()
    protected val context = test.targetContext
    protected val states = RadioStates.get(context)
    protected val server = LocalServer.radio()

    // The name does not exist, so it can only be reached through a proxy.
    protected val far = RadioStation(id = 4711, name = "Far away", streamUrl = "http://radio.invalid/live.wav")
    protected val near = RadioStation(id = 4712, name = "Next door", streamUrl = "${server.url}/live.wav")
    protected val hidden = far.copy(id = 4713, name = "Hidden", proxyType = ProxyType.TOR.name, useProxy = true, proxyHost = "127.0.0.1", proxyPort = 9050)
    protected val before = PreferencesHelper.getCurrentStation(context)
    protected var tor: FakeSocks? = null
    protected lateinit var screen: ActivityScenario<MainActivity>

    @Before
    fun setUp() {
        assumeTrue("Something listens at port 9050", runCatching { Socket().use { it.connect(InetSocketAddress("127.0.0.1", 9050), 300) } }.isFailure)
        clean()
        // The debug build asks for notifications at the first start, over everything else.
        test.uiAutomation.executeShellCommand("pm grant ${context.packageName} android.permission.POST_NOTIFICATIONS").close()
        PreferencesHelper.saveCurrentStation(context, null)
        // Its note would stand over everything.
        PreferencesHelper.toldWhatMoved(context)
        PreferencesHelper.setShowsIntro(context, false)
        // After a key press the strip would have the focus, which tints its colours.
        test.setInTouchMode(true)
        screen = ActivityScenario.launch(MainActivity::class.java)
    }

    @After
    fun tearDown() {
        if (!::screen.isInitialized) return
        tell(RadioService.ACTION_STOP)
        clean()
        // First, or the app finds it again, and the next test begins with Tor.
        tor?.close()
        main { TorManager.stop() }
        screen.close()
        server.close()
        PreferencesHelper.saveCurrentStation(context, before)
        writeSettings(context)
    }

    protected fun clean() {
        rule(AppRule.NONE)
        PreferencesHelper.setEmbeddedTorEnabled(context, false)
        PreferencesHelper.setCustomProxy(context, ProxySettings(port = 8080))
    }

    protected fun rule(rule: AppRule) = PreferencesHelper.setForceFlags(context, rule.flags)

    protected fun main(what: () -> Unit) = test.runOnMainSync(what)
    protected fun tell(action: String) = main { context.startService(Intent(context, RadioService::class.java).setAction(action)) }
    protected fun text(id: Int, vararg args: Any) = context.getString(id, *args)

    protected fun torRuns() {
        tor = FakeSocks(9050, server.url.substringAfterLast(':').toInt())
        main { TorService.start(context) }
        wait("Tor") { TorManager.state == TorState.CONNECTED }
    }

    protected fun torDies() {
        tor?.close()
        tor = null
        main { TorManager.requestTorStatus(context) }
        wait("No Tor") { TorManager.state != TorState.CONNECTED }
    }

    protected fun play(station: RadioStation, until: Phase = Phase.PLAYING) {
        PreferencesHelper.saveCurrentStation(context, station)
        main { ContextCompat.startForegroundService(context, PlayIntentFactory.play(context, station)) }
        phase(until)
    }

    protected fun phase(phase: Phase) = wait("$phase") { states.playback.value.phase == phase }

    protected fun wait(what: String, done: () -> Boolean) = try {
        rule.waitUntil(20_000) { done() }
    } catch (e: Throwable) {
        throw AssertionError("$what never came: ${states.playback.value.phase}, ${states.route.value}, ${TorManager.state}", e)
    }

    protected fun shown(matcher: SemanticsMatcher) = rule.onAllNodes(matcher).fetchSemanticsNodes(false).isNotEmpty()
    protected fun see(id: Int, vararg args: Any) = wait(text(id, *args)) { shown(hasText(text(id, *args))) }
    protected fun gone(id: Int) = wait("The end of " + text(id)) { !shown(hasText(text(id))) }
    protected fun tap(id: Int) = rule.onNode(hasText(text(id)) and SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick)).performClick()
    protected fun openSheet() {
        // Without a rule or trouble there is no strip, and the player opens it.
        if (!states.route.value.needsStrip) {
            screen.onActivity { it.openRoute() }
            return see(R.string.sheet_change)
        }
        // Beside the button that a blocked strip has.
        rule.onNode(hasText(strip().title) and SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion))
            .performTouchInput { down(Offset(20f, height / 2f)); up() }
        see(R.string.sheet_change)
    }

    protected class Shown(val title: String, val look: StripLook)
    protected fun strip() = states.route.value.strip().let { Shown(text(it.title.id, *it.title.args.toTypedArray()), it.look) }

    protected fun hasAnyAncestorSheet() = hasAnyAncestor(SemanticsMatcher.keyIsDefined(SemanticsProperties.PaneTitle))

    protected fun isButton() = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)

    protected fun onTab(id: Int) = wait(text(id)) { shown(hasText(text(id)) and isSelectable() and isSelected()) }
    protected fun back() = screen.onActivity { it.onBackPressedDispatcher.onBackPressed() }
    protected fun playerShown() = screenValue { it.findViewById<View>(R.id.routeStrip).visibility != View.VISIBLE }
    protected fun <T> screenValue(read: (MainActivity) -> T): T {
        var value: T? = null
        screen.onActivity { value = read(it) }
        @Suppress("UNCHECKED_CAST") return value as T
    }

    protected fun link(tab: Int, section: String? = null) = screen.onActivity {
        it.startActivity(
            // The scenario knows its activity by the intent, which a link replaces.
            Intent(it.intent).setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MainActivity.EXTRA_SCROLL_TO_TAB, tab).putExtra(MainActivity.EXTRA_SETTINGS_SECTION, section)
        )
    }
}
