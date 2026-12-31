package com.opensource.i2pradio.playback

import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test

/** With a phone that is on and unlocked. */
class PhoneLockTest {
    private var receiver: BroadcastReceiver? = null
    private val test = InstrumentationRegistry.getInstrumentation()
    private val context = object : ContextWrapper(test.targetContext) {
        override fun registerReceiver(receiver: BroadcastReceiver?, filter: IntentFilter?): Intent? {
            this@PhoneLockTest.receiver = receiver
            return null
        }
    }

    /** An alarm can switch the screen on again before Android says that it went off. */
    @Test
    fun aScreenThatWasOffCountsAsLocked() = test.runOnMainSync {
        val seen = mutableListOf<Boolean>()
        lateinit var lock: PhoneLock
        lock = PhoneLock(context) { seen += lock.isLocked }
        lock.start()
        fun hear(action: String) = receiver!!.onReceive(context as Context, Intent(action))
        assertEquals(listOf(false), seen)
        hear(Intent.ACTION_SCREEN_OFF)
        assertEquals(listOf(false, true), seen)
        hear(Intent.ACTION_SCREEN_ON)
        assertEquals(listOf(false, true, false), seen)
        hear(Intent.ACTION_SCREEN_OFF)
        hear(Intent.ACTION_USER_PRESENT)
        assertEquals(listOf(false, true, false, true, false), seen)
    }
}
