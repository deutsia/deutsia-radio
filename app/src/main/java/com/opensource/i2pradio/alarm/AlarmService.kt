package com.opensource.i2pradio.alarm

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.os.UserManagerCompat
import androidx.media.AudioAttributesCompat
import androidx.media.AudioFocusRequestCompat
import androidx.media.AudioManagerCompat
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.playback.LockScreenNames
import com.opensource.i2pradio.playback.PhoneLock
import com.opensource.i2pradio.playback.ReconnectLocks
import com.opensource.i2pradio.recording.RecordingScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** What the alarm does at the moment, for screens. */
data class AlarmRing(
    /** The alarms that ring, or will ring at [at]. */
    val ids: Set<Long>,
    /** False while the station is only looked for. */
    val isRinging: Boolean,
    val at: Long,
    val sound: Sound = Sound.NOTHING,
    /**
     * Null without a station. This and what follows is also null while the phone is locked and the
     * user wants no names there, so all of it may be shown over the lock screen.
     */
    val stationName: String? = null,
    /** How the station is reached, or has to be. [ProxyType.NONE] is directly. */
    val network: ProxyType? = null,
    /** What is wrong with the station. */
    val trouble: AlarmTrouble? = null,
    /** In the library, for the colour of its plate. 0 without a name. */
    val stationId: Long = 0
) {
    // The generated version would print the name of the station.
    override fun toString() = "AlarmRing($ids, isRinging=$isRinging, $sound, $network, $trouble)"
}

/**
 * Rings. Starts a few minutes before the time, so that the station already runs when it is turned
 * up. Whatever is wrong with the station, the phone sounds instead, see [RingSound].
 *
 * It has a player of its own: that of the radio gives way to other apps, and is silent when it
 * gives up. It keeps no state that a restart would lose, that is all in [AlarmStore].
 */
