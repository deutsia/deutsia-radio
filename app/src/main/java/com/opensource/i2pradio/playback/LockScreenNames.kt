package com.opensource.i2pradio.playback

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.utils.LibraryLock

/** Whether the names of stations and songs must not be read on the locked phone. */
object LockScreenNames {
    /**
     * Always with an encrypted library: its names are only for those who can open it. Also when that
     * cannot be found out. Reads a file, so not on the main thread.
     */
    fun areHidden(context: Context): Boolean = PreferencesHelper.hidesNamesOnLockScreen(context) || areNeverShown(context)

    /**
     * Whether they must not be read while the phone is unlocked either. With an encrypted library nothing outside the window of
     * the app has a name: the history of the notifications, a headset and other apps keep what was there before the lock.
     */
    fun areNeverShown(context: Context): Boolean = LibraryLock.isEncrypted(context)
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
        override fun onReceive(context: Context?, intent: Intent?) = look(intent?.action)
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

    private fun look(news: String? = null) {
        val now = when (news) {
            Intent.ACTION_USER_PRESENT -> false
            // An alarm may have switched it on again already, before the lock has closed.
            Intent.ACTION_SCREEN_OFF -> true
            else -> !context.getSystemService(PowerManager::class.java).isInteractive ||
                context.getSystemService(KeyguardManager::class.java).isKeyguardLocked
        }
        if (now == isLocked) return
        isLocked = now
        onChanged()
    }
}
