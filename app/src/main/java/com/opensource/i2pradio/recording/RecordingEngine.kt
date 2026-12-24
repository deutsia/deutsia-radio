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
        val recorder = StreamRecorder(
            session = session,
            connection = RecordingConnection(session, decide, BandwidthTrackingInterceptor(context)),
            output = RecordingOutput(fileName(session.stationName), RecordingStorage(context), onFirstByte = onFirstByte, onData = onData),
            retry = RecordingRetry(retrySettings, SystemClock::elapsedRealtime),
            resolve = { resolve(session, it) }
        )
        Thread({ onEnded(recorder.run()) }, "Recording-${session.id}").apply {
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

    private fun fileName(stationName: String): String {
        val name = stationName.replace(Regex("[^\\p{L}\\p{M}\\p{N}\\s]"), "").trim().replace(Regex("\\s+"), "_").take(60)
        return "${name}_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date())
    }
}
