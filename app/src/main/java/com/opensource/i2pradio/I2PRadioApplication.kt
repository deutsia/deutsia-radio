package com.opensource.i2pradio

import android.app.Application
import android.util.Log
import com.opensource.i2pradio.auto.AndroidAutoComponentManager
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.recording.RecordingScheduler
import com.opensource.i2pradio.recording.UnfinishedRecordings
import com.opensource.i2pradio.tor.TorManager
import com.opensource.i2pradio.tor.TorService
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.util.SecureImageLoader
import com.opensource.i2pradio.util.appScope
import com.opensource.i2pradio.utils.DatabaseEncryptionManager
import com.opensource.i2pradio.utils.OldSettings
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

        // The app may have been killed while the library was being encrypted, decrypted or
        // given a new password
        try {
            DatabaseEncryptionManager.finishConversion(this, RadioDatabase.NAME)
        } catch (e: OldSettings.UnreadableException) {
            // Nothing has changed, and the library is not opened before it is known. The next start tries again.
            Log.e("I2PRadioApplication", "The settings of the encryption can't be read", e)
        }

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
