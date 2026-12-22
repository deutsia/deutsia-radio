package com.opensource.i2pradio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.drawable.BitmapDrawable
import android.media.AudioManager
import android.media.audiofx.AudioEffect
import com.opensource.i2pradio.audio.EqualizerManager
import com.opensource.i2pradio.audio.FocusAction
import com.opensource.i2pradio.audio.FocusEvent
import com.opensource.i2pradio.audio.FocusResult
import com.opensource.i2pradio.audio.FocusState
import com.opensource.i2pradio.audio.ResumeWay
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.app.NotificationCompat
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import androidx.media.app.NotificationCompat as MediaNotificationCompat
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.Metadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.metadata.icy.IcyInfo
import coil.request.ImageRequest
import coil.request.SuccessResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.data.RadioRepository
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.data.SortOrder
import com.opensource.i2pradio.i2p.I2PManager
import com.opensource.i2pradio.net.BlockReason
import com.opensource.i2pradio.net.ProxySettings
import com.opensource.i2pradio.net.StationRoute
import com.opensource.i2pradio.net.StreamHttpClient
import com.opensource.i2pradio.net.StreamRoute
import com.opensource.i2pradio.net.StreamRouteInputs
import com.opensource.i2pradio.net.StreamRouter
import com.opensource.i2pradio.tor.TorManager
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.state.ServiceReading
import com.opensource.i2pradio.util.BandwidthTrackingInterceptor
import com.opensource.i2pradio.util.SecureImageLoader
import com.opensource.i2pradio.util.StreamUserAgent
import okhttp3.Call
import okhttp3.Request
import okhttp3.Response
import android.content.ContentValues
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.documentfile.provider.DocumentFile
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class RadioService : Service() {
    private var player: ExoPlayer? = null
    private val binder = RadioBinder()
    @Volatile
    private var currentStreamUrl: String? = null
    // The station's own address. currentStreamUrl can be what its playlist led to.
    private var currentStationUrl: String = ""
    // False while currentStreamUrl may still be a playlist nobody has read.
    private var currentUrlIsResolved = false
    private var currentProxyHost: String? = null
    private var currentProxyPort: Int = 4444
    private var currentProxyType: ProxyType = ProxyType.NONE
    private var currentCustomProxyProtocol: String = "HTTP"
    private var currentProxyUsername: String = ""
    private var currentProxyPassword: String = ""
    private var currentProxyAuthType: String = "NONE"
    private var currentProxyConnectionTimeout: Int = 30
    // Hints from Radio Browser. Used for media-source selection, FLV
    // rejection, and recording extension. Default values match manually-added
    // stations (no hint available, behaviour identical to previous versions).
    private var currentHlsHint: Boolean = false
    private var currentCodecHint: String = ""
    private val handler = Handler(Looper.getMainLooper())
    private var reconnectAttempts = 0
    // Monotonic timestamp (elapsedRealtime) marking when the current reconnect cycle
    // started. 0 means we're not currently recovering from an error, which also gates
    // the network-available callback so it never resurrects a deliberately stopped stream.
    private var reconnectCycleStartMs = 0L
    private var connectivityManager: ConnectivityManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var networkCallbackRegistered = false

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    @Volatile private var currentOkHttpClient: OkHttpClient? = null
    private val okHttpClientLock = Any()

    private val isStartingNewStream = AtomicBoolean(false)

    // The newest play request. Raised by everything that makes an older one
    // unwanted: play, stop, pause, losing audio focus for good, shutdown.
    private val playRequests = RequestGuard()
    private var playJob: Job? = null
    // Same for the media session's metadata: a logo can load for a long time.
    private val metadataUpdates = RequestGuard()
    private var lastStartId = 0
    // Nothing was started since the service was created or last stopped.
    private var isStopped = true

    /** A station was chosen and its playlist is still being looked up. */
    val resolutionInFlight: Boolean get() = playRequests.inFlight

    private fun cancelPendingPlay() {
        playRequests.cancel()
        playJob?.cancel()
        playJob = null
    }

    private lateinit var audioManager: AudioManager
    private var audioFocusRequest: android.media.AudioFocusRequest? = null
    // Changed only on the main thread, where the system also delivers focus changes.
    private var focusState = FocusState()
    private var wasDuckedByFocusLoss = false

    private fun onFocusEvent(event: FocusEvent): FocusAction {
        val (next, action) = focusState.after(event)
        focusState = next
        return action
    }

    // Acts at once: posted to the handler, "resume" could overtake a stop.
    private val audioFocusChangeListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        android.util.Log.d("RadioService", "Audio focus change: $focusChange")
        when (focusChange) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                endDucking()
                if (onFocusEvent(FocusEvent.Gained) == FocusAction.RESUME) resumePlayback()
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                // Another media app took over. A recording goes on, it makes no sound.
                if (onFocusEvent(FocusEvent.LostForGood) == FocusAction.PAUSE) silence()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                // e.g. an incoming phone call. The request stays registered, so that
                // the system tells us when it is over.
                if (onFocusEvent(FocusEvent.LostTransiently(isTryingToPlay())) == FocusAction.WAIT) waitForFocus()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                // Brief interruption (e.g. a notification). Duck the volume instead
                // of stopping, then restore it on AUDIOFOCUS_GAIN.
                player?.let {
                    if (it.isPlaying) {
                        it.volume = 0.2f
                        wasDuckedByFocusLoss = true
                    }
                }
            }
        }
    }

    private fun endDucking() {
        if (wasDuckedByFocusLoss) player?.volume = 1.0f
        wasDuckedByFocusLoss = false
    }

