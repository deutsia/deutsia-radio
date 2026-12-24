package com.opensource.i2pradio.playback

import androidx.annotation.VisibleForTesting
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Stations that do not want to be played by apps like this one. SomaFM says so in its terms of
 * service and refuses the name of the app. It is asked once when the user presses play, in case
 * that changes, but not again and again, and nothing is done to get around the refusal.
 */
object NoThirdPartyApps {
    @VisibleForTesting
    internal var hosts = setOf("somafm.com")

    fun owns(url: String?): Boolean {
        val host = url?.toHttpUrlOrNull()?.host ?: return false
        return hosts.any { host == it || host.endsWith(".$it") }
    }
}
