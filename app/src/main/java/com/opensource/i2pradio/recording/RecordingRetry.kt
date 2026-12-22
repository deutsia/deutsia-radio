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
    private var hasRecorded = false
    private var failures = 0
    private var outageSince = 0L
    private var connectedAt = 0L

    /** Another station: the old one's failures don't count for it. */
    fun newStream() {
        failures = 0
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
        if (failures > 0 && clock() - connectedAt >= STABLE_MILLIS) failures = 0
    }

    /** The wait before the next attempt, or null to give up. */
    fun afterFailure(): Long? {
        val now = clock()
        if (failures == 0) outageSince = now
        failures++
        // The user has just pressed record and wants to know whether it works.
        if (!hasRecorded) return if (failures < FIRST_ATTEMPTS) failures * firstWaitMillis else null

        val settings = settings()
        val left = settings.windowMillis - (now - outageSince)
        if (!settings.enabled || left <= 0) return null
        val growing = firstWaitMillis shl (failures - 1).coerceAtMost(MAX_DOUBLINGS)
        return growing.coerceAtMost(settings.intervalMillis.coerceAtLeast(firstWaitMillis)).coerceAtMost(left)
    }

    private companion object {
        const val FIRST_ATTEMPTS = 3
        const val MAX_DOUBLINGS = 10
        const val STABLE_MILLIS = 10_000L
    }
}
