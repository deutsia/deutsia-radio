package com.opensource.i2pradio.recording

import com.opensource.i2pradio.net.StationRoute
import okhttp3.Call
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

enum class StreamKind { PROGRESSIVE, HLS, DASH }

/**
 * A stream to record, together with the settings it must be reached through.
 * Immutable: playback can move on to another station without changing it.
 */
data class RecordingSource(
    val stationId: Long,
    val station: StationRoute,
    val hlsHint: Boolean,
    val codecHint: String,
    /** What the station's playlist led to, or the station's own address. */
    val url: String = station.url,
    /** Null while [url] may still be a playlist nobody has read. */
    val kind: StreamKind? = null
) {
    // The generated version would print the address.
    override fun toString() = "RecordingSource($kind)"
}

/**
 * One recording, from pressing record until its files are finished. It owns
 * everything that is needed to stop it, so ending one can't touch another.
 *
 * [stop] and [switchTo] may be called on any thread, the rest is for the thread
 * that records.
 */
class RecordingSession(val id: Long, val stationName: String, first: RecordingSource) {

    val startedAtMillis: Long = System.currentTimeMillis()

    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private var next: RecordingSource? = first
    private var call: Call? = null

    /** The stream being recorded, or the one the recording is about to switch to. */
    @Volatile var source: RecordingSource = first
        private set

    /** False once the user, or the end of playback, stopped the recording. */
    @Volatile var isActive = true
        private set

    /** Whether to leave the current stream: stopped, or switched to another one. */
    val isInterrupted: Boolean get() = lock.withLock { !isActive || next != null }

    fun stop() = lock.withLock {
        isActive = false
        interrupt()
    }

    fun switchTo(source: RecordingSource) = lock.withLock {
        this.source = source
        next = source
        interrupt()
    }

    private fun interrupt() {
        call?.cancel()
        changed.signalAll()
    }

    /** The stream to record from now on. */
    fun takeSource(): RecordingSource = lock.withLock {
        next = null
        source
    }

    /** Lets [stop] and [switchTo] cancel [call], also if they came first. */
    fun track(call: Call): Call = lock.withLock {
        this.call = call
        if (isInterrupted) call.cancel()
        call
    }

    /** Wait, but not longer than until the session is interrupted. */
    fun pause(millis: Long) = lock.withLock {
        var nanos = TimeUnit.MILLISECONDS.toNanos(millis)
        while (!isInterrupted && nanos > 0) nanos = changed.awaitNanos(nanos)
    }

    companion object {
        private val lastId = AtomicLong()

        /** Also unique across restarts of the app, for a UI that outlives the service. */
        fun newId(): Long = lastId.updateAndGet { maxOf(it + 1, System.currentTimeMillis()) }
    }
}
