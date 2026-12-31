package com.opensource.i2pradio.recording

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.playback.LockScreenNames
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.util.appScope
import com.opensource.i2pradio.utils.LibraryLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Sees to it that scheduled recordings start. There is a single alarm, for the next thing
 * that happens to any schedule. Whenever it rings, and whenever something changes,
 * everything is worked out anew from [ScheduleStore] and the clock.
 *
 * Never opens a library that is encrypted.
 */
object RecordingScheduler {

    private const val TAG = "RecordingScheduler"
    private const val RETRY_START_MILLIS = 1_000L
    private const val RETRY_READ_MILLIS = 15 * 60_000L
    private const val QUICK_RETRY_MILLIS = 60_000L
    private const val MAX_QUICK_RETRIES = 5

    private val _changes = MutableStateFlow(0)

    /** Counts up when schedules, their stations, their results or the permissions may have changed. */
    val changes: StateFlow<Int> = _changes.asStateFlow()

    private val hidesNames = AtomicBoolean()

    /** Work everything out again, for example when a screen returns from the settings of the phone. */
    fun refresh(context: Context) {
        val app = context.applicationContext
        appScope.launch(Dispatchers.IO) { update(app) }
        if (hidesNames.compareAndSet(false, true)) appScope.launch(Dispatchers.IO) { hideNames(app) }
    }

    /** Notifications that were there before the user hid the names, or encrypted the library, must not keep them. */
    private suspend fun hideNames(context: Context) = merge(PreferencesHelper.changes(context), _changes)
        // Only then, because this looks at the lock of the library, which makes one if there is none.
        .map { mayShowNames(context) && LockScreenNames.areHidden(context) }.distinctUntilChanged().filter { it }
        .collect {
            ScheduleNotifications.removeNamedResults(context)
            // The service shows its own again.
            _changes.update { it + 1 }
        }

    private fun mayShowNames(context: Context) =
        ScheduledRecordingService.running.value.isNotEmpty() || ScheduleNotifications.hasNamedResults(context)

    /**
     * Start what is due, set the alarm for what comes next, and tell the user about what was
     * missed. Off the main thread.
     *
     * @param isAlarm called by the alarm, so there is no point in setting it for right now
     * @param retries how often the store could not be read since the alarm rang
     */
    internal fun update(
        context: Context, isAlarm: Boolean = false, retries: Int = 0,
        store: ScheduleStore = ScheduleStore.get(context.applicationContext)
    ) {
        val app = context.applicationContext
        val snapshots = store.allOrNull()
        if (snapshots == null) {
            readAgainLater(app, isAlarm, retries)
            return
        }
        if (snapshots.isNotEmpty()) catchUp(app)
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
            plan.lost.forEach { (snapshot, run) ->
                // It was cut off with the app, which could not remove this.
                ScheduleNotifications.manager(app).cancel(ScheduleNotifications.runningId(snapshot.scheduleId))
                ScheduleNotifications.showResult(app, snapshot.scheduleId, snapshot.stationName, run)
            }
        }
        _changes.update { it + 1 }
    }

    /**
     * The keys of the phone may not be ready yet. The alarm for the next recording stays as it
     * is, so these are others.
     */
    private fun readAgainLater(context: Context, isAlarm: Boolean, retries: Int) {
        val now = System.currentTimeMillis()
        if (isAlarm && retries < MAX_QUICK_RETRIES) {
            // A recording should begin now.
            setExact(context, now + QUICK_RETRY_MILLIS, alarm(context, ScheduleReceiver.ACTION_QUICK_RETRY, retries + 1))
        } else {
            // Not worth waking the phone.
            alarms(context).set(AlarmManager.RTC, now + RETRY_READ_MILLIS, alarm(context, ScheduleReceiver.ACTION_RETRY))
        }
    }

    /** The app ended before a change reached the store. Opening the library brings it there. */
    internal fun catchUp(context: Context) {
        val isBehind = ScheduleCopyMark.get(context).isSet || ScheduleCopyMark.ofAlarms(context).isSet
        if (!isBehind || RadioDatabase.openOrNull() != null) return
        try {
            if (!LibraryLock.isEncrypted(context)) RadioDatabase.getDatabase(context)
        } catch (e: Exception) {
            Log.w(TAG, "The library can't be opened: ${e.javaClass.simpleName}")
        }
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
        val intent = alarm(context, ScheduleReceiver.ACTION_ALARM)
        // Before the alarm is set, or it could not ring.
        setReceiver(context, at != null)
        if (at == null) alarms(context).cancel(intent) else setExact(context, at, intent)
    }

    /**
     * Without a plan the app has no reason to be started with the phone. That would also start
     * Tor, if the user wants it with the app.
     */
    private fun setReceiver(context: Context, isNeeded: Boolean) {
        val receiver = ComponentName(context, ScheduleReceiver::class.java)
        val state =
            if (isNeeded) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
        val packages = context.packageManager
        if (packages.getComponentEnabledSetting(receiver) != state) {
            packages.setComponentEnabledSetting(receiver, state, PackageManager.DONT_KILL_APP)
        }
    }

    private fun setExact(context: Context, at: Long, intent: PendingIntent) {
        val alarms = alarms(context)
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

    /** Each [action] has an alarm of its own. */
    private fun alarm(context: Context, action: String, retries: Int = 0): PendingIntent = PendingIntent.getBroadcast(
        context, 0,
        Intent(context, ScheduleReceiver::class.java).setAction(action).putExtra(ScheduleReceiver.EXTRA_RETRIES, retries),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )
}
