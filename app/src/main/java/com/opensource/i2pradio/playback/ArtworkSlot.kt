package com.opensource.i2pradio.playback

import com.opensource.i2pradio.RequestGuard

/**
 * The logo of the current station and the one load that may fill it. A logo can
 * take long, above all through Tor: one that arrives after the station changed or
 * playback was stopped is refused.
 *
 * Not thread-safe: every call belongs on the main thread.
 *
 * @param K what is loaded, and in which way
 * @param A the loaded image
 */
class ArtworkSlot<K : Any, A : Any> {
    private val loads = RequestGuard()
    private var key: K? = null

    var artwork: A? = null
        private set

    /**
     * The station has the logo [newKey], or none. An image of another key is dropped.
     * @return the id of the load to start now, or null if the logo is there, on its
     *   way or not wanted. A load that has failed is started again.
     */
    fun request(newKey: K?): Int? {
        if (newKey != key) clear()
        if (newKey == null || artwork != null || loads.inFlight) return null
        key = newKey
        return loads.begin()
    }

    /** The load [id] has ended, with null if it failed. True if there is a new image to show. */
    fun finish(id: Int, loaded: A?): Boolean {
        if (!loads.finish(id)) return false
        artwork = loaded
        return loaded != null
    }

    /** Nothing that is still loading may appear any more. */
    fun clear() {
        loads.cancel()
        key = null
        artwork = null
    }
}
