package com.opensource.i2pradio.playback

import android.content.Context
import android.net.wifi.WifiManager
import android.os.PowerManager

/**
 * Keeps the phone awake while a dropped stream is being recovered. ExoPlayer has
 * locks of its own, but only while it plays or loads: between two attempts the
 * phone could fall asleep, and with it the timer for the next one. Scheduled recordings
 * have no player at all.
 */
class ReconnectLocks(context: Context) {
    private val wakeLock = (context.getSystemService(Context.POWER_SERVICE) as PowerManager)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, TAG)
        .apply { setReferenceCounted(false) }

    // The replacement for this mode only works while the screen is on.
    @Suppress("DEPRECATION")
    private val wifiLock = (context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager)
        ?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, TAG)
        ?.apply { setReferenceCounted(false) }

    /** Hold on from now, or for longer. The wake lock ends by itself if [release] never comes. */
    fun hold(timeoutMillis: Long) {
        wakeLock.acquire(timeoutMillis)
        wifiLock?.acquire()
    }

    fun release() {
        if (wakeLock.isHeld) wakeLock.release()
        if (wifiLock?.isHeld == true) wifiLock.release()
    }

    companion object {
        /** One for all: Android keeps the names in its statistics, and they must not say what the app did. */
        const val TAG = "deutsia:radio"
    }
}