class AlarmService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val checks = Channel<Unit>(Channel.CONFLATED)
    private val locks by lazy { ReconnectLocks(this, "deutsia:alarm") }
    private val audio by lazy { getSystemService(AUDIO_SERVICE) as AudioManager }
    private val phoneLock by lazy { PhoneLock(this) { publish() } }
    /** Until it is known. */
    private var hidesNames = true
    private var lastStartId = 0
    private var isNewStart = true

    private val beganAt = SystemClock.elapsedRealtime()
    private var next: AlarmPlan.Next? = null
    private var ringing: Ringing? = null
    /** When the ring that comes or runs is due, in [SystemClock.elapsedRealtime]. */
    private var ringAt = Long.MAX_VALUE
    /** The same for the last alarm that joined. */
    private var joinedAt = 0L

    private var stream: AlarmStream? = null
    private var looking: Job? = null
    /** Whether it is known if there is a station. */
    private var hasLooked = false
    /** Why there is no [stream]. */
    private var noStream: AlarmTrouble? = null
    private var phone: PhoneSound? = null
    private var sound = Sound.NOTHING
    private var sounding: Job? = null
    private var focus: AudioFocusRequestCompat? = null
    /** Of the user, if it had to be changed. */
    private var alarmVolume: Int? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        AlarmNotifications.createChannels(this)
        phoneLock.start()
        scope.launch {
            while (true) {
                check()
                withTimeoutOrNull(waitMillis()) { checks.receive() }
            }
        }
        scope.launch { AlarmScheduler.changes.collect { checks.trySend(Unit) } }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        if (!showForeground()) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        checks.trySend(Unit)
        return START_STICKY
    }

    /** Must happen at once after each start. */
    private fun showForeground(): Boolean = try {
        val ring = _state.value
        val isRinging = ring?.isRinging == true
        val id = if (isRinging) AlarmNotifications.RINGING_ID else AlarmNotifications.SOON_ID
        val notification =
            if (isRinging) AlarmNotifications.ringing(this, ring!!) else AlarmNotifications.soon(this, ring?.at)
        ServiceCompat.startForeground(
            this, id, notification, if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
        )
        true
    } catch (e: IllegalStateException) {
        // Android restarted the service by itself and doesn't let it work. An exact alarm may, see onDestroy.
        Log.w(TAG, "Not allowed to run in the foreground")
        false
    }

    private fun waitMillis(): Long = when {
        ringing != null -> LOOK_MILLIS
        else -> next?.let { (it.at - System.currentTimeMillis()).coerceIn(0, LOOK_MILLIS) } ?: LOOK_MILLIS
    }

    /** Compare what is done with what should be. */
    private suspend fun check() {
        val startId = lastStartId
        val isNew = isNewStart.also { isNewStart = false }
        val plan = withContext(Dispatchers.IO) { AlarmScheduler.begin(this@AlarmService, isNew) }
        val now = SystemClock.elapsedRealtime()
        val wall = System.currentTimeMillis()
        val before = ringing
        ringing = plan.state.ringing
        next = plan.next
        val ring = plan.state.ringing
        if (ring != null) {
            if (before == null) {
                // Usually that is now. It is some time ago if the app died or the phone was off.
                ringAt = now - (wall - ring.since).coerceAtLeast(0)
                joinedAt = now - (wall - ring.joinedAt).coerceIn(0, AlarmTiming.LATE_MILLIS)
            } else if (ring.joinedAt != before.joinedAt) joinedAt = now
            // The clock of the phone may have been set back meanwhile.
            if (now - joinedAt >= AlarmTiming.LATE_MILLIS) return giveUp(ring)
            locks.hold(AlarmTiming.LATE_MILLIS)
            // First, so that nothing about the station can hold it up.
            if (sounding == null) begin(ring)
            // The third time: it may be the station that ends the app.
            if (ring.starts <= 2) lookForStation(plan.state, ring.ids)
        } else {
            silence()
            val prepareAt = plan.prepareAt
            if (prepareAt == null || prepareAt > wall) return leave(startId)
            ringAt = now + (plan.next!!.at - wall)
            lookForStation(plan.state, plan.next.ids)
            locks.hold(plan.next.at - wall + LOOK_MILLIS)
        }
        publish()
    }

    private suspend fun giveUp(ring: Ringing) {
        silence()
        withContext(Dispatchers.IO) {
            AlarmScheduler.stop(this@AlarmService)
            AlarmNotifications.showUnheard(this@AlarmService, ring.since)
        }
        checks.trySend(Unit)
    }

    /** Nothing to do. */
    private fun leave(startId: Int) {
        dropStation()
        _state.value = null
        locks.release()
        // Not if it was started again since: that start is checked next.
        if (stopSelfResult(startId)) ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    }

    // ===== The station =====

    /** Not awaited: the keystore can be slow, and the buttons must work meanwhile. */
    private fun lookForStation(state: AlarmState, ids: Set<Long>) {
        looking?.cancel()
        looking = scope.launch {
            hidesNames = !UserManagerCompat.isUserUnlocked(this@AlarmService) ||
                withContext(Dispatchers.IO) { LockScreenNames.areHidden(this@AlarmService) }
            follow(state, ids)
            hasLooked = true
            publish()
        }
    }

    private fun dropStation() {
        looking?.cancel()
        hasLooked = false
        stream?.stop()
        stream = null
    }

    /** Play the station of one of [ids]. The one that plays goes on, if it still belongs to one of them. */
    private suspend fun follow(state: AlarmState, ids: Set<Long>) {
        val wanted = state.alarms.filter { it.id in ids }.sortedBy { it.id }.map { it.stationId }.filter { it != 0L }
        val copies = when {
            wanted.isEmpty() -> null.also { noStream = AlarmTrouble.NO_STATION }
            !UserManagerCompat.isUserUnlocked(this) -> null.also { noStream = AlarmTrouble.PHONE_NOT_UNLOCKED }
            else -> withContext(Dispatchers.IO) {
                // If the app ended in the middle of a change, a library without a password can be asked.
                RecordingScheduler.catchUp(this@AlarmService)
                try {
                    AlarmStations.get(this@AlarmService).all()
                } catch (e: Exception) {
                    Log.w(TAG, "The stations can't be read: ${e.javaClass.simpleName}")
                    null
                }
            }.also { noStream = AlarmTrouble.STATION_UNKNOWN }
        }
        val running = stream
        val copy = copies?.let { all ->
            noStream = AlarmTrouble.STATION_GONE
            val found = wanted.mapNotNull { id -> all.find { it.id == id } }
            found.find { it.id == running?.stationId } ?: found.firstOrNull()
        }
        when {
            copy == null -> {
                running?.stop()
                stream = null
            }
            running != null && running.canFollow(copy) -> running.look(copy)
            else -> {
                running?.stop()
                stream = AlarmStream(this, scope, copy, { ringAt - DIRECT_MILLIS }, ::publish)
            }
        }
    }

    // ===== The sound =====

    private fun begin(ring: Ringing) {
        AlarmNotifications.cancelPlain(this)
        takeFocus()
        raiseVolume()
        val choice = RingSound()
        val volume = RingVolume()
        sounding = scope.launch {
            var isInCall = false
            var askedAt = 0L
            while (isActive) {
                val now = SystemClock.elapsedRealtime()
                if (now - askedAt >= CALL_MILLIS) {
                    askedAt = now
                    isInCall = audio.mode == AudioManager.MODE_IN_CALL || audio.mode == AudioManager.MODE_IN_COMMUNICATION
                }
                val stream = stream
                val station = stream?.sound ?: if (hasLooked) StationSound.MISSING else StationSound.CONNECTING
                val chosen = choice.next(
                    RingMoment(
                        now, ringAt, station, stream?.since ?: beganAt, beganAt, isInCall,
                        avoidsStation = ring.starts > 2
                    )
                )
                volume.step(chosen, now)
                stream?.volume = volume.station
                if (chosen == Sound.PHONE || chosen == Sound.PHONE_QUIET) {
                    if (phone == null) phone = PhoneSound(this@AlarmService)
                } else if (volume.phone == 0f) {
                    phone?.stop()
                    phone = null
                }
                phone?.volume = volume.phone
                if (chosen != sound) {
                    Log.d(TAG, "Sounds now: $chosen")
                    sound = chosen
                    publish()
                }
                delay(STEP_MILLIS)
            }
        }
    }

    /** What sounded for the alarm that is over. */
    private fun silence() {
        if (sounding == null) return
        sounding?.cancel()
        sounding = null
        phone?.stop()
        phone = null
        dropStation()
        sound = Sound.NOTHING
        ringAt = Long.MAX_VALUE
        focus?.let { AudioManagerCompat.abandonAudioFocusRequest(audio, it) }
        focus = null
        alarmVolume?.let(::setAlarmVolume)
        alarmVolume = null
    }

    /** So that others stop. It rings whatever the answer is, and also if another app takes the focus later. */
    private fun takeFocus() {
        focus = AudioFocusRequestCompat.Builder(AudioManagerCompat.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributesCompat.Builder().setUsage(AudioAttributesCompat.USAGE_ALARM)
                    .setContentType(AudioAttributesCompat.CONTENT_TYPE_MUSIC).build()
            )
            .setOnAudioFocusChangeListener { }
            .build().also { AudioManagerCompat.requestAudioFocus(audio, it) }
    }

    /** Most phones do not let the user turn alarms down to nothing. */
    private fun raiseVolume() {
        val volume = audio.getStreamVolume(AudioManager.STREAM_ALARM)
        // With total silence it is the wish of the user, and nothing would be heard.
        val isSilent = (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).currentInterruptionFilter ==
            NotificationManager.INTERRUPTION_FILTER_NONE
        if (volume > 0 || isSilent) return
        alarmVolume = volume
        setAlarmVolume(audio.getStreamMaxVolume(AudioManager.STREAM_ALARM) / 2)
    }

    private fun setAlarmVolume(volume: Int) = try {
        audio.setStreamVolume(AudioManager.STREAM_ALARM, volume, 0)
    } catch (e: SecurityException) {
        Log.w(TAG, "The alarm volume can't be changed")
    }

    // ===== What is shown =====

    private fun publish() {
        val ring = ringing
        val next = next
        val stream = stream
        val showsNames = !hidesNames || !phoneLock.isLocked
        val shown = AlarmRing(
            ids = ring?.ids ?: next?.ids ?: return,
            isRinging = ring != null,
            at = ring?.since ?: next?.at ?: return,
            sound = sound,
            stationName = stream?.name.takeIf { showsNames },
            stationId = stream?.stationId?.takeIf { showsNames } ?: 0,
            network = stream?.network.takeIf { showsNames },
            trouble = (if (stream != null) stream.trouble else noStream.takeIf { hasLooked }).takeIf { showsNames }
        )
        // Android drops notifications that come too often.
        if (shown == _state.value) return
        _state.value = shown
        showForeground()
    }

    override fun onDestroy() {
        silence()
        dropStation()
        scope.cancel()
        phoneLock.stop()
        locks.release()
        _state.value = null
        isRunning = false
        // If something should ring now, an alarm starts it again.
        AlarmScheduler.refresh(this)
        super.onDestroy()
    }

    companion object {
        private const val TAG = "AlarmService"
        private const val STARTING_MILLIS = 20_000L
        private const val LOOK_MILLIS = 30_000L
        private const val STEP_MILLIS = 100L
        private const val CALL_MILLIS = 2_000L
        /** A station that needs no other app is there soon, and would only use up data before. */
        private const val DIRECT_MILLIS = 60_000L

        private val _state = MutableStateFlow<AlarmRing?>(null)
        /** Null while there is nothing to do. */
        val state: StateFlow<AlarmRing?> = _state.asStateFlow()

        @Volatile
        internal var isRunning = false
            private set

        /** @return false if Android doesn't allow it now */
        internal fun start(context: Context): Boolean = try {
            // The phone could fall asleep before the service has a lock of its own.
            (context.getSystemService(POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "deutsia:alarm-start").acquire(STARTING_MILLIS)
            ContextCompat.startForegroundService(context, Intent(context, AlarmService::class.java))
            true
        } catch (e: IllegalStateException) {
            Log.w(TAG, "Not allowed to start from the background")
            false
        }
    }
}
