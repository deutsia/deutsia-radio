package com.opensource.i2pradio

import android.app.Activity
import android.app.Application
import android.os.Bundle
import com.opensource.i2pradio.auto.AndroidAutoComponentManager
import com.opensource.i2pradio.recording.RecordingScheduler
import com.opensource.i2pradio.recording.UnfinishedRecordings
import com.opensource.i2pradio.tor.TorManager
import com.opensource.i2pradio.tor.TorService
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.util.SecureImageLoader
import com.opensource.i2pradio.util.appScope
import com.opensource.i2pradio.utils.LibraryLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class I2PRadioApplication : Application() {

    private val torStateListener: (TorManager.TorState) -> Unit = { _ ->
        // Invalidate image loader cache when Tor state changes
        // This ensures images use the correct proxy settings
        SecureImageLoader.invalidateCache()
    }

    override fun onCreate() {
        super.onCreate()

        // The errors of the player library name the address of the station
        androidx.media3.common.util.Log.setLogStackTraces(false)

        // Before anything is stored, or a new installation would count as an old one
        PreferencesHelper.keepLook(this)

        // Then this: the app may have been killed while the library was being encrypted, decrypted or
        // given a new password, and nothing may open it before that is completed
        LibraryLock.start(this)
        registerActivityLifecycleCallbacks(LockWhenLeft(this))

        appScope.launch(Dispatchers.IO) { UnfinishedRecordings.finishAll(this@I2PRadioApplication) }
        // After a force stop or an update there is no alarm any more
        RecordingScheduler.refresh(this)

        // Reconcile the Android Auto media library component with the stored
        // opt-in preference on every launch. Off by default — the component
        // stays disabled unless the user explicitly enabled it in Settings.
        AndroidAutoComponentManager.applyStoredPreference(this)

        // Dynamic colors are now applied at Activity level in MainActivity
        // to allow toggling Material You on/off without requiring app restart

        // Initialize TorManager early if Tor is enabled
        // This ensures Force Tor settings work immediately on app launch
        if (PreferencesHelper.isEmbeddedTorEnabled(this)) {
            TorManager.initialize(this)
            // Add listener to invalidate image loader when Tor state changes
            TorManager.addStateListener(torStateListener)
            // Auto-start Tor if enabled and not already connected
            if (PreferencesHelper.isAutoStartTorEnabled(this) &&
                TorManager.state != TorManager.TorState.CONNECTED &&
                TorManager.state != TorManager.TorState.STARTING) {
                TorService.start(this)
            }
        }
    }
}

/** Locks the library when no screen of the app is seen any more, also if that happens during the login. */
private class LockWhenLeft(private val app: Application) : Application.ActivityLifecycleCallbacks {
    private var started = 0

    override fun onActivityStarted(activity: Activity) {
        started++
    }

    override fun onActivityStopped(activity: Activity) {
        started--
        // A screen that is only made anew is not left
        if (started == 0 && !activity.isChangingConfigurations) LibraryLock.lock(app)
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}
