package com.opensource.i2pradio.ui.state

import com.opensource.i2pradio.net.ForceFlags
import android.content.Intent
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.opensource.i2pradio.PlayIntentFactory
import com.opensource.i2pradio.R
import com.opensource.i2pradio.RadioService
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.data.LibraryView
import com.opensource.i2pradio.data.RadioRepository
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.data.SortOrder
import com.opensource.i2pradio.recording.RecordingPhase
import com.opensource.i2pradio.tor.TorManager
import com.opensource.i2pradio.ui.LocalServer
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.gallery.GalleryActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

/** The two flows in front of the real service, with a radio station on this device. */
class RadioStatesTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val states = RadioStates.get(context)
    private val server = LocalServer.radio()
    private val station = RadioStation(id = 4711, name = "Silence", streamUrl = "${server.url}/live.wav")
    private val stationBefore = PreferencesHelper.getCurrentStation(context)
    private val portCheckBefore = TorManager.isPortOpen
    private val forceBefore = PreferencesHelper.getForceFlags(context)
    private val reconnectBefore = PreferencesHelper.isAutoReconnectEnabled(context)
    private lateinit var screen: ActivityScenario<GalleryActivity>

    @Before
    fun setUp() {
        // A visible app may start its service.
        screen = ActivityScenario.launch(GalleryActivity::class.java)
        PreferencesHelper.setForceFlags(context, ForceFlags())
        PreferencesHelper.saveCurrentStation(context, station)
    }

    @After
    fun tearDown() {
        send(Intent(context, RadioService::class.java).setAction(RadioService.ACTION_STOP))
        PreferencesHelper.setForceFlags(context, forceBefore)
        PreferencesHelper.setAutoReconnectEnabled(context, reconnectBefore)
        TorManager.isPortOpen = portCheckBefore
        PreferencesHelper.saveCurrentStation(context, stationBefore)
        screen.close()
        server.close()
    }

    /** The device may have a Tor of its own, which TorManager would find after a few seconds. */
    private fun tor(running: Boolean) {
        TorManager.isPortOpen = { _, _ -> running }
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            // A test that ended the service of Tor before this one also ended the look at the port.
            if (running) TorManager.initialize(context) else TorManager.stop()
        }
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
        // First, because a flow begins with its last value, and that is from before this test.
        states.playback.wait("Stopped") { it.phase == Phase.STOPPED && it.station?.id == station.id }
        val log = launch(Dispatchers.Main.immediate) { states.playback.collect { phases += it.phase } }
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
        tor(running = false)
        val log = launch(Dispatchers.Main.immediate) { states.route.collect {} }
        PreferencesHelper.setForceFlags(context, ForceFlags(torAll = true))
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

    /** Longer than the flows go on without anybody who collects them. */
    private fun leaveTheApp() = Thread.sleep(6_500)

    /** Everything that a screen sees from the moment it comes back. */
    private suspend fun comeBack(): List<PlaybackUiState> {
        val seen = mutableListOf<PlaybackUiState>()
        withContext(Dispatchers.Main.immediate) {
            val log = launch { states.playback.collect { seen += it } }
            delay(1_500)
            log.cancel()
        }
        return seen
    }

    @Test
    fun aBlockedStationIsStillBlockedAfterAWhileAway() = runBlocking(Dispatchers.Default) {
        tor(running = false)
        PreferencesHelper.setForceFlags(context, ForceFlags(torAll = true))
        send(PlayIntentFactory.play(context, station))
        states.playback.wait("Blocked") { it.phase == Phase.BLOCKED }
        leaveTheApp()
        val seen = comeBack()
        assertEquals(listOf(Phase.BLOCKED), seen.map { it.phase }.distinct())
        assertEquals(PlaybackError.TOR_NOT_CONNECTED, seen.last().error)
        val log = launch(Dispatchers.Main.immediate) { states.route.collect {} }
        assertEquals(StripLook.BLOCKED, states.route.wait("Refused") { it.now?.doing == Doing.REFUSED }.strip().look)
        // Tor connects, so nothing says "blocked" any more, although nobody pressed Play again.
        tor(running = true)
        val connected = states.route.wait("Tor") { it.now?.doing == Doing.NOTHING }
        assertEquals(StripLook.PROTECTED, connected.strip().look)
        assertEquals(Way.TOR, connected.wayOf(station, current = true))
        assertEquals(0, server.visits.get())
        log.cancel()
    }

    @Test
    fun aRefusalEndsWithTheRule() = runBlocking(Dispatchers.Default) {
        val log = launch(Dispatchers.Main.immediate) { states.route.collect {} }
        tor(running = false)
        PreferencesHelper.setForceFlags(context, ForceFlags(torAll = true))
        send(PlayIntentFactory.play(context, station))
        states.route.wait("Refused") { it.now?.doing == Doing.REFUSED }
        // Without the rule the station can be played, so nothing says "blocked" any more.
        PreferencesHelper.setForceFlags(context, ForceFlags())
        val free = states.route.wait("No refusal") { it.now?.doing == Doing.NOTHING }
        assertEquals(Way.DIRECT, free.wayOf(station, current = true))
        assertEquals(0, server.visits.get())
        log.cancel()
    }

    @Test
    fun aPlayingStationNeverLooksStoppedAfterAWhileAway() = runBlocking(Dispatchers.Default) {
        send(PlayIntentFactory.play(context, station))
        states.playback.wait("Playing") { it.phase == Phase.PLAYING }
        leaveTheApp()
        val seen = comeBack()
        assertTrue("$seen", seen.all { it.phase.onAir && it.way == Way.DIRECT })
    }

    @Test
    fun aTorStationWithoutTorIsBlockedAlsoWithoutARule() = runBlocking(Dispatchers.Default) {
        tor(running = false)
        // A playlist is asked for before the player starts. Nothing listens at port 1.
        val hidden = station.copy(
            streamUrl = "${server.url}/live.m3u", proxyType = ProxyType.TOR.name, useProxy = true, proxyHost = "127.0.0.1", proxyPort = 1
        )
        PreferencesHelper.saveCurrentStation(context, hidden)
        val log = launch(Dispatchers.Main.immediate) { states.route.collect {} }
        send(PlayIntentFactory.play(context, hidden))
        val route = states.route.wait("Refused") { it.now?.doing == Doing.REFUSED }
        assertEquals(StripLook.BLOCKED, route.strip().look)
        assertEquals(R.string.route_tor_failed, route.strip().title.id)
        assertEquals(Way.BLOCKED, route.wayOf(hidden, current = true))
        assertEquals(0, server.visits.get())
        log.cancel()
    }

    /** From a directory it plays without an id. Saved and then moved to Tor, it may not play on directly. */
    @Test
    fun aStationThatWasSavedWhileItPlaysFollowsItsNewWay() = runBlocking(Dispatchers.Default) {
        tor(running = false)
        send(PlayIntentFactory.play(context, station.copy(id = 0)))
        states.playback.wait("Playing") { it.phase == Phase.PLAYING }
        val visits = server.visits.get()
        send(PlayIntentFactory.stationSaved(context, station))
        assertEquals(Phase.PLAYING, states.playback.wait("The id") { it.station?.id == station.id }.phase)
        assertEquals("It plays on as before", visits, server.visits.get())
        val moved = station.copy(proxyType = ProxyType.TOR.name, useProxy = true, proxyHost = "127.0.0.1", proxyPort = 1)
        send(PlayIntentFactory.stationEdited(context, moved))
        states.playback.wait("Blocked") { it.phase == Phase.BLOCKED }
        delay(2_000)
        assertEquals(visits, server.visits.get())
    }

    /** The service may not have heard that it was saved, for example because the library had it all along. */
    @Test
    fun aStationWithoutAnIdFollowsAnEditOfItsAddress() = runBlocking(Dispatchers.Default) {
        tor(running = false)
        send(PlayIntentFactory.play(context, station.copy(id = 0)))
        states.playback.wait("Playing") { it.phase == Phase.PLAYING }
        val visits = server.visits.get()
        val moved = station.copy(proxyType = ProxyType.TOR.name, useProxy = true, proxyHost = "127.0.0.1", proxyPort = 1)
        send(PlayIntentFactory.stationEdited(context, moved))
        states.playback.wait("Blocked") { it.phase == Phase.BLOCKED }
        delay(2_000)
        assertEquals(visits, server.visits.get())
    }

    @Test
    fun aStationWithoutAnIdFollowsAnEditThatMovesItToAnotherAddress() = runBlocking(Dispatchers.Default) {
        tor(running = false)
        send(PlayIntentFactory.play(context, station.copy(id = 0)))
        states.playback.wait("Playing") { it.phase == Phase.PLAYING }
        val visits = server.visits.get()
        val moved = station.copy(
            streamUrl = "${server.url}/other.wav", proxyType = ProxyType.TOR.name, useProxy = true, proxyHost = "127.0.0.1", proxyPort = 1
        )
        send(PlayIntentFactory.stationEdited(context, moved, formerUrl = station.streamUrl))
        states.playback.wait("Blocked") { it.phase == Phase.BLOCKED && it.station?.id == moved.id }
        delay(2_000)
        assertEquals(visits, server.visits.get())
    }

    /** An import tells nobody but the library. */
    @Test
    fun aStationWithoutAnIdFollowsTheLibrary() = runBlocking(Dispatchers.Default) {
        tor(running = false)
        send(PlayIntentFactory.play(context, station.copy(id = 0)))
        states.playback.wait("Playing") { it.phase == Phase.PLAYING }
        val visits = server.visits.get()
        val library = RadioRepository(context)
        val id = library.insertStation(
            station.copy(id = 0, proxyType = ProxyType.TOR.name, useProxy = true, proxyHost = "127.0.0.1", proxyPort = 1)
        )
        try {
            states.playback.wait("Blocked") { it.phase == Phase.BLOCKED }
            delay(2_000)
            assertEquals(visits, server.visits.get())
        } finally {
            library.deleteStationsByIds(listOf(id))
        }
    }

    @Test
    fun aRecordingOfAnotherStationFollowsTheLibrary() = runBlocking(Dispatchers.Default) {
        tor(running = false)
        val library = RadioRepository(context)
        LocalServer.radio().use { other ->
            val id = library.insertStation(station.copy(id = 0, name = "Recording test", streamUrl = "${other.url}/live.wav"))
            val recorded = library.getStationById(id)!!
            try {
                send(PlayIntentFactory.play(context, recorded))
                states.playback.wait("Playing") { it.phase == Phase.PLAYING }
                val before = states.playback.value.lastRecording?.id
                send(
                    Intent(context, RadioService::class.java).setAction(RadioService.ACTION_START_RECORDING)
                        .putExtra(PlayIntentFactory.STATION_NAME, recorded.name)
                )
                states.playback.wait("Recording") { it.recording?.phase == RecordingPhase.RECORDING }
                send(PlayIntentFactory.play(context, station))
                states.playback.wait("The other station") { it.phase == Phase.PLAYING && it.station?.id == station.id }
                val visits = other.visits.get()
                library.updateStation(recorded.copy(proxyType = ProxyType.TOR.name, useProxy = true, proxyHost = "127.0.0.1", proxyPort = 1))
                val waiting = states.playback.wait("Waiting for Tor") { it.recording?.phase == RecordingPhase.WAITING }
                assertEquals(Phase.PLAYING, waiting.phase)
                delay(2_000)
                assertEquals(visits, other.visits.get())
                send(Intent(context, RadioService::class.java).setAction(RadioService.ACTION_STOP_RECORDING))
                delete(states.playback.wait("Saved") { it.lastRecording != null && it.lastRecording?.id != before }.lastRecording!!)
            } finally {
                library.deleteStationsByIds(listOf(id))
            }
        }
    }

    @Test
    fun aStationThatWasDeletedAndSavedAgainFollowsItsNewWay() = runBlocking(Dispatchers.Default) {
        tor(running = false)
        send(PlayIntentFactory.play(context, station))
        states.playback.wait("Playing") { it.phase == Phase.PLAYING }
        val visits = server.visits.get()
        val again = station.copy(id = 4713)
        PreferencesHelper.saveCurrentStation(context, again)
        send(PlayIntentFactory.stationSaved(context, again, former = station.id))
        assertEquals(Phase.PLAYING, states.playback.wait("The new id") { it.station?.id == again.id }.phase)
        send(PlayIntentFactory.stationEdited(context, again.copy(proxyType = ProxyType.TOR.name, useProxy = true, proxyHost = "127.0.0.1", proxyPort = 1)))
        states.playback.wait("Blocked") { it.phase == Phase.BLOCKED }
        delay(2_000)
        assertEquals(visits, server.visits.get())
    }

    @Test
    fun aPlaylistIsAskedAgainWhenItsServerIsGone(): Unit = runBlocking(Dispatchers.Default) {
        PreferencesHelper.setAutoReconnectEnabled(context, true)
        val old = LocalServer.shortRadio(seconds = 3)
        val named = java.util.concurrent.atomic.AtomicReference("${old.url}/live.mp3")
        LocalServer.radio { if (it.endsWith(".m3u")) named.get().toByteArray() else null }.use { list ->
            send(PlayIntentFactory.play(context, station.copy(streamUrl = "${list.url}/list.m3u")))
            states.playback.wait("Playing") { it.phase == Phase.PLAYING }
            named.set("${list.url}/new.wav")
            old.close()
            withTimeout(60_000) { while ("/new.wav" !in list.paths) delay(200) }
            states.playback.wait("Playing again") { it.phase == Phase.PLAYING }
        }
    }

    @Test
    fun theStationThatPlaysCountsAndNotTheStoredOne() = runBlocking(Dispatchers.Default) {
        val log = launch(Dispatchers.Main.immediate) { states.route.collect {} }
        PreferencesHelper.saveCurrentStation(context, station.copy(id = 4712, name = "Another", streamUrl = "https://another.invalid/"))
        send(PlayIntentFactory.play(context, station))
        val playing = states.playback.wait("Playing") { it.phase == Phase.PLAYING }
        assertEquals(station.id, playing.station?.id)
        assertEquals(station.name, playing.station?.name)
        val route = states.route.wait("The direct route") { it.now?.doing == Doing.PLAYING }
        assertEquals(station.name, route.now?.station)
        log.cancel()
    }

    @Test
    fun aLostStreamThatARuleHoldsBackSaysBlockedAndSendsNothing() = runBlocking(Dispatchers.Default) {
        tor(running = false)
        PreferencesHelper.setAutoReconnectEnabled(context, true)
        LocalServer.shortRadio(seconds = 4).use { short ->
            val lost = station.copy(streamUrl = "${short.url}/live.mp3", codecHint = "MP3")
            PreferencesHelper.saveCurrentStation(context, lost)
            val log = launch(Dispatchers.Main.immediate) { states.route.collect {} }
            send(PlayIntentFactory.play(context, lost))
            states.playback.wait("Playing") { it.phase == Phase.PLAYING }
            PreferencesHelper.setForceFlags(context, ForceFlags(torAll = true))
            val visits = short.visits.get()
            states.route.wait("Refused") { it.now?.doing == Doing.REFUSED }
            assertEquals(Phase.RECONNECTING, states.playback.value.phase)
            assertEquals(PlaybackError.TOR_NOT_CONNECTED, states.playback.value.error)
            assertEquals(StripLook.BLOCKED, states.route.value.strip().look)
            delay(3_000)
            assertEquals(visits, short.visits.get())
            log.cancel()
        }
    }

    /** A WAV file says how long it is. That a live one claims hours must not hide that its sound is over. */
    @Test
    fun aLiveWavThatStopsIsConnectedAgain() = runBlocking(Dispatchers.Default) {
        PreferencesHelper.setAutoReconnectEnabled(context, true)
        LocalServer.shortWav(seconds = 2).use { short ->
            val lost = station.copy(streamUrl = "${short.url}/live.wav")
            PreferencesHelper.saveCurrentStation(context, lost)
            send(PlayIntentFactory.play(context, lost))
            states.playback.wait("Playing") { it.phase == Phase.PLAYING }
            val visits = short.visits.get()
            states.playback.wait("Reconnecting") { it.phase == Phase.RECONNECTING }
            states.playback.wait("Playing again") { it.phase == Phase.PLAYING }
            assertTrue(short.visits.get() > visits)
        }
    }

    @Test
    fun theAnswerOfTheServerOutlivesGivingUp() = runBlocking(Dispatchers.Default) {
        PreferencesHelper.setAutoReconnectEnabled(context, false)
        LocalServer.status(404).use { gone ->
            val station = station.copy(streamUrl = "${gone.url}/live.wav", codecHint = "MP3")
            PreferencesHelper.saveCurrentStation(context, station)
            val log = launch(Dispatchers.Main.immediate) { states.playback.collect {} }
            send(PlayIntentFactory.play(context, station))
            assertEquals(PlaybackError.GONE, states.playback.wait("Failed") { it.phase == Phase.FAILED }.error)
            log.cancel()
        }
    }

    @Test
    fun aRecordingWaitsGoesOnAndIsSaved() = runBlocking(Dispatchers.Default) {
        val open = AtomicBoolean()
        LocalServer.droppingRadio(open::get).use { dropping ->
            val other = station.copy(id = 4712, name = "Recording test", streamUrl = "${dropping.url}/live.mp3", codecHint = "MP3")
            val log = launch(Dispatchers.Main.immediate) { states.route.collect {} }
            send(PlayIntentFactory.play(context, station))
            states.playback.wait("Playing") { it.phase == Phase.PLAYING }
            val before = states.playback.value.lastRecording?.id
            send(
                Intent(context, RadioService::class.java).setAction(RadioService.ACTION_START_RECORDING)
                    .putExtra(PlayIntentFactory.STATION_NAME, "Recording test")
            )
            val own = states.playback.wait("Recording") { it.recording?.phase == RecordingPhase.RECORDING }.recording!!
            assertTrue(own.ofThisStation)
            // It is worked out from the state above, a moment later.
            assertEquals(Way.DIRECT, states.route.wait("Way of the recording") { it.recording != null }.recording)

            send(PlayIntentFactory.switchRecording(context, other))
            val waiting = states.playback.wait("Waiting") { it.recording?.phase == RecordingPhase.WAITING }
            assertEquals(Phase.PLAYING, waiting.phase)
            val gap = waiting.recording!!
            assertEquals(own.id, gap.id)
            assertEquals("Recording test", gap.stationName)
            assertEquals(false, gap.ofThisStation)
            assertEquals(true, gap.goesOnInSameFile)
            val length = gap.lengthAt(System.currentTimeMillis())
            assertTrue("$length", length in 1..20_000)

            open.set(true)
            val again = states.playback.wait("Going on") { it.recording?.phase == RecordingPhase.RECORDING }.recording!!
            assertTrue(again.lengthAt(System.currentTimeMillis()) >= length)
            delay(1_000)
            send(Intent(context, RadioService::class.java).setAction(RadioService.ACTION_STOP_RECORDING))
            val end = states.playback.wait("Saved") { it.lastRecording != null && it.lastRecording?.id != before }
            assertNull(end.recording)
            assertEquals(own.id, end.lastRecording?.id)
            assertNull(end.lastRecording?.error)
            assertTrue(end.lastRecording!!.files.isNotEmpty() && end.lastRecording!!.lengthMillis > length)
            delete(end.lastRecording!!)
            log.cancel()
        }
    }

    private fun delete(recording: RecordingEnd) = recording.files.forEach { saved ->
        val name = saved.path.substringAfterLast('/')
        val deleted = context.contentResolver.delete(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, "${MediaStore.MediaColumns.DISPLAY_NAME} = ?", arrayOf(name)
        )
        assertEquals(saved.path, 1, deleted)
    }

    /** The rule came after a direct recording, so the strip must not be green for a moment either. */
    @Test
    fun aRecordingWithoutAPlayerIsNeverForgottenAfterAWhileAway() = runBlocking(Dispatchers.Default) {
        // Stopping it first makes TorManager look at the port again.
        tor(running = false)
        tor(running = true)
        PreferencesHelper.setAutoReconnectEnabled(context, false)
        val across = PreferencesHelper.isRecordAcrossStationsEnabled(context)
        PreferencesHelper.setRecordAcrossStations(context, true)
        try {
            LocalServer.status(404).use { gone ->
                val log = launch(Dispatchers.Main.immediate) { states.route.collect {} }
                send(PlayIntentFactory.play(context, station))
                states.playback.wait("Playing") { it.phase == Phase.PLAYING }
                val before = states.playback.value.lastRecording?.id
                send(
                    Intent(context, RadioService::class.java).setAction(RadioService.ACTION_START_RECORDING)
                        .putExtra(PlayIntentFactory.STATION_NAME, "Recording test")
                )
                states.playback.wait("Recording") { it.recording?.phase == RecordingPhase.RECORDING }
                // A station that failed and is edited then leaves the player stopped, and the recording goes on.
                val failing = station.copy(id = 4712, name = "Gone", streamUrl = "${gone.url}/live.wav")
                PreferencesHelper.saveCurrentStation(context, failing)
                send(PlayIntentFactory.play(context, failing))
                states.playback.wait("Failed") { it.phase == Phase.FAILED }
                send(PlayIntentFactory.stationEdited(context, failing.copy(streamUrl = "${gone.url}/other.wav")))
                states.playback.wait("Stopped") { it.phase == Phase.STOPPED && it.recording != null }
                PreferencesHelper.setForceFlags(context, ForceFlags(torAll = true))
                val ruled = states.route.wait("The rule") { it.rule == AppRule.TOR && it.directory == Way.TOR }
                assertEquals(R.string.route_recording_direct, ruled.strip().title.id)
                log.cancel()

                // Twice: the route goes on for a while, and only then the playback that it collects.
                leaveTheApp()
                leaveTheApp()
                val strips = mutableListOf<RouteStrip>()
                val watch = launch(Dispatchers.Main.immediate) { states.route.collect { strips += it.strip() } }
                val seen = comeBack()
                watch.cancel()
                assertTrue("$seen", seen.isNotEmpty() && seen.all { it.phase == Phase.STOPPED && it.recording?.way == Way.DIRECT })
                assertTrue("$strips", strips.isNotEmpty() && strips.all { it.title.id == R.string.route_recording_direct })

                val end = launch(Dispatchers.Main.immediate) { states.playback.collect {} }
                send(Intent(context, RadioService::class.java).setAction(RadioService.ACTION_STOP_RECORDING))
                delete(states.playback.wait("Saved") { it.lastRecording != null && it.lastRecording?.id != before }.lastRecording!!)
                end.cancel()
            }
        } finally {
            PreferencesHelper.setRecordAcrossStations(context, across)
        }
    }

    /** No activity of the app that could store the next station is there: only the gallery. */
    @Test
    fun skippingStoresTheNextStation() = runBlocking(Dispatchers.Default) {
        val log = launch(Dispatchers.Main.immediate) { states.playback.collect {} }
        val library = RadioRepository(context)
        val view = PreferencesHelper.getLibraryView(context)
        val ids = listOf("First", "Second").map { library.insertStation(station.copy(id = 0, name = it, genre = "Skip test")) }
        try {
            PreferencesHelper.setLibraryView(context, LibraryView(genres = setOf("Skip test"), sort = SortOrder.NAME))
            val first = library.getStationById(ids[0])!!
            PreferencesHelper.saveCurrentStation(context, first)
            send(PlayIntentFactory.play(context, first))
            states.playback.wait("The first") { it.phase == Phase.PLAYING && it.station?.id == ids[0] }
            send(Intent(context, RadioService::class.java).setAction(RadioService.ACTION_SKIP_TO_NEXT))
            val next = states.playback.wait("The second") { it.phase == Phase.PLAYING && it.station?.id == ids[1] }
            assertEquals("Skip test", next.station?.genre)
            assertEquals(ids[1], PreferencesHelper.getCurrentStation(context)?.id)
        } finally {
            PreferencesHelper.setLibraryView(context, view)
            library.deleteStationsByIds(ids)
            log.cancel()
        }
    }

    private fun List<Phase>.distinctUntilChanged() = filterIndexed { i, phase -> i == 0 || this[i - 1] != phase }
}
