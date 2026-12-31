package com.opensource.i2pradio.recording

import com.opensource.i2pradio.DashRecorder
import com.opensource.i2pradio.HlsRecorder
import com.opensource.i2pradio.R
import com.opensource.i2pradio.playback.NoThirdPartyApps
import com.opensource.i2pradio.util.PlaylistResolver
import java.io.IOException

/** Reads one stream into a [RecordingOutput]. */
interface StreamReader {
    /** Whether what [read] adds after an [IOException] can follow what is there. */
    val goesOnInSameFile: Boolean

    /** Whether it has an end. Then another reader would begin again at its start. */
    val isOnDemand: Boolean

    /**
     * Returns when the stream is complete or the session was interrupted. Called
     * again after an [IOException], to go on where it was.
     */
    @Throws(IOException::class)
    fun read()

    /** The station's playlist names [source] by now, which is of the same kind. False if only a new reader can go on with that. */
    fun follow(source: RecordingSource): Boolean
}

data class RecordingResult(val files: List<SavedRecording>, val error: RecordingError?)

/** Records until it is stopped, the stream is complete or there is no hope left. */
class StreamRecorder(
    private val session: RecordingSession,
    private val connection: RecordingConnection,
    private val output: RecordingOutput,
    private val retry: RecordingRetry,
    /** Reads the station's playlist, if it is one. Null if that fails. */
    private val resolve: (RecordingSource) -> RecordingSource?
) {
    fun run(): RecordingResult {
        var error = guarded { recordAll() }
        val closeError = guarded {
            output.closeFile()
            null
        }
        connection.close()
        error = error ?: closeError
        if (output.saved.isEmpty() && error == null) {
            error = RecordingError(R.string.recording_error_nothing_recorded)
        }
        return RecordingResult(output.saved, error)
    }

    private fun guarded(block: () -> RecordingError?): RecordingError? = try {
        block()
    } catch (e: RecordingWriteException) {
        android.util.Log.e(TAG, "Recording can't be written: ${e.cause?.javaClass?.simpleName}")
        e.error
    } catch (e: Exception) {
        android.util.Log.e(TAG, "Recording failed: ${e.javaClass.simpleName}")
        RecordingError(R.string.recording_error_generic, e.message ?: e.javaClass.simpleName)
    }

    /** Null if it was stopped or everything was read. */
    private fun recordAll(): RecordingError? {
        while (session.isActive) {
            retry.newStream()
            record(session.takeSource())?.let { return it }
            // Nobody interrupted, so the stream was read to its end.
            if (!session.isInterrupted) return null
        }
        return null
    }

    private fun record(first: RecordingSource): RecordingError? {
        var source = first
        var reader: StreamReader? = null
        while (!session.isInterrupted) {
            try {
                if (source.kind == null) {
                    connection.requireRoute(source)
                    source = resolve(source) ?: throw PlaylistException("Playlist can't be read")
                }
                val current = reader ?: readerFor(source).also { reader = it }
                current.read()
                return null
            } catch (e: IOException) {
                if (session.isInterrupted) return null
                if (!retry.hasRecorded && e !is RouteBlockedException && NoThirdPartyApps.owns(source.url)) {
                    return RecordingError(R.string.error_station_no_apps)
                }
                val segmented = isSegmented(source, e)
                val wait = retry.afterFailure(segmented) ?: return RecordingError.of(e)
                // One failed request of many is not yet a gap in the recording.
                if (!segmented || retry.failures > 1) {
                    session.lost((e as? RouteBlockedException)?.reason, reader?.goesOnInSameFile)
                }
                android.util.Log.w(TAG, "Recording lost its stream (${e.javaClass.simpleName}), next attempt in $wait ms")
                session.pause(wait)
                // Every other time, as the player does it
                if (retry.failures % 2 == 0 && reader?.isOnDemand != true) resolvedAnew(source)?.let {
                    if (it.kind != source.kind || reader?.follow(it) != true) reader = null
                    source = it
                }
            }
        }
        return null
    }

    /** The playlist may name another server by now. Null if it can't be read, or leads to the same. */
    private fun resolvedAnew(source: RecordingSource): RecordingSource? {
        if (session.isInterrupted || source.kind == null || source.url == source.station.url) return null
        val station = source.copy(url = source.station.url, kind = null)
        try {
            connection.requireRoute(station)
        } catch (_: RouteBlockedException) {
            return null
        }
        PlaylistResolver.forget(station.url)
        return resolve(station)?.takeIf { it != source }
    }

    /** Without its proxy a recording can't go on, however many requests it is made of. */
    private fun isSegmented(source: RecordingSource, e: IOException) =
        (source.kind == StreamKind.HLS || source.kind == StreamKind.DASH) && e !is RouteBlockedException

    private fun readerFor(source: RecordingSource): StreamReader = when (source.kind) {
        StreamKind.HLS -> HlsRecorder(source, session, connection, output, retry)
        StreamKind.DASH -> DashRecorder(source, session, connection, output, retry)
        else -> ProgressiveRecorder(source, session, connection, output, retry)
    }

    private companion object {
        const val TAG = "StreamRecorder"
    }
}
