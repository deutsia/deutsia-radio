package com.opensource.i2pradio

/**
 * Makes sure that only the newest of several slow requests takes effect.
 *
 * Not thread-safe: every call belongs on the main thread, which is also what
 * makes "newest" well defined.
 */
class RequestGuard {
    private var latest = 0

    /** Whether the newest request is still waiting for its result. */
    var inFlight = false
        private set

    /** Start a request. Its result only counts until the next [begin] or [cancel]. */
    fun begin(): Int {
        inFlight = true
        return ++latest
    }

    /** The user moved on: whatever is still running must not take effect. */
    fun cancel() {
        latest++
        inFlight = false
    }

    /** True if [id] is still wanted. Must be asked before anything else is touched. */
    fun finish(id: Int): Boolean {
        if (id != latest) return false
        inFlight = false
        return true
    }

    /** Marks the present moment, see [isUnchangedSince]. */
    fun snapshot(): Int = latest

    fun isUnchangedSince(snapshot: Int): Boolean = snapshot == latest
}