// Broadcast receiver to pause playback when audio output device disconnects (e.g., Bluetooth)
private val becomingNoisyReceiver = object : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
            android.util.Log.d("RadioService", "Audio becoming noisy - pausing playback")
            // Also before the sound starts or comes back: it must not come out of the speaker.
            if (isTryingToPlay() || focusState.resumeOnGain) pausePlayback()
        }
    }
}
    private var becomingNoisyReceiverRegistered = false

    private var mediaSession: MediaSessionCompat? = null
    private var currentCoverArtUri: String? = null
    private val sessionDeactivateHandler = Handler(Looper.getMainLooper())
    private var sessionDeactivateRunnable: Runnable? = null
    private val SESSION_DEACTIVATE_DELAY = 5 * 60 * 1000L // 5 minutes

    // What the media session shows, and with it the play or pause button.
    private var publishedState = PlaybackStateCompat.STATE_NONE
    // Only for read(): what the last play request asked for, without its login, and what went
    // wrong since. currentStationId is already the next station while a skip is on its way.
    private var requestedStation: RadioStation? = null
    private var failure: ServiceReading.Failure? = null

    private var isRecording = false
    private var currentStationName: String = "Unknown Station"
    // Id of the station currently playing, used to find neighbours in the
    // custom-order queue for skip next/previous. -1 when the station isn't
    // from the library (e.g. played from Browse without being saved), which
    // disables skipping.
    @Volatile private var currentStationId: Long = -1L
    private val radioRepository by lazy { RadioRepository(this) }
    private var recordingCall: Call? = null
    private var recordingThread: Thread? = null
    private var recordingOutputStream: OutputStream? = null
    private val isRecordingActive = AtomicBoolean(false)
    private var recordingFile: File? = null
    private var recordingMediaStoreUri: Uri? = null  // For Android 10+ MediaStore recordings

    // From the station and not from the player, which is gone during an interruption.
    private val isLiveStream: Boolean
        get() = currentStreamUrl?.let { !isHlsStream(it) && !currentHlsHint && !isDashStream(it) } ?: false
    // How the player connects. Its buffer must not be used on another route.
    private var playerRoute: StreamRoute? = null

    /** A stream to record together with the proxy settings it must be reached through. */
    private class RecordingSource(val url: String, val proxyType: ProxyType, val proxy: ProxySettings)

    // What is being recorded. Playback can already be on another station, so its
    // proxy must not be used here, nor the other way round.
    @Volatile private var recordingSource: RecordingSource? = null
    // The station the recording belongs to, or is about to be switched to.
    private var recordedStationId = -1L
    private var recordedStation: StationRoute? = null
    private val pendingRecordingSource = AtomicReference<RecordingSource?>()
    // Separate from playRequests: both requests are sent for the same tap.
    private val recordingSwitches = RequestGuard()

    /** Continue with the stream waiting in [pendingRecordingSource]. Returns its URL. */
    private fun takePendingRecordingSource(): String? {
        val next = pendingRecordingSource.getAndSet(null) ?: return null
        recordingSource = next
        return next.url
    }

    private val switchStreamRequested = AtomicBoolean(false)

    private var sleepTimerRunnable: Runnable? = null
    private var sleepTimerEndTime: Long = 0L

    private var reconnectRunnable: Runnable? = null

    private var currentMetadata: String? = null
    private var currentArtist: String? = null
    private var currentTitle: String? = null
    private var currentBitrate: Int = 0
    private var currentCodec: String? = null

    private var playbackStartTimeMillis: Long = 0L
    private var playbackTimeUpdateRunnable: Runnable? = null
    private val playbackTimeUpdateInterval = 1000L // Update every second

    private var equalizerManager: EqualizerManager? = null

    companion object {
        const val ACTION_PLAY = "com.opensource.i2pradio.PLAY"
        const val ACTION_PAUSE = "com.opensource.i2pradio.PAUSE"
        // Continue with the station the service already has.
        const val ACTION_RESUME = "com.opensource.i2pradio.RESUME"
        const val ACTION_STOP = "com.opensource.i2pradio.STOP"
        const val ACTION_SKIP_TO_NEXT = "com.opensource.i2pradio.SKIP_TO_NEXT"
        const val ACTION_SKIP_TO_PREVIOUS = "com.opensource.i2pradio.SKIP_TO_PREVIOUS"
        const val ACTION_START_RECORDING = "com.opensource.i2pradio.START_RECORDING"
        const val ACTION_STOP_RECORDING = "com.opensource.i2pradio.STOP_RECORDING"
        const val ACTION_SWITCH_RECORDING_STREAM = "com.opensource.i2pradio.SWITCH_RECORDING_STREAM"
        const val ACTION_STATION_EDITED = "com.opensource.i2pradio.STATION_EDITED"
        const val ACTION_SET_SLEEP_TIMER = "com.opensource.i2pradio.SET_SLEEP_TIMER"
        const val ACTION_CANCEL_SLEEP_TIMER = "com.opensource.i2pradio.CANCEL_SLEEP_TIMER"
        const val CHANNEL_ID = "DeutsiaRadioChannel"
        const val NOTIFICATION_ID = 1

        const val BROADCAST_METADATA_CHANGED = "com.opensource.i2pradio.METADATA_CHANGED"
        const val BROADCAST_STREAM_INFO_CHANGED = "com.opensource.i2pradio.STREAM_INFO_CHANGED"
        const val BROADCAST_PLAYBACK_STATE_CHANGED = "com.opensource.i2pradio.PLAYBACK_STATE_CHANGED"
        const val BROADCAST_CURRENT_STATION_CHANGED = "com.opensource.i2pradio.CURRENT_STATION_CHANGED"
        const val BROADCAST_RECORDING_ERROR = "com.opensource.i2pradio.RECORDING_ERROR"
        const val BROADCAST_RECORDING_COMPLETE = "com.opensource.i2pradio.RECORDING_COMPLETE"
        const val EXTRA_METADATA = "metadata"
        const val EXTRA_ARTIST = "artist"
        const val EXTRA_TITLE = "title"

        // Common delimiters used in ICY metadata to separate artist and title
        private val METADATA_DELIMITERS = listOf(" - ", " – ", " — ", " | ", " / ", " • ", " : ")
        const val EXTRA_BITRATE = "bitrate"
        const val EXTRA_CODEC = "codec"
        const val EXTRA_IS_BUFFERING = "is_buffering"
        const val EXTRA_IS_PLAYING = "is_playing"
        const val EXTRA_ERROR_MESSAGE = "error_message"
        const val EXTRA_FILE_PATH = "file_path"
        const val EXTRA_FILE_SIZE = "file_size"

        const val BROADCAST_COVER_ART_CHANGED = "com.opensource.i2pradio.COVER_ART_CHANGED"
        const val EXTRA_COVER_ART_URI = "cover_art_uri"
        const val EXTRA_STATION_ID = "station_id"

        const val BROADCAST_PLAYBACK_TIME_UPDATE = "com.opensource.i2pradio.PLAYBACK_TIME_UPDATE"
        const val EXTRA_PLAYBACK_ELAPSED_MS = "playback_elapsed_ms"
        const val EXTRA_BUFFERED_POSITION_MS = "buffered_position_ms"
        const val EXTRA_CURRENT_POSITION_MS = "current_position_ms"

        const val BROADCAST_SLEEP_TIMER_STATE_CHANGED = "com.opensource.i2pradio.SLEEP_TIMER_STATE_CHANGED"
        const val EXTRA_SLEEP_TIMER_REMAINING_MS = "sleep_timer_remaining_ms"
        const val EXTRA_SLEEP_TIMER_MINUTES = "sleep_timer_minutes"

        const val BROADCAST_STREAM_ERROR = "com.opensource.i2pradio.STREAM_ERROR"
        const val EXTRA_STREAM_ERROR_TYPE = "stream_error_type"
        const val ERROR_TYPE_TOR_NOT_CONNECTED = "tor_not_connected"
        const val ERROR_TYPE_I2P_NOT_CONNECTED = "i2p_not_connected"
        const val ERROR_TYPE_CUSTOM_PROXY_NOT_CONFIGURED = "custom_proxy_not_configured"
        const val ERROR_TYPE_STATION_PROXY_INVALID = "station_proxy_invalid"
        const val ERROR_TYPE_MAX_RETRIES = "max_retries"
        const val ERROR_TYPE_STREAM_FAILED = "stream_failed"
        const val ERROR_TYPE_UNSUPPORTED_CODEC = "unsupported_codec"
        const val ERROR_TYPE_PLAYLIST_UNREADABLE = "playlist_unreadable"
        const val EXTRA_UNSUPPORTED_CODEC_NAME = "unsupported_codec_name"
        // Distinct error types for specific HTTP response codes. These let
        // the UI show a targeted message instead of the generic
        // "reconnect loop" that an opaque STREAM_FAILED would trigger.
        const val ERROR_TYPE_STATION_GEOBLOCKED = "station_geoblocked"   // 403 / 451
        const val ERROR_TYPE_STATION_GONE = "station_gone"               // 404 / 410
        const val ERROR_TYPE_STATION_AUTH_REQUIRED = "station_auth_required"  // 401
    }

    inner class RadioBinder : Binder() {
        fun getService(): RadioService = this@RadioService
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        equalizerManager = EqualizerManager(this)
        initializeMediaSession()

        // Initialize I2P proxy availability monitoring (background health checks)
        I2PManager.initialize()

        // Register receiver to pause playback when audio output device disconnects
        val becomingNoisyFilter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        registerReceiver(becomingNoisyReceiver, becomingNoisyFilter)
        becomingNoisyReceiverRegistered = true

        registerNetworkCallback()
    }

    private fun initializeMediaSession() {
    mediaSession = MediaSessionCompat(this, "DeutsiaRadioSession").apply {
        val sessionActivityIntent = Intent(this@RadioService, MainActivity::class.java)
        val sessionActivityPendingIntent = PendingIntent.getActivity(
            this@RadioService,
            99,
            sessionActivityIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        setSessionActivity(sessionActivityPendingIntent)

        @Suppress("DEPRECATION")
        setFlags(MediaSessionCompat.FLAG_HANDLES_TRANSPORT_CONTROLS or MediaSessionCompat.FLAG_HANDLES_MEDIA_BUTTONS)

        setCallback(object : MediaSessionCompat.Callback() {
            override fun onPlay() {
                resumePlayback()
            }

            override fun onPause() {
                pausePlayback()
            }

            override fun onStop() {
                stopPlaybackAndSelf()
            }

            override fun onSkipToNext() {
                skipToStation(1)
            }

            override fun onSkipToPrevious() {
                skipToStation(-1)
            }
        })
    }
}
    private fun updatePlaybackState(state: Int) {
        publishedState = state
        if (state == PlaybackStateCompat.STATE_PLAYING || state == PlaybackStateCompat.STATE_STOPPED) failure = null
        var actions = PlaybackStateCompat.ACTION_PLAY or
            PlaybackStateCompat.ACTION_PAUSE or
            PlaybackStateCompat.ACTION_STOP or
            PlaybackStateCompat.ACTION_PLAY_PAUSE
        if (canSkip()) {
            actions = actions or
                PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
                PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS
        }
        val playbackStateBuilder = PlaybackStateCompat.Builder()
            .setActions(actions)
            .setState(state, PlaybackStateCompat.PLAYBACK_POSITION_UNKNOWN, 1.0f)

        mediaSession?.setPlaybackState(playbackStateBuilder.build())
    }

    private fun updateMediaMetadata(stationName: String, coverArtUri: String?, isHiddenStation: Boolean) {
        val updateId = metadataUpdates.begin()
        // Prefer the live ICY title/artist when we have one so the system
        // media controls match what the Now Playing view shows. Fall back to
        // the station name otherwise.
        val icyTitle = currentTitle?.takeIf { it.isNotBlank() }
        val icyArtist = currentArtist?.takeIf { it.isNotBlank() }
        val displayTitle = icyTitle ?: stationName
        val displayArtist = icyArtist ?: stationName
        // Always keep the station name visible as the subtitle/album so the
        // user still knows which station is playing on the lockscreen.
        val displaySubtitle = stationName

        val metadataBuilder = MediaMetadataCompat.Builder()
            .putString(MediaMetadataCompat.METADATA_KEY_TITLE, displayTitle)
            .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_TITLE, displayTitle)
            .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, displayArtist)
            .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_SUBTITLE, displaySubtitle)
            .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, stationName)

        if (!coverArtUri.isNullOrEmpty()) {
            mediaSession?.setMetadata(metadataBuilder.build())
            serviceScope.launch(Dispatchers.IO) {
                try {
                    val request = ImageRequest.Builder(this@RadioService)
                        .data(coverArtUri)
                        .allowHardware(false)
                        .build()

                    val result = SecureImageLoader.execute(this@RadioService, request, isHiddenStation)
                    if (result is SuccessResult) {
                        val bitmap = (result.drawable as? BitmapDrawable)?.bitmap
                        if (bitmap != null) {
                            val updatedMetadata = metadataBuilder
                                .putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, bitmap)
                                .putBitmap(MediaMetadataCompat.METADATA_KEY_DISPLAY_ICON, bitmap)
                                .build()

                            handler.post {
                                if (metadataUpdates.finish(updateId)) mediaSession?.setMetadata(updatedMetadata)
                            }
                            return@launch
                        }
                    }
                } catch (e: Exception) {
                    android.util.Log.e("RadioService", "Failed to load cover art for media session", e)
                }

                handler.post {
                    if (metadataUpdates.finish(updateId)) mediaSession?.setMetadata(metadataBuilder.build())
                }
            }
        } else {
            mediaSession?.setMetadata(metadataBuilder.build())
        }
    }

    private fun activateMediaSession() {
        cancelSessionDeactivation()
        mediaSession?.isActive = true
        android.util.Log.d("RadioService", "MediaSession activated")
    }

    private fun deactivateMediaSession() {
        mediaSession?.isActive = false
        android.util.Log.d("RadioService", "MediaSession deactivated")
    }

    private fun scheduleSessionDeactivation() {
        cancelSessionDeactivation()
        sessionDeactivateRunnable = Runnable {
            when {
                // Keeps the position, so that play goes on there.
                player != null -> deactivateMediaSession()
                isRecording -> scheduleSessionDeactivation()
                else -> stopPlaybackAndSelf()
            }
        }
        sessionDeactivateRunnable?.let { runnable ->
            sessionDeactivateHandler.postDelayed(runnable, SESSION_DEACTIVATE_DELAY)
            android.util.Log.d("RadioService", "Scheduled MediaSession deactivation in ${SESSION_DEACTIVATE_DELAY / 1000}s")
        }
    }

    private fun cancelSessionDeactivation() {
        sessionDeactivateRunnable?.let {
            sessionDeactivateHandler.removeCallbacks(it)
            sessionDeactivateRunnable = null
        }
    }

    override fun onBind(intent: Intent?): IBinder {
        return binder
    }

    /**
     * Stop everything and end the service. Called directly and never through
     * startService: Android 8+ refuses that while the app is in the background.
     * Leaves the sleep timer alone.
     */
    private fun stopPlaybackAndSelf() {
        isStopped = true
        stopRecording()
        dropPlayback()
        deactivateMediaSession()
        stopForeground(true)
        // With the id, a play request that is already on its way keeps the service.
        stopSelf(lastStartId)
    }

    /** End playback and forget its stream, but leave a recording and the service alone. */
    private fun dropPlayback() {
        cancelSessionDeactivation()
        cancelPendingPlay()
        currentStreamUrl = null
        endReconnectCycle()
        updatePlaybackState(PlaybackStateCompat.STATE_STOPPED)
        broadcastPlaybackStateChanged(isBuffering = false, isPlaying = false)
        stopStream()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    lastStartId = startId
    when (intent?.action) {
        ACTION_PLAY -> {
            startPlaying(intent)
        }
        ACTION_PAUSE -> {
            pausePlayback()
        }
        ACTION_RESUME -> {
            resumePlayback()
        }
        ACTION_SKIP_TO_NEXT -> {
            skipToStation(1)
        }
        ACTION_SKIP_TO_PREVIOUS -> {
            skipToStation(-1)
        }
        ACTION_STOP -> {
            stopPlaybackAndSelf()
        }
        ACTION_START_RECORDING -> {
            val stationName = intent.getStringExtra(PlayIntentFactory.STATION_NAME) ?: "Unknown Station"
            startRecording(stationName)
        }
        ACTION_STOP_RECORDING -> {
            stopRecording()
        }
        ACTION_SWITCH_RECORDING_STREAM -> {
            switchRecordingTo(intent)
        }
        ACTION_STATION_EDITED -> {
            onStationEdited(intent)
        }
        ACTION_SET_SLEEP_TIMER -> {
            val minutes = intent.getIntExtra(EXTRA_SLEEP_TIMER_MINUTES, 0)
            setSleepTimer(minutes)
        }
        ACTION_CANCEL_SLEEP_TIMER -> {
            cancelSleepTimer()
        }
    }
    // A command that starts nothing must not keep a stopped service, even if it
    // arrived too early for stopPlaybackAndSelf() to end it. A sleep timer needs it.
    if (isStopped && !isRecording && intent?.action != ACTION_SET_SLEEP_TIMER) stopSelf(startId)
    return START_STICKY
}

    private fun startPlaying(intent: Intent) {
        val streamUrl = intent.getStringExtra(PlayIntentFactory.STREAM_URL) ?: return
        // Pinned here, so that reconnects and recordings keep the station's
        // network after currentStreamUrl became the resolved URL.
        val (proxyType, stationProxy) = PlayIntentFactory.routeFrom(intent, streamUrl)
        val stationName = intent.getStringExtra(PlayIntentFactory.STATION_NAME) ?: "Unknown Station"
        val coverArtUri = intent.getStringExtra(PlayIntentFactory.COVER_ART_URI)

        // Hints from the station catalog. These are authoritative
        // signals from Radio Browser used to pick the media source
        // type and recording extension before we've seen any traffic.
        val hlsHint = intent.getBooleanExtra(PlayIntentFactory.HLS_HINT, false)
        val codecHint = intent.getStringExtra(PlayIntentFactory.CODEC_HINT) ?: ""

        cancelPendingPlay()
        isStopped = false
        currentStationUrl = streamUrl
        currentStreamUrl = streamUrl
        currentUrlIsResolved = false
        currentProxyHost = stationProxy.host
        currentProxyPort = stationProxy.port
        currentProxyType = proxyType
        currentCustomProxyProtocol = stationProxy.protocol
        currentProxyUsername = stationProxy.username
        currentProxyPassword = stationProxy.password
        currentProxyAuthType = stationProxy.authType
        currentProxyConnectionTimeout = stationProxy.connectionTimeoutSeconds
        currentHlsHint = hlsHint
        currentCodecHint = codecHint
        currentStationName = stationName
        currentCoverArtUri = coverArtUri
        currentStationId = intent.getLongExtra(EXTRA_STATION_ID, -1L)
        requestedStation = RadioStation(
            id = currentStationId.coerceAtLeast(0), name = stationName, streamUrl = streamUrl,
            proxyHost = stationProxy.host, proxyPort = stationProxy.port, useProxy = stationProxy.host.isNotEmpty(),
            proxyType = proxyType.name, coverArtUri = coverArtUri
        )
        failure = null
        endReconnectCycle()
        onFocusEvent(FocusEvent.StationChosen)

        updatePlaybackState(PlaybackStateCompat.STATE_BUFFERING)
        startForeground(NOTIFICATION_ID, createNotification(getString(R.string.notification_connecting)))
        // The old station must not go on under the new name while the new one
        // is looked up, nor let its errors and pending retries start anything.
        // Focus is kept, so that no other app starts to play in between.
        releasePlayer()
        broadcastPlaybackStateChanged(isBuffering = true, isPlaying = false)
        activateMediaSession()
        updateMediaMetadata(stationName, coverArtUri, StreamRouter.isHiddenServiceStation(proxyType, streamUrl))

        // Reject FLV streams up front - ExoPlayer can't decode them and
        // users will otherwise hit a confusing playback error.
        if (isFlvCodec(codecHint)) {
            rejectUnsupportedCodec("FLV")
            return
        }

        startPlayAfterResolve(streamUrl, proxyType, stationProxy, hlsHint, codecHint)
    }

    private fun switchRecordingTo(intent: Intent) {
        val newStreamUrl = intent.getStringExtra(PlayIntentFactory.STREAM_URL) ?: return
        val (newProxyType, newProxy) = PlayIntentFactory.routeFrom(intent, newStreamUrl)
        val newStationName = intent.getStringExtra(PlayIntentFactory.STATION_NAME) ?: "Unknown Station"
        val newHlsHint = intent.getBooleanExtra(PlayIntentFactory.HLS_HINT, false)
        val newCodecHint = intent.getStringExtra(PlayIntentFactory.CODEC_HINT) ?: ""

        recordedStationId = intent.getLongExtra(EXTRA_STATION_ID, -1L)
        recordedStation = StationRoute(newStreamUrl, newProxyType, newProxy)
        val requestId = recordingSwitches.begin()
        serviceScope.launch(Dispatchers.IO) {
            val resolution = resolveStreamUrlBlocking(
                newStreamUrl, newProxyType, newProxy, newHlsHint, newCodecHint
            )
            val resolvedUrl = resolution?.url ?: newStreamUrl
            handler.post {
                if (recordingSwitches.finish(requestId)) {
                    switchRecordingStream(resolvedUrl, newProxyType, newProxy, newStationName)
                }
            }
        }
    }

    /**
     * A library station was edited. The UI shows its new proxy from now on, so
     * nothing may stay connected, or reconnect, the way it was before.
     */
    private fun onStationEdited(intent: Intent) {
        val stationId = intent.getLongExtra(EXTRA_STATION_ID, -1L)
        val stationUrl = intent.getStringExtra(PlayIntentFactory.STREAM_URL) ?: return
        val (proxyType, stationProxy) = PlayIntentFactory.routeFrom(intent, stationUrl)
        val edited = StationRoute(stationUrl, proxyType, stationProxy)

        if (isRecording && recordedStationId == stationId && recordedStation?.connectsLike(edited) == false) {
            switchRecordingTo(intent)
        }
        if (currentStreamUrl == null || currentStationId != stationId || currentStation().connectsLike(edited)) return

        when {
            !focusState.resumeOnGain && isTryingToPlay() -> startPlaying(intent)
            // Paused or failed. The next press on play sends the new settings.
            isRecording -> dropPlayback()
            else -> stopPlaybackAndSelf()
        }
    }

    private fun setSleepTimer(minutes: Int) {
        cancelSleepTimer(broadcastChange = false)
        if (minutes <= 0) {
            broadcastSleepTimerState()
            return
        }

        sleepTimerEndTime = System.currentTimeMillis() + (minutes * 60 * 1000L)
        sleepTimerRunnable = Runnable {
            android.util.Log.d("RadioService", "Sleep timer triggered, stopping playback")
            sleepTimerRunnable = null
            sleepTimerEndTime = 0L
            // Clear the persisted "last selected duration" so the toggle no longer
            // appears active after the timer has fired (fixes stale-state bug).
            PreferencesHelper.setSleepTimerMinutes(this, 0)
            broadcastSleepTimerState()
            stopPlaybackAndSelf()
        }
        handler.postDelayed(sleepTimerRunnable!!, minutes * 60 * 1000L)
        android.util.Log.d("RadioService", "Sleep timer set for $minutes minutes")
        broadcastSleepTimerState()
    }

    private fun cancelSleepTimer(broadcastChange: Boolean = true) {
        sleepTimerRunnable?.let {
            handler.removeCallbacks(it)
            sleepTimerRunnable = null
        }
        sleepTimerEndTime = 0L
        if (broadcastChange) {
            broadcastSleepTimerState()
        }
    }

    fun getSleepTimerRemainingMillis(): Long {
        return if (sleepTimerEndTime > 0) {
            maxOf(0L, sleepTimerEndTime - System.currentTimeMillis())
        } else 0L
    }

    private fun broadcastSleepTimerState() {
        val intent = Intent(BROADCAST_SLEEP_TIMER_STATE_CHANGED).apply {
            putExtra(EXTRA_SLEEP_TIMER_REMAINING_MS, getSleepTimerRemainingMillis())
        }
        LocalBroadcastManager.getInstance(this).sendBroadcast(intent)
    }

    private fun startRecording(stationName: String) {
        if (isRecording) {
            android.util.Log.w("RadioService", "Recording already in progress")
            return
        }

        // A paused live stream is disconnected, and a recording ends when playback does.
        val streamUrl = currentStreamUrl?.takeUnless { isLiveStream && isPaused() } ?: run {
            android.util.Log.e("RadioService", "Cannot start recording: no stream URL")
            broadcastRecordingError(getString(R.string.recording_error_no_stream))
            return
        }

        currentStationName = stationName
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
        // HLS / DASH detection combines URL extension signals with the hls
        // hint from Radio Browser so extensionless HLS streams are captured
        // with the correct container.
        val isHls = isHlsStream(streamUrl) || currentHlsHint
        val isDash = isDashStream(streamUrl)
        // detectRecordingFormat uses codecHint first, URL extension as
        // fallback. Content-Type from the HTTP response is applied inside
        // the recording thread if the codec hint wasn't authoritative.
        val initialFormat = when {
            isHls -> "ts"
            isDash -> "m4a"
            else -> detectRecordingFormat(currentCodecHint, streamUrl)
        }
        val sanitizedName = stationName.replace(Regex("[^a-zA-Z0-9\\s]"), "").replace(Regex("\\s+"), "_")
        val fileName = "${sanitizedName}_$timestamp.$initialFormat"
        val format = initialFormat

        android.util.Log.d("RadioService", "Starting recording for: $stationName, URL: $streamUrl (HLS=$isHls, DASH=$isDash, codecHint=$currentCodecHint, format=$format)")

        val mimeType = when {
            isHls -> HlsRecorder.mimeTypeForExtension(format)
            isDash -> DashRecorder.mimeTypeForExtension()
            else -> mimeTypeForFormat(format)
        }

        val customDirUri = PreferencesHelper.getRecordingDirectoryUri(this)
        val useCustomDir = customDirUri != null
        val useMediaStore = !useCustomDir && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        var recordingsDir: File? = null

        if (!useCustomDir && !useMediaStore) {
            @Suppress("DEPRECATION")
            val musicDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)
            recordingsDir = File(musicDir, "deutsia radio")
            if (!recordingsDir.exists()) {
                val created = recordingsDir.mkdirs()
                android.util.Log.d("RadioService", "Created recordings directory: $created, path: ${recordingsDir.absolutePath}")
                if (!created && !recordingsDir.exists()) {
                    android.util.Log.e("RadioService", "Failed to create recordings directory")
                    broadcastRecordingError(getString(R.string.recording_error_cannot_create_directory))
                    return
                }
            }
        }

        android.util.Log.d("RadioService", "Recording will use custom dir: $useCustomDir, MediaStore: $useMediaStore, format: $format, mimeType: $mimeType")

        recordingSource = RecordingSource(streamUrl, currentProxyType, currentStationProxy())
        recordedStationId = currentStationId
        recordedStation = currentStation()
        pendingRecordingSource.set(null)
        switchStreamRequested.set(false)
        isRecordingActive.set(true)
        isRecording = true

        val initialCall: Call? = if (!isHls && !isDash) {
            val recordingClient = buildRecordingHttpClient() ?: run {
                android.util.Log.e("RadioService", "Recording refused: proxy requirement not met")
                isRecordingActive.set(false)
                isRecording = false
                broadcastRecordingError(getString(R.string.recording_error_proxy_blocked))
                return
            }
            val request = Request.Builder()
                .url(streamUrl)
                .header("User-Agent", StreamUserAgent.VALUE)
                .header("Icy-MetaData", "0")
                .header("Accept", "*/*")
                .header("Connection", "keep-alive")
                .build()
            recordingClient.newCall(request).also { recordingCall = it }
        } else {
            // HLS/DASH: the provider-based path handles null internally.
            // Verify up front so we surface a user-facing error before the
            // recording thread starts, instead of silently ending with an
            // empty output file.
            if (buildRecordingHttpClient() == null) {
                android.util.Log.e("RadioService", "Recording refused: proxy requirement not met")
                isRecordingActive.set(false)
                isRecording = false
                broadcastRecordingError(getString(R.string.recording_error_proxy_blocked))
                return
            }
            recordingCall = null
            null
        }

        val finalFileName = fileName
        val finalRecordingsDir = recordingsDir
        val finalStreamUrl = streamUrl
        val finalMimeType = mimeType
        val finalUseMediaStore = useMediaStore
        val finalUseCustomDir = useCustomDir
        val finalCustomDirUri = customDirUri
        val finalFormat = format
        val finalCodecHint = currentCodecHint
        val finalIsHls = isHls
        val finalIsDash = isDash

        recordingThread = Thread({
            var response: Response? = null
            var outputStream: BufferedOutputStream? = null
            var totalBytesWritten = 0L
            var lastFlushBytes = 0L
            var lastLogTime = System.currentTimeMillis()
            val flushInterval = 64 * 1024L
            val logInterval = 10_000L
            var file: File? = null
            var mediaStoreUri: Uri? = null
            var filePath: String? = null
            var connectionRetries = 0
            val maxConnectionRetries = 3

            // These may be updated for HLS streams after format detection
            var actualFileName = finalFileName
            var actualMimeType = finalMimeType

            try {
                android.util.Log.d("RadioService", "Recording thread started, connecting to: $finalStreamUrl (HLS=$finalIsHls, DASH=$finalIsDash)")

                if (!finalIsHls && !finalIsDash) {
                    val call = initialCall!!
                    while (connectionRetries < maxConnectionRetries && isRecordingActive.get()) {
                        try {
                            response = call.execute()
                            break
                        } catch (e: java.net.SocketTimeoutException) {
                            connectionRetries++
                            if (connectionRetries < maxConnectionRetries && isRecordingActive.get()) {
                                android.util.Log.w("RadioService", "Recording connection timeout, retry $connectionRetries/$maxConnectionRetries")
                                Thread.sleep(1000L * connectionRetries)
                            } else {
                                throw e
                            }
                        } catch (e: java.net.ConnectException) {
                            connectionRetries++
                            if (connectionRetries < maxConnectionRetries && isRecordingActive.get()) {
                                android.util.Log.w("RadioService", "Recording connection failed, retry $connectionRetries/$maxConnectionRetries")
                                Thread.sleep(1000L * connectionRetries)
                            } else {
                                throw e
                            }
                        }
                    }

                    if (response == null) {
                        android.util.Log.e("RadioService", "Recording: no response after retries")
                        handler.post {
                            broadcastRecordingError(getString(R.string.recording_error_connection_failed))
                            cleanupRecording()
                        }
                        return@Thread
                    }

                    android.util.Log.d("RadioService", "Recording response received: ${response!!.code}")

                    if (!response!!.isSuccessful) {
                        val errorMsg = "HTTP ${response!!.code}: ${response!!.message}"
                        android.util.Log.e("RadioService", "Recording request failed: $errorMsg")
                        handler.post {
                            broadcastRecordingError(errorMsg)
                            cleanupRecording()
                        }
                        return@Thread
                    }

                    val responseBody = response!!.body
                    if (responseBody == null) {
                        android.util.Log.e("RadioService", "Recording response has no body")
                        handler.post {
                            broadcastRecordingError(getString(R.string.recording_error_connection_failed))
                            cleanupRecording()
                        }
                        return@Thread
                    }

                    // Refine extension / MIME from the Content-Type header
                    // before the first byte is written. We only override the
                    // URL-based guess if the server told us something more
                    // specific; the codec hint (when present) has already
                    // been applied via finalFormat/finalMimeType.
                    val contentTypeHeader = response!!.header("Content-Type").orEmpty()
                    val ctFormat = formatFromContentType(contentTypeHeader)
                    if (ctFormat != null && ctFormat != finalFormat) {
                        // Trust the server only when the codec hint didn't
                        // already resolve the format (i.e. we fell through to
                        // URL-extension detection).
                        val hintResolved = detectRecordingFormatFromCodecHint(finalCodecHint) != null
                        if (!hintResolved) {
                            val baseName = actualFileName.substringBeforeLast('.', actualFileName)
                            actualFileName = "$baseName.$ctFormat"
                            actualMimeType = mimeTypeForFormat(ctFormat)
                            android.util.Log.d(
                                "RadioService",
                                "Recording format upgraded from Content-Type '$contentTypeHeader' to $ctFormat"
                            )
                        }
                    }
                }

                // Pre-detect fMP4/CMAF format for HLS streams before creating output file
                if (finalIsHls && isRecordingActive.get()) {
                    try {
                        // If the required proxy disappeared between
                        // startRecording's up-front check and now, abort
                        // here rather than probe over a non-proxied client.
                        // The provider path downstream also returns null,
                        // so the recorder would halt either way - fail fast
                        // with a user-visible error.
                        val detectClient = buildRecordingHttpClient() ?: run {
                            android.util.Log.e("RadioService", "HLS format detection aborted: proxy requirement not met")
                            handler.post {
                                broadcastRecordingError(getString(R.string.recording_error_proxy_blocked))
                                cleanupRecording()
                            }
                            return@Thread
                        }
                        val detectRequest = Request.Builder()
                            .url(finalStreamUrl)
                            .header("User-Agent", StreamUserAgent.VALUE)
                            .build()
                        val detectCall = detectClient.newCall(detectRequest)
                        val playlistText = detectCall.execute().use { r ->
                            if (r.isSuccessful) r.body?.string() else null
                        }
                        if (playlistText != null) {
                            var parsed = HlsRecorder.parsePlaylist(playlistText)
                            // If master playlist, fetch the best variant's media playlist
                            if (parsed.isMaster) {
                                val variant = parsed.variants.maxByOrNull { it.bandwidth }
                                if (variant != null) {
                                    val mediaUrl = HlsRecorder.resolveUrl(finalStreamUrl, variant.uri)
                                    val mediaRequest = Request.Builder()
                                        .url(mediaUrl)
                                        .header("User-Agent", StreamUserAgent.VALUE)
                                        .build()
                                    val mediaText = detectClient.newCall(mediaRequest).execute().use { r ->
                                        if (r.isSuccessful) r.body?.string() else null
                                    }
                                    if (mediaText != null) {
                                        parsed = HlsRecorder.parsePlaylist(mediaText)
                                    }
                                }
                            }
                            // Detect fMP4/CMAF by init segment or segment extension
                            val isFmp4 = parsed.initSegmentUri != null ||
                                parsed.segments.firstOrNull()?.let { seg ->
                                    val ext = HlsRecorder.detectSegmentExtension(seg)
                                    ext == "m4s" || ext == "mp4" || ext == "m4a"
                                } == true
                            if (isFmp4) {
                                actualFileName = finalFileName.replace(".ts", ".m4a")
                                actualMimeType = "audio/mp4"
                                android.util.Log.d("RadioService", "HLS stream uses fMP4/CMAF, recording as: $actualFileName")
                            }
                        }
                    } catch (e: Exception) {
                        android.util.Log.w("RadioService", "HLS format detection failed, defaulting to .ts: ${e.message}")
                    }
                }

                if (finalUseCustomDir && finalCustomDirUri != null) {
                    try {
                        val treeUri = Uri.parse(finalCustomDirUri)
                        val docFile = DocumentFile.fromTreeUri(this@RadioService, treeUri)
                        if (docFile == null || !docFile.canWrite()) {
                            android.util.Log.e("RadioService", "Cannot write to custom directory")
                            handler.post {
                                broadcastRecordingError(getString(R.string.recording_error_cannot_write_directory))
                                cleanupRecording()
                            }
                            return@Thread
                        }

                        val newFile = docFile.createFile(actualMimeType, actualFileName.substringBeforeLast("."))
                        if (newFile == null) {
                            android.util.Log.e("RadioService", "Failed to create file in custom directory")
                            handler.post {
                                broadcastRecordingError(getString(R.string.recording_error_cannot_create_file))
                                cleanupRecording()
                            }
                            return@Thread
                        }

                        filePath = newFile.name ?: actualFileName
                        android.util.Log.d("RadioService", "Recording stream connected, writing to custom dir: $filePath")

                        val rawOutputStream = contentResolver.openOutputStream(newFile.uri)
                        if (rawOutputStream == null) {
                            android.util.Log.e("RadioService", "Failed to open custom directory output stream")
                            newFile.delete()
                            handler.post {
                                broadcastRecordingError(getString(R.string.recording_error_cannot_open_file))
                                cleanupRecording()
                            }
                            return@Thread
                        }

                        outputStream = BufferedOutputStream(rawOutputStream, 64 * 1024)
                    } catch (e: Exception) {
                        android.util.Log.e("RadioService", "Custom directory error: ${e.message}", e)
                        handler.post {
                            broadcastRecordingError(getString(R.string.recording_error_directory_access, e.message))
                            cleanupRecording()
                        }
                        return@Thread
                    }
                } else if (finalUseMediaStore) {
                    // HLS recordings (MPEG-TS containers) can't be inserted into
                    // MediaStore.Audio because MediaProvider's audio MIME
                    // allowlist doesn't include mp2t. Route HLS/DASH recordings
                    // through MediaStore.Downloads instead, which accepts any
                    // MIME type. Progressive audio still goes to Music/.
                    val useDownloadsStore = finalIsHls || finalIsDash
                    val collectionUri = if (useDownloadsStore) {
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI
                    } else {
                        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                    }
                    val relativePath = if (useDownloadsStore) {
                        "Download/deutsia_radio"
                    } else {
                        "Music/deutsia radio"
                    }
                    val contentValues = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, actualFileName)
                        put(MediaStore.MediaColumns.MIME_TYPE, actualMimeType)
                        put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    }

                    val resolver = contentResolver
                    mediaStoreUri = resolver.insert(collectionUri, contentValues)

                    if (mediaStoreUri == null) {
                        android.util.Log.e("RadioService", "Failed to create MediaStore entry")
                        handler.post {
                            broadcastRecordingError(getString(R.string.recording_error_cannot_create_file))
                            cleanupRecording()
                        }
                        return@Thread
                    }

                    recordingMediaStoreUri = mediaStoreUri
                    filePath = "$relativePath/$actualFileName"
                    android.util.Log.d("RadioService", "Recording stream connected, writing to MediaStore: $filePath (URI: $mediaStoreUri)")

                    val rawOutputStream = resolver.openOutputStream(mediaStoreUri)
                    if (rawOutputStream == null) {
                        android.util.Log.e("RadioService", "Failed to open MediaStore output stream")
                        resolver.delete(mediaStoreUri, null, null)
                        handler.post {
                            broadcastRecordingError(getString(R.string.recording_error_cannot_open_file))
                            cleanupRecording()
                        }
                        return@Thread
                    }

                    outputStream = BufferedOutputStream(rawOutputStream, 64 * 1024)
                } else {
                    file = File(finalRecordingsDir!!, actualFileName)
                    recordingFile = file
                    filePath = file!!.absolutePath
                    android.util.Log.d("RadioService", "Recording stream connected, writing to: $filePath")

                    outputStream = BufferedOutputStream(
                        FileOutputStream(file),
                        64 * 1024
                    )
                }

                recordingOutputStream = outputStream
                handler.post { updateNotificationWithRecording() }

                if (finalIsHls) {
                    val hlsOutput = outputStream!!
                    val hlsRecorder = HlsRecorder(
                        httpClientProvider = { buildRecordingHttpClient() },
                        isActive = isRecordingActive,
                        switchRequested = switchStreamRequested,
                        newStreamUrlProvider = { takePendingRecordingSource() },
                        activeCallSetter = { c -> recordingCall = c },
                    )
                    val result = hlsRecorder.record(finalStreamUrl, hlsOutput) { bytes ->
                        totalBytesWritten = bytes
                        val now = System.currentTimeMillis()
                        if (now - lastLogTime >= logInterval) {
                            android.util.Log.d("RadioService", "Recording: ${totalBytesWritten / 1024}KB written to ${filePath ?: file?.name ?: "unknown"} (HLS)")
                            lastLogTime = now
                        }
                    }
                    totalBytesWritten = result.bytesWritten
                    android.util.Log.d("RadioService", "HLS recording finished: ${totalBytesWritten / 1024}KB (ext=${result.segmentExtension}, normal=${result.completedNormally})")
                    if (!result.completedNormally && result.bytesWritten == 0L && isRecordingActive.get()) {
                        handler.post {
                            broadcastRecordingError(getString(R.string.recording_error_hls_playlist))
                        }
                    }
                } else if (finalIsDash) {
                    val dashOutput = outputStream!!
                    val dashRecorder = DashRecorder(
                        httpClientProvider = { buildRecordingHttpClient() },
                        isActive = isRecordingActive,
                        switchRequested = switchStreamRequested,
                        newStreamUrlProvider = { takePendingRecordingSource() },
                        activeCallSetter = { c -> recordingCall = c },
                    )
                    val result = dashRecorder.record(finalStreamUrl, dashOutput) { bytes ->
                        totalBytesWritten = bytes
                        val now = System.currentTimeMillis()
                        if (now - lastLogTime >= logInterval) {
                            android.util.Log.d("RadioService", "Recording: ${totalBytesWritten / 1024}KB written to ${filePath ?: file?.name ?: "unknown"} (DASH)")
                            lastLogTime = now
                        }
                    }
                    totalBytesWritten = result.bytesWritten
                    android.util.Log.d("RadioService", "DASH recording finished: ${totalBytesWritten / 1024}KB (ext=${result.segmentExtension}, normal=${result.completedNormally})")
                    if (!result.completedNormally && result.bytesWritten == 0L && isRecordingActive.get()) {
                        handler.post {
                            broadcastRecordingError(getString(R.string.recording_error_hls_playlist))
                        }
                    }
                } else {
                    var currentInputStream = response!!.body!!.byteStream()
                    var currentResponse: Response? = response
                    val buffer = ByteArray(8192)

                    outerLoop@ while (isRecordingActive.get() && !Thread.currentThread().isInterrupted) {
                        while (isRecordingActive.get() && !Thread.currentThread().isInterrupted) {
                            val bytesRead = try {
                                currentInputStream.read(buffer)
                            } catch (e: java.io.IOException) {
                                if (switchStreamRequested.get()) {
                                    android.util.Log.d("RadioService", "Recording read interrupted for stream switch")
                                    -1
                                } else if (isRecordingActive.get()) {
                                    android.util.Log.e("RadioService", "Recording read error: ${e.message}")
                                    -1
                                } else {
                                    -1
                                }
                            }

                            if (bytesRead == -1) {
                                if (switchStreamRequested.compareAndSet(true, false)) {
                                    val newStreamUrl = takePendingRecordingSource()
                                    if (newStreamUrl != null) {
                                        android.util.Log.d("RadioService", "Switching recording to the new stream")

                                        try {
                                            outputStream.flush()
                                        } catch (e: Exception) {
                                            android.util.Log.w("RadioService", "Error flushing before stream switch: ${e.message}")
                                        }

                                        try {
                                            currentResponse?.close()
                                        } catch (e: Exception) {
                                            android.util.Log.w("RadioService", "Error closing old response: ${e.message}")
                                        }

                                        val newRecordingClient = buildRecordingHttpClient()
                                        if (newRecordingClient == null) {
                                            android.util.Log.e("RadioService", "Stream-switch aborted: proxy requirement not met (fail-closed)")
                                            handler.post {
                                                broadcastRecordingError(getString(R.string.recording_error_proxy_blocked))
                                            }
                                            break@outerLoop
                                        }
                                        val newRequest = Request.Builder()
                                            .url(newStreamUrl)
                                            .header("User-Agent", StreamUserAgent.VALUE)
                                            .header("Icy-MetaData", "0")
                                            .header("Accept", "*/*")
                                            .header("Connection", "keep-alive")
                                            .build()

                                        try {
                                            val newCall = newRecordingClient.newCall(newRequest)
                                            recordingCall = newCall
                                            val newResponse = newCall.execute()

                                            if (newResponse.isSuccessful && newResponse.body != null) {
                                                currentResponse = newResponse
                                                currentInputStream = newResponse.body!!.byteStream()
                                                android.util.Log.d("RadioService", "Recording switched to new stream successfully")
                                                continue@outerLoop
                                            } else {
                                                android.util.Log.e("RadioService", "Failed to connect to new stream: ${newResponse.code}")
                                                newResponse.close()
                                            }
                                        } catch (e: Exception) {
                                            android.util.Log.e("RadioService", "Error switching to new stream: ${e.message}")
                                        }

                                    }
                                }

                                android.util.Log.d("RadioService", "Recording stream ended (EOF)")
                                break@outerLoop
                            }

                            if (bytesRead > 0) {
                                try {
                                    outputStream.write(buffer, 0, bytesRead)
                                    totalBytesWritten += bytesRead

                                    if (totalBytesWritten - lastFlushBytes >= flushInterval) {
                                        outputStream.flush()
                                        lastFlushBytes = totalBytesWritten
                                    }

                                    val now = System.currentTimeMillis()
                                    if (now - lastLogTime >= logInterval) {
                                        android.util.Log.d("RadioService", "Recording: ${totalBytesWritten / 1024}KB written to ${filePath ?: file?.name ?: "unknown"}")
                                        lastLogTime = now
                                    }
                                } catch (e: java.io.IOException) {
                                    android.util.Log.e("RadioService", "Recording write error: ${e.message}")
                                    break@outerLoop
                                }
                            }
                        }
                    }

                    try {
                        outputStream.flush()
                    } catch (e: Exception) {
                        android.util.Log.w("RadioService", "Error during final flush: ${e.message}")
                    }

                    try {
                        currentResponse?.close()
                    } catch (e: Exception) {
                        android.util.Log.w("RadioService", "Error closing final response: ${e.message}")
                    }
                }

            } catch (e: java.net.SocketTimeoutException) {
                android.util.Log.e("RadioService", "Recording connection timed out", e)
                handler.post {
                    broadcastRecordingError(getString(R.string.recording_error_connection_timeout))
                    cleanupRecording()
                }
            } catch (e: java.net.ConnectException) {
                android.util.Log.e("RadioService", "Recording connection refused", e)
                handler.post {
                    broadcastRecordingError(getString(R.string.recording_error_connection_refused))
                    cleanupRecording()
                }
            } catch (e: java.io.IOException) {
                if (isRecordingActive.get()) {
                    android.util.Log.e("RadioService", "Recording I/O error: ${e.message}", e)
                    handler.post { broadcastRecordingError(getString(R.string.recording_error_io, e.message)) }
                } else {
                    android.util.Log.d("RadioService", "Recording stopped normally (${totalBytesWritten / 1024}KB saved)")
                }
            } catch (e: InterruptedException) {
                android.util.Log.d("RadioService", "Recording thread interrupted")
            } catch (e: Exception) {
                android.util.Log.e("RadioService", "Recording error: ${e.javaClass.simpleName}: ${e.message}", e)
                handler.post { broadcastRecordingError(getString(R.string.recording_error_generic, e.message)) }
            } finally {
                try {
                    outputStream?.flush()
                    outputStream?.close()
                } catch (e: Exception) {
                    android.util.Log.w("RadioService", "Error closing output: ${e.message}")
                }
                try {
                    response?.close()
                } catch (e: Exception) {
                    android.util.Log.w("RadioService", "Error closing response: ${e.message}")
                }

                recordingOutputStream = null

                if (mediaStoreUri != null) {
                    val resolver = contentResolver
                    val sizeKB = totalBytesWritten / 1024
                    if (sizeKB > 0) {
                        val updateValues = ContentValues().apply {
                            put(MediaStore.Audio.Media.IS_PENDING, 0)
                        }
                        resolver.update(mediaStoreUri, updateValues, null, null)
                        android.util.Log.d("RadioService", "Recording saved to MediaStore: $filePath (${sizeKB}KB)")
                        val savedPath = filePath ?: "Music/i2pradio/unknown"
                        handler.post { broadcastRecordingComplete(savedPath, totalBytesWritten) }
                    } else {
                        android.util.Log.w("RadioService", "Recording is empty, deleting MediaStore entry: $filePath")
                        resolver.delete(mediaStoreUri, null, null)
                    }
                    recordingMediaStoreUri = null
                } else if (file != null) {
                    file?.let { f ->
                        if (f.exists()) {
                            val sizeKB = f.length() / 1024
                            if (sizeKB > 0) {
                                android.util.Log.d("RadioService", "Recording saved: ${f.absolutePath} (${sizeKB}KB)")
                                handler.post { broadcastRecordingComplete(f.absolutePath, totalBytesWritten) }
                            } else {
                                android.util.Log.w("RadioService", "Recording file is empty, deleting: ${f.absolutePath}")
                                f.delete()
                            }
                        } else {
                            android.util.Log.e("RadioService", "Recording file not found: ${f.absolutePath}")
                        }
                    }
                } else if (finalUseCustomDir && filePath != null) {
                    val sizeKB = totalBytesWritten / 1024
                    if (sizeKB > 0) {
                        android.util.Log.d("RadioService", "Recording saved to custom dir: $filePath (${sizeKB}KB)")
                        handler.post { broadcastRecordingComplete(filePath!!, totalBytesWritten) }
                    } else {
                        android.util.Log.w("RadioService", "Recording is empty: $filePath")
                    }
                }
            }
        }, "RecordingThread-${System.currentTimeMillis()}").apply {
            priority = Thread.MIN_PRIORITY
            isDaemon = false
        }

        recordingThread?.start()
        android.util.Log.d("RadioService", "Recording thread started for: $stationName")
    }

    private fun broadcastRecordingError(message: String) {
        android.util.Log.e("RadioService", "Recording error: $message")
        val intent = Intent(BROADCAST_RECORDING_ERROR).apply {
            putExtra(EXTRA_ERROR_MESSAGE, message)
        }
        LocalBroadcastManager.getInstance(this).sendBroadcast(intent)
    }

    private fun broadcastRecordingComplete(filePath: String, fileSize: Long) {
        android.util.Log.d("RadioService", "Recording complete: $filePath (${fileSize / 1024}KB)")
        val intent = Intent(BROADCAST_RECORDING_COMPLETE).apply {
            putExtra(EXTRA_FILE_PATH, filePath)
            putExtra(EXTRA_FILE_SIZE, fileSize)
        }
        LocalBroadcastManager.getInstance(this).sendBroadcast(intent)
    }

    /** The proxy settings of the station that is playing or being recorded. */
    private fun currentStationProxy() = ProxySettings(
        host = currentProxyHost ?: "",
        port = currentProxyPort,
        protocol = currentCustomProxyProtocol,
        username = currentProxyUsername,
        password = currentProxyPassword,
        authType = currentProxyAuthType,
        connectionTimeoutSeconds = currentProxyConnectionTimeout
    )

    private fun currentStation() = StationRoute(currentStationUrl, currentProxyType, currentStationProxy())

    /**
     * Build an OkHttp client for recording traffic, on the route [StreamRouter]
     * picks for [recordingSource], which need not be the station being played.
     *
     * Returns null when the route is blocked. Callers MUST treat null as a hard
     * abort: this also runs for every HLS/DASH segment and reconnect, so any
     * fallback here would leak.
     */
    private fun buildRecordingHttpClient(): OkHttpClient? {
        val source = recordingSource ?: return null
        val route = StreamRouteInputs.decide(
            this, source.proxyType, source.proxy, source.url
        )
        if (route is StreamRoute.Blocked) {
            android.util.Log.e("RadioService", "Recording refused: ${route.reason}")
            return null
        }
        android.util.Log.d("RadioService", "Recording route: $route")

        val recordingConnectionPool = okhttp3.ConnectionPool(
            maxIdleConnections = 1,
            keepAliveDuration = 30,
            timeUnit = TimeUnit.SECONDS
        )

        val recordingDispatcher = okhttp3.Dispatcher().apply {
            maxRequests = 1
            maxRequestsPerHost = 1
        }

        val builder = OkHttpClient.Builder()
            .connectionPool(recordingConnectionPool)
            .dispatcher(recordingDispatcher)
            .addInterceptor(BandwidthTrackingInterceptor(this))
            .connectTimeout(60, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
        return StreamHttpClient.apply(builder, route).build()
    }

    private fun detectStreamFormat(streamUrl: String): String {
        val urlLower = streamUrl.lowercase()
        return when {
            urlLower.contains(".ogg") || urlLower.contains("/ogg") || urlLower.contains("vorbis") -> "ogg"
            urlLower.contains(".opus") || urlLower.contains("/opus") -> "opus"
            urlLower.contains(".aac") || urlLower.contains("/aac") -> "aac"
            urlLower.contains(".flac") || urlLower.contains("/flac") -> "flac"
            urlLower.contains(".m4a") -> "m4a"
            else -> "mp3"
        }
    }

    /**
     * Pick a recording file extension, preferring the Radio Browser codec
     * hint (most reliable) and falling back to URL extension detection
     * (the legacy behaviour). The content-type from the first HTTP response
     * is applied in the recording thread as an additional refinement.
     */
    private fun detectRecordingFormat(codecHint: String, streamUrl: String): String {
        return detectRecordingFormatFromCodecHint(codecHint) ?: detectStreamFormat(streamUrl)
    }

    /**
     * Map a Radio Browser codec string to a file extension, or return null
     * if the hint is missing / ambiguous ("UNKNOWN", empty). Video+audio
     * containers are kept as their real container (.ts for MPEG-TS, .mp4 for
     * MP4) so the file is actually playable; ExoPlayer's audio renderer can
     * still decode audio-only playback from them.
     */
    private fun detectRecordingFormatFromCodecHint(codecHint: String): String? {
        if (codecHint.isBlank()) return null
        val upper = codecHint.uppercase()
        // UNKNOWN alone (or UNKNOWN,H.264 etc.) means Radio Browser doesn't
        // trust its own probe - fall through to other signals.
        if (upper.startsWith("UNKNOWN")) return null
        // Video+audio containers. Tokens split by ',' contain a video codec.
        if (upper.contains("H.264") || upper.contains("H264") ||
            upper.contains("HEVC") || upper.contains("H.265")) {
            // AAC,H.264 → MPEG-TS (.ts); MP4,H.264 → .mp4
            return if (upper.startsWith("MP4")) "mp4" else "ts"
        }
        return when (upper.substringBefore(',').trim()) {
            "MP3" -> "mp3"
            "AAC", "AAC+" -> "aac"
            "OGG" -> "ogg"
            "FLAC" -> "flac"
            "MP4" -> "m4a"
            "FLV" -> null  // FLV is rejected before recording can start
            else -> null
        }
    }

    /**
     * Best-effort MIME type for a given file extension.
     */
    private fun mimeTypeForFormat(format: String): String {
        return when (format) {
            "ogg" -> "audio/ogg"
            "opus" -> "audio/opus"
            "aac" -> "audio/aac"
            "flac" -> "audio/flac"
            "m4a" -> "audio/mp4"
            "mp4" -> "video/mp4"
            "ts" -> "video/mp2t"
            "webm" -> "audio/webm"
            else -> "audio/mpeg"
        }
    }

    /**
     * Derive a file extension from a Content-Type response header. Returns
     * null for unrecognised values so callers can keep their existing guess.
     */
    private fun formatFromContentType(contentType: String): String? {
        if (contentType.isBlank()) return null
        val ct = contentType.substringBefore(';').trim().lowercase()
        return when (ct) {
            "audio/mpeg", "audio/mp3" -> "mp3"
            "audio/aac", "audio/aacp" -> "aac"
            "audio/ogg", "application/ogg" -> "ogg"
            "audio/opus" -> "opus"
            "audio/flac", "audio/x-flac" -> "flac"
            "audio/mp4", "audio/m4a", "audio/x-m4a" -> "m4a"
            "audio/webm" -> "webm"
            "video/mp4" -> "mp4"
            "video/mp2t" -> "ts"
            else -> null
        }
    }

    /**
     * Whether a codec hint identifies an FLV stream (audio- or AV-container
     * FLV). Checked before playback and recording - ExoPlayer's default
     * renderers cannot decode FLV so we surface a clear error to the user
     * instead of a generic decoder failure.
     */
    private fun isFlvCodec(codecHint: String): Boolean {
        if (codecHint.isBlank()) return false
        val upper = codecHint.uppercase()
        return upper == "FLV" || upper.startsWith("FLV,")
    }

    /**
     * Inspect a [PlaybackException] for a well-known HTTP status code and
     * broadcast a targeted error type to the UI. Called on every
     * onPlayerError so the user gets an accurate toast even during the
     * reconnect loop (each attempt surfaces the same classification).
     *
     * Walks the cause chain because ExoPlayer usually wraps the
     * InvalidResponseCodeException inside a higher-level PlaybackException.
     */
    private fun classifyAndBroadcastHttpError(error: PlaybackException) {
        var cause: Throwable? = error
        var httpException: HttpDataSource.InvalidResponseCodeException? = null
        while (cause != null) {
            if (cause is HttpDataSource.InvalidResponseCodeException) {
                httpException = cause
                break
            }
            cause = cause.cause
        }
        val responseCode = httpException?.responseCode ?: return
        val errorType = when (responseCode) {
            401 -> ERROR_TYPE_STATION_AUTH_REQUIRED
            403, 451 -> ERROR_TYPE_STATION_GEOBLOCKED
            404, 410 -> ERROR_TYPE_STATION_GONE
            else -> return
        }
        android.util.Log.w(
            "RadioService",
            "HTTP $responseCode on stream - broadcasting $errorType"
        )
        broadcastStreamError(errorType)
    }

    /**
     * Abort playback with a clear "unsupported codec" error. Used for FLV
     * and potentially future codecs we know we can't decode.
     */
    private fun rejectUnsupportedCodec(codecName: String) {
        android.util.Log.w("RadioService", "Rejecting stream with unsupported codec: $codecName")
        isStartingNewStream.set(false)
        stopStream()
        updatePlaybackState(PlaybackStateCompat.STATE_ERROR)
        broadcastPlaybackStateChanged(isBuffering = false, isPlaying = false)
        broadcastStreamError(ERROR_TYPE_UNSUPPORTED_CODEC, codecName)
        startForeground(
            NOTIFICATION_ID,
            createNotification(getString(R.string.notification_unsupported_codec, codecName))
        )
    }

    private fun isHlsStream(streamUrl: String): Boolean {
        val path = try {
            Uri.parse(streamUrl).path?.lowercase() ?: ""
        } catch (e: Exception) {
            streamUrl.substringBefore('?').lowercase()
        }
        return path.endsWith(".m3u8") || path.contains(".m3u8")
    }

    private fun isDashStream(streamUrl: String): Boolean {
        val path = try {
            Uri.parse(streamUrl).path?.lowercase() ?: ""
        } catch (e: Exception) {
            streamUrl.substringBefore('?').lowercase()
        }
        return path.endsWith(".mpd") || path.contains(".mpd")
    }

    private fun switchRecordingStream(
        newStreamUrl: String,
        newProxyType: ProxyType,
        newProxy: ProxySettings,
        newStationName: String
    ) {
        if (!isRecording) {
            android.util.Log.d("RadioService", "switchRecordingStream called but not recording")
            return
        }

        android.util.Log.d("RadioService", "Switching recording to station: $newStationName")

        // The current* fields belong to playback and are left alone.
        pendingRecordingSource.set(RecordingSource(newStreamUrl, newProxyType, newProxy))
        switchStreamRequested.set(true)
        recordingCall?.cancel()
    }

    private fun stopRecording() {
        if (!isRecording) {
            android.util.Log.d("RadioService", "stopRecording called but not recording")
            return
        }

        android.util.Log.d("RadioService", "Stopping recording...")
        recordingSwitches.cancel()

        val currentCall = recordingCall
        val currentThread = recordingThread
        val currentFile = recordingFile

        isRecordingActive.set(false)
        isRecording = false

        Thread({
            try {
                Thread.sleep(200)

                try {
                    currentCall?.cancel()
                } catch (e: Exception) {
                    android.util.Log.w("RadioService", "Error canceling recording call: ${e.message}")
                }

                currentThread?.let { thread ->
                    try {
                        thread.join(5000)
                        if (thread.isAlive) {
                            android.util.Log.w("RadioService", "Recording thread still alive after 5s, interrupting")
                            thread.interrupt()
                            thread.join(1000)
                        }
                    } catch (e: InterruptedException) {
                        android.util.Log.w("RadioService", "Interrupted while waiting for recording thread")
                        Thread.currentThread().interrupt()
                    }
                }

                currentFile?.let { file ->
                    if (file.exists()) {
                        val sizeKB = file.length() / 1024
                        if (sizeKB > 0) {
                            android.util.Log.d("RadioService", "Recording complete: ${file.absolutePath} (${sizeKB}KB)")
                        } else {
                            android.util.Log.w("RadioService", "Recording file is empty: ${file.absolutePath}")
                            file.delete()
                        }
                    } else {
                        android.util.Log.e("RadioService", "Recording file not found: ${file.absolutePath}")
                    }
                }

            } catch (e: Exception) {
                android.util.Log.e("RadioService", "Error during recording cleanup: ${e.message}", e)
            } finally {
                handler.post {
                    cleanupRecording()
                    if (player?.isPlaying == true) {
                        startForeground(NOTIFICATION_ID, createNotification("Playing"))
                    }
                    android.util.Log.d("RadioService", "Recording stopped and cleaned up")
                }
            }
        }, "RecordingCleanup").start()
    }

    private fun cleanupRecording() {
        try {
            recordingOutputStream?.close()
        } catch (e: Exception) {
            android.util.Log.e("RadioService", "Error closing output stream", e)
        }

        recordingMediaStoreUri?.let { uri ->
            try {
                contentResolver.delete(uri, null, null)
                android.util.Log.d("RadioService", "Deleted pending MediaStore entry: $uri")
            } catch (e: Exception) {
                android.util.Log.w("RadioService", "Error deleting MediaStore entry: ${e.message}")
            }
        }

        recordingCall = null
        recordingThread = null
        recordingOutputStream = null
        recordingMediaStoreUri = null
        isRecording = false
        isRecordingActive.set(false)
    }

    private fun updateNotificationWithRecording() {
        if (player?.isPlaying == true) {
            startForeground(NOTIFICATION_ID, createNotification(getString(R.string.notification_playing_recording)))
        }
    }

    /**
     * Resolve a playlist pointer (if any) on a worker thread and then call
     * [playStream] on the main thread with the final direct URL.
     *
     * URL resolution is kept strictly separate from format/codec detection.
     * If resolution fails we surface [ERROR_TYPE_PLAYLIST_UNREADABLE] rather
     * than silently falling back to the original URL: in practice, pointer
     * URLs never play back directly and pretending they might would just
     * waste reconnect attempts on something that can't work.
     */
    private fun startPlayAfterResolve(
        streamUrl: String,
        proxyType: ProxyType,
        stationProxy: ProxySettings,
        hlsHint: Boolean,
        codecHint: String
    ) {
        val requestId = playRequests.begin()
        playJob = serviceScope.launch(Dispatchers.IO) {
            val resolution = resolveStreamUrlBlocking(
                streamUrl, proxyType, stationProxy, hlsHint, codecHint
            ) { isActive }
            // Not wanted any more: no need to contact the Tor port either.
            if (!isActive) return@launch
            val torMissing = resolution == null && isTorProxyUnreachable(
                StreamRouteInputs.decide(this@RadioService, proxyType, stationProxy, streamUrl)
            )
            handler.post {
                // The user stopped or chose another station meanwhile. Checked before
                // anything is written: the fields belong to that station now.
                if (!playRequests.finish(requestId)) {
                    android.util.Log.d("RadioService", "Dropping the result of a superseded play request")
                    return@post
                }
                if (resolution == null) {
                    android.util.Log.e("RadioService", "Playlist pointer resolution failed (Tor missing: $torMissing)")
                    if (torMissing) {
                        failBeforeStart(ERROR_TYPE_TOR_NOT_CONNECTED, R.string.notification_tor_blocked)
                    } else {
                        failBeforeStart(ERROR_TYPE_PLAYLIST_UNREADABLE, R.string.notification_playlist_unreadable)
                    }
                    return@post
                }
                val resolved = resolution.url
                currentUrlIsResolved = true
                // OR the catalog hlsHint with what the probe actually saw
                // on the wire. This fixes URLs whose extension lies (.pls
                // serving an HLS manifest, .m3u serving #EXTM3U, etc.).
                val effectiveHlsHint = hlsHint || resolution.hlsDetected
                if (resolved != streamUrl) {
                    android.util.Log.d("RadioService", "Resolved pointer to a different URL")
                    // Update currentStreamUrl so recording picks up the direct
                    // URL (pointers would otherwise confuse the recording
                    // thread, which expects raw audio bytes).
                    currentStreamUrl = resolved
                }
                if (resolution.hlsDetected && !hlsHint) {
                    android.util.Log.d(
                        "RadioService",
                        "Probe detected HLS on $resolved - overriding media source"
                    )
                    // Persist so reconnect / recording uses HlsMediaSource too.
                    currentHlsHint = true
                }
                playStream(
                    resolved, stationProxy.host, stationProxy.port, proxyType,
                    stationProxy.protocol, stationProxy.username, stationProxy.password,
                    stationProxy.authType, stationProxy.connectionTimeoutSeconds, effectiveHlsHint, codecHint
                )
            }
        }
    }

    /**
     * Outcome of blocking URL resolution: the final direct URL plus whether
     * the probe revealed HLS content. [hlsDetected] overrides a missing
     * catalog hlsHint when the URL extension lied about the real format
     * (classic case: .pls URLs that serve an HLS manifest directly).
     */
    private data class ResolvedStream(val url: String, val hlsDetected: Boolean)

    /**
     * Resolve a playlist pointer over the same route playback will use.
     * Returns [ResolvedStream] with the final URL and an HLS-detected flag, or
     * null if the pointer couldn't be parsed/fetched.
     *
     * This runs BEFORE playStream's own check, so a blocked route must stop it
     * here: the original URL is returned untouched, without opening a socket,
     * and playStream then blocks and shows the right error.
     *
     * Runs on the caller's thread - callers must ensure they're off the
     * main thread when invoking.
     */
    private fun resolveStreamUrlBlocking(
        streamUrl: String,
        proxyType: ProxyType,
        stationProxy: ProxySettings,
        hlsHint: Boolean = false,
        codecHint: String = "",
        stillWanted: () -> Boolean = { true }
    ): ResolvedStream? {
        // Fast path: if Radio Browser's catalog hints are authoritative for
        // this URL (codec is a direct audio codec, or HLS flag is set), skip
        // the probe entirely. This saves a full round-trip (painful over
        // Tor/I2P) for the majority of extensionless Shoutcast/Icecast URLs
        // that previously triggered a content-type probe.
        //
        // This does NOT bypass the proxy - it just skips OUR probe request.
        // ExoPlayer's subsequent stream fetch still goes through the proper
        // proxy pipeline in playStream().
        if (com.opensource.i2pradio.util.PlaylistResolver
                .canSkipWithHints(streamUrl, hlsHint, codecHint)) {
            return ResolvedStream(streamUrl, hlsDetected = hlsHint)
        }
        return try {
            val route = StreamRouteInputs.decide(this, proxyType, stationProxy, streamUrl)
            if (route is StreamRoute.Blocked) {
                android.util.Log.w("RadioService", "Resolver skipping: ${route.reason} - deferring to playStream")
                return ResolvedStream(streamUrl, hlsDetected = false)
            }

            // Short timeouts on purpose: a slow pointer host shouldn't stall
            // playback start for tens of seconds. ExoPlayer's own timeouts
            // still govern the actual audio fetch downstream.
            val builder = OkHttpClient.Builder()
                .connectTimeout(6, TimeUnit.SECONDS)
                .readTimeout(6, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)

            val client = StreamHttpClient.apply(builder, route).build()
            when (val result = com.opensource.i2pradio.util.PlaylistResolver.resolve(streamUrl, client) { next ->
                // Fails this resolution, which is never cached.
                if (!stillWanted()) throw CancellationException("play request superseded")
                // A playlist can point somewhere that needs another route, e.g. from
                // a clearnet .pls to a .onion stream. playStream decides that one anew.
                StreamRouteInputs.decide(this, proxyType, stationProxy, next) == route
            }) {
                is com.opensource.i2pradio.util.PlaylistResolver.Result.Resolved ->
                    ResolvedStream(result.url, result.hlsDetected)
                is com.opensource.i2pradio.util.PlaylistResolver.Result.Failed -> {
                    android.util.Log.w("RadioService", "Playlist resolution failed: ${result.reason}")
                    null
                }
            }
        } catch (e: Exception) {
            android.util.Log.w("RadioService", "Unexpected error during playlist resolution: ${e.message}", e)
            // Fall through - caller will treat null as a failure.
            null
        }
    }

    private fun playStream(
        streamUrl: String,
        proxyHost: String,
        proxyPort: Int,
        proxyType: ProxyType = ProxyType.NONE,
        customProxyProtocol: String = "HTTP",
        proxyUsername: String = "",
        proxyPassword: String = "",
        proxyAuthType: String = "NONE",
        proxyConnectionTimeout: Int = 30,
        hlsHint: Boolean = false,
        codecHint: String = ""
    ) {
        try {
            // Reject FLV up front - ExoPlayer's default renderers can't decode
            // it. Checked here (in addition to the ACTION_PLAY handler) so
            // reconnects on an FLV station also short-circuit cleanly.
            if (isFlvCodec(codecHint)) {
                rejectUnsupportedCodec("FLV")
                return
            }

            val route = StreamRouteInputs.decide(
                this, proxyType,
                ProxySettings(
                    proxyHost, proxyPort, customProxyProtocol,
                    proxyUsername, proxyPassword, proxyAuthType, proxyConnectionTimeout
                ),
                streamUrl
            )
            android.util.Log.d("RadioService", "Stream route: $route")
            if (route is StreamRoute.Blocked) {
                blockStream(route.reason)
                return
            }

            // Warn user if I2P is not detected but still attempt to play
            // (detection may fail for external proxies or unusual configurations).
            if (route is StreamRoute.Proxied && route.type == ProxyType.I2P && !I2PManager.isAvailable()) {
                android.util.Log.w("RadioService", "I2P not detected - warning user but attempting stream anyway")
                broadcastStreamError(ERROR_TYPE_I2P_NOT_CONNECTED)
            }
            warnIfTorProxyUnreachable(route)

            if (!gainAudioFocus()) return
            isStartingNewStream.set(true)

            releasePlayer()
            playerRoute = route

            val okHttpClient = synchronized(okHttpClientLock) {
                val connectTimeoutSeconds = when {
                    route !is StreamRoute.Proxied -> 30L
                    route.type == ProxyType.CUSTOM && route.proxy.connectionTimeoutSeconds > 0 ->
                        route.proxy.connectionTimeoutSeconds.toLong()
                    else -> 60L
                }
                val builder = OkHttpClient.Builder()
                    .addInterceptor(BandwidthTrackingInterceptor(this))
                    .connectTimeout(connectTimeoutSeconds, TimeUnit.SECONDS)
                    .readTimeout(0, TimeUnit.SECONDS)
                    .retryOnConnectionFailure(true)
                if (route is StreamRoute.Proxied) {
                    builder.addInterceptor { chain ->
                        // No URLs here: these are the streams the user wants kept private.
                        val startTime = SystemClock.elapsedRealtime()
                        try {
                            chain.proceed(chain.request()).also {
                                android.util.Log.d("RadioService", "Proxied response: ${it.code} (${SystemClock.elapsedRealtime() - startTime}ms)")
                            }
                        } catch (e: java.io.IOException) {
                            android.util.Log.e("RadioService", "Proxied request failed: ${e.javaClass.simpleName}")
                            throw e
                        }
                    }
                }
                StreamHttpClient.apply(builder, route).build().also { currentOkHttpClient = it }
            }

            val dataSourceFactory = OkHttpDataSource.Factory(okHttpClient)
                .setUserAgent(StreamUserAgent.VALUE)
                .setDefaultRequestProperties(mapOf("Icy-MetaData" to "1"))

            val loadControl = DefaultLoadControl.Builder()
                .setBufferDurationsMs(5_000, 15_000, 1_000, 2_000)
                .build()

            val audioAttributes = androidx.media3.common.AudioAttributes.Builder()
                .setUsage(androidx.media3.common.C.USAGE_MEDIA)
                .setContentType(androidx.media3.common.C.AUDIO_CONTENT_TYPE_MUSIC)
                .build()

            player = ExoPlayer.Builder(this)
                .setLoadControl(loadControl)
                // We manage audio focus ourselves (see audioFocusChangeListener) so we
                // can fully release the network on a phone call and reconnect after,
                // instead of letting ExoPlayer pause-and-buffer. Passing true here would
                // create a second, conflicting focus owner.
                .setAudioAttributes(audioAttributes, false)
                .setWakeMode(androidx.media3.common.C.WAKE_MODE_NETWORK)
                .build().apply {
                // Combine URL extension signals with the hlsHint from Radio
                // Browser. This fixes streams with extensionless URLs (e.g.
                // /listen?sid=1) that are actually HLS - the catalog tells us
                // truthfully what they are even when the URL doesn't.
                val useHls = isHlsStream(streamUrl) || hlsHint
                val useDash = isDashStream(streamUrl)

                val mediaSource: MediaSource = when {
                    useHls -> {
                        HlsMediaSource.Factory(dataSourceFactory)
                            .createMediaSource(MediaItem.fromUri(streamUrl))
                    }
                    useDash -> {
                        DashMediaSource.Factory(dataSourceFactory)
                            .createMediaSource(MediaItem.fromUri(streamUrl))
                    }
                    else -> {
                        ProgressiveMediaSource.Factory(dataSourceFactory)
                            .createMediaSource(MediaItem.fromUri(streamUrl))
                    }
                }

                setMediaSource(mediaSource)
                prepare()
                playWhenReady = true

                isStartingNewStream.set(false)

                addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) {
                        android.util.Log.e("RadioService", "Playback error: ${error.message}")
                        // Loading ahead failed while paused. Play connects again.
                        if (!playWhenReady) return
                        // Surface distinct errors for well-known HTTP status
                        // codes so the UI can show something actionable
                        // (geo-block vs station removed vs auth needed)
                        // instead of the generic "stream failed" toast a
                        // reconnect loop eventually yields.
                        classifyAndBroadcastHttpError(error)
                        scheduleReconnect()
                    }

                    override fun onPlaybackStateChanged(playbackState: Int) {
                        when (playbackState) {
                            Player.STATE_READY -> {
                                endReconnectCycle()
                                player?.audioSessionId?.let { sessionId ->
                                    if (sessionId != 0) {
                                        broadcastAudioSessionOpen(sessionId)
                                        equalizerManager?.initialize(sessionId)
                                    }
                                }
                                extractStreamInfo()
                                if (playWhenReady) startPlaybackTimeUpdates()
                                android.util.Log.d("RadioService", "Stream ready")
                            }
                            // A paused player may go on loading, but stays paused.
                            Player.STATE_BUFFERING -> if (playWhenReady) {
                                publishLoading(R.string.notification_buffering)
                                android.util.Log.d("RadioService", "Buffering stream...")
                            }
                            Player.STATE_ENDED -> {
                                android.util.Log.d("RadioService", "Stream ended, reconnecting...")
                                scheduleReconnect()
                            }
                            Player.STATE_IDLE -> {
                                android.util.Log.d("RadioService", "Player idle")
                                if (!isStartingNewStream.get() && reconnectCycleStartMs == 0L) {
                                    broadcastPlaybackStateChanged(isBuffering = false, isPlaying = false)
                                }
                            }
                        }
                    }

                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        if (isPlaying) {
                            // The only place that says "playing": here it is true.
                            updatePlaybackState(PlaybackStateCompat.STATE_PLAYING)
                            activateMediaSession()
                            val status = if (isRecording) getString(R.string.notification_playing_recording) else getString(R.string.notification_playing)
                            startForeground(NOTIFICATION_ID, createNotification(status))
                            broadcastPlaybackStateChanged(isBuffering = false, isPlaying = true)
                            if (playbackStartTimeMillis == 0L) {
                                startPlaybackTimeUpdates()
                            } else if ( playbackTimeUpdateRunnable == null) {
                                playbackTimeUpdateRunnable = object : Runnable {
                                    override fun run() {
                                        if (player?.isPlaying == true) {
                                            broadcastPlaybackTimeUpdate()
                                            handler.postDelayed(this, playbackTimeUpdateInterval)
                                        }
                                    }
                                }
                                handler.post(playbackTimeUpdateRunnable!!)
                            }
                        } else if (player?.playbackState == Player.STATE_READY) {
                            // Player paused (e.g., via notification, headphone disconnect, audio focus loss)
                            updatePlaybackState(PlaybackStateCompat.STATE_PAUSED)
                            broadcastPlaybackStateChanged(isBuffering = false, isPlaying = false)
                            playbackTimeUpdateRunnable?.let { handler.removeCallbacks(it) }
                            playbackTimeUpdateRunnable = null
                        }
                    }

                    override fun onMetadata(metadata: Metadata) {
                        // Extract ICY metadata (artist/track info)
                        for (i in 0 until metadata.length()) {
                            val entry = metadata.get(i)
                            if (entry is IcyInfo) {
                                entry.title?.let { rawTitle ->
                                    // Trim whitespace from the metadata
                                    val trimmedTitle = rawTitle.trim()
                                    if (trimmedTitle.isNotBlank() && trimmedTitle != currentMetadata) {
                                        currentMetadata = trimmedTitle

                                        // Parse artist and title from metadata
                                        val (artist, title) = parseMetadata(trimmedTitle)
                                        currentArtist = artist
                                        currentTitle = title

                                        broadcastMetadataChanged(trimmedTitle, artist, title)
                                        // Push the ICY info into the MediaSession so the
                                        // system media panel / lockscreen / Bluetooth
                                        // controls show the current track, not just the
                                        // station name.
                                        updateMediaMetadata(
                                            currentStationName,
                                            currentCoverArtUri,
                                            StreamRouter.isHiddenServiceStation(currentProxyType, currentStreamUrl.orEmpty())
                                        )
                                        android.util.Log.d("RadioService", "ICY metadata: $trimmedTitle (Artist: $artist, Title: $title)")
                                    }
                                }
                            }
                        }
                    }
                })
            }

            // Note: startForeground is called in onStartCommand before playStream()

        } catch (e: Exception) {
            android.util.Log.e("RadioService", "Error playing stream", e)
            isStartingNewStream.set(false)  // Reset flag on exception
            scheduleReconnect()
        }
    }

    /**
     * Ask for audio focus unless we still hold it. True if playback may start;
     * otherwise everything is done that the answer asks for.
     */
    private fun gainAudioFocus(): Boolean {
        if (focusState.focus == FocusState.Focus.HELD) return true
        val answer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            // One request for good: asking again with it renews it.
            val request = audioFocusRequest
                ?: android.media.AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(
                        android.media.AudioAttributes.Builder()
                            .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build()
                    )
                    .setAcceptsDelayedFocusGain(true)
                    .setOnAudioFocusChangeListener(audioFocusChangeListener, handler)
                    .build()
                    .also { audioFocusRequest = it }
            audioManager.requestAudioFocus(request)
        } else {
            @Suppress("DEPRECATION")
            audioManager.requestAudioFocus(
                audioFocusChangeListener,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN
            )
        }
        val result = when (answer) {
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED -> FocusResult.GRANTED
            AudioManager.AUDIOFOCUS_REQUEST_DELAYED -> FocusResult.DELAYED
            else -> FocusResult.FAILED
        }
        android.util.Log.d("RadioService", "Audio focus request: $result")
        when (onFocusEvent(FocusEvent.Requested(result, reconnectCycleStartMs != 0L))) {
            FocusAction.START -> return true
            FocusAction.WAIT -> waitForFocus()
            FocusAction.RETRY_LATER -> scheduleReconnect()
            else -> silence(R.string.notification_audio_focus_denied)
        }
        return false
    }

    private fun abandonFocus() {
        endDucking()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        } else {
            @Suppress("DEPRECATION")
            audioManager.abandonAudioFocus(audioFocusChangeListener)
        }
        onFocusEvent(FocusEvent.Released)
    }

    /** Playing, or on the way to it. False while paused, also by a call. */
    private fun isTryingToPlay(): Boolean =
        resolutionInFlight || reconnectCycleStartMs != 0L || (player?.playWhenReady == true && isPlayerLoaded())

    /** Paused until the user presses play, not just until a call ends. */
    private fun isPaused(): Boolean =
        publishedState == PlaybackStateCompat.STATE_PAUSED && !focusState.resumeOnGain

    /** The player holds the stream: it is neither missing, failed nor at the end. */
    private fun isPlayerLoaded(): Boolean =
        player?.playbackState.let { it == Player.STATE_BUFFERING || it == Player.STATE_READY }

    private fun publishPaused(notificationText: Int = R.string.notification_paused) {
        updatePlaybackState(PlaybackStateCompat.STATE_PAUSED)
        broadcastPlaybackStateChanged(isBuffering = false, isPlaying = false)
        startForeground(NOTIFICATION_ID, createNotification(getString(notificationText)))
    }

    private fun publishLoading(notificationText: Int) {
        updatePlaybackState(PlaybackStateCompat.STATE_BUFFERING)
        broadcastPlaybackStateChanged(isBuffering = true, isPlaying = false)
        startForeground(NOTIFICATION_ID, createNotification(getString(notificationText)))
    }

    private fun blockStream(reason: BlockReason) {
        android.util.Log.e("RadioService", "Stream blocked: $reason")
        val (errorType, notificationText) = when (reason) {
            BlockReason.TOR_NOT_CONNECTED ->
                ERROR_TYPE_TOR_NOT_CONNECTED to R.string.notification_tor_blocked
            BlockReason.GLOBAL_PROXY_NOT_CONFIGURED ->
                ERROR_TYPE_CUSTOM_PROXY_NOT_CONFIGURED to R.string.custom_proxy_not_configured_notification
            BlockReason.STATION_PROXY_INVALID ->
                ERROR_TYPE_STATION_PROXY_INVALID to R.string.notification_station_proxy_invalid
            BlockReason.MALFORMED_URL ->
                ERROR_TYPE_STREAM_FAILED to R.string.error_stream_failed
        }
        failBeforeStart(errorType, notificationText)
    }

    /**
     * Report a station that could not be started. Also releases the old player:
     * otherwise the previous station keeps playing under the new station's name.
     */
    private fun failBeforeStart(errorType: String, notificationText: Int) {
        isStartingNewStream.set(false)
        stopStream()
        updatePlaybackState(PlaybackStateCompat.STATE_ERROR)
        broadcastPlaybackStateChanged(isBuffering = false, isPlaying = false)
        broadcastStreamError(errorType)
        startForeground(NOTIFICATION_ID, createNotification(getString(notificationText)))
    }

    /**
     * Whether [route] needs a Tor proxy that nothing answers for. Contacts only
     * the proxy itself. TorManager can't tell: it doesn't run while Tor
     * integration is off, and the user may have their own Tor app.
     */
    private fun isTorProxyUnreachable(route: StreamRoute): Boolean {
        if (route !is StreamRoute.Proxied || route.type != ProxyType.TOR) return false
        return try {
            java.net.Socket().use { it.connect(InetSocketAddress(route.proxy.host, route.proxy.port), 5000) }
            false
        } catch (e: java.io.IOException) {
            true
        }
    }

    private fun warnIfTorProxyUnreachable(route: StreamRoute) {
        if (route !is StreamRoute.Proxied || route.type != ProxyType.TOR) return
        val requestedAt = playRequests.snapshot()
        serviceScope.launch(Dispatchers.IO) {
            if (!isTorProxyUnreachable(route)) return@launch
            handler.post {
                // Not about another station, and not once Tor answered after all.
                if (playRequests.isUnchangedSince(requestedAt) && publishedState != PlaybackStateCompat.STATE_PLAYING) {
                    broadcastStreamError(ERROR_TYPE_TOR_NOT_CONNECTED)
                }
            }
        }
    }

    // Register a callback so that when connectivity is restored after a drop
    // (e.g. moving back into coverage, or WiFi/cellular handover) we can retry
    // the stream immediately instead of waiting for the next scheduled attempt.
    private fun registerNetworkCallback() {
        if (networkCallbackRegistered) return
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        connectivityManager = cm
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                handler.post { onNetworkAvailable() }
            }
        }
        networkCallback = callback
        try {
            cm.registerDefaultNetworkCallback(callback)
            networkCallbackRegistered = true
        } catch (e: Exception) {
            android.util.Log.w("RadioService", "Failed to register network callback: ${e.message}")
        }
    }

    private fun unregisterNetworkCallback() {
        if (!networkCallbackRegistered) return
        try {
            networkCallback?.let { connectivityManager?.unregisterNetworkCallback(it) }
        } catch (e: Exception) {
            android.util.Log.w("RadioService", "Failed to unregister network callback: ${e.message}")
        }
        networkCallback = null
        networkCallbackRegistered = false
    }

    private fun onNetworkAvailable() {
        if (!PreferencesHelper.isAutoReconnectEnabled(this)) return
        // Only reconnect if we're mid-recovery (an error/stall set reconnectCycleStartMs)
        // and still have a stream we were trying to play. A deliberate pause/stop nulls
        // currentStreamUrl or never starts a cycle, so this won't resume a stopped stream.
        if (reconnectCycleStartMs == 0L || currentStreamUrl == null) return
        if (player?.isPlaying == true) return
        android.util.Log.d("RadioService", "Network available - retrying stream immediately")
        // Connectivity is back, so grant a fresh retry window from now.
        reconnectCycleStartMs = SystemClock.elapsedRealtime()
        reconnectAttempts = 0
        reconnectRunnable?.let { handler.removeCallbacks(it) }
        playCurrentStream()
    }

    private fun playCurrentStream() {
        val url = currentStreamUrl ?: return
        playStream(url, currentProxyHost ?: "", currentProxyPort, currentProxyType,
            currentCustomProxyProtocol, currentProxyUsername, currentProxyPassword,
            currentProxyAuthType, currentProxyConnectionTimeout,
            currentHlsHint, currentCodecHint)
    }

    /** No longer recovering: neither the timer nor a returning network may retry. */
    private fun endReconnectCycle() {
        reconnectRunnable?.let { handler.removeCallbacks(it) }
        reconnectRunnable = null
        reconnectAttempts = 0
        reconnectCycleStartMs = 0L
    }

    private fun giveUpReconnecting() {
        endReconnectCycle()
        failBeforeStart(ERROR_TYPE_MAX_RETRIES, R.string.notification_connection_failed)
    }

    private fun scheduleReconnect() {
        if (currentStreamUrl == null) {
            android.util.Log.d("RadioService", "No stream to reconnect to")
            broadcastPlaybackStateChanged(isBuffering = false, isPlaying = false)
            return
        }

        if (!PreferencesHelper.isAutoReconnectEnabled(this)) {
            android.util.Log.d("RadioService", "Auto-reconnect disabled, giving up")
            giveUpReconnecting()
            return
        }

        val now = SystemClock.elapsedRealtime()
        if (reconnectCycleStartMs == 0L) {
            reconnectCycleStartMs = now
        }

        // Total time budget for recovery. Once it elapses we stop hammering the
        // network and surface a failure; the network-available callback can still
        // kick off a fresh attempt later if connectivity returns.
        val budgetMs = PreferencesHelper.getReconnectDurationMinutes(this).coerceAtLeast(1) * 60_000L
        if (now - reconnectCycleStartMs > budgetMs) {
            android.util.Log.e("RadioService", "Reconnect window exhausted (${budgetMs}ms), giving up")
            giveUpReconnecting()
            return
        }

        val intervalMs = PreferencesHelper.getReconnectIntervalSeconds(this).coerceAtLeast(1) * 1000L
        reconnectAttempts++

        android.util.Log.d("RadioService", "Reconnecting in ${intervalMs}ms (attempt $reconnectAttempts)")
        // Keep buffering state while reconnecting
        publishLoading(R.string.notification_reconnecting)

        // Cancel any pending reconnect before scheduling a new one
        reconnectRunnable?.let { handler.removeCallbacks(it) }

        reconnectRunnable = Runnable { playCurrentStream() }
        handler.postDelayed(reconnectRunnable!!, intervalMs)
    }
    
    /**
     * Pause until the user presses play, without forgetting the station. Stopping
     * instead would leave the media keys and the notification with nothing to play.
     */
    private fun pausePlayback() {
        if (currentStreamUrl == null || isPaused()) return
        if (isLiveStream || !PreferencesHelper.isRecordAcrossStationsEnabled(this)) {
            stopRecording()
        }
        if (isLiveStream || !isPlayerLoaded()) {
            silence()
        } else {
            cancelPendingPlay()
            endReconnectCycle()
            player?.pause()
            abandonFocus()
            publishPaused()
            scheduleSessionDeactivation()
        }
    }

    /** Only a station in the library has neighbours. */
    private fun canSkip() = currentStationId > 0L

    // ---- Skip / queue (custom-order library) ----
    // The queue is the library in Custom order. Skipping replays the neighbouring
    // station through the normal ACTION_PLAY path, so each station's proxy is set
    // up exactly as a manual play would. No-ops when the current station isn't in
    // the library or there's nothing to skip to. Wraps around at the ends.
    private fun skipToStation(direction: Int) {
        if (!canSkip()) return
        val requestedAt = playRequests.snapshot()
        serviceScope.launch {
            // The queue follows the current library view: its persisted sort order
            // and genre filter. Each sort is effectively its own queue.
            val sortOrder = try {
                SortOrder.valueOf(PreferencesHelper.getSortOrder(this@RadioService))
            } catch (e: Exception) {
                SortOrder.DEFAULT
            }
            val genreFilter = PreferencesHelper.getGenreFilter(this@RadioService)
            val stations = try {
                radioRepository.getQueueStations(sortOrder, genreFilter)
            } catch (e: Exception) {
                emptyList()
            }
            // Stopped, or another station chosen, while the queue was loading.
            if (!playRequests.isUnchangedSince(requestedAt)) return@launch
            val id = currentStationId
            if (stations.size < 2) return@launch
            val index = stations.indexOfFirst { it.id == id }
            if (index < 0) return@launch
            val n = stations.size
            val nextIndex = ((index + direction) % n + n) % n
            val next = stations[nextIndex]
            try {
                startService(PlayIntentFactory.play(this@RadioService, next))
            } catch (e: IllegalStateException) {
                // Refused in the background, e.g. a skip key after playback was stopped.
                android.util.Log.w("RadioService", "Skip not possible from the background")
                return@launch
            }
            currentStationId = next.id
            // MainActivity does this too, but it may be gone while the notification skips.
            PreferencesHelper.saveCurrentStation(this@RadioService, next)
            broadcastCurrentStationChanged(next.id)
        }
    }

    private fun broadcastCurrentStationChanged(stationId: Long) {
        val intent = Intent(BROADCAST_CURRENT_STATION_CHANGED).apply {
            putExtra(EXTRA_STATION_ID, stationId)
        }
        LocalBroadcastManager.getInstance(this).sendBroadcast(intent)
    }

    // Fall silent for an interruption (phone call, navigation prompt, etc.) and go
    // on when it is over. Our focus request stays registered for that. A live stream
    // is disconnected, so that we don't load audio nobody can hear; other content
    // keeps its position.
    private fun waitForFocus() {
        cancelPendingPlay()
        endReconnectCycle()
        if (isLiveStream || !isPlayerLoaded()) releasePlayer() else player?.pause()
        publishPaused()
    }

    /** Disconnect until the user presses play. The station is kept for that, but not for ever. */
    private fun silence(notificationText: Int = R.string.notification_paused) {
        cancelPendingPlay()
        endReconnectCycle()
        stopStream()
        publishPaused(notificationText)
        scheduleSessionDeactivation()
    }

    /** Play was pressed, or an interruption ended. */
    private fun resumePlayback() {
        if (currentStreamUrl == null) {
            updatePlaybackState(PlaybackStateCompat.STATE_STOPPED)
            broadcastPlaybackStateChanged(isBuffering = false, isPlaying = false)
            return
        }
        if (resolutionInFlight) return
        val route = StreamRouteInputs.decide(
            this, currentProxyType, currentStationProxy(), currentStreamUrl.orEmpty()
        )
        when (ResumeWay.of(
            loaded = isPlayerLoaded(),
            playing = player?.playWhenReady == true,
            live = isLiveStream,
            sameRoute = route == playerRoute
        )) {
            ResumeWay.NOTHING -> return
            ResumeWay.CONTINUE -> if (gainAudioFocus()) {
                activateMediaSession()
                if (player?.playbackState == Player.STATE_BUFFERING) publishLoading(R.string.notification_buffering)
                player?.play()
            }
            // Live streams go on at the live edge instead of in an old buffer.
            ResumeWay.RECONNECT -> {
                failure = null
                activateMediaSession()
                publishLoading(R.string.notification_connecting)
                if (currentUrlIsResolved) {
                    playCurrentStream()
                } else {
                    startPlayAfterResolve(
                        currentStationUrl, currentProxyType, currentStationProxy(), currentHlsHint, currentCodecHint
                    )
                }
            }
        }
    }

    /** End playback for good, or until play is pressed. */
    private fun stopStream() {
        releasePlayer()
        abandonFocus()
    }

    /** Let go of the player but keep audio focus, e.g. to connect again. */
    private fun releasePlayer() {
        // Stop playback time updates first
        stopPlaybackTimeUpdates()
        playerRoute = null

        // Cancel only the reconnect runnable, not ALL callbacks
        // Using removeCallbacksAndMessages(null) is too aggressive and can
        // interfere with other pending operations
        reconnectRunnable?.let { handler.removeCallbacks(it) }
        reconnectRunnable = null

        // Clear metadata, bitrate, and codec when stopping stream
        // This prevents stale metadata from appearing when switching stations
        // or when the UI is recreated (e.g., Material You toggle)
        currentMetadata = null
        currentArtist = null
        currentTitle = null
        currentBitrate = 0
        currentCodec = null

        // Broadcast audio session close before releasing player
        player?.audioSessionId?.let { sessionId ->
            if (sessionId != 0) {
                broadcastAudioSessionClose(sessionId)
            }
        }

        player?.apply {
            stop()
            release()
        }
        player = null

        // Clean up OkHttp client resources to prevent memory leaks
        // Synchronized to prevent race conditions when rapidly switching streams
        synchronized(okHttpClientLock) {
            currentOkHttpClient?.let { client ->
                try {
                    // Shutdown dispatcher to stop background threads
                    client.dispatcher.executorService.shutdown()
                    // Evict all connections from the pool
                    client.connectionPool.evictAll()
                    // Close the cache if present
                    client.cache?.close()
                    android.util.Log.d("RadioService", "OkHttp client resources cleaned up")
                } catch (e: Exception) {
                    android.util.Log.w("RadioService", "Error cleaning up OkHttp client: ${e.message}")
                }
            }
            currentOkHttpClient = null
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notification_channel_description)
            }

            val notificationManager = getSystemService(NotificationManager::class.java)
            notificationManager.createNotificationChannel(channel)
        }
    }

    private fun createNotification(status: String): Notification {
        val notificationIntent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this, 0, notificationIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val canPlay = when (publishedState) {
            PlaybackStateCompat.STATE_PLAYING, PlaybackStateCompat.STATE_BUFFERING -> false
            else -> true
        }
        val playPausePendingIntent = PendingIntent.getService(
            this, if (canPlay) 5 else 1,
            Intent(this, RadioService::class.java).apply { action = if (canPlay) ACTION_RESUME else ACTION_PAUSE },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val stopIntent = Intent(this, RadioService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this, 2, stopIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val previousPendingIntent = PendingIntent.getService(
            this, 3,
            Intent(this, RadioService::class.java).apply { action = ACTION_SKIP_TO_PREVIOUS },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val nextPendingIntent = PendingIntent.getService(
            this, 4,
            Intent(this, RadioService::class.java).apply { action = ACTION_SKIP_TO_NEXT },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        // Build media style with session token for Now Playing card integration.
        // Compact view shows previous / play-pause / next, or play-pause / stop
        // for a station outside the library, which has no neighbours to skip to.
        val canSkip = canSkip()
        val mediaStyle = MediaNotificationCompat.MediaStyle()
            .setShowActionsInCompactView(*(if (canSkip) intArrayOf(0, 1, 2) else intArrayOf(0, 1)))

        // Set session token for media notification integration
        mediaSession?.sessionToken?.let { token ->
            mediaStyle.setMediaSession(token)
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(currentStationName)
            .setContentText(status)
            .setSmallIcon(R.drawable.ic_radio)
            .setContentIntent(pendingIntent)
            .apply {
                if (canSkip) addAction(R.drawable.ic_skip_previous, getString(R.string.notification_action_previous), previousPendingIntent)
            }
            .addAction(
                if (canPlay) R.drawable.ic_play else R.drawable.ic_pause,
                getString(if (canPlay) R.string.notification_action_play else R.string.notification_action_pause),
                playPausePendingIntent
            )
            .apply {
                if (canSkip) addAction(R.drawable.ic_skip_next, getString(R.string.notification_action_next), nextPendingIntent)
            }
            .addAction(R.drawable.ic_stop, getString(R.string.notification_action_stop), stopPendingIntent)
            .setStyle(mediaStyle)
            .setOngoing(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()
    }

    /**
     * Extract stream format info (bitrate, codec) from ExoPlayer
     */
    private fun extractStreamInfo() {
        player?.let { exoPlayer ->
            val format = exoPlayer.audioFormat
            if (format != null) {
                val newBitrate = format.bitrate.takeIf { it != Format.NO_VALUE } ?: 0
                val newCodec = format.codecs ?: format.sampleMimeType?.replace("audio/", "")?.uppercase() ?: "Unknown"

                if (newBitrate != currentBitrate || newCodec != currentCodec) {
                    currentBitrate = newBitrate
                    currentCodec = newCodec
                    broadcastStreamInfoChanged(currentBitrate, currentCodec ?: "Unknown")
                    android.util.Log.d("RadioService", "Stream info: ${currentBitrate / 1000}kbps, $currentCodec")
                }
            }
        }
    }

    /**
     * Parse metadata string to extract artist and title.
     * Tries common delimiters like " - ", " | ", etc.
     * Returns Pair(artist, title) or Pair(null, originalMetadata) if no delimiter found.
     */
    private fun parseMetadata(metadata: String): Pair<String?, String?> {
        // Try each delimiter in order of preference
        for (delimiter in METADATA_DELIMITERS) {
            val index = metadata.indexOf(delimiter)
            if (index > 0 && index < metadata.length - delimiter.length) {
                val artist = metadata.substring(0, index).trim()
                val title = metadata.substring(index + delimiter.length).trim()
                // Only accept if both parts are non-empty
                if (artist.isNotBlank() && title.isNotBlank()) {
                    return Pair(artist, title)
                }
            }
        }
        // No delimiter found - return the whole thing as the title
        return Pair(null, metadata)
    }

    /**
     * Broadcast metadata change to UI with parsed artist and title
     */
    private fun broadcastMetadataChanged(metadata: String, artist: String?, title: String?) {
        val intent = Intent(BROADCAST_METADATA_CHANGED).apply {
            putExtra(EXTRA_METADATA, metadata)
            putExtra(EXTRA_ARTIST, artist)
            putExtra(EXTRA_TITLE, title)
        }
        LocalBroadcastManager.getInstance(this).sendBroadcast(intent)
    }

    /**
     * Broadcast stream info change to UI
     */
    private fun broadcastStreamInfoChanged(bitrate: Int, codec: String) {
        val intent = Intent(BROADCAST_STREAM_INFO_CHANGED).apply {
            putExtra(EXTRA_BITRATE, bitrate)
            putExtra(EXTRA_CODEC, codec)
        }
        LocalBroadcastManager.getInstance(this).sendBroadcast(intent)
    }

    /**
     * Broadcast playback state change to UI (buffering, playing, etc.)
     */
    private fun broadcastPlaybackStateChanged(isBuffering: Boolean, isPlaying: Boolean) {
        val intent = Intent(BROADCAST_PLAYBACK_STATE_CHANGED).apply {
            putExtra(EXTRA_IS_BUFFERING, isBuffering)
            putExtra(EXTRA_IS_PLAYING, isPlaying)
        }
        LocalBroadcastManager.getInstance(this).sendBroadcast(intent)
    }

    /**
     * Broadcast cover art change to UI for real-time updates
     */
    fun broadcastCoverArtChanged(coverArtUri: String?, stationId: Long = -1L) {
        currentCoverArtUri = coverArtUri
        val intent = Intent(BROADCAST_COVER_ART_CHANGED).apply {
            putExtra(EXTRA_COVER_ART_URI, coverArtUri)
            putExtra(EXTRA_STATION_ID, stationId)
        }
        LocalBroadcastManager.getInstance(this).sendBroadcast(intent)
        android.util.Log.d("RadioService", "Broadcast cover art changed: $coverArtUri")

        // Also update the media session with new cover art
        updateMediaMetadata(
            currentStationName,
            coverArtUri,
            StreamRouter.isHiddenServiceStation(currentProxyType, currentStreamUrl.orEmpty())
        )
    }

    /**
     * Broadcast playback time update for buffer bar UI
     */
    private fun broadcastPlaybackTimeUpdate() {
        val elapsedMs = if (playbackStartTimeMillis > 0) {
            System.currentTimeMillis() - playbackStartTimeMillis
        } else 0L

        val bufferedPositionMs = player?.bufferedPosition ?: 0L
        val currentPositionMs = player?.currentPosition ?: 0L

        val intent = Intent(BROADCAST_PLAYBACK_TIME_UPDATE).apply {
            putExtra(EXTRA_PLAYBACK_ELAPSED_MS, elapsedMs)
            putExtra(EXTRA_BUFFERED_POSITION_MS, bufferedPositionMs)
            putExtra(EXTRA_CURRENT_POSITION_MS, currentPositionMs)
        }
        LocalBroadcastManager.getInstance(this).sendBroadcast(intent)
    }

    /**
     * Broadcast stream error to UI for toast notification
     */
    private fun broadcastStreamError(errorType: String, codecName: String? = null) {
        failure = ServiceReading.Failure(errorType, codecName, System.currentTimeMillis())
        val intent = Intent(BROADCAST_STREAM_ERROR).apply {
            putExtra(EXTRA_STREAM_ERROR_TYPE, errorType)
            if (codecName != null) {
                putExtra(EXTRA_UNSUPPORTED_CODEC_NAME, codecName)
            }
        }
        LocalBroadcastManager.getInstance(this).sendBroadcast(intent)
    }

    /**
     * Start periodic playback time updates
     */
    private fun startPlaybackTimeUpdates() {
        stopPlaybackTimeUpdates()
        playbackStartTimeMillis = System.currentTimeMillis()
        playbackTimeUpdateRunnable = object : Runnable {
            override fun run() {
                if (player?.isPlaying == true) {
                    broadcastPlaybackTimeUpdate()
                    handler.postDelayed(this, playbackTimeUpdateInterval)
                }
            }
        }
        handler.post(playbackTimeUpdateRunnable!!)
    }

    /**
     * Stop periodic playback time updates
     */
    private fun stopPlaybackTimeUpdates() {
        playbackTimeUpdateRunnable?.let { handler.removeCallbacks(it) }
        playbackTimeUpdateRunnable = null
        playbackStartTimeMillis = 0L
    }

    /**
     * Get current cover art URI
     */
    fun getCurrentCoverArtUri(): String? = currentCoverArtUri

    /**
     * Get current metadata (for UI binding)
     */
    fun getCurrentMetadata(): String? = currentMetadata

    /**
     * Get current parsed artist (for UI binding)
     */
    fun getCurrentArtist(): String? = currentArtist

    /**
     * Get current parsed title (for UI binding)
     */
    fun getCurrentTitle(): String? = currentTitle

    /**
     * Get current bitrate in bps (for UI binding)
     */
    fun getCurrentBitrate(): Int = currentBitrate

    /**
     * Get current codec (for UI binding)
     */
    fun getCurrentCodec(): String? = currentCodec

    /**
     * Get ExoPlayer's audio session ID for equalizer
     */
    fun getAudioSessionId(): Int = player?.audioSessionId ?: 0

    /**
     * Get the built-in equalizer manager
     */
    fun getEqualizerManager(): EqualizerManager? = equalizerManager

    /**
     * Set the player volume (0.0 to 1.0)
     * This only affects the radio stream, not system-wide audio
     */
    fun setPlayerVolume(volume: Float) {
        player?.volume = volume.coerceIn(0f, 1f)
    }

    /**
     * Get the current player volume (0.0 to 1.0)
     */
    fun getPlayerVolume(): Float = player?.volume ?: 1f

    /**
     * Check if the player is currently playing
     */
    fun isPlaying(): Boolean = player?.isPlaying == true

    /**
     * Check if the player is currently buffering
     */
    fun isBuffering(): Boolean = resolutionInFlight ||
        (player?.playbackState == Player.STATE_BUFFERING && player?.playWhenReady == true)

    /** What the playback state of the new screens is made of, see RadioStates. */
    internal fun read() = ServiceReading(
        published = publishedState,
        station = requestedStation,
        failure = failure,
        reconnecting = reconnectCycleStartMs != 0L,
        reconnectTry = reconnectAttempts,
        waitingForFocus = focusState.resumeOnGain,
        route = playerRoute,
        title = currentTitle,
        artist = currentArtist,
        song = currentMetadata,
        bitrate = currentBitrate,
        codec = currentCodec,
        sleepEndsAt = sleepTimerEndTime,
        playingSince = playbackStartTimeMillis
    )

    /**
     * Broadcast audio session open to allow equalizer apps to attach.
     * This follows the standard Android audio effect protocol.
     */
    private fun broadcastAudioSessionOpen(audioSessionId: Int) {
        if (audioSessionId == 0) return

        val intent = Intent(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION).apply {
            putExtra(AudioEffect.EXTRA_AUDIO_SESSION, audioSessionId)
            putExtra(AudioEffect.EXTRA_PACKAGE_NAME, packageName)
            putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC)
        }
        sendBroadcast(intent)
        android.util.Log.d("RadioService", "Broadcast audio session open: $audioSessionId")
    }

    /**
     * Broadcast audio session close to notify equalizer apps to detach.
     */
    private fun broadcastAudioSessionClose(audioSessionId: Int) {
        if (audioSessionId == 0) return

        val intent = Intent(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION).apply {
            putExtra(AudioEffect.EXTRA_AUDIO_SESSION, audioSessionId)
            putExtra(AudioEffect.EXTRA_PACKAGE_NAME, packageName)
        }
        sendBroadcast(intent)
        android.util.Log.d("RadioService", "Broadcast audio session close: $audioSessionId")
    }

    /**
     * Called when the user swipes the app away from recent apps.
     * Stop playback and clean up resources.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        android.util.Log.d("RadioService", "App task removed, stopping playback")
        cancelPendingPlay()
        stopRecording()
        cancelSleepTimer()
        updatePlaybackState(PlaybackStateCompat.STATE_STOPPED)
        deactivateMediaSession()
        stopStream()
        stopForeground(true)
        stopSelf()
    }

    override fun onDestroy() {
        super.onDestroy()
        cancelPendingPlay()
        // Unregister audio becoming noisy receiver
        if (becomingNoisyReceiverRegistered) {
            unregisterReceiver(becomingNoisyReceiver)
            becomingNoisyReceiverRegistered = false
        }
        unregisterNetworkCallback()
        stopRecording()
        cancelSleepTimer()
        equalizerManager?.release()
        equalizerManager = null
        stopStream()
        cancelSessionDeactivation()
        mediaSession?.apply {
            isActive = false
            release()
        }
        mediaSession = null
        // Cancel service-scoped coroutines to prevent leaks
        serviceScope.cancel()
    }
}
