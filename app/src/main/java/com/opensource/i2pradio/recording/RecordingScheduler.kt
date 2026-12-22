package com.opensource.i2pradio.recording

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import com.opensource.i2pradio.util.appScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Sees to it that scheduled recordings start. There is a single alarm, for the next thing
 * that happens to any schedule. Whenever it rings, and whenever something changes,
 * everything is worked out anew from [ScheduleStore] and the clock.
 *
 * Never opens the library.
 */
object RecordingScheduler {

    private const val TAG = "RecordingScheduler"
    private const val RETRY_START_MILLIS = 1_000L
    private const val RETRY_READ_MILLIS = 15 * 60_000L

    private val _changes = MutableStateFlow(0)

    /** Counts up when schedules, their stations, their results or the permissions may have changed. */
    val changes: StateFlow<Int> = _changes.asStateFlow()

    /** Work everything out again, for example when a screen returns from the settings of the phone. */
    fun refresh(context: Context) {
        val app = context.applicationContext
        appScope.launch(Dispatchers.IO) { update(app) }
    }

    /**
     * Start what is due, set the alarm for what comes next, and tell the user about what was
     * missed. Off the main thread.
     *
     * @param isAlarm called by the alarm, so there is no point in setting it for right now
     */
    internal fun update(context: Context, isAlarm: Boolean = false) {
        val app = context.applicationContext
        val snapshots = ScheduleStore.get(app).allOrNull()
        if (snapshots == null) {
            // The keys of the phone may not be ready yet. Don't wake it for that.
            alarms(app).set(AlarmManager.RTC, System.currentTimeMillis() + RETRY_READ_MILLIS, alarm(app))
            return
        }
        synchronized(this) {
            val running = ScheduledRecordingService.running.value.keys
            val now = System.currentTimeMillis()
            lateinit var plan: SchedulePlan
            ScheduleLog.get(app).update { histories ->
                plan = SchedulePlan.of(snapshots, histories, running, now, ScheduleAccess.mayUseExactAlarms(app))
                plan.histories
            }
            var wakeAt = plan.wakeAt
            if (plan.due.any { it.snapshot.scheduleId !in running } && !ScheduledRecordingService.start(app) && !isAlarm) {
                // Android refuses it in the background, but not when an exact alarm rings.
                wakeAt = now + RETRY_START_MILLIS
            }
            setAlarm(app, wakeAt)
            plan.lost.forEach { (snapshot, run) -> ScheduleNotifications.showResult(app, snapshot.scheduleId, snapshot.stationName, run) }
        }
        _changes.update { it + 1 }
    }

    /** What must be recorded now, for the service. */
    internal fun due(context: Context): List<DueRecording>? {
        val snapshots = ScheduleStore.get(context).allOrNull() ?: return null
        val running = ScheduledRecordingService.running.value.keys
        return SchedulePlan.of(snapshots, ScheduleLog.get(context).all(), running, System.currentTimeMillis(), true).due
    }

    /** @param ids of all schedules in the library */
    internal fun schedulesChanged(context: Context, ids: Set<Long>) {
        ScheduleLog.get(context).update { histories -> histories.filterKeys { it in ids } }
        update(context)
    }

    private fun setAlarm(context: Context, at: Long?) {
        val alarms = alarms(context)
        val intent = alarm(context)
        if (at == null) {
            alarms.cancel(intent)
            return
        }
        try {
            if (ScheduleAccess.mayUseExactAlarms(context)) {
                alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
                return
            }
        } catch (e: SecurityException) {
            // Taken back just now.
            Log.w(TAG, "Exact alarms are not allowed")
        }
        // Late, and Android may refuse the service then. But the user gets to know.
        alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
    }

    private fun alarms(context: Context) = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

    private fun alarm(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, 0, Intent(context, ScheduleReceiver::class.java).setAction(ScheduleReceiver.ACTION_ALARM),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )
}
