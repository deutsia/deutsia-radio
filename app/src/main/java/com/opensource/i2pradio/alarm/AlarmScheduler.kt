package com.opensource.i2pradio.alarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import com.opensource.i2pradio.MainActivity
import com.opensource.i2pradio.recording.ScheduleAccess
import com.opensource.i2pradio.util.appScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.TimeZone

/**
 * Sees to it that alarms ring. Android is told of two things: the next ring, and a moment shortly
 * before, to look for the station. Everything is worked out anew from [AlarmStore] and the clock
 * whenever something happens. The library is not needed.
 */
internal object AlarmScheduler {

    private const val TAG = "AlarmScheduler"
    /** While something rings, Android starts the app again after this time if it dies. */
    const val GUARD_MILLIS = 90_000L

    private val _changes = MutableStateFlow(0)
    /** Counts up when alarms, their stations or the way to them may have changed. */
    val changes: StateFlow<Int> = _changes.asStateFlow()

    /** Work everything out again. */
    fun refresh(context: Context) {
        val app = context.applicationContext
        appScope.launch(Dispatchers.IO) { update(app) }
    }

    /**
     * Set the alarms of Android, and tell the user about what was missed. Off the main thread.
     * Only an exact alarm may start [AlarmService] at any time, so if it is needed at once and
     * this is not one, an alarm is set for now.
     *
     * @param isAlarm called by such an alarm
     * @param isStarted whether that could start the service
     */
    @Synchronized
    fun update(context: Context, isAlarm: Boolean = false, isStarted: Boolean = false) {
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        val plan = look(app, now)
        val isRunning = isStarted || AlarmService.isRunning
        if (plan.rings && isAlarm && !isRunning) {
            // Android does not let the service start. It can still play the sound itself.
            val ringing = AlarmStore.get(app).update { AlarmPlan.begin(plan, now) }.ringing!!
            // Posting it again would make it last longer. The guard alarm only does if it is gone, as after a restart of the phone.
            if (plan.due.isNotEmpty() || !AlarmNotifications.isPlainShown(app)) {
                AlarmNotifications.ringWithoutService(app, ringing.since, ringing.joinedAt + AlarmTiming.LATE_MILLIS - now)
            }
        } else if (!plan.rings) AlarmNotifications.cancelPlain(app)
        // Before the alarms are set, or they could not ring.
        setReceiver(app, plan.state.alarms.any { it.isEnabled })
        val ring = when {
            !plan.rings -> plan.next?.at
            isAlarm || isRunning -> minOf(now + GUARD_MILLIS, plan.next?.at ?: Long.MAX_VALUE)
            else -> now
        }
        setRing(app, ring)
        val early = plan.prepareAt?.let { if (it > now) it else now }
        setEarly(app, early?.takeUnless { plan.rings || (it == now && (isAlarm || isRunning)) })
        AlarmNotifications.showSnoozed(app, plan.state.alarms.mapNotNull { it.snoozedUntil }.filter { it > now }.minOrNull())
        _changes.update { it + 1 }
    }

    /** What is to be done now. Clears away and reports what is over. */
    private fun look(context: Context, now: Long): AlarmPlan {
        lateinit var plan: AlarmPlan
        AlarmStore.get(context).update { state -> AlarmPlan.of(state, now, TimeZone.getDefault()).also { plan = it }.state }
        plan.missed.forEach { AlarmNotifications.showMissed(context, it) }
        plan.unheard?.let { AlarmNotifications.showUnheard(context, it) }
        return plan
    }

    /**
     * For the service: what is due rings from now on.
     * @param isNewStart the service has just begun, so if something rings already, the app had died
     */
    @Synchronized
    fun begin(context: Context, isNewStart: Boolean): AlarmPlan {
        val now = System.currentTimeMillis()
        val store = AlarmStore.get(context)
        look(context, now)
        store.update { state ->
            val ringing = state.ringing
            if (isNewStart && ringing != null) state.copy(ringing = ringing.copy(starts = ringing.starts + 1)) else state
        }
        val plan = look(context, now)
        store.update { AlarmPlan.begin(plan, now) }
        // Now it is stored that it rings, so nothing is due any more.
        return look(context, now).also { if (it.rings) setRing(context, minOf(now + GUARD_MILLIS, it.next?.at ?: Long.MAX_VALUE)) }
    }

    /** Change the alarms, and everything that follows from it. Off the main thread. */
    fun change(context: Context, change: (AlarmState, Long, TimeZone) -> AlarmState): AlarmState {
        val changed = synchronized(this) {
            val now = System.currentTimeMillis()
            look(context, now)
            AlarmStore.get(context).update { change(it, now, TimeZone.getDefault()) }
        }
        update(context)
        return changed
    }

    fun stop(context: Context) {
        change(context) { state, _, _ -> AlarmPlan.stop(state) }
        AlarmNotifications.cancelPlain(context)
    }

    fun snooze(context: Context, minutes: Int) {
        change(context) { state, now, _ -> AlarmPlan.snooze(state, now + minutes * 60_000L) }
        AlarmNotifications.cancelPlain(context)
    }

    /** Without an alarm the app has no reason to be started with the phone. */
    private fun setReceiver(context: Context, isNeeded: Boolean) {
        val receiver = ComponentName(context, AlarmReceiver::class.java)
        val state = if (isNeeded) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
        val packages = context.packageManager
        if (packages.getComponentEnabledSetting(receiver) != state) {
            packages.setComponentEnabledSetting(receiver, state, PackageManager.DONT_KILL_APP)
        }
    }

    /** The only kind of alarm that Android never moves. It also shows the time in the status bar. */
    private fun setRing(context: Context, at: Long?) {
        val intent = intent(context, AlarmReceiver.ACTION_RING)
        if (at == null) return alarms(context).cancel(intent)
        val open = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        exactly(context, at, intent) { alarms(context).setAlarmClock(AlarmManager.AlarmClockInfo(at, open), intent) }
    }

    /** Android may hold this one back for some minutes while the phone sleeps. So nothing depends on it. */
    private fun setEarly(context: Context, at: Long?) {
        val intent = intent(context, AlarmReceiver.ACTION_EARLY)
        if (at == null) return alarms(context).cancel(intent)
        exactly(context, at, intent) { alarms(context).setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent) }
    }

    private fun exactly(context: Context, at: Long, intent: PendingIntent, set: () -> Unit) {
        try {
            if (ScheduleAccess.mayUseExactAlarms(context)) return set()
        } catch (e: SecurityException) {
            // Taken back just now.
            Log.w(TAG, "Exact alarms are not allowed")
        }
        alarms(context).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
    }

    private fun alarms(context: Context) = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

    private fun intent(context: Context, action: String): PendingIntent =
        PendingIntent.getBroadcast(context, 0, AlarmReceiver.intent(context, action), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
}
