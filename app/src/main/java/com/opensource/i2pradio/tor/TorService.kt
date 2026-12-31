package com.opensource.i2pradio.tor

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.opensource.i2pradio.MainActivity
import com.opensource.i2pradio.R
import com.opensource.i2pradio.RadioService
import com.opensource.i2pradio.net.StreamRouteInputs
import com.opensource.i2pradio.ui.LocaleHelper
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.connection.Connections
import com.opensource.i2pradio.ui.parts.text
import com.opensource.i2pradio.ui.shell.torFacts
import com.opensource.i2pradio.ui.state.AppRule
import com.opensource.i2pradio.ui.state.RouteUiState
import com.opensource.i2pradio.ui.state.needsTor
import com.opensource.i2pradio.ui.state.torLine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/**
 * Foreground service that manages Tor connectivity via Orbot.
 * This service keeps the Tor connection status updated and provides notifications.
 */
class TorService : Service() {

    companion object {
        private const val TAG = "TorService"
        const val CHANNEL_ID = "TorServiceChannel"
        const val NOTIFICATION_ID = 2

        const val ACTION_START = "com.opensource.i2pradio.tor.START"
        const val ACTION_STOP = "com.opensource.i2pradio.tor.STOP"

        private const val ACTION_STOP_BY_USER = "com.opensource.i2pradio.tor.STOP_BY_USER"

        private const val EXTRA_OPEN_INVIZIBLE = "open_invizible"

        /**
         * Start the Tor service.
         *
         * @param openInviZible Whether InviZible's own screen may come up. Only true
         *        when the user just tapped something, see [TorManager.start].
         */
        fun start(context: Context, openInviZible: Boolean = false) {
            val intent = Intent(context, TorService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_OPEN_INVIZIBLE, openInviZible)
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (e: IllegalStateException) {
                // Android 8+ refuses background services, and 12+ also foreground ones,
                // when the process was not started by the user (Android Auto, a receiver).
                // Tor's state stays as it is: TorManager finds a running proxy by itself.
                Log.w(TAG, "Not allowed to start the Tor service from the background: ${e.javaClass.simpleName}")
            }
        }

        /**
         * Stop the Tor service.
         */
        fun stop(context: Context) {
            val intent = Intent(context, TorService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }

    private val binder = TorBinder()
    private var isShown = false
    private var isStopping = false
    private var again: Job? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    inner class TorBinder : Binder() {
        fun getService(): TorService = this@TorService
    }

    private val stateListener: (TorManager.TorState) -> Unit = { state ->
        updateNotification(state)
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        TorManager.addStateListener(stateListener)
        // The button says whether playback ends too. That depends on the rule, and all words on the language.
        scope.launch { PreferencesHelper.changes(this@TorService).drop(1).collect { updateNotification(TorManager.state) } }
    }

    override fun onBind(intent: Intent?): IBinder {
        return binder
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                Log.d(TAG, "Starting Tor service...")
                isStopping = false
                isShown = true
                startForeground(NOTIFICATION_ID, createNotification(TorManager.TorState.STARTING))
                postAgain()
                TorManager.start(this, intent.getBooleanExtra(EXTRA_OPEN_INVIZIBLE, false)) { success ->
                    if (!success) {
                        Log.e(TAG, "Failed to start Tor")
                    }
                }
            }
            ACTION_STOP -> {
                stopTor()
            }
            ACTION_STOP_BY_USER -> stopByUser()
        }
        return START_STICKY
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.tor_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.tor_channel_description)
                setShowBadge(false)
            }

            val notificationManager = getSystemService(NotificationManager::class.java)
            notificationManager.createNotificationChannel(channel)
        }
    }

    /** The words of the route sheet, so that the two never say different things. */
    private fun createNotification(state: TorManager.TorState): Notification {
        val texts = LocaleHelper.applyLanguage(applicationContext)
        val route = RouteUiState(StreamRouteInputs.read(this, withLogin = false), state)
        val line = route.torLine(torFacts(texts))
        val open = PendingIntent.getActivity(
            // Not the number of the player's: Android would take the two for one.
            this, 2,
            Intent(this, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_SCROLL_TO_TAB, MainActivity.TAB_SETTINGS)
                .putExtra(MainActivity.EXTRA_SETTINGS_SECTION, MainActivity.SETTINGS_SECTION_TOR),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        // Under a rule that needs Tor nothing may go on without it. The button says so, because nothing asks here.
        val stopsAll = route.needsTor && state == TorManager.TorState.CONNECTED
        val label = when {
            stopsAll -> R.string.sheet_stop_tor_and_playback
            state == TorManager.TorState.CONNECTED -> R.string.sheet_stop_tor
            state == TorManager.TorState.STARTING -> R.string.button_cancel
            else -> R.string.button_close
        }
        val closes = label == R.string.button_close
        val stop = PendingIntent.getService(
            this, 0, Intent(this, TorService::class.java).setAction(if (closes) ACTION_STOP else ACTION_STOP_BY_USER),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(line.title.text(texts))
            .setContentText(line.detail?.text(texts))
            .setStyle(NotificationCompat.BigTextStyle().bigText(line.detail?.text(texts)))
            .setSmallIcon(if (state == TorManager.TorState.CONNECTED) R.drawable.ic_route_tor else R.drawable.ic_media_radio)
            .setContentIntent(open)
            .setOngoing(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(if (closes) R.drawable.ic_media_close else R.drawable.ic_media_stop, texts.getString(label), stop)
            .build()
    }

    /** The button of the notification. The same as stopping Tor in the app, after its question. */
    private fun stopByUser() {
        val needsTor = AppRule.of(PreferencesHelper.getForceFlags(this)).needsTor
        if (needsTor && TorManager.isConnected()) {
            startService(Intent(this, RadioService::class.java).setAction(RadioService.ACTION_STOP))
        }
        Connections.chooseTor(this, on = false)
        stopTor()
    }

    private fun stopTor() {
        Log.d(TAG, "Stopping Tor service...")
        isStopping = true
        TorManager.stop()
        stopForeground(true)
        // One that was made only to stop Tor was never in the foreground.
        getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
        stopSelf()
    }

    private fun updateNotification(state: TorManager.TorState) {
        // Only while it stands there: one that is posted later would stay for ever.
        if (!isShown || isStopping) return
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, createNotification(state))
        postAgain()
    }

    /** Android drops updates that come too fast, and the first one can arrive after the second. */
    private fun postAgain() {
        again?.cancel()
        again = scope.launch {
            delay(1_000)
            if (isShown && !isStopping) getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, createNotification(TorManager.state))
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
        TorManager.removeStateListener(stateListener)
        TorManager.cleanup(this)
        TorManager.stop()
    }
}
