package com.opensource.i2pradio.recording

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.net.SettingsSource
import com.opensource.i2pradio.net.StreamRoute
import com.opensource.i2pradio.playback.ReconnectLocks
import com.opensource.i2pradio.tor.TorManager
import com.opensource.i2pradio.ui.PreferencesHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.coroutines.resume

/**
 * Records what [RecordingScheduler] says is due, apart from the radio: it has no player, no
 * audio focus and no media session, so neither disturbs the other. Several schedules can
 * run at the same time.
 *
 * It keeps no state that a restart would lose. What is due, and until when, is worked out
 * from the clock each time, so it also goes on after the app was killed.
 */
class ScheduledRecordingService : Service() {

    /** Main thread only. */
    private class Active(val run: ScheduledRun, var snapshot: ScheduleSnapshot)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val active = mutableMapOf<Long, Active>()
    /** Those that ended since [check] began to look what is due. */
    private val justEnded = mutableSetOf<Long>()
    /** Stopped by the user while nothing recorded them, and not yet noted by [check]. */
    private val stopped = mutableSetOf<Long>()
    private val checks = Channel<Unit>(Channel.CONFLATED)
    private val engine by lazy { RecordingEngine(this) }
    private val locks by lazy { ReconnectLocks(this, "deutsia:schedule") }
    private var lastStartId = 0
    /** The notification that keeps the service in the foreground. */
    private var foregroundId = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ScheduleNotifications.createChannels(this)
        scope.launch { for (check in checks) check() }
        scope.launch { RecordingScheduler.changes.collect { checks.trySend(Unit) } }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        if (!showForeground()) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_STOP) {
            val id = intent.getLongExtra(EXTRA_ID, 0)
            val run = active[id]?.run
            if (run != null) run.end(RunReason.STOPPED) else {
                // The notification is a leftover from before the app was killed.
                ScheduleNotifications.manager(this).cancel(ScheduleNotifications.runningId(id))
                // Its time may not be over, and then it would begin again.
                stopped += id
            }
        }
        checks.trySend(Unit)
        return START_STICKY
    }

    /** Must happen at once after each start. */
    private fun showForeground(): Boolean {
        val shown = active.entries.firstOrNull { ScheduleNotifications.runningId(it.key) == foregroundId } ?: active.entries.firstOrNull()
        return try {
            val id = shown?.let { ScheduleNotifications.runningId(it.key) } ?: ScheduleNotifications.STARTING_ID
            val notification = shown?.let { notificationOf(it.key, it.value) } ?: ScheduleNotifications.starting(this)
            ServiceCompat.startForeground(
                this, id, notification,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
            )
            foregroundId = id
            true
        } catch (e: IllegalStateException) {
            // Android restarted the service by itself and doesn't let it work. An exact alarm may.
            Log.w(TAG, "Not allowed to run in the foreground")
            RecordingScheduler.refresh(this)
            false
        }
    }

    /** Compare what runs with what should. */
    private suspend fun check() {
        val startId = lastStartId
        val noted = stopped.toSet()
        if (noted.isNotEmpty()) withContext(Dispatchers.IO) { noteStopped(noted) }
        val snapshots = withContext(Dispatchers.IO) { ScheduleStore.get(this@ScheduledRecordingService).allOrNull() }
            ?.associateBy { it.scheduleId }
        // If it can't be read just now, what runs goes on.
        if (snapshots != null) {
            for ((id, active) in active.toMap()) follow(active, snapshots[id])
            // Last, with nothing between the answer and its use: a recording that the user stops
            // meanwhile must not begin again. Each end leads to another check.
            justEnded.clear()
            val due = withContext(Dispatchers.IO) { RecordingScheduler.due(this@ScheduledRecordingService) }.orEmpty()
            due.filter { it.snapshot.scheduleId !in active && it.snapshot.scheduleId !in justEnded && it.snapshot.scheduleId !in stopped }.forEach(::begin)
        }
        stopped -= noted
        if (active.isEmpty()) {
            locks.release()
            // Not if it was started again since: that start is checked next.
            if (stopSelfResult(startId)) ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            return
        }
        active.values.forEach { it.run.look() }
        val now = System.currentTimeMillis()
        val end = active.values.maxOf { it.run.window.endMillis }
        locks.hold((end - now).coerceAtLeast(0) + CLOSING_MILLIS)
        // The names may have to be hidden now.
        publish()
        showForeground()
    }

    private fun noteStopped(ids: Set<Long>) {
        val log = ScheduleLog.get(this)
        for (id in ids) log.updateRun(id) { it?.stoppedAfterCutOff(System.currentTimeMillis()) }
        RecordingScheduler.update(this)
    }

    /** The schedule or its station may have been edited. */
    private suspend fun follow(active: Active, snapshot: ScheduleSnapshot?) {
        if (snapshot == active.snapshot) return
        val now = System.currentTimeMillis()
        val window = snapshot?.timing?.let { timing ->
            active.run.window.takeIf { timing.nextWindow(it.startMillis) == it } ?: timing.nextWindow(now)
        }
        if (snapshot == null || window == null || (window != active.run.window && window.startMillis > now)) {
            active.run.end(RunReason.CHANGED)
        } else {
            active.snapshot = snapshot
            active.run.change(window, snapshot.toSource())
            // So that a restart of the app recognizes it.
            withContext(Dispatchers.IO) {
                ScheduleLog.get(this@ScheduledRecordingService).updateRun(snapshot.scheduleId) { run ->
                    run?.takeIf { it.state == RunState.RUNNING }?.copy(window = window)
                }
            }
        }
    }

    private fun begin(due: DueRecording) {
        val (snapshot, window, history) = due
        val id = snapshot.scheduleId
        val earlier = history.run?.takeIf { it.state == RunState.RUNNING && it.window == window }
        val isLate = System.currentTimeMillis() - window.startMillis > ScheduledRun.toleranceOf(window)
        val run = ScheduledRun(
            window, snapshot.stationName, snapshot.toSource(), earlier,
            lateReason = when {
                earlier != null -> RunReason.APP_STOPPED
                // One that was planned after its start is late by the user's choice.
                isLate && history.plannedAt <= window.startMillis -> RunReason.NOT_STARTED
                else -> null
            },
            tools = Tools(id)
        )
        val entry = Active(run, snapshot)
        active[id] = entry
        publish()
        scope.launch {
            val log = ScheduleLog.get(this@ScheduledRecordingService)
            withContext(Dispatchers.IO) { log.updateRun(id) { earlier ?: ScheduleRun(window) } }
            Log.d(TAG, "Recording schedule $id")
            val result = run.run()
            Log.d(TAG, "Schedule $id ended: ${result.state} ${result.reason}, ${result.recordedMillis} ms, ${result.files.size} file(s)")
            withContext(Dispatchers.IO) { log.updateRun(id) { result } }
            ended(id, entry, result)
        }
    }

    private suspend fun ended(id: Long, entry: Active, result: ScheduleRun) {
        active.remove(id)
        justEnded += id
        publish()
        val notificationId = ScheduleNotifications.runningId(id)
        // Another recording takes over the foreground, or check() ends it.
        if (active.isNotEmpty() && foregroundId == notificationId) showForeground()
        if (foregroundId != notificationId) ScheduleNotifications.manager(this).cancel(notificationId)
        ScheduleNotifications.showResult(this, id, entry.snapshot.stationName, result)
        // Sets the next alarm. The change makes check() look whether anything is left to do.
        withContext(Dispatchers.IO) { RecordingScheduler.update(this@ScheduledRecordingService) }
    }

    private fun notificationOf(id: Long, entry: Active) = ScheduleNotifications.running(
        this, id, entry.snapshot.stationName, entry.run.phase, entry.run.window.endMillis
    )

    /** Tell screens and the notifications how the recordings are doing. */
    private fun publish() {
        _running.value = active.mapValues { RunStatus(it.value.run.phase, it.value.run.network) }
        for ((id, entry) in active) {
            ScheduleNotifications.manager(this).notify(ScheduleNotifications.runningId(id), notificationOf(id, entry))
        }
    }

    private inner class Tools(private val id: Long) : ScheduledRun.Tools {
        override fun now() = System.currentTimeMillis()
        override fun elapsed() = SystemClock.elapsedRealtime()

        override suspend fun decideRoute(source: RecordingSource): StreamRoute = withContext(Dispatchers.IO) { decide(source) }

        /** Blocks. For each request, because the station may be moved to Tor at any time. */
        private fun decide(source: RecordingSource): StreamRoute {
            val route = engine.decideRoute(source)
            val isAsStored = when (route) {
                StreamRoute.Direct -> true
                is StreamRoute.Proxied -> route.type == ProxyType.CUSTOM && route.source == SettingsSource.STATION
                is StreamRoute.Blocked -> false
            }
            if (!isAsStored) return route
            val context = this@ScheduledRecordingService
            if (!ScheduleCopyMark.get(context).awaitCurrent(COPY_MILLIS)) return ScheduledRun.OUT_OF_DATE
            // The store may just have learned of a change, and check() has not come to it yet.
            val stored = ScheduleStore.get(context).get(id)?.station
            return if (stored == null || stored.connectsLike(source.station)) route else ScheduledRun.OUT_OF_DATE
        }

        override suspend fun answers(route: StreamRoute.Proxied): Boolean = withContext(Dispatchers.IO) {
            try {
                Socket().use { it.connect(InetSocketAddress(route.proxy.host, route.proxy.port), PROXY_TIMEOUT_MILLIS) }
                true
            } catch (e: Exception) {
                false
            }
        }

        override suspend fun record(
            session: RecordingSession, onRoute: (RecordingSource, StreamRoute) -> Unit, onAudio: () -> Unit
        ): RecordingResult = suspendCancellableCoroutine { waiting ->
            waiting.invokeOnCancellation { session.stop() }
            engine.start(
                session,
                // Not as set for the radio: a schedule tries until its end.
                retrySettings = { RetrySettings(true, Long.MAX_VALUE, MAX_RETRY_MILLIS) },
                decide = { source -> decide(source).also { onRoute(source, it) } },
                onData = onAudio
            ) { if (waiting.isActive) waiting.resume(it) }
        }

        override fun startTor() {
            // Without the integration the app has nothing to do with Tor. Never opens InviZible's screen.
            if (PreferencesHelper.isEmbeddedTorEnabled(this@ScheduledRecordingService)) {
                TorManager.start(this@ScheduledRecordingService)
            }
        }

        override fun onChange() = publish()

        override fun onProgress(recordedMillis: Long) {
            scope.launch(Dispatchers.IO) {
                ScheduleLog.get(this@ScheduledRecordingService).updateRun(id) { run ->
                    run?.takeIf { it.state == RunState.RUNNING }?.copy(recordedMillis = recordedMillis)
                }
            }
        }
    }

    override fun onDestroy() {
        active.values.forEach { it.run.end(RunReason.APP_STOPPED) }
        active.clear()
        _running.value = emptyMap()
        scope.cancel()
        locks.release()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "ScheduledRecording"
        private const val ACTION_STOP = "com.opensource.i2pradio.recording.STOP_SCHEDULED"
        private const val EXTRA_ID = "schedule_id"
        /** Time to finish the files after the end. */
        private const val CLOSING_MILLIS = 60_000L
        private const val MAX_RETRY_MILLIS = 30_000L
        private const val PROXY_TIMEOUT_MILLIS = 3000
        private const val STARTING_MILLIS = 20_000L
        /** How long a change of the library may take to reach the store. */
        private const val COPY_MILLIS = 3_000L

        private val _running = MutableStateFlow<Map<Long, RunStatus>>(emptyMap())

        /** The schedules that are being recorded, by their id. */
        val running: StateFlow<Map<Long, RunStatus>> = _running.asStateFlow()

        /** @return false if Android doesn't allow it now */
        internal fun start(context: Context): Boolean = try {
            // The phone could fall asleep before the service has a lock of its own.
            (context.getSystemService(POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "deutsia:schedule-start").acquire(STARTING_MILLIS)
            ContextCompat.startForegroundService(context, Intent(context, ScheduledRecordingService::class.java))
            true
        } catch (e: IllegalStateException) {
            Log.w(TAG, "Not allowed to start from the background")
            false
        }

        /** End a running recording and keep its file. The next one of the schedule is not affected. */
        fun stop(context: Context, scheduleId: Long) {
            if (scheduleId in running.value) context.startService(stopIntent(context, scheduleId))
        }

        internal fun stopIntent(context: Context, scheduleId: Long): Intent =
            Intent(context, ScheduledRecordingService::class.java).setAction(ACTION_STOP).putExtra(EXTRA_ID, scheduleId)
    }
}
