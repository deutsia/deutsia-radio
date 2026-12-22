package com.opensource.i2pradio.playback

/** The decisions about a stream that was interrupted, free of Android types for testing. */
object ReconnectPolicy {
    private const val STALL_DIRECT_MILLIS = 30_000L
    private const val STALL_PROXIED_MILLIS = 90_000L
    private const val OLD_CONNECTION_DIRECT_MILLIS = 5_000L
    private const val OLD_CONNECTION_PROXIED_MILLIS = 20_000L

    /** Nobody expects the radio to start by itself hours later, e.g. after a flight. */
    const val REVIVE_WITHIN_MILLIS = 60 * 60_000L

    /**
     * How long a stream may load without playing before it is connected again.
     * @param networkChanged the connection is older than the current network, so it is
     *   probably dead. A new one always gets the full time.
     */
    fun stallTimeoutMillis(proxied: Boolean, connectTimeoutSeconds: Long, networkChanged: Boolean): Long =
        if (networkChanged) {
            if (proxied) OLD_CONNECTION_PROXIED_MILLIS else OLD_CONNECTION_DIRECT_MILLIS
        } else {
            maxOf(if (proxied) STALL_PROXIED_MILLIS else STALL_DIRECT_MILLIS, connectTimeoutSeconds * 1000L)
        }

    /** On a first attempt a slow server gets all the time it needs, the user is waiting for it. */
    fun watchesForStall(hasPlayed: Boolean, reconnecting: Boolean): Boolean = hasPlayed || reconnecting

    /**
     * Whether a network that came back restarts a stream that was already given up.
     * @param offlineForMillis since it was given up, null if there was a network then:
     *   the stream itself was the problem, and only play tries it again
     * @param otherAudio something else plays by now and must not be interrupted
     */
    fun revives(offlineForMillis: Long?, otherAudio: Boolean): Boolean =
        offlineForMillis != null && offlineForMillis <= REVIVE_WITHIN_MILLIS && !otherAudio

    /**
     * Whether the service goes on when the user swipes the app away.
     * @param tryingToPlay playing, buffering, reconnecting or looking up a playlist
     * @param resumesAfterInterruption silent only until e.g. a call ends
     */
    fun outlivesTask(recording: Boolean, tryingToPlay: Boolean, resumesAfterInterruption: Boolean): Boolean =
        recording || tryingToPlay || resumesAfterInterruption
}
