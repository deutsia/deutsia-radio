package com.opensource.i2pradio.recording

/** The user's auto-reconnect settings. */
data class RetrySettings(val enabled: Boolean, val windowMillis: Long, val intervalMillis: Long)

/**
 * Decides whether and when a recording that has no connection tries again. Asks
 * for the settings each time, so that a change counts at once.
 */
class RecordingRetry(
    private val settings: () -> RetrySettings,
    private val clock: () -> Long,
    private val firstWaitMillis: Long = 1000L
) {
    var hasRecorded = false
        private set
    /** In a row, since the stream was last stable. */
    var failures = 0
        private set
    private var outageSince = 0L
    private var connectedAt = 0L
    private var refusals = 0

    /**
     * Whether the server refused so many segments that it is more than a gap. At
     * once if nothing was ever recorded, as the user waits for an answer then.
     */
    val isRefusedForGood: Boolean get() = refusals > 0 && (!hasRecorded || refusals >= MAX_IN_A_ROW)

    /** Another station: the old one's failures don't count for it. */
    fun newStream() {
        failures = 0
        refusals = 0
    }

    fun connected() {
        connectedAt = clock()
    }

    /**
     * Audio arrived. The outage is only over once that has gone on for a while, or
     * a server that hangs up after every few bytes would be asked for ever.
     */
    fun received() {
        hasRecorded = true
        refusals = 0
        if (failures > 0 && clock() - connectedAt >= STABLE_MILLIS) failures = 0
    }

    /** A segment is missing, and the next one is asked for instead. */
    fun refused() {
        refusals++
    }

    /**
     * The wait before the next attempt, or null to give up.
     * @param segmented Made of many requests, where a failed one is not yet a lost
     *   connection. The user's settings only count after a few of them in a row.
     */
    fun afterFailure(segmented: Boolean = false): Long? {
        val now = clock()
        if (failures == 0) outageSince = now
        failures++
        // The user has just pressed record and wants to know whether it works.
        if (!hasRecorded) return if (failures < FIRST_ATTEMPTS) failures * firstWaitMillis else null

        val settings = settings()
        val left = settings.windowMillis - (now - outageSince)
        val growing = (firstWaitMillis shl (failures - 1).coerceAtMost(MAX_DOUBLINGS))
            .coerceAtMost(settings.intervalMillis.coerceAtLeast(firstWaitMillis))
        if (settings.enabled && left > 0) return growing.coerceAtMost(left)
        return if (segmented && failures < MAX_IN_A_ROW) growing else null
    }

    private companion object {
        const val FIRST_ATTEMPTS = 3
        const val MAX_IN_A_ROW = 5
        const val MAX_DOUBLINGS = 10
        const val STABLE_MILLIS = 10_000L
    }
}
