package com.opensource.i2pradio.recording

import com.opensource.i2pradio.net.BlockReason
import com.opensource.i2pradio.net.StationRoute
import com.opensource.i2pradio.net.StreamRoute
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
    val kind: StreamKind? = null,
    val stationName: String = ""
) {
    /** The part after the ? is often a token that changes each time. */
    fun isSameWithoutToken(other: RecordingSource) = url.substringBefore('?') == other.url.substringBefore('?')

    // The generated version would print the address.
    override fun toString() = "RecordingSource($kind)"
}

enum class RecordingPhase {
    /** Connecting to a station. Nothing of it was recorded yet. */
    STARTING,
    RECORDING,
    /** The stream was lost, and is looked for again. */
    WAITING
}

/** How a recording is doing, for the screens. */
data class RecordingProgress(
    val phase: RecordingPhase = RecordingPhase.STARTING,
    /** What was recorded before [since], without the gaps. */
    val lengthMillis: Long = 0,
    /** Wall clock. Only counts while [phase] is RECORDING. */
    val since: Long = 0,
    /** The missing route, if that is why it waits. */
    val waitsFor: BlockReason? = null,
    /** While waiting. False if the format needs a second file, null if that is not known. */
    val goesOnInSameFile: Boolean? = null,
    /** How it connects. It can differ from the route of the player and from a new rule. */
    val route: StreamRoute? = null
)

/**
 * One recording, from pressing record until its files are finished. It owns
 * everything that is needed to stop it, so ending one can't touch another.
 *
 * [stop] and [switchTo] may be called on any thread, the rest is for the thread
 * that records.
 */
class RecordingSession(
    val id: Long, val stationName: String, first: RecordingSource,
    private val clock: () -> Long = System::currentTimeMillis,
    /** [progress] has changed. Called on any thread, and must return at once. */
    private val onProgress: () -> Unit = {}
) {

    val startedAtMillis: Long = clock()

    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private var next: RecordingSource? = first
    private var call: Call? = null
    private var hasRecorded = false
    private var lastAudioAt = 0L

    /** The stream being recorded, or the one the recording is about to switch to. */
    @Volatile var source: RecordingSource = first
        private set

    @Volatile var progress = RecordingProgress()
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

    /** The station got [stationId] in the library. The recording goes on as it is. */
    fun savedAs(stationId: Long) = lock.withLock { source = source.copy(stationId = stationId) }

    fun switchTo(source: RecordingSource) = lock.withLock {
        this.source = source
        next = source
        report(stopped().copy(phase = RecordingPhase.STARTING, waitsFor = null, goesOnInSameFile = null, route = null))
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

    /** Audio arrived. */
    fun received() = lock.withLock {
        if (isInterrupted) return
        hasRecorded = true
        lastAudioAt = clock()
        if (progress.phase != RecordingPhase.RECORDING) report(
            progress.copy(phase = RecordingPhase.RECORDING, since = lastAudioAt, waitsFor = null, goesOnInSameFile = null)
        )
    }

    /** The stream is gone, or did not come yet. */
    fun lost(waitsFor: BlockReason?, goesOnInSameFile: Boolean?) = lock.withLock {
        if (isInterrupted) return
        val phase = if (hasRecorded) RecordingPhase.WAITING else RecordingPhase.STARTING
        report(stopped().copy(phase = phase, waitsFor = waitsFor, goesOnInSameFile = goesOnInSameFile))
    }

    /** Requests go this way from now on. Null when there is no connection. */
    fun connects(route: StreamRoute?) = lock.withLock {
        if (!isInterrupted) report(progress.copy(route = route))
    }

    /** How much was recorded, without the gaps. */
    fun recordedMillis(): Long = lock.withLock { stopped().lengthMillis }

    /** The silence before a loss was noticed does not count. */
    private fun stopped() = if (progress.phase != RecordingPhase.RECORDING) progress else {
        progress.copy(lengthMillis = progress.lengthMillis + (lastAudioAt - progress.since).coerceAtLeast(0))
    }

    private fun report(new: RecordingProgress) {
        if (new == progress) return
        progress = new
        onProgress()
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
