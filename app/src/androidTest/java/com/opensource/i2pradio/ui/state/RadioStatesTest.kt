package com.opensource.i2pradio.ui.state

import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.opensource.i2pradio.PlayIntentFactory
import com.opensource.i2pradio.R
import com.opensource.i2pradio.RadioService
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.tor.TorManager
import com.opensource.i2pradio.ui.LocalServer
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.gallery.GalleryActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/** The two flows in front of the real service, with a radio station on this device. */
class RadioStatesTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val states = RadioStates.get(context)
    private val server = LocalServer.radio()
    private val station = RadioStation(id = 4711, name = "Silence", streamUrl = "${server.url}/live.wav")
    private val stationBefore = PreferencesHelper.getCurrentStation(context)
    private val forceTorBefore = PreferencesHelper.isForceTorAll(context)
    private lateinit var screen: ActivityScenario<GalleryActivity>

    @Before
    fun setUp() {
        // A visible app may start its service.
        screen = ActivityScenario.launch(GalleryActivity::class.java)
        PreferencesHelper.setForceTorAll(context, false)
        PreferencesHelper.saveCurrentStation(context, station)
    }

    @After
    fun tearDown() {
        send(Intent(context, RadioService::class.java).setAction(RadioService.ACTION_STOP))
        PreferencesHelper.setForceTorAll(context, forceTorBefore)
        PreferencesHelper.saveCurrentStation(context, stationBefore)
        screen.close()
        server.close()
    }

    private fun send(intent: Intent) = InstrumentationRegistry.getInstrumentation().runOnMainSync {
        ContextCompat.startForegroundService(context, intent)
    }

    private suspend fun <T> StateFlow<T>.wait(what: String, accept: (T) -> Boolean): T = try {
        withTimeout(20_000) { first(accept) }
    } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
        throw AssertionError("$what never came, still $value", e)
    }

    @Test
    fun playingAndStoppingArriveWithTheRealRoute() = runBlocking(Dispatchers.Default) {
        val phases = mutableListOf<Phase>()
        val log = launch(Dispatchers.Main.immediate) { states.playback.collect { phases += it.phase } }
        states.playback.wait("Stopped") { it.phase == Phase.STOPPED && it.station?.id == station.id }
        send(PlayIntentFactory.play(context, station))
        val playing = states.playback.wait("Playing") { it.phase == Phase.PLAYING }
        assertEquals(Way.DIRECT, playing.way)
        val route = states.route.wait("The direct route") { it.now?.doing == Doing.PLAYING }
        assertEquals(R.string.route_direct, route.strip().title.id)
        assertEquals(Way.DIRECT, route.wayOf(station, current = true))
        send(Intent(context, RadioService::class.java).setAction(RadioService.ACTION_STOP))
        states.playback.wait("Stopped again") { it.phase == Phase.STOPPED && it.way == null }
        states.route.wait("Silence") { it.now?.doing == Doing.NOTHING }
        log.cancel()
        assertEquals(listOf(Phase.STOPPED, Phase.CONNECTING, Phase.PLAYING, Phase.STOPPED), phases.distinctUntilChanged())
    }

    @Test
    fun aTorRuleWithoutTorBlocksAndSendsNothing() = runBlocking(Dispatchers.Default) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync { TorManager.stop() }
        val log = launch(Dispatchers.Main.immediate) { states.route.collect {} }
        PreferencesHelper.setForceTorAll(context, true)
        val rule = states.route.wait("The rule") { it.rule == AppRule.TOR }
        assertEquals(Way.BLOCKED, rule.directory)
        send(PlayIntentFactory.play(context, station))
        val blocked = states.playback.wait("Blocked") { it.phase == Phase.BLOCKED }
        assertEquals(PlaybackError.TOR_NOT_CONNECTED, blocked.error)
        val route = states.route.wait("Refused") { it.now?.doing == Doing.REFUSED }
        assertEquals(StripLook.BLOCKED, route.strip().look)
        assertEquals(Way.BLOCKED, route.wayOf(station, current = true))
        assertEquals(0, server.visits.get())
        log.cancel()
    }

    private fun List<Phase>.distinctUntilChanged() = filterIndexed { i, phase -> i == 0 || this[i - 1] != phase }
}
