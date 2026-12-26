package com.opensource.i2pradio.recording

import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.net.BlockReason
import com.opensource.i2pradio.net.SettingsSource
import com.opensource.i2pradio.net.StreamRoute
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** What a scheduled recording does at the moment. */
enum class RunPhase {
    CONNECTING,
    RECORDING,
    /** Tor or the required proxy is missing. Nothing is sent. */
    WAITING_FOR_ROUTE,
    /** The station does not answer. */
    WAITING_FOR_STATION,
    /** The file can't be written. */
    WAITING_FOR_STORAGE
}

/**
 * How a scheduled recording is doing, for the screens.
 * @property network How it connects, or has to connect while it waits: [ProxyType.NONE] is
 *   directly, so the station sees the address of the user. Null for the moment in which that
 *   is worked out.
 */
data class RunStatus(val phase: RunPhase, val network: ProxyType? = null)

/**
 * Records one window of a schedule: tries until it ends, whatever goes wrong. A route that
 * is blocked is only waited for. Everything but the recording itself runs on the thread of
 * the caller, which must be a single one.
 */
internal class ScheduledRun(
    window: RecordingWindow,
    private val stationName: String,
    source: RecordingSource,
    /** The same recording, if it was cut off with the app. */
    private val earlier: ScheduleRun? = null,
    /** Why it begins late, if it does. */
    lateReason: RunReason? = null,
    private val tools: Tools
) {
    interface Tools {
        /** Wall clock, for the window. */
        fun now(): Long
        /** Goes on evenly, for lengths. */
        fun elapsed(): Long
        /** May be [OUT_OF_DATE]. */
        suspend fun decideRoute(source: RecordingSource): StreamRoute
        /** Whether the proxy of [route] accepts connections. Asks only the proxy itself. */
        suspend fun answers(route: StreamRoute.Proxied): Boolean
        /**
         * Returns when the files are finished. The callbacks come on any thread.
         * @param onRoute called before each request, with what is asked for and the way it goes.
         *   A playlist can lead to an address that needs another way than its own.
         */
        suspend fun record(session: RecordingSession, onRoute: (RecordingSource, StreamRoute) -> Unit, onAudio: () -> Unit): RecordingResult
        fun startTor()
        fun onChange()
        /** Called with the first audio and then now and then, for the case that the app is cut off. */
        fun onProgress(recordedMillis: Long)
    }

    var window = window
        private set
    var phase = RunPhase.CONNECTING
        private set(value) {
            if (field == value) return
            field = value
            tools.onChange()
        }

    private var source = source
    private var session: RecordingSession? = null
    private data class Request(val source: RecordingSource, val route: StreamRoute)
    /** The last one of [session]. Null if it has just been told to find its way anew. */
    @Volatile
    private var lastRequest: Request? = null
    /** Where the stream belongs now. Null if the station was just changed. */
    var network: ProxyType? = null
        private set(value) {
            if (field == value) return
            field = value
            tools.onChange()
        }
    private val coverage = Coverage(tools::elapsed, earlier?.recordedMillis ?: 0)
    private val files = earlier?.files.orEmpty().toMutableList()
    /** What went wrong last, for the case that something is missing in the end. */
    private var problem = lateReason
    private var ending: RunReason? = null
    private var isEnded = false
    private var torAskedAt: Long? = null
    /** Audio only counts from here on. */
    private var lostAt = tools.elapsed()

    /** Something happened that a wait should not sleep through. */
    private val news = Channel<Unit>(Channel.CONFLATED)
    private val timerNews = Channel<Unit>(Channel.CONFLATED)

    val recordedMillis: Long get() = coverage.millis

    /** End it before the window does. [run] returns when the files are finished. */
    fun end(reason: RunReason?) {
        if (isEnded) return
        isEnded = true
        ending = reason
        session?.stop()
        news.trySend(Unit)
        timerNews.trySend(Unit)
    }

    /** The schedule or the station was edited. */
    fun change(window: RecordingWindow, source: RecordingSource) {
        if (window != this.window) {
            this.window = window
            timerNews.trySend(Unit)
            tools.onChange()
        }
        if (source == this.source) return
        val reconnects = !source.station.connectsLike(this.source.station)
        this.source = source
        if (reconnects) {
            reconnect(source)
            phase = RunPhase.CONNECTING
            network = null
            news.trySend(Unit)
            look()
        }
    }

    private fun reconnect(source: RecordingSource) {
        // First, so that it can't hide the new one.
        lastRequest = null
        session?.switchTo(source)
        // The old audio says nothing about the new route.
        lostAt = tools.elapsed()
    }

    suspend fun run(): ScheduleRun = coroutineScope {
        val watch = launch { watch() }
        recordUntilEnd()
        watch.cancel()
        result()
    }

    private suspend fun recordUntilEnd() {
        var failures = 0
        while (!isEnded) {
            val source = source
            val route = tools.decideRoute(source)
            if (tools.now() >= window.endMillis) end(null)
            // Edited or ended while that was decided.
            if (isEnded || source !== this.source) continue
            wakeTorFor(route)
            if (route is StreamRoute.Blocked) {
                lost(reasonOf(route), RunPhase.WAITING_FOR_ROUTE)
                sleep(LOOK_MILLIS)
                continue
            }
            if (phase == RunPhase.WAITING_FOR_ROUTE) phase = RunPhase.CONNECTING
            val heardBefore = coverage.lastAudio
            network = networkOf(route)
            lastRequest = null
            val session = RecordingSession(RecordingSession.newId(), stationName, source).also { session = it }
            val result = tools.record(session, { asked, way -> lastRequest = Request(asked, way) }, coverage::audio)
            this.session = null
            files += result.files.map { it.path }
            if (isEnded) return
            val hadAudio = coverage.lastAudio != heardBefore
            failures = if (hadAudio) 0 else failures + 1
            val error = result.error
            when {
                // It was a file, and that is complete.
                error == null -> return end(RunReason.STREAM_ENDED)
                // It does not want this app, so it is not asked for hours.
                error.messageId == R.string.error_station_no_apps -> return end(RunReason.NO_CONNECTION)
                error.messageId == R.string.recording_error_proxy_blocked -> {
                    lost(reasonOf(lastRequest?.route), RunPhase.WAITING_FOR_ROUTE)
                    sleep(LOOK_MILLIS)
                }
                // Once it has audio, a session gives up for no other reason.
                hadAudio || error.messageId in STORAGE_ERRORS -> {
                    lost(RunReason.CANNOT_SAVE, RunPhase.WAITING_FOR_STORAGE)
                    sleep(STORAGE_WAIT_MILLIS)
                }
                else -> {
                    lostConnection(route)
                    sleep((FIRST_WAIT_MILLIS shl (failures - 1).coerceIn(0, 4)).coerceAtMost(MAX_WAIT_MILLIS))
                }
            }
        }
    }

    /** Something outside has changed, maybe a rule for the route. */
    fun look() {
        timerNews.trySend(Unit)
    }

    /** Ends the recording on time, and sees when the stream falls silent or needs another route. */
    private suspend fun watch() {
        var reportedAt: Long? = null
        while (!isEnded) {
            val left = window.endMillis - tools.now()
            if (left <= 0) return end(null)
            withTimeoutOrNull(minOf(left, LOOK_MILLIS)) { timerNews.receive() }
            if (isEnded) return
            val open = lastRequest
            val route = tools.decideRoute(open?.source ?: source)
            if (isEnded) return
            // Not if it went on to another address or way meanwhile. That one is looked at next time.
            if (session != null && open != null && open == lastRequest && !mayStayOpen(open.route, route)) {
                // Force Tor, or another rule, was switched on or off. An open connection would
                // go on the old way, so it is cut. The same file goes on if the format allows it.
                reconnect(source)
            }
            network = networkOf(route)
            val isHeard = !coverage.isSilent && (coverage.lastAudio ?: 0) > lostAt
            if (isHeard) {
                phase = RunPhase.RECORDING
            } else if (session != null) {
                // The session waits for its route by itself. See to it that Tor comes back.
                wakeTorFor(route)
                if (route is StreamRoute.Blocked) {
                    lost(reasonOf(route), RunPhase.WAITING_FOR_ROUTE)
                } else if (phase != RunPhase.CONNECTING || tools.elapsed() - lostAt > Coverage.MAX_SILENCE_MILLIS) {
                    lostConnection(route)
                }
            }
            if (isHeard && reportedAt.let { it == null || tools.elapsed() - it >= REPORT_MILLIS }) {
                reportedAt = tools.elapsed()
                // Never 0, which means that there is nothing.
                tools.onProgress(recordedMillis.coerceAtLeast(1))
            }
        }
    }

    /** Tor, I2P or a proxy that should be there by itself may be the one that does not answer. */
    private suspend fun lostConnection(route: StreamRoute) {
        if (route is StreamRoute.Proxied && !tools.answers(route)) {
            lost(RunReason.BLOCKED, RunPhase.WAITING_FOR_ROUTE)
        } else {
            lost(RunReason.NO_CONNECTION, RunPhase.WAITING_FOR_STATION)
        }
    }

    private fun lost(why: RunReason, phase: RunPhase) {
        problem = why
        this.phase = phase
        lostAt = tools.elapsed()
    }

    private fun reasonOf(blocked: StreamRoute?) =
        if (blocked === OUT_OF_DATE) RunReason.OUT_OF_DATE else RunReason.BLOCKED

    /** Where a stream belongs, also while that can't be reached. */
    private fun networkOf(route: StreamRoute): ProxyType = if (route === OUT_OF_DATE) source.station.type else when (route) {
        StreamRoute.Direct -> ProxyType.NONE
        is StreamRoute.Proxied -> route.type
        is StreamRoute.Blocked -> when (route.reason) {
            BlockReason.TOR_NOT_CONNECTED -> ProxyType.TOR
            BlockReason.GLOBAL_PROXY_NOT_CONFIGURED, BlockReason.STATION_PROXY_INVALID -> ProxyType.CUSTOM
            BlockReason.I2P_NEEDED -> ProxyType.I2P
            BlockReason.MALFORMED_URL -> ProxyType.NONE
        }
    }

    private fun wakeTorFor(route: StreamRoute) {
        val isMissing = when (route) {
            is StreamRoute.Blocked -> route.reason == BlockReason.TOR_NOT_CONNECTED
            // Tor should be there by itself, but the app doesn't see one.
            is StreamRoute.Proxied -> route.type == ProxyType.TOR && route.source != SettingsSource.TOR_MANAGER
            StreamRoute.Direct -> false
        }
        val last = torAskedAt
        if (!isMissing || (last != null && tools.elapsed() - last < TOR_MILLIS)) return
        torAskedAt = tools.elapsed()
        tools.startTor()
    }

    private suspend fun sleep(millis: Long) {
        withTimeoutOrNull(millis) { news.receive() }
    }

    private fun result(): ScheduleRun {
        val recorded = recordedMillis
        val isWhole = window.endMillis - window.startMillis - recorded <= toleranceOf(window)
        val state = when {
            files.isEmpty() && (earlier?.recordedMillis ?: 0) == 0L -> RunState.MISSED
            isWhole -> RunState.SAVED
            else -> RunState.PARTLY
        }
        return ScheduleRun(
            window, state,
            if (state == RunState.SAVED) null else ending ?: problem,
            if (state == RunState.MISSED) 0 else recorded,
            files.toList()
        )
    }

    /** How much audio arrived, without the gaps. */
    internal class Coverage(private val clock: () -> Long, millis: Long) {
        @get:Synchronized
        var millis = millis
            private set
        @get:Synchronized
        var lastAudio: Long? = null
            private set

        @get:Synchronized
        val isSilent: Boolean get() = lastAudio.let { it == null || clock() - it > MAX_SILENCE_MILLIS }

        @Synchronized
        fun audio() {
            val now = clock()
            lastAudio?.let { if (now - it <= MAX_SILENCE_MILLIS) millis += now - it }
            lastAudio = now
        }

        companion object {
            /** The pieces of HLS and DASH can be long, and Tor can stall for a while. */
            const val MAX_SILENCE_MILLIS = 60_000L
        }
    }

    internal companion object {
        /** The stored way to the station may be an old one. Recognized by being this very object. */
        val OUT_OF_DATE = StreamRoute.Blocked(BlockReason.STATION_PROXY_INVALID)

        /** Whether what was opened on the way [open] is still allowed, now that [required] is the way to take. */
        fun mayStayOpen(open: StreamRoute, required: StreamRoute): Boolean = when (open) {
            // Then there is no connection.
            is StreamRoute.Blocked -> true
            StreamRoute.Direct -> required == StreamRoute.Direct
            is StreamRoute.Proxied -> when (required) {
                StreamRoute.Direct -> false
                // Tor has gone away, so nothing can come any more except through it.
                is StreamRoute.Blocked ->
                    required.reason == BlockReason.TOR_NOT_CONNECTED && open.source == SettingsSource.TOR_MANAGER
                // Who chose the proxy and how long it may take to answer makes no difference.
                is StreamRoute.Proxied -> open.type == required.type &&
                    open.proxy.copy(connectionTimeoutSeconds = 0) == required.proxy.copy(connectionTimeoutSeconds = 0)
            }
        }

        /** What may be missing from a recording that counts as whole. One that begins later is late. */
        fun toleranceOf(window: RecordingWindow): Long = minOf(60_000L, (window.endMillis - window.startMillis) / 10)

        const val LOOK_MILLIS = 5_000L
        const val REPORT_MILLIS = 30_000L
        const val TOR_MILLIS = 60_000L
        const val FIRST_WAIT_MILLIS = 5_000L
        const val MAX_WAIT_MILLIS = 60_000L
        const val STORAGE_WAIT_MILLIS = 5 * 60_000L

        val STORAGE_ERRORS = setOf(
            R.string.recording_error_cannot_write_directory, R.string.recording_error_cannot_create_directory,
            R.string.recording_error_cannot_create_file, R.string.recording_error_cannot_open_file,
            R.string.recording_error_directory_access
        )
    }
}
