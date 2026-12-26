package com.opensource.i2pradio.recording

import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.net.BlockReason
import com.opensource.i2pradio.net.ProxySettings
import com.opensource.i2pradio.net.SettingsSource
import com.opensource.i2pradio.net.StationRoute
import com.opensource.i2pradio.net.StreamRoute
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ScheduledRunTest {

    private val minute = 60_000L
    private val blocked = StreamRoute.Blocked(BlockReason.TOR_NOT_CONNECTED)
    private val tor = StreamRoute.Proxied(ProxyType.TOR, ProxySettings("127.0.0.1", 9050), SettingsSource.TOR_MANAGER)
    private val window = RecordingWindow(0, 60 * minute)

    private fun source(url: String = "http://radio.example/") =
        RecordingSource(1, StationRoute(url, ProxyType.NONE, ProxySettings()), false, "")

    /** Records for as long as the station sends, checks once a second. */
    private inner class FakeTools(private val scope: TestScope) : ScheduledRun.Tools {
        var route: StreamRoute = StreamRoute.Direct
        var hasAudio = true
        /** How often a session was told to connect anew. */
        var reconnects = 0
        /** Ends a session, unless null. */
        var failure: RecordingError? = null
        var isComplete = false
        val sessions = mutableListOf<RecordingSession>()
        var torStarts = 0
        var isProxyThere = true
        val progress = mutableListOf<Long>()
        /** What the station's playlist leads to, unless null, and the way that needs. */
        var streamUrl: String? = null
        var streamRoute: StreamRoute = StreamRoute.Direct
        private fun resolved(source: RecordingSource) = streamUrl?.let { source.copy(url = it) } ?: source

        override fun now() = scope.currentTime
        override fun elapsed() = scope.currentTime
        override suspend fun decideRoute(source: RecordingSource) = if (source.url == streamUrl) streamRoute else route

        override suspend fun record(session: RecordingSession, onRoute: (RecordingSource, StreamRoute) -> Unit, onAudio: () -> Unit): RecordingResult {
            sessions += session
            session.takeSource()
            resolved(session.source).let { onRoute(it, decideRoute(it)) }
            var heard = false
            while (session.isActive) {
                if (session.isInterrupted) {
                    session.takeSource()
                    resolved(session.source).let { onRoute(it, decideRoute(it)) }
                    reconnects++
                }
                failure?.let { return RecordingResult(files(heard), it) }
                if (isComplete) break
                if (hasAudio && route !is StreamRoute.Blocked) {
                    heard = true
                    onAudio()
                }
                delay(1000)
            }
            return RecordingResult(files(heard), if (heard) null else RecordingError(R.string.recording_error_nothing_recorded))
        }

        private fun files(heard: Boolean) =
            if (heard) listOf(SavedRecording("Music/${sessions.size}.mp3", 5000)) else emptyList()

        override suspend fun answers(route: StreamRoute.Proxied) = isProxyThere
        override fun startTor() { torStarts++ }
        override fun onChange() = Unit
        override fun onProgress(recordedMillis: Long) { progress += recordedMillis }
    }

    private fun run(tools: FakeTools, earlier: ScheduleRun? = null, late: RunReason? = null) =
        ScheduledRun(window, "Station", source(), earlier, late, tools)

    @Test
    fun recordsTheWholeWindow() = runTest {
        val tools = FakeTools(this)
        val run = run(tools)
        val result = async { run.run() }
        advanceTimeBy(10 * minute)
        assertEquals(RunPhase.RECORDING, run.phase)
        assertEquals(ProxyType.NONE, run.network)
        val end = result.await()
        assertEquals(60 * minute, currentTime, 2000)
        assertEquals(ScheduleRun(window, RunState.SAVED, null, end.recordedMillis, listOf("Music/1.mp3")), end)
        assertEquals(60 * minute, end.recordedMillis, 2000)
        assertEquals(0, tools.torStarts)
        assertEquals(119, tools.progress.size, 2)
        // Soon, or a short piece before a cut would count as nothing
        assertTrue(tools.progress.first() in 1..5000)
    }

    @Test
    fun aStationThatWantsNoAppsIsNotAskedAgain() = runTest {
        val tools = FakeTools(this).apply { failure = RecordingError(R.string.error_station_no_apps); hasAudio = false }
        assertEquals(ScheduleRun(window, RunState.MISSED, RunReason.NO_CONNECTION), run(tools).run())
        assertEquals(1, tools.sessions.size)
    }

    /** The plan's rule: wait until the window ends, then it is missed. Never go another way. */
    @Test
    fun aBlockedRouteIsOnlyWaitedFor() = runTest {
        val tools = FakeTools(this).apply { route = blocked }
        val run = run(tools)
        val result = async { run.run() }
        advanceTimeBy(10 * minute)
        assertEquals(RunPhase.WAITING_FOR_ROUTE, run.phase)
        assertEquals(ScheduleRun(window, RunState.MISSED, RunReason.BLOCKED), result.await())
        assertTrue(tools.sessions.isEmpty())
        assertEquals(60 * minute, currentTime, 2000)
        // Asked again now and then, not all the time
        assertTrue("${tools.torStarts}", tools.torStarts in 30..60)
    }

    @Test
    fun recordsTheRestWhenTorComes() = runTest {
        val tools = FakeTools(this).apply { route = blocked }
        val result = async { run(tools).run() }
        advanceTimeBy(20 * minute)
        tools.route = tor
        val end = result.await()
        assertEquals(RunState.PARTLY to RunReason.BLOCKED, end.state to end.reason)
        assertEquals(40 * minute, end.recordedMillis, 10_000)
    }

    /** The recorder waits by itself then. Somebody still has to ask for Tor. */
    @Test
    fun asksForTorWhenItGoesAwayInTheMiddle() = runTest {
        val tools = FakeTools(this).apply { route = tor }
        val run = run(tools)
        val result = async { run.run() }
        advanceTimeBy(10 * minute)
        tools.route = blocked
        advanceTimeBy(5 * minute)
        assertEquals(RunPhase.WAITING_FOR_ROUTE, run.phase)
        assertTrue("${tools.torStarts}", tools.torStarts in 3..5)
        tools.route = tor
        advanceTimeBy(minute)
        assertEquals(RunPhase.RECORDING, run.phase)
        val end = result.await()
        assertEquals(1, tools.sessions.size)
        assertEquals(55 * minute, end.recordedMillis, 10_000)
        assertEquals(RunState.PARTLY to RunReason.BLOCKED, end.state to end.reason)
    }

    /** An open direct connection must not outlive the moment Force Tor is switched on. */
    @Test
    fun aNewRuleCutsTheOldConnection() = runTest {
        for (isTorThere in listOf(true, false)) {
            val tools = FakeTools(this)
            val run = ScheduledRun(RecordingWindow(currentTime, currentTime + 60 * minute), "", source(), tools = tools)
            val result = async { run.run() }
            advanceTimeBy(10 * minute)
            assertEquals(0, tools.reconnects)
            tools.route = if (isTorThere) tor else blocked
            advanceTimeBy(7000)
            assertEquals(1, tools.reconnects)
            assertEquals(ProxyType.TOR, run.network)
            assertEquals(if (isTorThere) RunPhase.RECORDING else RunPhase.WAITING_FOR_ROUTE, run.phase)
            // Tor going away is no reason to cut: what is open runs through Tor
            tools.route = blocked
            advanceTimeBy(5 * minute)
            assertEquals(1, tools.reconnects)
            run.end(null)
            result.await()
        }
    }

    /** The address of the station is an ordinary one, but the entry in its playlist is a .onion. */
    @Test
    fun aPlaylistMayLeadToAnotherNetwork() = runTest {
        val tools = FakeTools(this).apply {
            streamUrl = "http://abc.onion/"
            streamRoute = tor
        }
        val run = run(tools)
        val result = async { run.run() }
        advanceTimeBy(10 * minute)
        assertEquals(0, tools.reconnects)
        assertEquals(ProxyType.TOR, run.network)
        // Another way for the stream still cuts it
        tools.streamRoute = tor.copy(proxy = tor.proxy.copy(port = 9150))
        advanceTimeBy(7000)
        assertEquals(1, tools.reconnects)
        result.await()
    }

    private fun proxied(host: String, source: SettingsSource, port: Int = 8080) =
        StreamRoute.Proxied(ProxyType.CUSTOM, ProxySettings(host, port), source)

    /** The type of the network stays the same here, but the rule allows only the other proxy, or none. */
    @Test
    fun aNewRuleAlsoCutsTheConnectionOfAnotherProxy() = runTest {
        val own = proxied("own.example", SettingsSource.STATION)
        val global = proxied("global.example", SettingsSource.GLOBAL)
        val missing = StreamRoute.Blocked(BlockReason.GLOBAL_PROXY_NOT_CONFIGURED)
        val changes = listOf(own to global, own to missing, global to proxied("global.example", SettingsSource.GLOBAL, 8081))
        for ((before, after) in changes) {
            val tools = FakeTools(this).apply { route = before }
            val run = ScheduledRun(RecordingWindow(currentTime, currentTime + 60 * minute), "", source(), tools = tools)
            val result = async { run.run() }
            advanceTimeBy(10 * minute)
            assertEquals(0, tools.reconnects)
            tools.route = after
            advanceTimeBy(7000)
            assertEquals(1, tools.reconnects)
            assertEquals(if (after == missing) RunPhase.WAITING_FOR_ROUTE else RunPhase.RECORDING, run.phase)
            advanceTimeBy(5 * minute)
            assertEquals(1, tools.reconnects)
            run.end(null)
            result.await()
        }
    }

    @Test
    fun onlyAnotherWayIsAReasonToCut() {
        val direct = StreamRoute.Direct
        val own = proxied("own.example", SettingsSource.STATION)
        assertTrue(ScheduledRun.mayStayOpen(direct, direct))
        assertTrue(ScheduledRun.mayStayOpen(tor, tor.copy(source = SettingsSource.DEFAULT)))
        assertTrue(ScheduledRun.mayStayOpen(tor, blocked))
        assertTrue(ScheduledRun.mayStayOpen(own, own.copy(proxy = own.proxy.copy(connectionTimeoutSeconds = 9))))
        assertFalse(ScheduledRun.mayStayOpen(direct, tor))
        assertFalse(ScheduledRun.mayStayOpen(tor, direct))
        assertFalse(ScheduledRun.mayStayOpen(direct, ScheduledRun.OUT_OF_DATE))
        assertFalse(ScheduledRun.mayStayOpen(own, own.copy(proxy = own.proxy.copy(username = "u", password = "p"))))
        // A Tor of the station's own is not the one that Force Tor asks for
        val ownTor = StreamRoute.Proxied(ProxyType.TOR, ProxySettings("tor.example", 9050), SettingsSource.STATION)
        assertFalse(ScheduledRun.mayStayOpen(ownTor, tor))
        assertFalse(ScheduledRun.mayStayOpen(ownTor, blocked))
    }

    /** The way that is stored may be from before the station was moved to Tor. */
    @Test
    fun anOldCopyIsNotFollowed() = runTest {
        val tools = FakeTools(this).apply { route = ScheduledRun.OUT_OF_DATE }
        val run = run(tools)
        val result = async { run.run() }
        advanceTimeBy(10 * minute)
        assertEquals(RunPhase.WAITING_FOR_ROUTE, run.phase)
        assertEquals(ProxyType.NONE, run.network)
        assertEquals(ScheduleRun(window, RunState.MISSED, RunReason.OUT_OF_DATE), result.await())
        assertTrue(tools.sessions.isEmpty())
        assertEquals(0, tools.torStarts)
    }

    /** Without the integration the app doesn't see a Tor. Then it can only be asked for. */
    @Test
    fun asksForTorThatIsOnlyExpected() = runTest {
        val tools = FakeTools(this).apply { route = tor.copy(source = SettingsSource.DEFAULT) }
        run(tools).run()
        assertEquals(1, tools.torStarts)
    }

    @Test
    fun aStationThatIsDownIsTriedUntilTheEnd() = runTest {
        val tools = FakeTools(this).apply { failure = RecordingError(R.string.recording_error_connection_refused) }
        val result = async { run(tools).run() }
        advanceTimeBy(30 * minute)
        val attempts = tools.sessions.size
        assertTrue("$attempts", attempts in 25..40)
        tools.failure = null
        val end = result.await()
        assertEquals(RunState.PARTLY to RunReason.NO_CONNECTION, end.state to end.reason)
        assertEquals(attempts + 1, tools.sessions.size)
    }

    /** The station's own Tor or I2P: no rule blocks it, but nothing listens there. */
    @Test
    fun aProxyThatIsDownIsNotTheStationsFault() = runTest {
        val tools = FakeTools(this).apply {
            route = tor.copy(source = SettingsSource.DEFAULT)
            failure = RecordingError(R.string.recording_error_connection_refused)
            isProxyThere = false
        }
        val run = run(tools)
        val result = async { run.run() }
        advanceTimeBy(10 * minute)
        assertEquals(RunPhase.WAITING_FOR_ROUTE, run.phase)
        assertEquals(RunReason.BLOCKED, result.await().reason)
        assertTrue(tools.torStarts > 10)
    }

    @Test
    fun aFullStorageIsNotFilledWithPieces() = runTest {
        val tools = FakeTools(this).apply { failure = RecordingError(R.string.recording_error_cannot_create_file) }
        val end = run(tools).run()
        assertEquals(RunState.MISSED to RunReason.CANNOT_SAVE, end.state to end.reason)
        assertEquals(12, tools.sessions.size)
    }

    @Test
    fun aStreamThatIsCompleteIsNotRecordedTwice() = runTest {
        val tools = FakeTools(this)
        val result = async { run(tools).run() }
        advanceTimeBy(10 * minute)
        tools.isComplete = true
        assertEquals(RunReason.STREAM_ENDED, result.await().reason)
        assertEquals(1, tools.sessions.size)
        assertEquals(10 * minute, currentTime, 6000)
    }

    @Test
    fun theUserCanStopItAtAnyTime() = runTest {
        for (isBlocked in listOf(false, true)) {
            val tools = FakeTools(this).apply { if (isBlocked) route = blocked }
            val run = ScheduledRun(RecordingWindow(currentTime, currentTime + 60 * minute), "", source(), tools = tools)
            val result = async { run.run() }
            advanceTimeBy(20 * minute)
            val stoppedAt = currentTime
            run.end(RunReason.STOPPED)
            val end = result.await()
            assertEquals(stoppedAt, currentTime, 1000)
            assertEquals(RunReason.STOPPED, end.reason)
            assertEquals(if (isBlocked) RunState.MISSED else RunState.PARTLY, end.state)
        }
    }

    @Test
    fun followsAnEdit() = runTest {
        val tools = FakeTools(this)
        val run = run(tools)
        val result = async { run.run() }
        advanceTimeBy(10 * minute)
        run.change(window, source("http://other.example/"))
        runCurrent()
        assertEquals("http://other.example/", tools.sessions.single().source.url)
        run.change(RecordingWindow(0, 30 * minute), source("http://other.example/"))
        val end = result.await()
        assertEquals(30 * minute, currentTime, 2000)
        assertEquals(RunState.SAVED, end.state)
        assertEquals(RecordingWindow(0, 30 * minute), end.window)
        assertEquals(1, tools.sessions.size)
    }

    @Test
    fun goesOnAfterTheAppWasCutOff() = runTest {
        advanceTimeBy(30 * minute)
        val earlier = ScheduleRun(window, recordedMillis = 20 * minute, files = listOf("Music/0.mp3"))
        val end = run(FakeTools(this), earlier, RunReason.APP_STOPPED).run()
        assertEquals(50 * minute, end.recordedMillis, 3000)
        assertEquals(listOf("Music/0.mp3", "Music/1.mp3"), end.files)
        assertEquals(RunState.PARTLY to RunReason.APP_STOPPED, end.state to end.reason)
    }

    @Test
    fun aSilentStreamIsNotCountedAsRecorded() = runTest {
        val tools = FakeTools(this)
        val run = run(tools)
        val result = async { run.run() }
        advanceTimeBy(10 * minute)
        tools.hasAudio = false
        advanceTimeBy(2 * minute)
        assertEquals(RunPhase.WAITING_FOR_STATION, run.phase)
        val end = result.await()
        assertEquals(RunState.PARTLY to RunReason.NO_CONNECTION, end.state to end.reason)
        assertEquals(10 * minute, end.recordedMillis, 2000)
    }

    @Test
    fun nothingIsAskedAfterTheEnd() = runTest {
        advanceTimeBy(61 * minute)
        val tools = FakeTools(this)
        assertEquals(RunState.MISSED, run(tools, late = RunReason.NOT_STARTED).run().state)
        assertTrue(tools.sessions.isEmpty())
        assertNull(tools.progress.firstOrNull())
    }

    private fun assertEquals(expected: Long, actual: Long, tolerance: Long) =
        assertTrue("$actual instead of $expected", kotlin.math.abs(expected - actual) <= tolerance)

    private fun assertEquals(expected: Int, actual: Int, tolerance: Int) =
        assertEquals(expected.toLong(), actual.toLong(), tolerance.toLong())
}
