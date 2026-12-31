package com.opensource.i2pradio.recording

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.opensource.i2pradio.I2PRadioApplication
import com.opensource.i2pradio.util.appScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * The alarm of [RecordingScheduler], and everything after which Android has forgotten it or
 * it rings at the wrong time: the start of the phone, an update of the app, a change of the
 * clock, the time zone or the permission. Not exported. Android itself can still call it.
 * Only switched on while something is planned.
 */
class ScheduleReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in ACTIONS) return
        val app = context.applicationContext
        I2PRadioApplication.startUp(app)
        val result = goAsync()
        appScope.launch(Dispatchers.IO) {
            try {
                RecordingScheduler.update(
                    app,
                    isAlarm = intent.action == ACTION_ALARM || intent.action == ACTION_QUICK_RETRY,
                    retries = intent.getIntExtra(EXTRA_RETRIES, 0)
                )
            } finally {
                result.finish()
            }
        }
    }

    internal companion object {
        const val ACTION_ALARM = "com.opensource.i2pradio.recording.ALARM"
        /** The alarm rang, but what is planned could not be read. */
        const val ACTION_QUICK_RETRY = "com.opensource.i2pradio.recording.QUICK_RETRY"
        const val ACTION_RETRY = "com.opensource.i2pradio.recording.RETRY"
        const val EXTRA_RETRIES = "retries"
        private val ACTIONS = setOf(
            ACTION_ALARM,
            ACTION_QUICK_RETRY,
            ACTION_RETRY,
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED"
        )
    }
}
