package com.opensource.i2pradio.recording

import android.content.Context
import android.os.SystemClock
import com.opensource.i2pradio.net.StreamRoute
import com.opensource.i2pradio.net.StreamRouteInputs
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.util.BandwidthTrackingInterceptor
import com.opensource.i2pradio.util.StreamResolver
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * Runs recordings, each on a thread of its own. Knows nothing about playback or a
 * library: all it needs is in the immutable [RecordingSource] of a session. So a
 * recording can run in any service, also while an encrypted library is locked.
 */
class RecordingEngine(context: Context) {

    private val context = context.applicationContext

    /**
     * Records until [RecordingSession.stop], the end of the stream or a final error.
     * The callbacks come from the recording thread.
     *
     * @param retrySettings asked again at each failure
     * @param decide asked for each request how it may be sent
     * @param onFirstByte the first file exists now
     * @param onData called for each piece that arrives
     * @param onEnded called once, when all files are finished
     */
    fun start(
        session: RecordingSession,
        retrySettings: () -> RetrySettings = ::userRetrySettings,
        decide: (RecordingSource) -> StreamRoute = ::decideRoute,
        onFirstByte: () -> Unit = {},
        onData: () -> Unit = {},
        onEnded: (RecordingResult) -> Unit
    ) {
        val store = if (SealedRecordings.areOn(context)) SealedStore(context, session) else RecordingStorage(context)
        val recorder = StreamRecorder(
            session = session,
            connection = RecordingConnection(session, decide, BandwidthTrackingInterceptor(context)),
            output = RecordingOutput(newName(session.stationName, System.currentTimeMillis()), store, onFirstByte = onFirstByte, onData = onData),
            retry = RecordingRetry(retrySettings, SystemClock::elapsedRealtime),
            resolve = { resolve(session, it) }
        )
        running.incrementAndGet()
        Thread({
            val result = try { recorder.run() } finally { running.decrementAndGet() }
            onEnded(result)
        }, "Recording").apply {
            priority = Thread.MIN_PRIORITY
            start()
        }
    }

    /** On the station's own route, whatever is playing. May be called on any thread. */
    fun decideRoute(source: RecordingSource): StreamRoute =
        StreamRouteInputs.decide(context, source.station.type, source.station.proxy, source.url)

    private fun userRetrySettings() = RetrySettings(
        enabled = PreferencesHelper.isAutoReconnectEnabled(context),
        windowMillis = PreferencesHelper.getReconnectDurationMinutes(context).coerceAtLeast(1) * 60_000L,
        intervalMillis = PreferencesHelper.getReconnectIntervalSeconds(context) * 1000L
    )

    private fun resolve(session: RecordingSession, source: RecordingSource): RecordingSource? {
        val station = source.station
        val resolved = StreamResolver.resolveBlocking(
            context, station.url, station.type, station.proxy, source.hlsHint, source.codecHint, track = { session.track(it) }
        ) { !session.isInterrupted }
        if (resolved == null || !resolved.wasResolved) return null
        return source.copy(
            url = resolved.url,
            kind = streamKind(resolved.url, source.hlsHint || resolved.hlsDetected)
        )
    }

    companion object {
        /** Not the names: they would stay in the memory of the locked app. */
        private val given = HashSet<Int>()
        private val running = AtomicInteger()

        /** Whether something is recorded, in whichever service, or its files are not finished yet. */
        val isRunning: Boolean get() = running.get() > 0

        /** The name of a file, without its ending. [KeptRecording] reads it. */
        internal fun nameOf(stationName: String, startMillis: Long): String =
            stationName.replace(Regex("[^\\p{L}\\p{M}\\p{N}\\s]"), "").trim().replace(Regex("\\s+"), "_").take(60).ifEmpty { "Radio" } +
                "_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date(startMillis))

        /** Two that begin in the same second would write into one file, and without the names of their stations they often do. */
        @Synchronized
        internal fun newName(stationName: String, now: Long): String = generateSequence(now) { it + 1000 }.map { nameOf(stationName, it) }.first { given.add(it.hashCode()) }
    }
}
