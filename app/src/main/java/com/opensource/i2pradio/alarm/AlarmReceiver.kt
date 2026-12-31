package com.opensource.i2pradio.alarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.opensource.i2pradio.util.appScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * The alarms of [AlarmScheduler], the buttons of the notifications, and everything after which
 * Android has forgotten an alarm or it rings at the wrong time. Not exported. Android itself can
 * still call it, also before the phone is unlocked for the first time. Only switched on while an
 * alarm is.
 */
class AlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action !in ACTIONS) return
        val app = context.applicationContext
        val isAlarm = action == ACTION_RING || action == ACTION_EARLY || action == ACTION_LATE
        // First of all. The service finds out itself what there is to do.
        val isStarted = isAlarm && AlarmService.start(app)
        val result = goAsync()
        appScope.launch(Dispatchers.IO) {
            try {
                when (action) {
                    ACTION_STOP -> AlarmScheduler.stop(app)
                    ACTION_SNOOZE -> AlarmScheduler.snooze(app, AlarmRepository.SNOOZE_MINUTES)
                    ACTION_SKIP -> AlarmScheduler.change(app) { state, now, zone ->
                        AlarmPlan.skipAt(state, intent.getLongExtra(EXTRA_AT, 0), now, zone)
                    }
                    ACTION_SHOW -> if (AlarmService.isRunning) AlarmService.start(app)
                    else -> AlarmScheduler.update(app, isAlarm, isStarted)
                }
            } finally {
                result.finish()
            }
        }
    }

    internal companion object {
        private const val PREFIX = "com.opensource.i2pradio.alarm."
        const val ACTION_RING = PREFIX + "RING"
        const val ACTION_EARLY = PREFIX + "EARLY"
        /** The first of them did not come. */
        const val ACTION_LATE = PREFIX + "LATE"
        const val ACTION_STOP = PREFIX + "STOP"
        const val ACTION_SNOOZE = PREFIX + "SNOOZE"
        /** Leave out what rings at [EXTRA_AT]. */
        const val ACTION_SKIP = PREFIX + "SKIP"
        const val EXTRA_AT = "at"
        /** The notification was swiped away. It holds the buttons, so it comes back. */
        const val ACTION_SHOW = PREFIX + "SHOW"

        private val ACTIONS = setOf(
            ACTION_RING, ACTION_EARLY, ACTION_LATE, ACTION_STOP, ACTION_SNOOZE, ACTION_SKIP, ACTION_SHOW,
            Intent.ACTION_LOCKED_BOOT_COMPLETED,
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED"
        )

        fun intent(context: Context, action: String): Intent = Intent(context, AlarmReceiver::class.java).setAction(action)
            .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
    }
}
