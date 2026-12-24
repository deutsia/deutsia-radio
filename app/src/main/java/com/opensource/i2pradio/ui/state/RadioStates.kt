package com.opensource.i2pradio.ui.state

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.os.IBinder
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import com.opensource.i2pradio.RadioService
import com.opensource.i2pradio.net.RouteInputs
import com.opensource.i2pradio.net.StreamRouteInputs
import com.opensource.i2pradio.recording.RunStatus
import com.opensource.i2pradio.recording.ScheduledRecordingService
import com.opensource.i2pradio.tor.TorManager
import com.opensource.i2pradio.ui.PreferencesHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * The only two things a screen reads: [playback] and [route]. They stand in front of the
 * broadcasts and the binder of [RadioService], [TorManager] and the settings.
 *
 * Nothing is registered or bound before somebody collects them, and it ends a few seconds
 * after the last one stops, so that a turned screen does not start over.
 */
class RadioStates private constructor(private val context: Context) {

    // Everything below runs on the main thread, where the service also changes its state.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val sharing = SharingStarted.WhileSubscribed(5_000)

    private var last = PlaybackUiState().after(null, PreferencesHelper.getCurrentStation(context))

    val playback: StateFlow<PlaybackUiState> = playbackFlow().stateIn(scope, sharing, last)

    val route: StateFlow<RouteUiState> = combine(routeInputs(), playback, ScheduledRecordingService.running) { (inputs, tor), playback, scheduled ->
        routeOf(inputs, tor, playback, scheduled.values)
    }.stateIn(scope, sharing, routeOf(readInputs(), TorManager.state, playback.value, ScheduledRecordingService.running.value.values))

    private fun routeOf(inputs: RouteInputs, tor: TorManager.TorState, playback: PlaybackUiState, scheduled: Collection<RunStatus>) = RouteUiState(
        inputs, tor, playback.routeNow(TorManager.connectedSince, inputs::decide),
        AppRule.of(inputs.force).toBeNamed(listOfNotNull(playback.recording?.way) + scheduled.mapNotNull { it.way })
    )

    private fun readInputs() = StreamRouteInputs.read(context, withLogin = false)

    private fun routeInputs(): Flow<Pair<RouteInputs, TorManager.TorState>> = callbackFlow {
        val send = { trySend(readInputs() to TorManager.state) }
        val listener: (TorManager.TorState) -> Unit = { send() }
        TorManager.addStateListener(listener)
        launch { PreferencesHelper.changes(context).collect { send() } }
        awaitClose { TorManager.removeStateListener(listener) }
    }.conflate()

    private fun playbackFlow(): Flow<PlaybackUiState> = callbackFlow {
        var service: RadioService? = null
        var station = PreferencesHelper.getCurrentStation(context)
        // Until the service has answered, whatever it did last is a better guess than "stopped".
        var asked = false

        fun update() {
            // A recording can go on while the player is stopped.
            val idle = last.recording == null && (last.phase == Phase.NOTHING || last.phase == Phase.STOPPED)
            if (!asked && !idle) return
            last = last.after(service?.read(), station)
            trySend(last)
        }

        // The broadcasts only say that something changed. The service itself says what.
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) = update()
        }
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                service = (binder as RadioService.RadioBinder).getService()
                asked = true
                update()
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                service = null
                update()
            }
        }
        val broadcasts = LocalBroadcastManager.getInstance(context)
        broadcasts.registerReceiver(receiver, IntentFilter().apply {
            addAction(RadioService.BROADCAST_PLAYBACK_STATE_CHANGED)
            addAction(RadioService.BROADCAST_METADATA_CHANGED)
            addAction(RadioService.BROADCAST_STREAM_INFO_CHANGED)
            addAction(RadioService.BROADCAST_SLEEP_TIMER_STATE_CHANGED)
            addAction(RadioService.BROADCAST_STREAM_ERROR)
            addAction(RadioService.BROADCAST_DETAILS_CHANGED)
            addAction(RadioService.BROADCAST_RECORDING_PROGRESS)
            addAction(RadioService.BROADCAST_RECORDING_ERROR)
            addAction(RadioService.BROADCAST_RECORDING_COMPLETE)
        })
        asked = !context.bindService(Intent(context, RadioService::class.java), connection, Context.BIND_AUTO_CREATE)
        launch {
            PreferencesHelper.changes(context).collect {
                station = PreferencesHelper.getCurrentStation(context)
                update()
            }
        }
        awaitClose {
            broadcasts.unregisterReceiver(receiver)
            context.unbindService(connection)
        }
    }.conflate()

    companion object {
        @Volatile private var instance: RadioStates? = null

        fun get(context: Context): RadioStates = instance ?: synchronized(this) {
            instance ?: RadioStates(context.applicationContext).also { instance = it }
        }
    }
}
