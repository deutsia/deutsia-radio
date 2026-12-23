package com.opensource.i2pradio.playback

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.utils.DatabaseEncryptionManager

/** Whether the names of stations and songs must not be read on the locked phone. */
object LockScreenNames {
    /**
     * Always with an encrypted library: its names are only for those who can open it. Also when that
     * cannot be found out. Reads a file, so not on the main thread.
     */
    fun areHidden(context: Context): Boolean = PreferencesHelper.hidesNamesOnLockScreen(context) ||
        runCatching { DatabaseEncryptionManager.isDatabaseEncryptionEnabled(context) }.getOrDefault(true)
}

/**
 * Whether the phone is locked. The lock screen shows the media session however private the
 * notification is, so names have to be taken out of both. That happens as soon as the screen goes
 * off, because Android does not say when the lock closes. Main thread only.
 */
class PhoneLock(private val context: Context, private val onChanged: () -> Unit) {
    var isLocked = true
        private set

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) = look(unlocked = intent?.action == Intent.ACTION_USER_PRESENT)
    }

    fun start() {
        context.registerReceiver(receiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        })
        look()
    }

    fun stop() = context.unregisterReceiver(receiver)

    private fun look(unlocked: Boolean = false) {
        val isOff = !context.getSystemService(PowerManager::class.java).isInteractive
        val now = !unlocked && (isOff || context.getSystemService(KeyguardManager::class.java).isKeyguardLocked)
        if (now == isLocked) return
        isLocked = now
        onChanged()
    }
}
