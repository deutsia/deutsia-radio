package com.opensource.i2pradio

import android.app.Activity
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import androidx.core.os.UserManagerCompat
import com.opensource.i2pradio.alarm.AlarmScheduler
import com.opensource.i2pradio.alarm.RingingDialogs
import com.opensource.i2pradio.auto.AndroidAutoComponentManager
import com.opensource.i2pradio.net.StreamHttpClient
import com.opensource.i2pradio.recording.DeviceKeyFile
import com.opensource.i2pradio.recording.RecordingScheduler
import com.opensource.i2pradio.recording.ScheduleRepository
import com.opensource.i2pradio.recording.SealedRecordings
import com.opensource.i2pradio.recording.UnfinishedRecordings
import com.opensource.i2pradio.tor.TorManager
import com.opensource.i2pradio.tor.TorService
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.util.SecureImageLoader
import com.opensource.i2pradio.util.appScope
import com.opensource.i2pradio.utils.LibraryLock
import com.opensource.i2pradio.utils.UpdateReceiver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class I2PRadioApplication : Application() {

    private val torStateListener: (TorManager.TorState) -> Unit = { _ ->
        // Invalidate image loader cache when Tor state changes
        // This ensures images use the correct proxy settings
        SecureImageLoader.invalidateCache()
    }

    private var hasStarted = false

    override fun onCreate() {
        super.onCreate()
        // Only looks at two files, and nothing of the app may run for that
        if (UpdateReceiver.isOwnProcess(this)) return

        // The player library names the address of the station
        androidx.media3.common.util.Log.setLogLevel(androidx.media3.common.util.Log.LOG_LEVEL_OFF)
        Thread.getDefaultUncaughtExceptionHandler()?.let { android ->
            Thread.setDefaultUncaughtExceptionHandler { thread, e -> android.uncaughtException(thread, if (hidesMessages()) nameless(e) else e) }
        }

        if (UserManagerCompat.isUserUnlocked(this)) return startUp()
        // The phone was started and not unlocked yet. Only an alarm runs then, see AlarmReceiver,
        // and nothing else of the app can be read.
        registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                unregisterReceiver(this)
                startUp()
            }
        }, IntentFilter(Intent.ACTION_USER_UNLOCKED))
        AlarmScheduler.refresh(this)
    }

    private fun hidesMessages() = try {
        UserManagerCompat.isUserUnlocked(this) && LibraryLock.isEncrypted(this)
    } catch (_: Exception) {
        true
    }

    /** Main thread only. */
    private fun startUp() {
        if (hasStarted) return
        hasStarted = true

        // Before anything is stored, or a new installation would count as an old one
        PreferencesHelper.keepLook(this)

        // Then this: the app may have been killed while the library was being encrypted, decrypted or
        // given a new password, and nothing may open it before that is completed
        LibraryLock.start(this)
        StreamHttpClient.hidesServers = { LibraryLock.isEncrypted(this) }
        registerActivityLifecycleCallbacks(LockWhenLeft { LibraryLock.lock(this) })
        registerActivityLifecycleCallbacks(RingingDialogs())

        appScope.launch(Dispatchers.IO) {
            UnfinishedRecordings.finishAll(this@I2PRadioApplication)
            SealedRecordings.tidy(this@I2PRadioApplication)
            DeviceKeyFile.sweepAll(this@I2PRadioApplication)
        }
        // After a force stop or an update there is no alarm any more
        RecordingScheduler.refresh(this)
        appScope.launch(Dispatchers.IO) {
            RecordingScheduler.update(this@I2PRadioApplication)
            ScheduleRepository.quietDown(this@I2PRadioApplication)
        }
        AlarmScheduler.refresh(this)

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

    companion object {
        /**
         * If the app already runs since before the first unlock, make up for what was left out then.
         * Whatever may come before Android has told us about the unlock calls this first.
         */
        fun startUp(context: Context) {
            (context.applicationContext as? I2PRadioApplication)?.startUp()
        }
    }
}

/** For Android, which keeps what a crash says: where it was, but no message, because that can name a station or an address. */
internal fun nameless(e: Throwable): Throwable = RuntimeException(e.javaClass.name).apply { stackTrace = e.stackTrace }

/** Locks the library when no screen of the app is seen any more, also if that happens during the login. */
internal class LockWhenLeft(private val lock: () -> Unit) : Application.ActivityLifecycleCallbacks {
    /** Not a number: the screen of an alarm can have been started before anybody looked, and ends later. */
    private val started = HashSet<Activity>()

    override fun onActivityStarted(activity: Activity) {
        started += activity
    }

    override fun onActivityStopped(activity: Activity) {
        // A screen that is only made anew is not left
        if (started.remove(activity) && started.isEmpty() && !activity.isChangingConfigurations) lock()
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}
