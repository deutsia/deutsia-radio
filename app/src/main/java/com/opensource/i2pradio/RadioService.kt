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
import android.content.res.Configuration
import android.graphics.Bitmap
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.audiofx.AudioEffect
import android.net.ConnectivityManager
import android.net.Network
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.annotation.VisibleForTesting
import androidx.core.app.NotificationCompat
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import androidx.media.app.NotificationCompat as MediaNotificationCompat
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Metadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import com.opensource.i2pradio.alarm.AlarmService
import com.opensource.i2pradio.audio.EqualizerManager
import com.opensource.i2pradio.audio.FocusAction
import com.opensource.i2pradio.audio.FocusEvent
import com.opensource.i2pradio.audio.FocusResult
import com.opensource.i2pradio.audio.FocusState
import com.opensource.i2pradio.audio.ResumeWay
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.data.RadioRepository
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.i2p.I2PManager
import com.opensource.i2pradio.net.BlockReason
import com.opensource.i2pradio.net.LogoOwner
import com.opensource.i2pradio.net.OpenCalls
import com.opensource.i2pradio.net.ProxySettings
import com.opensource.i2pradio.net.StationRoute
import com.opensource.i2pradio.net.StreamHttpClient
import com.opensource.i2pradio.net.StreamRoute
import com.opensource.i2pradio.net.StreamRouteInputs
import com.opensource.i2pradio.net.StreamRouter
import com.opensource.i2pradio.playback.ArtworkSlot
import com.opensource.i2pradio.playback.HttpFailure
import com.opensource.i2pradio.playback.LockScreenNames
import com.opensource.i2pradio.playback.NoThirdPartyApps
import com.opensource.i2pradio.playback.PhoneLock
import com.opensource.i2pradio.playback.ReconnectLocks
import com.opensource.i2pradio.playback.ReconnectPolicy
import com.opensource.i2pradio.playback.SongTitle
import com.opensource.i2pradio.playback.StationPictures
import com.opensource.i2pradio.playback.TrackPictures
import com.opensource.i2pradio.playback.isFlvCodec
import com.opensource.i2pradio.playback.streamSource
import com.opensource.i2pradio.recording.RecordingEngine
import com.opensource.i2pradio.recording.RecordingError
import com.opensource.i2pradio.recording.RecordingResult
import com.opensource.i2pradio.recording.RecordingSession
import com.opensource.i2pradio.recording.RecordingSource
import com.opensource.i2pradio.recording.SavedRecording
import com.opensource.i2pradio.recording.isDashStream
import com.opensource.i2pradio.recording.isHlsStream
import com.opensource.i2pradio.recording.streamKind
import com.opensource.i2pradio.tor.TorManager
import com.opensource.i2pradio.tor.TorService
import com.opensource.i2pradio.ui.LocaleHelper
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.connection.Connections
import com.opensource.i2pradio.ui.library.LibraryChoice
import com.opensource.i2pradio.ui.parts.text
import com.opensource.i2pradio.ui.state.MediaButton
import com.opensource.i2pradio.ui.state.PlaybackUiState
import com.opensource.i2pradio.ui.state.RecordingEnd
import com.opensource.i2pradio.ui.state.RouteUiState
import com.opensource.i2pradio.ui.state.ServiceReading
import com.opensource.i2pradio.ui.state.TorWish
import com.opensource.i2pradio.ui.state.mediaWords
import com.opensource.i2pradio.ui.state.torWish
import com.opensource.i2pradio.util.BandwidthTrackingInterceptor
import com.opensource.i2pradio.util.FirstLogos
import com.opensource.i2pradio.util.PlaylistResolver
import com.opensource.i2pradio.util.QueueNavigator
import com.opensource.i2pradio.util.SecureImageLoader
import com.opensource.i2pradio.util.SleepTimerUtils
import com.opensource.i2pradio.util.StreamResolver
import com.opensource.i2pradio.util.StreamUserAgent
import com.opensource.i2pradio.util.appScope
import com.opensource.i2pradio.utils.HiddenSettings
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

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
    // Only what the catalog said. currentHlsHint also knows what the playlist led to.
    private var stationHlsHint: Boolean = false
    private var currentCodecHint: String = ""
    private val handler = Handler(Looper.getMainLooper())
    private var reconnectAttempts = 0
    // Monotonic timestamp (elapsedRealtime) marking when the current reconnect cycle
    // started. 0 means we're not currently recovering from an error, which also gates
    // the network-available callback so it never resurrects a deliberately stopped stream.
    private var reconnectCycleStartMs = 0L
    private val isReconnecting: Boolean get() = reconnectCycleStartMs != 0L
    private val reconnectLocks by lazy { ReconnectLocks(this) }
    // The player has its own, but a recording goes on when it falls silent.
    private val recordingLocks by lazy { ReconnectLocks(this) }
    // Attempts in a row that the server refused, see HttpFailure.
    private var refusalsInARow = 0
    // The user was told that the proxy app is missing. Once is enough per cycle.
    private var proxyWarningShown = false
    // When a stream was given up without any network, which may then bring it back.
    private var gaveUpOfflineAtMs = 0L
    private var gaveUp: LateStart? = null

    // The chosen station has already played, so a silent connection means it was lost.
    private var hasPlayed = false
    private var stallRunnable: Runnable? = null
    private var stallTimeoutProxied = false
    private var connectTimeoutSeconds = 0L
    private var connectedAtMs = 0L

    // Null while the phone is offline. Changed only on the main thread.
    private var defaultNetwork: Network? = null
    private var networkChangedAtMs = 0L
    private var connectivityManager: ConnectivityManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var networkCallbackRegistered = false

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    @Volatile private var currentOkHttpClient: OkHttpClient? = null
    private val openCalls = OpenCalls()
    private val okHttpClientLock = Any()

    private val isStartingNewStream = AtomicBoolean(false)

    // The newest play request. Raised by everything that makes an older one
    // unwanted: play, stop, pause, losing audio focus for good, shutdown.
    private val playRequests = RequestGuard()
    private var playJob: Job? = null
    /** Asks for the playlist of a station. Over Tor it may wait for a minute. */
    @Volatile private var playlistCall: okhttp3.Call? = null
    private var lastStartId = 0
    // Nothing was started since the service was created or last stopped.
    private var isStopped = true

    /** A station was chosen and its playlist is still being looked up. */
    val resolutionInFlight: Boolean get() = playRequests.inFlight

    private fun cancelPendingPlay() {
        playRequests.cancel()
        playJob?.cancel()
        playJob = null
        playlistCall?.cancel()
        playlistCall = null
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
                if (onFocusEvent(FocusEvent.Gained) == FocusAction.RESUME) {
                    // An alarm that began during a call gets the sound only after us.
                    if (AlarmService.state.value?.isRinging == true) silence() else resumePlayback(byUser = false)
                }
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
                        wasDuckedByFocusLoss = true
                        applyVolume()
                    }
                }
            }
        }
    }

    private fun endDucking() {
        wasDuckedByFocusLoss = false
        applyVolume()
    }

    // Kept here, because every new connection has a new player.
    private var volume = 1f
    private var muted = false

    private fun applyVolume() {
        player?.volume = when {
            muted -> 0f
            // Quieter for the other sound, but never louder than the user wants it.
            wasDuckedByFocusLoss -> minOf(volume, 0.2f)
            else -> volume
        }
    }

// Broadcast receiver to pause playback when audio output device disconnects (e.g., Bluetooth)
private val becomingNoisyReceiver = object : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
            android.util.Log.d("RadioService", "Audio becoming noisy - pausing playback")
            // Also before the sound starts or comes back: it must not come out of the speaker.
            if (isTryingToPlay() || focusState.resumeOnGain || gaveUpOfflineAtMs != 0L) pausePlayback()
        }
    }
}
    private var becomingNoisyReceiverRegistered = false

    /** Android may not send the broadcast above while nothing sounds, as between two tries to connect. */
    private val outputsCallback = object : AudioDeviceCallback() {
        // Comes at once with those that are there.
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>?) {
            if (!outputCheckWaits) noteOutputs()
        }

        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>?) {
            if (outputCheckWaits) return
            val gone = outputs?.headphonesGone() == true
            if (!gone || player?.isPlaying == true || !isTryingToPlay() && gaveUpOfflineAtMs == 0L) return noteOutputs()
            // From one Bluetooth device to another, the old one goes before the new one comes.
            outputCheckWaits = true
            handler.postDelayed(outputCheck, OUTPUT_CHANGE_MS)
        }
    }
    private var outputs: LateStart? = null
    private var outputCheckWaits = false
    private val outputCheck = Runnable {
        val gone = outputs?.headphonesGone() == true
        noteOutputs()
        if (gone && (isTryingToPlay() || gaveUpOfflineAtMs != 0L)) pausePlayback()
    }

    /** Also when the user presses play, who then wants the sound where it is now. */
    private fun noteOutputs() {
        handler.removeCallbacks(outputCheck)
        outputCheckWaits = false
        outputs = LateStart(this)
    }

    private var mediaSession: MediaSessionCompat? = null
    private var currentCoverArtUri: String? = null

    /** What the media session and the notification show. The media controls of the system read both. */
    private data class Shown(
        val title: String, val detail: String, val station: String, val picture: Bitmap?, val buttons: List<MediaButton>,
        /** Wall clock, 0 while nothing is recorded. */
        val recordingSince: Long
    )
    private var shown: Shown? = null
    private val refresh = Runnable { if (isForeground && currentStreamUrl != null) publish() }
    /** Android drops updates that come too fast, and the last one may be among them. */
    private val postAgain = Runnable { if (isForeground) shown?.let(::post) }
    private var isForeground = false
    private var texts: Context? = null
    private var plate: Pair<Any, Bitmap>? = null
    private val nameless by lazy { StationPictures.nameless(this) }
    private val phoneLock = PhoneLock(this) { checkNames() }
    private var hidesNames = true
    /** Also while the phone is unlocked. */
    private var neverShowsNames = true
    /** Whether the station has a heart. Null if that is not known, and for one that is not in the library. */
    private var liked: Boolean? = null
    /** The address of the station that the user started Tor for, from the notification. */
    private var waitingForTor: String? = null
    private var torWasStarting = false
    private var torStart: LateStart? = null
    /** The heart was touched while the library was locked: which station, and whether it is liked then. */
    private var likeAfterLogin: Pair<Long, Boolean>? = null
    private val torListener: (TorManager.TorState) -> Unit = { changed() }
    private val likeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) = lookUpLike()
    }
    private val artworkSlot = ArtworkSlot<Artwork, Bitmap>()
    private data class Artwork(val uri: String, val owner: LogoOwner)
    private var artworkJob: Job? = null
    // The picture of the song. It takes the place of the logo while there is one.
    private val trackPictures = TrackPictures(this, serviceScope) { changed() }

    private val sessionDeactivateHandler = Handler(Looper.getMainLooper())
    private var sessionDeactivateRunnable: Runnable? = null

    // What the media session shows, and with it the play or pause button.
    private var publishedState = PlaybackStateCompat.STATE_NONE
    // Only for read(): what the last play request asked for, without its login, and what went
    // wrong since. currentStationId is already the next station while a skip is on its way.
    private var requestedStation: RadioStation? = null
    private var failure: ServiceReading.Failure? = null
    private var lastRecording: RecordingEnd? = null

    private var currentStationName: String = "Unknown Station"
    // Id of the station currently playing, used to find its neighbours in the
    // queue for skip next/previous. -1 when the station isn't
    // from the library (e.g. played from Browse without being saved), which
    // disables skipping.
    @Volatile private var currentStationId: Long = -1L
    private val queue = QueueNavigator()
    private var queueJob: Job? = null
    private var likeJob: Job? = null

    // The recording the user can stop. An earlier one may still be finishing its
    // file. Changed only on the main thread.
    private var recording: RecordingSession? = null
    private val isRecording: Boolean get() = recording != null
    private val recordingEngine by lazy { RecordingEngine(this) }

    // From the station and not from the player, which is gone during an interruption.
    private val isLiveStream: Boolean
        get() = currentStreamUrl?.let { !isHlsStream(it) && !currentHlsHint && !isDashStream(it) } ?: false
    // How the player connects. Its buffer must not be used on another route.
    private var playerRoute: StreamRoute? = null

    private var sleepTimerRunnable: Runnable? = null
    private var sleepTimerEndTime: Long = 0L
    // The same by the clock that also runs in deep sleep and that nobody can set.
    private var sleepTimerEndElapsed = 0L

    private var reconnectRunnable: Runnable? = null

    private var currentMetadata: String? = null
    private var currentArtist: String? = null
    private var currentTitle: String? = null
    private var currentBitrate: Int = 0
    private var currentCodec: String? = null

    private var playbackStartTimeMillis: Long = 0L
    /** How the last station ended, until another one is chosen. */
    private var stopped: ServiceReading.Stopped? = null
    /** What the requests of one player show. Written by the threads that send them. */
    private class Requests {
        /** Null before the first one. */
        @Volatile var encrypted: Boolean? = null
        @Volatile var proxyRefused = false
        /** Nothing answered there when the playlist was asked for, before there was a player. */
        var i2pMissing = false
    }

    private var requests = Requests()
    private var playbackTimeUpdateRunnable: Runnable? = null
    private val playbackTimeUpdateInterval = 1000L // Update every second

    private var equalizerManager: EqualizerManager? = null

    companion object {
        // Shorter in a test
        @VisibleForTesting internal var SESSION_DEACTIVATE_DELAY = 5 * 60 * 1000L // 5 minutes

        const val ACTION_PLAY = "com.opensource.i2pradio.PLAY"
        const val ACTION_LIKE = "com.opensource.i2pradio.LIKE"
        const val ACTION_UNLIKE = "com.opensource.i2pradio.UNLIKE"
        const val ACTION_START_TOR = "com.opensource.i2pradio.START_TOR"
        private val STANDARD_BUTTONS = setOf(MediaButton.PREVIOUS, MediaButton.STOP, MediaButton.PLAY, MediaButton.NEXT)
        const val ACTION_PAUSE = "com.opensource.i2pradio.PAUSE"
        // Continue with the station the service already has.
        const val ACTION_RESUME = "com.opensource.i2pradio.RESUME"
        const val ACTION_STOP = "com.opensource.i2pradio.STOP"
        const val ACTION_SKIP_TO_NEXT = "com.opensource.i2pradio.SKIP_TO_NEXT"
        const val ACTION_SKIP_TO_PREVIOUS = "com.opensource.i2pradio.SKIP_TO_PREVIOUS"
        const val ACTION_START_RECORDING = "com.opensource.i2pradio.START_RECORDING"
        const val ACTION_STOP_RECORDING = "com.opensource.i2pradio.STOP_RECORDING"
        const val ACTION_SWITCH_RECORDING_STREAM = "com.opensource.i2pradio.SWITCH_RECORDING_STREAM"
        // Only so that a lost end does not keep the phone awake for ever.
        private const val MAX_RECORDING_MILLIS = 24 * 60 * 60_000L
        private const val OUTPUT_CHANGE_MS = 1_500L
        private const val POST_AGAIN_MS = 1_000L
        const val ACTION_STATION_EDITED = "com.opensource.i2pradio.STATION_EDITED"
        const val ACTION_STATION_SAVED = "com.opensource.i2pradio.STATION_SAVED"
        const val ACTION_SET_SLEEP_TIMER = "com.opensource.i2pradio.SET_SLEEP_TIMER"
        const val ACTION_CANCEL_SLEEP_TIMER = "com.opensource.i2pradio.CANCEL_SLEEP_TIMER"
        const val CHANNEL_ID = "DeutsiaRadioChannel"
        const val NOTIFICATION_ID = 1

        const val BROADCAST_METADATA_CHANGED = "com.opensource.i2pradio.METADATA_CHANGED"
        const val BROADCAST_STREAM_INFO_CHANGED = "com.opensource.i2pradio.STREAM_INFO_CHANGED"
        const val BROADCAST_PLAYBACK_STATE_CHANGED = "com.opensource.i2pradio.PLAYBACK_STATE_CHANGED"
        const val BROADCAST_CURRENT_STATION_CHANGED = "com.opensource.i2pradio.CURRENT_STATION_CHANGED"
        // It started, lost its stream, found it again or switched to another station.
        const val BROADCAST_RECORDING_PROGRESS = "com.opensource.i2pradio.RECORDING_PROGRESS"
        const val BROADCAST_RECORDING_ERROR = "com.opensource.i2pradio.RECORDING_ERROR"
        const val BROADCAST_RECORDING_COMPLETE = "com.opensource.i2pradio.RECORDING_COMPLETE"
        const val EXTRA_METADATA = "metadata"
        const val EXTRA_ARTIST = "artist"
        const val EXTRA_TITLE = "title"
        const val EXTRA_BITRATE = "bitrate"
        const val EXTRA_CODEC = "codec"
        const val EXTRA_IS_BUFFERING = "is_buffering"
        const val EXTRA_IS_PLAYING = "is_playing"
        const val EXTRA_ERROR_MESSAGE = "error_message"
        const val EXTRA_FILE_PATH = "file_path"
        const val EXTRA_FILE_SIZE = "file_size"
        const val EXTRA_FILE_COUNT = "file_count"
        const val EXTRA_RECORDING_ID = "recording_id"
        const val EXTRA_RUNNING_RECORDING_ID = "running_recording_id"
        const val EXTRA_RUNNING_RECORDING_SINCE = "running_recording_since"

        const val BROADCAST_COVER_ART_CHANGED = "com.opensource.i2pradio.COVER_ART_CHANGED"
        const val EXTRA_COVER_ART_URI = "cover_art_uri"
        const val EXTRA_STATION_ID = "station_id"

        const val BROADCAST_PLAYBACK_TIME_UPDATE = "com.opensource.i2pradio.PLAYBACK_TIME_UPDATE"
        const val EXTRA_PLAYBACK_ELAPSED_MS = "playback_elapsed_ms"
        const val EXTRA_BUFFERED_POSITION_MS = "buffered_position_ms"
        const val EXTRA_CURRENT_POSITION_MS = "current_position_ms"

        /** The volume, or whether the stream is encrypted. */
        const val BROADCAST_DETAILS_CHANGED = "com.opensource.i2pradio.DETAILS_CHANGED"

        const val BROADCAST_SLEEP_TIMER_STATE_CHANGED = "com.opensource.i2pradio.SLEEP_TIMER_STATE_CHANGED"
        const val EXTRA_SLEEP_TIMER_REMAINING_MS = "sleep_timer_remaining_ms"
        const val EXTRA_SLEEP_TIMER_MINUTES = "sleep_timer_minutes"
        /** The minutes are added to a timer that runs. */
        const val EXTRA_SLEEP_TIMER_LONGER = "sleep_timer_longer"

        const val BROADCAST_STREAM_ERROR = "com.opensource.i2pradio.STREAM_ERROR"
        const val EXTRA_STREAM_ERROR_TYPE = "stream_error_type"
        const val ERROR_TYPE_TOR_NOT_CONNECTED = "tor_not_connected"
        const val ERROR_TYPE_I2P_NOT_CONNECTED = "i2p_not_connected"
        const val ERROR_TYPE_CUSTOM_PROXY_NOT_CONFIGURED = "custom_proxy_not_configured"
        const val ERROR_TYPE_STATION_PROXY_INVALID = "station_proxy_invalid"
        const val ERROR_TYPE_NEEDS_I2P = "needs_i2p"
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
        const val ERROR_TYPE_NO_THIRD_PARTY_APPS = "no_third_party_apps"
    }

    inner class RadioBinder : Binder() {
        fun getService(): RadioService = this@RadioService
    }

    override fun onCreate() {
        super.onCreate()
        I2PRadioApplication.startUp(this)
        createNotificationChannel()
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        equalizerManager = EqualizerManager(this)
        initializeMediaSession()
        trackPictures.start()
        phoneLock.start()
        TorManager.addStateListener(torListener, notifyImmediately = false)
        LocalBroadcastManager.getInstance(this)
            .registerReceiver(likeReceiver, IntentFilter(MainActivity.BROADCAST_LIKE_STATE_CHANGED))
        serviceScope.launch {
            PreferencesHelper.changes(this@RadioService).collect {
                texts = null
                checkNames()
            }
        }
        serviceScope.launch {
            // Also after a login.
            RadioDatabase.changes.collect {
                likeAfterLogin?.let { (id, wanted) ->
                    likeAfterLogin = null
                    like(id, wanted)
                }
                followLibrary()
                lookUpLike()
            }
        }

        // Initialize I2P proxy availability monitoring (background health checks)
        I2PManager.initialize()

        // Register receiver to pause playback when audio output device disconnects
        val becomingNoisyFilter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        registerReceiver(becomingNoisyReceiver, becomingNoisyFilter)
        becomingNoisyReceiverRegistered = true
        audioManager.registerAudioDeviceCallback(outputsCallback, handler)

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

            override fun onCustomAction(action: String?, extras: Bundle?) {
                when (action) {
                    ACTION_LIKE -> like(currentStationId, true)
                    ACTION_UNLIKE -> like(currentStationId, false)
                    ACTION_STOP_RECORDING -> stopRecording()
                    ACTION_START_TOR -> startTor()
                    ACTION_STOP -> stopPlaybackAndSelf()
                }
            }
        })
    }
}
    private fun updatePlaybackState(state: Int) {
        publishedState = state
        if (state == PlaybackStateCompat.STATE_PLAYING || state == PlaybackStateCompat.STATE_STOPPED) failure = null
        sendPlaybackState()
    }

    private fun sendPlaybackState() {
        // While Tor is missing, playing would only be refused again, also from a headset.
        val buttons = shown?.buttons
        val plays = buttons == null || MediaButton.PLAY in buttons || MediaButton.STOP in buttons
        val skips = if (buttons == null) canSkip() else MediaButton.NEXT in buttons
        var actions = PlaybackStateCompat.ACTION_STOP
        if (plays) {
            actions = actions or PlaybackStateCompat.ACTION_PLAY or
                PlaybackStateCompat.ACTION_PAUSE or
                PlaybackStateCompat.ACTION_PLAY_PAUSE
        }
        if (skips) {
            actions = actions or
                PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
                PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS
        }
        val playbackStateBuilder = PlaybackStateCompat.Builder()
            .setActions(actions)
            .setState(publishedState, PlaybackStateCompat.PLAYBACK_POSITION_UNKNOWN, 1.0f)
        // Since Android 13 the system draws the buttons from this and not from the notification.
        // The others it makes from the actions above, with a pause sign for the one that stops.
        shown?.buttons?.forEach { button ->
            val face = face(button)
            if (button !in STANDARD_BUTTONS) playbackStateBuilder.addCustomAction(face.action, words().getString(face.label), face.icon)
        }

        mediaSession?.setPlaybackState(playbackStateBuilder.build())
    }

    /** Say what is shown anew, once everything that belongs to the change is done. */
    private fun changed() {
        handler.removeCallbacks(refresh)
        handler.post(refresh)
    }

    /** Also at every lock, because encryption can have been switched on in the meantime. */
    private fun checkNames() {
        changed()
        serviceScope.launch {
            hidesNames = withContext(Dispatchers.IO) { LockScreenNames.areHidden(this@RadioService) }
            neverShowsNames = withContext(Dispatchers.IO) { LockScreenNames.areNeverShown(this@RadioService) }
            changed()
        }
    }

    /** In the language that was chosen in the app. */
    private fun words(): Context = texts ?: LocaleHelper.applyLanguage(applicationContext).also { texts = it }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        texts = null
        changed()
    }

    /**
     * Bring the media session and the notification up to date with the station, song, state and
     * picture. The words never wait for the picture. True if that changed anything.
     */
    private fun publish(): Boolean {
        loadArtwork()
        val playback = PlaybackUiState().after(read(), null)
        val inputs = StreamRouteInputs.read(this, withLogin = false)
        val route = RouteUiState(inputs, TorManager.state, playback.routeNow(TorManager.connectedSince, inputs::decide))
        playWhenTorRuns(playback, route)
        val said = mediaWords(playback, route, canSkip(), liked, hidden = neverShowsNames || phoneLock.isLocked && hidesNames, isEncrypted = neverShowsNames)
        val texts = words()
        val next = Shown(
            title = said?.title?.text(texts) ?: texts.getString(R.string.app_name),
            detail = said?.detail?.text(texts).orEmpty(),
            station = if (said == null || said.hidden) "" else currentStationName,
            // Not only while it is locked: Android 14 brings the words of a dark screen up to date, but
            // shows the picture of before for a moment when it wakes.
            picture = if (said == null || hidesNames) nameless
                else TrackPictures.current.value?.bitmap ?: artworkSlot.artwork ?: plateOf(playback.station),
            buttons = said?.buttons ?: listOf(MediaButton.CLOSE),
            // Not to the millisecond, or it would be another time at every look.
            recordingSince = said?.recording?.let { now -> System.currentTimeMillis().let { it - now.lengthAt(it) } / 1000 * 1000 } ?: 0
        )
        val before = shown
        if (next.copy(recordingSince = 0) == before?.copy(recordingSince = 0) &&
            abs(next.recordingSince - before.recordingSince) <= 1000
        ) return false
        shown = next
        val metadata = MediaMetadataCompat.Builder()
            .putString(MediaMetadataCompat.METADATA_KEY_TITLE, next.title)
            .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_TITLE, next.title)
            // The only second line that the media controls show.
            .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, next.detail)
            .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_SUBTITLE, next.detail)
            .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, next.station)
        // Only ever the image and never its address, which the system would load
        // itself: past Tor and every proxy.
        next.picture?.let {
            metadata.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, it)
            metadata.putBitmap(MediaMetadataCompat.METADATA_KEY_DISPLAY_ICON, it)
        }
        mediaSession?.setMetadata(metadata.build())
        sendPlaybackState()
        // The media controls read the session again only when the notification is posted.
        if (isForeground) post(next)
        handler.removeCallbacks(postAgain)
        handler.postDelayed(postAgain, POST_AGAIN_MS)
        return true
    }

    private fun post(shown: Shown) = getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, createNotification(shown))

    /** Drawn anew only for another station or other colours. */
    private fun plateOf(station: RadioStation?): Bitmap? {
        if (station == null) return null
        val key = StationPictures.plateKey(this, station)
        plate?.let { (of, picture) -> if (of == key) return picture }
        return StationPictures.plate(this, station).also { plate = key to it }
    }

    /** The user started Tor from the notification to hear this station. The same rules as in the player. */
    private fun playWhenTorRuns(playback: PlaybackUiState, route: RouteUiState) {
        val wanted = waitingForTor ?: return
        if (route.tor == TorManager.TorState.STARTING) torWasStarting = true
        when (torWish(wanted, torWasStarting, playback, route)) {
            TorWish.WAITS -> Unit
            TorWish.PLAYS -> {
                waitingForTor = null
                val isUnwanted = torStart?.run { otherMusicBegan() || headphonesGone() } == true
                if (!isUnwanted) handler.post { resumePlayback(byUser = false) }
            }
            TorWish.ENDS -> waitingForTor = null
        }
    }

    private fun startTor() {
        if (currentStreamUrl == null) return
        correctSleepTimer()
        waitingForTor = currentStationUrl
        torStart = LateStart(this)
        torWasStarting = false
        Connections.chooseTor(this, on = true)
        // The stream found nobody at the port, which TorManager may not have noticed yet.
        if (TorManager.isConnected()) TorManager.stop()
        // InviZible's own screen cannot come up from here. The app opens it if Tor does not start.
        TorService.start(this)
        changed()
    }

    /** Whether the station is liked is only known while the library is open. */
    private fun lookUpLike() {
        val id = currentStationId
        likeJob?.cancel()
        if (id <= 0) return
        likeJob = serviceScope.launch {
            val now = fromLibrary { it.getStationById(id)?.isLiked }
            if (currentStationId != id) return@launch
            liked = now
            changed()
        }
    }

    private fun like(id: Long, wanted: Boolean) {
        if (id <= 0) return
        serviceScope.launch {
            val done = fromLibrary {
                it.setLiked(id, wanted)
                it.getStationById(id)
            }
            if (done == null) {
                if (RadioDatabase.isLocked(this@RadioService)) likeAfterLogin = id to wanted
                return@launch lookUpLike()
            }
            // The app starts with this copy, and may not be open to change it.
            PreferencesHelper.getCurrentStation(this@RadioService)?.takeIf { it.id == id }?.let {
                PreferencesHelper.saveCurrentStation(this@RadioService, it.copy(isLiked = done.isLiked))
            }
            // Screens that are open show it too. This also comes back here.
            LocalBroadcastManager.getInstance(this@RadioService).sendBroadcast(
                Intent(MainActivity.BROADCAST_LIKE_STATE_CHANGED).putExtra(MainActivity.EXTRA_IS_LIKED, done.isLiked)
                    .putExtra(MainActivity.EXTRA_STATION_ID, done.id)
                    .putExtra(MainActivity.EXTRA_RADIO_BROWSER_UUID, done.radioBrowserUuid)
            )
        }
    }

    private fun loadArtwork() {
        val uri = currentCoverArtUri?.takeUnless {
            it.isEmpty() || SecureImageLoader.mayNotAsk(this, it)
        }
        // The playlist of a Tor or I2P station can lead to an ordinary address.
        val isHiddenStation = StreamRouter.isHiddenServiceStation(currentProxyType, currentStationUrl) ||
            StreamRouter.isHiddenServiceStation(currentProxyType, currentStreamUrl.orEmpty())
        val artwork = uri?.let {
            Artwork(it, LogoOwner(isHiddenStation, currentStationProxy().takeIf { currentProxyType == ProxyType.CUSTOM }))
        }
        val loadId = artworkSlot.request(artwork)
        // Only a load that is wanted may go on.
        if (artwork == null || loadId != null) artworkJob?.cancel()
        if (artwork == null || loadId == null) return
        artworkJob = serviceScope.launch {
            val bitmap = withContext(Dispatchers.IO) { StationPictures.logo(this@RadioService, artwork.uri, artwork.owner) }
            if (artworkSlot.finish(loadId, bitmap)) changed()
        }
    }

    private fun dropArtwork() {
        artworkJob?.cancel()
        artworkJob = null
        artworkSlot.clear()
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
                // Keeps the position, so that play goes on there. A live one would ask its server for more all the time.
                player?.isCurrentMediaItemLive == false -> deactivateMediaSession()
                isRecording -> {
                    if (player != null) releasePlayer()
                    scheduleSessionDeactivation()
                }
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
    private fun stopPlaybackAndSelf(byTimer: Boolean = false) {
        // A second stop has nothing to tell.
        if (currentStreamUrl != null) stopped = ServiceReading.Stopped(
            if (playbackStartTimeMillis > 0) System.currentTimeMillis() - playbackStartTimeMillis else 0, byTimer
        )
        isStopped = true
        stopRecording()
        dropPlayback()
        deactivateMediaSession()
        isForeground = false
        stopForeground(true)
        // With the id, a play request that is already on its way keeps the service.
        stopSelf(lastStartId)
    }

    /** End playback and forget its stream, but leave a recording and the service alone. */
    private fun dropPlayback() {
        waitingForTor = null
        cancelSessionDeactivation()
        cancelPendingPlay()
        currentStreamUrl = null
        endReconnectCycle()
        updatePlaybackState(PlaybackStateCompat.STATE_STOPPED)
        broadcastPlaybackStateChanged(isBuffering = false, isPlaying = false)
        stopStream()
        dropArtwork()
        releaseProxy()
    }

    /** Once nothing connects any more. What is only paused or interrupted still may. */
    private fun releaseProxy() {
        if (currentStreamUrl == null && !isRecording) HiddenSettings.release(this)
    }

    /**
     * The library was locked. What played last must not stay in the memory then.
     * @return false if something still plays, is paused or is recorded
     */
    fun forgetStopped(): Boolean {
        if (currentStreamUrl != null || isRecording) return false
        currentStationUrl = ""
        currentStationName = "Unknown Station"
        currentStationId = -1L
        currentCoverArtUri = null
        currentProxyHost = null
        currentProxyUsername = ""
        currentProxyPassword = ""
        currentMetadata = null
        currentArtist = null
        currentTitle = null
        requestedStation = null
        lastRecording = null
        failure = null
        stopped = null
        broadcastPlaybackStateChanged(isBuffering = false, isPlaying = false)
        return true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    lastStartId = startId
    when (intent?.action) {
        ACTION_PLAY -> {
            noteOutputs()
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
        ACTION_LIKE, ACTION_UNLIKE -> {
            like(intent.getLongExtra(EXTRA_STATION_ID, -1L), wanted = intent.action == ACTION_LIKE)
        }
        ACTION_START_TOR -> {
            startTor()
        }
        ACTION_START_RECORDING -> {
            startRecording(intent)
        }
        ACTION_STOP_RECORDING -> {
            stopRecording()
        }
        ACTION_SWITCH_RECORDING_STREAM -> {
            switchRecordingTo(intent)
        }
        ACTION_STATION_EDITED, ACTION_STATION_SAVED -> {
            learnId(intent)
            onStationEdited(intent)
        }
        ACTION_SET_SLEEP_TIMER -> {
            val minutes = intent.getIntExtra(EXTRA_SLEEP_TIMER_MINUTES, 0)
            setSleepTimer(minutes, intent.getBooleanExtra(EXTRA_SLEEP_TIMER_LONGER, false))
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

        // What plays keeps its proxy when the library is locked
        HiddenSettings.hold(this)
        cancelPendingPlay()
        correctSleepTimer()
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
        stationHlsHint = hlsHint
        currentCodecHint = codecHint
        currentStationName = stationName
        currentCoverArtUri = coverArtUri
        FirstLogos.played(this, coverArtUri)
        currentStationId = intent.getLongExtra(EXTRA_STATION_ID, -1L)
        requestedStation = RadioStation(
            id = currentStationId.coerceAtLeast(0), name = stationName, streamUrl = streamUrl,
            proxyHost = stationProxy.host, proxyPort = stationProxy.port, useProxy = stationProxy.host.isNotEmpty(),
            proxyType = proxyType.name, coverArtUri = coverArtUri,
            radioBrowserUuid = intent.getStringExtra(PlayIntentFactory.RADIO_BROWSER_UUID)
        )
        waitingForTor = null
        liked = null
        lookUpLike()
        failure = null
        stopped = null
        rememberQueue()
        hasPlayed = false
        endReconnectCycle()
        onFocusEvent(FocusEvent.StationChosen)

        updatePlaybackState(PlaybackStateCompat.STATE_BUFFERING)
        // The old station must not go on under the new name while the new one
        // is looked up, nor let its errors and pending retries start anything.
        // Focus is kept, so that no other app starts to play in between.
        // Also puts the new station into the media session, which the system reads
        // when the notification is posted.
        releasePlayer()
        showNotification()
        broadcastPlaybackStateChanged(isBuffering = true, isPlaying = false)
        activateMediaSession()

        // Reject FLV streams up front - ExoPlayer can't decode them and
        // users will otherwise hit a confusing playback error.
        if (isFlvCodec(codecHint)) {
            rejectUnsupportedCodec("FLV")
            return
        }

        startPlayAfterResolve(streamUrl, proxyType, stationProxy, hlsHint, codecHint)
    }

    private fun switchRecordingTo(intent: Intent) {
        val session = recording ?: return
        val streamUrl = intent.getStringExtra(PlayIntentFactory.STREAM_URL) ?: return
        val (proxyType, proxy) = PlayIntentFactory.routeFrom(intent, streamUrl)
        val source = RecordingSource(
            stationId = intent.getLongExtra(EXTRA_STATION_ID, -1L),
            station = StationRoute(streamUrl, proxyType, proxy),
            hlsHint = intent.getBooleanExtra(PlayIntentFactory.HLS_HINT, false),
            codecHint = intent.getStringExtra(PlayIntentFactory.CODEC_HINT) ?: "",
            stationName = intent.getStringExtra(PlayIntentFactory.STATION_NAME) ?: "Unknown Station"
        )
        // After a skip both the service and an open screen ask for the same station.
        if (session.source.stationId == source.stationId && session.source.station.connectsLike(source.station)) return
        android.util.Log.d("RadioService", "Switching recording to another station")
        session.switchTo(source)
    }

    /** What plays without an id, because it came from a directory, or with one that is gone, may be in the library now. */
    private fun learnId(intent: Intent) {
        val id = intent.getLongExtra(EXTRA_STATION_ID, -1L)
        val url = intent.getStringExtra(PlayIntentFactory.STREAM_URL)
        if (id <= 0L || url == null) return
        val former = intent.getLongExtra(PlayIntentFactory.FORMER_ID, 0L)
        val formerUrl = intent.getStringExtra(PlayIntentFactory.FORMER_URL)
        fun isIt(ownId: Long, ownUrl: String) = ownUrl == url && (ownId <= 0L || ownId == former) || ownUrl == formerUrl && ownId <= 0L
        recording?.takeIf { isIt(it.source.stationId, it.source.station.url) }?.savedAs(id)
        if (currentStreamUrl != null && isIt(currentStationId, currentStationUrl)) {
            currentStationId = id
            requestedStation = requestedStation?.copy(id = id)
            rememberQueue()
            lookUpLike()
            // The screens too: nothing else may tell them.
            broadcastDetails()
        }
    }

    /**
     * A library station was edited, or one that was just saved had been there all along with
     * another proxy. The UI shows its new proxy from now on, so nothing may stay connected, or
     * reconnect, the way it was before.
     */
    private fun onStationEdited(intent: Intent) {
        val stationId = intent.getLongExtra(EXTRA_STATION_ID, -1L)
        val stationUrl = intent.getStringExtra(PlayIntentFactory.STREAM_URL) ?: return
        val (proxyType, stationProxy) = PlayIntentFactory.routeFrom(intent, stationUrl)
        val edited = StationRoute(stationUrl, proxyType, stationProxy)

        val recorded = recording?.source
        if (recorded != null && recorded.stationId == stationId && !recorded.station.connectsLike(edited)) {
            switchRecordingTo(intent)
        }
        if (currentStreamUrl == null || currentStationId != stationId) return
        if (currentStation().connectsLike(edited)) return showAs(intent)

        when {
            !focusState.resumeOnGain && isTryingToPlay() -> startPlaying(intent)
            // Paused or failed. The next press on play sends the new settings.
            isRecording -> dropPlayback()
            else -> stopPlaybackAndSelf()
        }
    }

    /** An import can change what plays or is recorded, and no screen tells about that. */
    private suspend fun followLibrary() {
        val playing = requestedStation?.takeIf { currentStreamUrl != null }
        val recorded = recording?.source
        if (playing == null && recorded == null) return
        val edits = fromLibrary { library ->
            listOfNotNull(
                playing?.let { library.findStation(it.id, it.streamUrl, it.radioBrowserUuid) },
                recorded?.let { source ->
                    val uuid = playing?.takeIf { it.streamUrl == source.station.url }?.radioBrowserUuid
                    library.findStation(source.stationId, source.station.url, uuid)
                }
            ).distinct().map { PlayIntentFactory.stationEdited(this, it) }
        }
        edits?.forEach {
            learnId(it)
            onStationEdited(it)
        }
    }

    /** Another name or logo for what plays. */
    private fun showAs(intent: Intent) {
        currentStationName = intent.getStringExtra(PlayIntentFactory.STATION_NAME) ?: return
        currentCoverArtUri = intent.getStringExtra(PlayIntentFactory.COVER_ART_URI)
        requestedStation = requestedStation?.copy(name = currentStationName, coverArtUri = currentCoverArtUri)
        changed()
    }

    /** [longer]: more time for the timer that runs, instead of a new one. */
    private fun setSleepTimer(minutes: Int, longer: Boolean) {
        val left = if (longer) getSleepTimerRemainingMillis() else 0L
        cancelSleepTimer(broadcastChange = false)
        val millis = (left + minutes * 60_000L).coerceAtMost(SleepTimerUtils.MAX_DURATION_MINUTES * 60_000L)
        // It ran out just before.
        if (minutes <= 0 || longer && left == 0L) {
            broadcastSleepTimerState()
            return
        }

        sleepTimerEndTime = System.currentTimeMillis() + millis
        sleepTimerEndElapsed = SystemClock.elapsedRealtime() + millis
        sleepTimerRunnable = Runnable {
            android.util.Log.d("RadioService", "Sleep timer triggered, stopping playback")
            sleepTimerRunnable = null
            sleepTimerEndTime = 0L
            broadcastSleepTimerState()
            stopPlaybackAndSelf(byTimer = true)
        }
        handler.postDelayed(sleepTimerRunnable!!, millis)
        android.util.Log.d("RadioService", "Sleep timer set for ${millis / 60_000} minutes")
        broadcastSleepTimerState()
    }

    /** While nothing plays the phone may sleep deeply, and the handler with it. */
    private fun correctSleepTimer() {
        val timer = sleepTimerRunnable ?: return
        val left = sleepTimerLeft()
        // It ended in the silence. What the user starts now is not meant.
        if (left <= 0) return cancelSleepTimer()
        handler.removeCallbacks(timer)
        handler.postDelayed(timer, left)
    }

    /** The timer ran out while the phone slept. Nothing may start by itself then. */
    private fun endedInSleep(): Boolean {
        val timer = sleepTimerRunnable?.takeIf { sleepTimerLeft() <= 0 } ?: return false
        handler.removeCallbacks(timer)
        timer.run()
        return true
    }

    private fun sleepTimerLeft() = sleepTimerEndElapsed - SystemClock.elapsedRealtime()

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

    private fun startRecording(intent: Intent) {
        val id = intent.getLongExtra(EXTRA_RECORDING_ID, 0L).takeIf { it > 0L } ?: RecordingSession.newId()
        val stationName = intent.getStringExtra(PlayIntentFactory.STATION_NAME) ?: "Unknown Station"
        fun refuse(messageId: Int) {
            val error = RecordingError(messageId)
            lastRecording = RecordingEnd(id, stationName, error = error)
            broadcastRecordingError(id, error)
        }
        if (isRecording) {
            refuse(R.string.recording_error_already_running)
            return
        }
        // A paused live stream is disconnected, and a recording ends when playback does.
        val streamUrl = currentStreamUrl?.takeUnless { isLiveStream && isPaused() } ?: run {
            refuse(R.string.recording_error_no_stream)
            return
        }
        val source = RecordingSource(
            stationId = currentStationId,
            station = currentStation(),
            hlsHint = currentHlsHint,
            codecHint = currentCodecHint,
            url = streamUrl,
            kind = if (currentUrlIsResolved) streamKind(streamUrl, currentHlsHint) else null,
            stationName = stationName
        )
        if (recordingEngine.decideRoute(source) is StreamRoute.Blocked) {
            refuse(R.string.recording_error_proxy_blocked)
            return
        }
        val session = RecordingSession(id, stationName, source) { handler.post { broadcastRecordingProgress() } }
        recording = session
        recordingLocks.hold(MAX_RECORDING_MILLIS)
        broadcastRecordingProgress()
        android.util.Log.d("RadioService", "Starting recording ${session.id}")

        recordingEngine.start(
            session,
            onFirstByte = { handler.post { if (recording === session) changed() } },
            onEnded = { result -> handler.post { onRecordingEnded(session, result) } }
        )
    }

    /** The recording has closed its files: the user stopped it or it ended by itself. */
    private fun onRecordingEnded(session: RecordingSession, result: RecordingResult) {
        android.util.Log.d("RadioService", "Recording ${session.id} ended with ${result.files.size} file(s)")
        if (recording === session) recording = null
        if (recording == null) recordingLocks.release()
        releaseProxy()
        lastRecording = RecordingEnd(
            session.id, session.source.stationName, session.recordedMillis(), result.files, result.error
        )
        result.error?.let { broadcastRecordingError(session.id, it) }
        if (result.files.isNotEmpty()) broadcastRecordingComplete(session.id, result.files)
        changed()
        // Playback was given up earlier and only the recording kept the service.
        if (!isRecording && currentStreamUrl == null && !isStopped) stopPlaybackAndSelf()
    }

    private fun broadcastRecordingError(recordingId: Long, error: RecordingError) {
        val message = if (error.detail == null) getString(error.messageId) else getString(error.messageId, error.detail)
        android.util.Log.e("RadioService", "Recording $recordingId: ${resources.getResourceEntryName(error.messageId)}")
        val intent = Intent(BROADCAST_RECORDING_ERROR).apply {
            putExtra(EXTRA_RECORDING_ID, recordingId)
            putExtra(EXTRA_ERROR_MESSAGE, message)
            // Lets a screen that did not know about the running recording show and stop it.
            recording?.let {
                putExtra(EXTRA_RUNNING_RECORDING_ID, it.id)
                putExtra(EXTRA_RUNNING_RECORDING_SINCE, it.startedAtMillis)
            }
        }
        LocalBroadcastManager.getInstance(this).sendBroadcast(intent)
    }

    private fun broadcastRecordingProgress() {
        changed()
        LocalBroadcastManager.getInstance(this).sendBroadcast(Intent(BROADCAST_RECORDING_PROGRESS))
    }

    private fun broadcastRecordingComplete(recordingId: Long, files: List<SavedRecording>) {
        val intent = Intent(BROADCAST_RECORDING_COMPLETE).apply {
            putExtra(EXTRA_RECORDING_ID, recordingId)
            putExtra(EXTRA_FILE_PATH, files.first().path)
            putExtra(EXTRA_FILE_COUNT, files.size)
            putExtra(EXTRA_FILE_SIZE, files.sumOf { it.bytes })
        }
        LocalBroadcastManager.getInstance(this).sendBroadcast(intent)
    }

    /** The proxy settings of the station that is playing. */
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
     * Tell the user when the server itself refused the stream, if that is worth
     * telling yet, see [HttpFailure].
     *
     * Walks the cause chain because ExoPlayer usually wraps the
     * InvalidResponseCodeException inside a higher-level PlaybackException.
     *
     * @param failedSegment the last error of a request for a piece of an HLS or DASH stream
     */
    private fun reportHttpError(error: PlaybackException, failedSegment: IOException?) {
        val refusal = generateSequence<Throwable>(error) { it.cause }
            .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
            .firstOrNull()
        if (refusal == null) {
            refusalsInARow = 0
            return
        }
        refusalsInARow++
        val isSegment = refusal === failedSegment
        val errorType = HttpFailure.errorType(
            refusal.responseCode, isSegment, refusalsInARow,
            retries = PreferencesHelper.isAutoReconnectEnabled(this)
        )
        android.util.Log.w(
            "RadioService",
            "HTTP ${refusal.responseCode} for a ${if (isSegment) "segment" else "stream or playlist"}, " +
                "$refusalsInARow in a row, showing: $errorType"
        )
        errorType?.let { broadcastStreamError(it) }
    }

    /**
     * Abort playback with a clear "unsupported codec" error. Used for FLV
     * and potentially future codecs we know we can't decode.
     */
    private fun rejectUnsupportedCodec(codecName: String) {
        android.util.Log.w("RadioService", "Rejecting stream with unsupported codec: $codecName")
        endReconnectCycle()
        isStartingNewStream.set(false)
        stopStream()
        updatePlaybackState(PlaybackStateCompat.STATE_ERROR)
        broadcastPlaybackStateChanged(isBuffering = false, isPlaying = false)
        broadcastStreamError(ERROR_TYPE_UNSUPPORTED_CODEC, codecName)
        showNotification()
    }

    /** Returns at once. [onRecordingEnded] follows when the files are finished. */
    private fun stopRecording() {
        recording?.stop() ?: return
        recording = null
        broadcastRecordingProgress()
    }

    /**
     * Resolve a playlist pointer (if any) on a worker thread and then call
     * [playStream] on the main thread with the final direct URL.
     *
     * URL resolution is kept strictly separate from format/codec detection.
     * If resolution fails we surface [HttpFailure.beforePlaying] rather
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
        val start = LateStart(this)
        playJob = serviceScope.launch(Dispatchers.IO) {
            var refusal: PlaylistResolver.Result.Failed? = null
            val resolution = StreamResolver.resolveBlocking(
                this@RadioService, streamUrl, proxyType, stationProxy, hlsHint, codecHint,
                track = {
                    if (isActive) playlistCall = it
                    // Also if it was cancelled just now.
                    if (!isActive) it.cancel()
                },
                onFailed = { refusal = it }
            ) { isActive }
            // Not wanted any more: no need to contact the Tor port either.
            if (!isActive) return@launch
            val missing = if (resolution != null) null
            else missingHelper(StreamRouteInputs.decide(this@RadioService, proxyType, stationProxy, streamUrl))
            handler.post {
                // The user stopped or chose another station meanwhile. Checked before
                // anything is written: the fields belong to that station now.
                if (!playRequests.finish(requestId)) {
                    android.util.Log.d("RadioService", "Dropping the result of a superseded play request")
                    return@post
                }
                if (resolution == null) {
                    android.util.Log.e("RadioService", "Playlist pointer resolution failed (missing: $missing)")
                    if (isReconnecting) {
                        // Tor or the playlist's server can be back at the next retry.
                        missing?.let(::warnProxyMissing)
                        requests.i2pMissing = missing == ERROR_TYPE_I2P_NOT_CONNECTED
                        scheduleReconnect()
                    } else {
                        failBeforeStart(missing ?: if (refusesApps(streamUrl)) ERROR_TYPE_NO_THIRD_PARTY_APPS else HttpFailure.beforePlaying(streamUrl, refusal))
                    }
                    return@post
                }
                // While we hold the focus, Android says itself that other music begins.
                if (start.headphonesGone() || focusState.focus != FocusState.Focus.HELD && start.otherMusicBegan()) {
                    return@post silence()
                }
                val resolved = resolution.url
                // OR the catalog hlsHint with what the probe actually saw
                // on the wire. This fixes URLs whose extension lies (.pls
                // serving an HLS manifest, .m3u serving #EXTM3U, etc.).
                val effectiveHlsHint = hlsHint || resolution.hlsDetected
                if (resolved != streamUrl) {
                    android.util.Log.d("RadioService", "Resolved pointer to a different URL")
                }
                // A blocked route has asked nobody, and what an earlier playlist said still counts.
                if (resolution.wasResolved) {
                    currentUrlIsResolved = true
                    // Update currentStreamUrl so recording picks up the direct
                    // URL (pointers would otherwise confuse the recording
                    // thread, which expects raw audio bytes).
                    currentStreamUrl = resolved
                    // Reconnects and recordings use HlsMediaSource too.
                    currentHlsHint = effectiveHlsHint
                }
                playStream(
                    resolved, stationProxy.host, stationProxy.port, proxyType,
                    stationProxy.protocol, stationProxy.username, stationProxy.password,
                    stationProxy.authType, stationProxy.connectionTimeoutSeconds, effectiveHlsHint, codecHint
                )
            }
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
            if (route is StreamRoute.Blocked) {
                blockStream(route.reason)
                return
            }

            // Warn user if I2P is not detected but still attempt to play
            // (detection may fail for external proxies or unusual configurations).
            if (route is StreamRoute.Proxied && route.type == ProxyType.I2P && !I2PManager.isAvailable()) {
                android.util.Log.w("RadioService", "I2P not detected - warning user but attempting stream anyway")
                warnProxyMissing(ERROR_TYPE_I2P_NOT_CONNECTED)
            }
            warnIfTorProxyUnreachable(route)

            if (!gainAudioFocus()) return
            isStartingNewStream.set(true)

            releasePlayer()
            playerRoute = route
            trackPictures.begin(currentStationUrl, streamUrl, proxyType, currentStationProxy())

            connectTimeoutSeconds = when {
                route !is StreamRoute.Proxied -> 30L
                route.type == ProxyType.CUSTOM -> route.proxy.connectSeconds
                else -> 60L
            }
            stallTimeoutProxied = route is StreamRoute.Proxied
            connectedAtMs = SystemClock.elapsedRealtime()

            val requests = requests
            val okHttpClient = synchronized(okHttpClientLock) {
                val builder = OkHttpClient.Builder()
                    .eventListener(openCalls)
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
                                requests.proxyRefused = false
                                android.util.Log.d("RadioService", "Proxied response: ${it.code} (${SystemClock.elapsedRealtime() - startTime}ms)")
                            }
                        } catch (e: java.io.IOException) {
                            requests.proxyRefused = e is java.net.ConnectException
                            android.util.Log.e("RadioService", "Proxied request failed: ${e.javaClass.simpleName}")
                            throw e
                        }
                    }
                }
                // The address of a station does not say it: a playlist or a redirect can lead from https to http.
                builder.addNetworkInterceptor { chain ->
                    if (!StreamRouter.isEncrypted(chain.request().isHttps, chain.request().url.host, route)) {
                        if (requests.encrypted == true) handler.post(::broadcastDetails)
                        requests.encrypted = false
                    } else if (requests.encrypted == null) requests.encrypted = true
                    chain.proceed(chain.request())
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
                // Or Android gets a report of everything that is played.
                .setUsePlatformDiagnostics(false)
                .build().apply {
                // Combine URL extension signals with the hlsHint from Radio
                // Browser. This fixes streams with extensionless URLs (e.g.
                // /listen?sid=1) that are actually HLS - the catalog tells us
                // truthfully what they are even when the URL doesn't.
                val useHls = isHlsStream(streamUrl) || hlsHint
                val useDash = isDashStream(streamUrl)

                setMediaSource(streamSource(streamUrl, hlsHint, dataSourceFactory))
                volume = if (muted) 0f else this@RadioService.volume
                prepare()
                playWhenReady = true

                isStartingNewStream.set(false)

                // Which kind of request failed is only known here, not in onPlayerError.
                var failedSegment: IOException? = null
                if (useHls || useDash) addAnalyticsListener(object : AnalyticsListener {
                    override fun onLoadError(
                        eventTime: AnalyticsListener.EventTime,
                        loadEventInfo: LoadEventInfo,
                        mediaLoadData: MediaLoadData,
                        error: IOException,
                        wasCanceled: Boolean
                    ) {
                        if (mediaLoadData.dataType != C.DATA_TYPE_MANIFEST) failedSegment = error
                    }
                })

                addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) {
                        android.util.Log.e("RadioService", "Playback error: ${error.javaClass.simpleName}")
                        // Loading ahead failed while paused. Play connects again.
                        if (!playWhenReady) return
                        // Without the app that leads there, trying again for minutes helps nobody. A station
                        // that has played goes on trying: that app may only be starting again.
                        val refused = !hasPlayed && refusesApps(currentStreamUrl)
                        if (helperOf(route) == null || hasPlayed || isReconnecting) {
                            if (refused) return failBeforeStart(ERROR_TYPE_NO_THIRD_PARTY_APPS)
                            reportHttpError(error, failedSegment)
                            return scheduleReconnect()
                        }
                        val requestedAt = playRequests.snapshot()
                        serviceScope.launch(Dispatchers.IO) {
                            val missing = missingHelper(route)
                            handler.post {
                                if (!playRequests.isUnchangedSince(requestedAt) || isReconnecting) return@post
                                if (missing != null) return@post failBeforeStart(missing)
                                if (refused) return@post failBeforeStart(ERROR_TYPE_NO_THIRD_PARTY_APPS)
                                reportHttpError(error, failedSegment)
                                scheduleReconnect()
                            }
                        }
                    }

                    override fun onPlaybackStateChanged(playbackState: Int) {
                        when (playbackState) {
                            Player.STATE_READY -> {
                                endReconnectCycle()
                                hasPlayed = true
                                player?.audioSessionId?.let { sessionId ->
                                    if (sessionId != 0) {
                                        broadcastAudioSessionOpen(sessionId)
                                        equalizerManager?.initialize(sessionId)
                                    }
                                }
                                extractStreamInfo()
                                // Not anew after each short wait for data.
                                if (playWhenReady && playbackStartTimeMillis == 0L) startPlaybackTimeUpdates()
                                android.util.Log.d("RadioService", "Stream ready")
                            }
                            // A paused player may go on loading, but stays paused.
                            Player.STATE_BUFFERING -> if (playWhenReady) {
                                publishLoading()
                                watchForStall()
                                android.util.Log.d("RadioService", "Buffering stream...")
                            }
                            Player.STATE_ENDED -> {
                                android.util.Log.d("RadioService", "Stream ended, reconnecting...")
                                scheduleReconnect()
                            }
                            Player.STATE_IDLE -> {
                                android.util.Log.d("RadioService", "Player idle")
                                if (!isStartingNewStream.get() && !isReconnecting) {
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
                            showNotification()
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

                    override fun onTracksChanged(tracks: Tracks) = trackPictures.onTracksChanged(tracks)

                    override fun onMetadata(metadata: Metadata) {
                        // First, so that the picture of the last song never appears with the new title.
                        trackPictures.onMetadata(metadata)
                        // Extract ICY metadata (artist/track info)
                        for (line in SongTitle.linesOf(metadata)) {
                            if (line == currentMetadata) continue
                            currentMetadata = line

                            // Parse artist and title from metadata
                            val (artist, title) = SongTitle.split(line)
                            currentArtist = artist
                            currentTitle = title

                            broadcastMetadataChanged(line, artist, title)
                            // Push the ICY info into the MediaSession so the
                            // system media panel / lockscreen / Bluetooth
                            // controls show the current track, not just the
                            // station name.
                            changed()
                        }
                    }
                })
            }

            // The listener came too late to hear that the player began to load.
            watchForStall()

            // Note: startForeground is called in onStartCommand before playStream()

        } catch (e: Exception) {
            android.util.Log.e("RadioService", "Error playing stream: ${e.javaClass.simpleName}")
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
        when (onFocusEvent(FocusEvent.Requested(result, isReconnecting))) {
            FocusAction.START -> return true
            FocusAction.WAIT -> waitForFocus()
            FocusAction.RETRY_LATER -> scheduleReconnect()
            else -> silence()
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
        resolutionInFlight || isReconnecting || (player?.playWhenReady == true && isPlayerLoaded())

    /** Paused until the user presses play, not just until a call ends. */
    private fun isPaused(): Boolean =
        publishedState == PlaybackStateCompat.STATE_PAUSED && !focusState.resumeOnGain

    /** The player holds the stream: it is neither missing, failed nor at the end. */
    private fun isPlayerLoaded(): Boolean =
        player?.playbackState.let { it == Player.STATE_BUFFERING || it == Player.STATE_READY }

    private fun publishPaused() {
        updatePlaybackState(PlaybackStateCompat.STATE_PAUSED)
        broadcastPlaybackStateChanged(isBuffering = false, isPlaying = false)
        showNotification()
    }

    private fun publishLoading() {
        updatePlaybackState(PlaybackStateCompat.STATE_BUFFERING)
        broadcastPlaybackStateChanged(isBuffering = true, isPlaying = false)
        showNotification()
    }

    private fun blockStream(reason: BlockReason) {
        android.util.Log.e("RadioService", "Stream blocked: $reason")
        if (reason == BlockReason.TOR_NOT_CONNECTED && isReconnecting) {
            // Still blocked, but Tor often needs longer than the network to come back.
            releasePlayer()
            warnProxyMissing(ERROR_TYPE_TOR_NOT_CONNECTED)
            scheduleReconnect()
            return
        }
        failBeforeStart(
            when (reason) {
                BlockReason.TOR_NOT_CONNECTED -> ERROR_TYPE_TOR_NOT_CONNECTED
                BlockReason.GLOBAL_PROXY_NOT_CONFIGURED -> ERROR_TYPE_CUSTOM_PROXY_NOT_CONFIGURED
                BlockReason.STATION_PROXY_INVALID -> ERROR_TYPE_STATION_PROXY_INVALID
                BlockReason.I2P_NEEDED -> ERROR_TYPE_NEEDS_I2P
                BlockReason.MALFORMED_URL -> ERROR_TYPE_STREAM_FAILED
            }
        )
    }

    /**
     * Report a station that could not be started. Also releases the old player:
     * otherwise the previous station keeps playing under the new station's name.
     * Ends a reconnect cycle too: nothing retries any more once this is shown.
     */
    private fun failBeforeStart(errorType: String) {
        endReconnectCycle()
        isStartingNewStream.set(false)
        stopStream()
        updatePlaybackState(PlaybackStateCompat.STATE_ERROR)
        broadcastPlaybackStateChanged(isBuffering = false, isPlaying = false)
        broadcastStreamError(errorType)
        showNotification()
    }

    /** Whether a failure of [url] is the station's wish. Without a network it says nothing. */
    private fun refusesApps(url: String?) = NoThirdPartyApps.owns(url) &&
        getSystemService(ConnectivityManager::class.java)?.activeNetwork != null

    /** The error for a [route] whose Tor or I2P app does not run. */
    private fun helperOf(route: StreamRoute): String? = when ((route as? StreamRoute.Proxied)?.type) {
        ProxyType.TOR -> ERROR_TYPE_TOR_NOT_CONNECTED
        ProxyType.I2P -> ERROR_TYPE_I2P_NOT_CONNECTED
        else -> null
    }

    /**
     * [helperOf] if nothing answers there. Contacts only the proxy itself. TorManager
     * can't tell: it doesn't run while Tor integration is off, and the user may have
     * their own Tor app.
     */
    private fun missingHelper(route: StreamRoute): String? {
        val error = helperOf(route) ?: return null
        val proxy = (route as StreamRoute.Proxied).proxy
        return try {
            java.net.Socket().use { it.connect(InetSocketAddress(proxy.host, proxy.port), 5000) }
            null
        } catch (e: java.io.IOException) {
            error
        }
    }

    private fun warnIfTorProxyUnreachable(route: StreamRoute) {
        if (route !is StreamRoute.Proxied || route.type != ProxyType.TOR) return
        val requestedAt = playRequests.snapshot()
        serviceScope.launch(Dispatchers.IO) {
            if (missingHelper(route) == null) return@launch
            handler.post {
                // Not about another station, and not once Tor answered after all.
                if (playRequests.isUnchangedSince(requestedAt) && publishedState != PlaybackStateCompat.STATE_PLAYING) {
                    warnProxyMissing(ERROR_TYPE_TOR_NOT_CONNECTED)
                }
            }
        }
    }

    /** Every retry finds out again that the proxy app is not running. */
    private fun warnProxyMissing(errorType: String) {
        if (proxyWarningShown) return
        proxyWarningShown = true
        broadcastStreamError(errorType)
    }

    // Register a callback so that when connectivity is restored after a drop
    // (e.g. moving back into coverage, or WiFi/cellular handover) we can retry
    // the stream immediately instead of waiting for the next scheduled attempt.
    private fun registerNetworkCallback() {
        if (networkCallbackRegistered) return
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        connectivityManager = cm
        defaultNetwork = cm.activeNetwork
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                handler.post { onNetworkAvailable(network) }
            }

            override fun onLost(network: Network) {
                handler.post { if (defaultNetwork == network) defaultNetwork = null }
            }
        }
        networkCallback = callback
        try {
            cm.registerDefaultNetworkCallback(callback)
            networkCallbackRegistered = true
        } catch (e: Exception) {
            android.util.Log.w("RadioService", "Failed to register network callback: ${e.javaClass.simpleName}")
        }
    }

    private fun unregisterNetworkCallback() {
        if (!networkCallbackRegistered) return
        try {
            networkCallback?.let { connectivityManager?.unregisterNetworkCallback(it) }
        } catch (e: Exception) {
            android.util.Log.w("RadioService", "Failed to unregister network callback: ${e.javaClass.simpleName}")
        }
        networkCallback = null
        networkCallbackRegistered = false
    }

    private fun onNetworkAvailable(network: Network) {
        // The callback starts with the network we already know.
        if (network == defaultNetwork) return
        defaultNetwork = network
        networkChangedAtMs = SystemClock.elapsedRealtime()
        val offlineForMs = gaveUpOfflineAtMs.takeIf { it != 0L }?.let { networkChangedAtMs - it }
        gaveUpOfflineAtMs = 0L
        if (!PreferencesHelper.isAutoReconnectEnabled(this) || currentStreamUrl == null) return
        // Pause, stop and a call end the cycle, so this won't resume a silenced stream.
        val revive = ReconnectPolicy.revives(offlineForMs, otherAudio = gaveUp?.otherMusicBegan() == true)
        if (!isReconnecting && !revive) {
            // The player may be waiting for data on a connection of the old network.
            watchForStall()
            return
        }
        if (player?.isPlaying == true || endedInSleep()) return
        correctSleepTimer()
        android.util.Log.d("RadioService", "Network available - retrying stream immediately")
        // Connectivity is back, so grant a fresh retry window from now.
        reconnectCycleStartMs = networkChangedAtMs
        reconnectAttempts = 0
        cancelRetry()
        if (revive) {
            failure = null
            activateMediaSession()
            publishLoading()
        }
        retryNow()
    }

    /** The next attempt of a reconnect cycle, unless auto-reconnect was turned off since. */
    private fun retryNow() {
        if (!PreferencesHelper.isAutoReconnectEnabled(this)) {
            giveUpReconnecting()
            return
        }
        reconnectLocks.hold(lockTimeoutMillis())
        // Every other time the playlist is asked again. In between not, because it can be what is not answering.
        // The known address stays until there is another one.
        if (currentStreamUrl != currentStationUrl && reconnectAttempts % 2 == 0) {
            PlaylistResolver.forget(currentStationUrl)
            // It could still come back, or fail, while the playlist is read.
            releasePlayer()
            readPlaylist()
        } else playCurrentStream()
    }

    private fun readPlaylist() = startPlayAfterResolve(
        currentStationUrl, currentProxyType, currentStationProxy(), stationHlsHint, currentCodecHint
    )

    /** Longer than an attempt can take, or the wait for the next one. Each of them renews it. */
    private fun lockTimeoutMillis(): Long =
        reconnectIntervalMillis() + 60_000L +
            ReconnectPolicy.stallTimeoutMillis(proxied = true, connectTimeoutSeconds, networkChanged = false)

    private fun reconnectBudgetMillis(): Long =
        PreferencesHelper.getReconnectDurationMinutes(this).coerceAtLeast(1) * 60_000L

    private fun reconnectIntervalMillis(): Long =
        PreferencesHelper.getReconnectIntervalSeconds(this).coerceAtLeast(1) * 1000L

    /**
     * Connect again if the player goes on loading for too long. The connection has no
     * read timeout, so after a dead spot it could otherwise wait for ever.
     */
    private fun watchForStall() {
        cancelStallWatch()
        if (!isStalling() || !ReconnectPolicy.watchesForStall(hasPlayed, isReconnecting)) return
        val timeoutMs = ReconnectPolicy.stallTimeoutMillis(
            stallTimeoutProxied, connectTimeoutSeconds, networkChanged = connectedAtMs < networkChangedAtMs
        )
        stallRunnable = Runnable {
            // A cycle must go on or end, also if auto-reconnect was turned off since:
            // scheduleReconnect() gives up then.
            if (isStalling() && (isReconnecting || PreferencesHelper.isAutoReconnectEnabled(this))) {
                android.util.Log.w("RadioService", "No data for ${timeoutMs}ms")
                // The first time enough time was lost already.
                scheduleReconnect(delayMs = if (isReconnecting) reconnectIntervalMillis() else 0L)
            }
        }.also { handler.postDelayed(it, timeoutMs) }
    }

    private fun isStalling(): Boolean =
        player?.playbackState == Player.STATE_BUFFERING && player?.playWhenReady == true

    private fun cancelStallWatch() {
        stallRunnable?.let { handler.removeCallbacks(it) }
        stallRunnable = null
    }

    private fun cancelRetry() {
        reconnectRunnable?.let { handler.removeCallbacks(it) }
        reconnectRunnable = null
    }

    private fun playCurrentStream() {
        val url = currentStreamUrl ?: return
        if (!currentUrlIsResolved) return readPlaylist()
        playStream(url, currentProxyHost ?: "", currentProxyPort, currentProxyType,
            currentCustomProxyProtocol, currentProxyUsername, currentProxyPassword,
            currentProxyAuthType, currentProxyConnectionTimeout,
            currentHlsHint, currentCodecHint)
    }

    /**
     * No longer recovering: neither a timer nor a returning network may retry, and the
     * phone may sleep. Not called by [releasePlayer], which every retry needs as well.
     */
    private fun endReconnectCycle() {
        cancelRetry()
        cancelStallWatch()
        reconnectAttempts = 0
        reconnectCycleStartMs = 0L
        refusalsInARow = 0
        proxyWarningShown = false
        gaveUpOfflineAtMs = 0L
        reconnectLocks.release()
    }

    private fun giveUpReconnecting() {
        // The last answer of the server says more than that nobody got through.
        val refusal = failure?.takeIf { refusalsInARow > 0 && it.type in HttpFailure.errorTypes }
        val noI2P = requests.i2pMissing || requests.proxyRefused && (playerRoute as? StreamRoute.Proxied)?.type == ProxyType.I2P
        failBeforeStart(if (noI2P) ERROR_TYPE_I2P_NOT_CONNECTED else ERROR_TYPE_MAX_RETRIES)
        if (refusal != null) {
            failure = refusal
            changed()
        }
    }

    private fun scheduleReconnect(delayMs: Long = reconnectIntervalMillis()) {
        if (currentStreamUrl == null) {
            android.util.Log.d("RadioService", "No stream to reconnect to")
            endReconnectCycle()
            broadcastPlaybackStateChanged(isBuffering = false, isPlaying = false)
            return
        }

        if (!PreferencesHelper.isAutoReconnectEnabled(this)) {
            android.util.Log.d("RadioService", "Auto-reconnect disabled, giving up")
            giveUpReconnecting()
            return
        }

        val now = SystemClock.elapsedRealtime()
        if (!isReconnecting) reconnectCycleStartMs = now

        // Total time budget for recovery. Once it elapses we stop hammering the
        // network and surface a failure. Only play starts a fresh attempt then, or
        // a network if there was none: then the station may be fine.
        val budgetMs = reconnectBudgetMillis()
        if (now - reconnectCycleStartMs > budgetMs) {
            android.util.Log.e("RadioService", "Reconnect window exhausted (${budgetMs}ms), giving up")
            giveUpReconnecting()
            if (defaultNetwork == null) {
                gaveUpOfflineAtMs = now
                gaveUp = LateStart(this)
            }
            return
        }

        reconnectAttempts++
        android.util.Log.d("RadioService", "Reconnecting in ${delayMs}ms (attempt $reconnectAttempts)")
        reconnectLocks.hold(lockTimeoutMillis())
        // Keep buffering state while reconnecting
        publishLoading()

        // Cancel any pending reconnect before scheduling a new one
        cancelRetry()
        cancelStallWatch()
        reconnectRunnable = Runnable { retryNow() }.also { handler.postDelayed(it, delayMs) }
    }

    /**
     * Pause until the user presses play, without forgetting the station. Stopping
     * instead would leave the media keys and the notification with nothing to play.
     */
    private fun pausePlayback() {
        // Also drops a skip whose queue is still loading, which can happen while paused.
        cancelPendingPlay()
        if (currentStreamUrl == null || isPaused()) return
        if (isLiveStream || !PreferencesHelper.isRecordAcrossStationsEnabled(this)) {
            stopRecording()
        }
        if (isLiveStream || !isPlayerLoaded()) {
            silence()
        } else {
            endReconnectCycle()
            player?.pause()
            abandonFocus()
            publishPaused()
            scheduleSessionDeactivation()
        }
    }

    /** Only a station in the library has neighbours. */
    private fun canSkip() = currentStationId > 0L

    // ---- Skip / queue ----
    // The queue is the list that the library shows: its order, filters and search.
    // Skipping replays the neighbouring station through the normal ACTION_PLAY path,
    // so each station's proxy is set up exactly as a manual play would.

    private suspend fun loadQueue(): List<RadioStation>? =
        fromLibrary { it.getQueueStations(LibraryChoice.get(this@RadioService)) }

    /** Null if the library cannot be read, e.g. because it is encrypted and locked. */
    private suspend fun <T> fromLibrary(read: suspend (RadioRepository) -> T): T? = withContext(Dispatchers.IO) {
        try {
            // Not kept: locking an encrypted library closes its database.
            read(RadioRepository(this@RadioService))
        } catch (e: CancellationException) {
            // A lock that closes the library in the middle ends the reading like this too, but not who asked for it.
            currentCoroutineContext().ensureActive()
            null
        } catch (e: Exception) {
            android.util.Log.w("RadioService", "Library not readable: ${e.javaClass.simpleName}")
            null
        }
    }

    /** Note where the chosen station is, in case it leaves the list while it plays. */
    private fun rememberQueue() {
        queueJob?.cancel()
        if (!canSkip()) return
        val id = currentStationId
        queueJob = serviceScope.launch {
            val ids = loadQueue()?.map { it.id } ?: return@launch
            if (currentStationId == id) queue.remember(ids, id)
        }
    }

    private fun skipToStation(direction: Int) {
        if (!canSkip()) return
        val requestedAt = playRequests.snapshot()
        serviceScope.launch {
            val stations = loadQueue() ?: return@launch
            // Stopped, or another station chosen, while the queue was loading.
            if (!playRequests.isUnchangedSince(requestedAt)) return@launch
            val nextId = queue.next(stations.map { it.id }, currentStationId, direction) ?: return@launch
            val next = stations.first { it.id == nextId }
            val play = PlayIntentFactory.play(this@RadioService, next)
            try {
                startService(play)
            } catch (e: IllegalStateException) {
                // Refused in the background, e.g. a skip key after playback was stopped.
                android.util.Log.w("RadioService", "Skip not possible from the background")
                return@launch
            }
            when {
                !isRecording -> Unit
                PreferencesHelper.isRecordAllStationsEnabled(this@RadioService) -> switchRecordingTo(play)
                !PreferencesHelper.isRecordAcrossStationsEnabled(this@RadioService) -> stopRecording()
            }
            currentStationId = next.id
            // No screen may be there to do it, and the next one starts with this station.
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
    private fun silence() {
        cancelPendingPlay()
        endReconnectCycle()
        stopStream()
        publishPaused()
        scheduleSessionDeactivation()
    }

    /** Play was pressed, or an interruption ended: then it is not [byUser]. */
    private fun resumePlayback(byUser: Boolean = true) {
        if (byUser) noteOutputs()
        if (currentStreamUrl == null) {
            updatePlaybackState(PlaybackStateCompat.STATE_STOPPED)
            broadcastPlaybackStateChanged(isBuffering = false, isPlaying = false)
            return
        }
        if (resolutionInFlight) return
        if (!byUser && endedInSleep()) return
        correctSleepTimer()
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
                if (player?.playbackState == Player.STATE_BUFFERING) publishLoading()
                player?.play()
                // A player that was loading all along does not report that again.
                watchForStall()
            }
            // Live streams go on at the live edge instead of in an old buffer.
            ResumeWay.RECONNECT -> {
                failure = null
                // The user's press gets the whole retry time, not the rest of an old one.
                endReconnectCycle()
                activateMediaSession()
                publishLoading()
                playCurrentStream()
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
        requests = Requests()

        // Cancel only these, not ALL callbacks
        // Using removeCallbacksAndMessages(null) is too aggressive and can
        // interfere with other pending operations
        cancelRetry()
        cancelStallWatch()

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
        trackPictures.clear()
        // The song is over. After stop there is no station to show either.
        changed()

        // Clean up OkHttp client resources to prevent memory leaks
        // Synchronized to prevent race conditions when rapidly switching streams
        synchronized(okHttpClientLock) {
            currentOkHttpClient?.let { client ->
                try {
                    // The player cannot end a wait for a station that has gone silent
                    openCalls.cancelAll()
                    // Shutdown dispatcher to stop background threads
                    client.dispatcher.executorService.shutdown()
                    // Evict all connections from the pool
                    client.connectionPool.evictAll()
                    // Close the cache if present
                    client.cache?.close()
                    android.util.Log.d("RadioService", "OkHttp client resources cleaned up")
                } catch (e: Exception) {
                    android.util.Log.w("RadioService", "Error cleaning up OkHttp client: ${e.javaClass.simpleName}")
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

    private fun showNotification() {
        // Without it publish() does not post, which startForeground does here.
        isForeground = false
        publish()
        isForeground = true
        startForeground(NOTIFICATION_ID, createNotification(shown!!))
    }

    private class ButtonFace(val action: String, @DrawableRes val icon: Int, @StringRes val label: Int, val requestCode: Int)

    private fun face(button: MediaButton) = when (button) {
        MediaButton.PREVIOUS -> ButtonFace(ACTION_SKIP_TO_PREVIOUS, R.drawable.ic_media_previous, R.string.notification_action_previous, 3)
        MediaButton.STOP -> ButtonFace(ACTION_STOP, R.drawable.ic_media_stop, R.string.notification_action_stop, 2)
        MediaButton.PLAY -> ButtonFace(ACTION_RESUME, R.drawable.ic_media_play, R.string.notification_action_play, 5)
        MediaButton.NEXT -> ButtonFace(ACTION_SKIP_TO_NEXT, R.drawable.ic_media_next, R.string.notification_action_next, 4)
        MediaButton.LIKE -> ButtonFace(ACTION_LIKE, R.drawable.ic_media_like, R.string.player_like, 6)
        MediaButton.UNLIKE -> ButtonFace(ACTION_UNLIKE, R.drawable.ic_media_liked, R.string.lib_unlike, 7)
        MediaButton.STOP_RECORDING -> ButtonFace(ACTION_STOP_RECORDING, R.drawable.ic_media_record, R.string.player_record_stop, 8)
        MediaButton.START_TOR -> ButtonFace(ACTION_START_TOR, R.drawable.ic_route_tor, R.string.route_start_tor, 9)
        MediaButton.CLOSE -> ButtonFace(ACTION_STOP, R.drawable.ic_media_close, R.string.mini_close, 2)
    }

    private fun createNotification(shown: Shown): Notification {
        val texts = words()
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val mediaStyle = MediaNotificationCompat.MediaStyle()
            .setShowActionsInCompactView(*IntArray(minOf(3, shown.buttons.size)) { it })
        mediaSession?.sessionToken?.let { mediaStyle.setMediaSession(it) }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(shown.title)
            .setContentText(shown.detail)
            .setLargeIcon(shown.picture)
            .setOnlyAlertOnce(true)
            .setSmallIcon(R.drawable.ic_media_radio)
            .setContentIntent(open)
            .apply {
                shown.buttons.forEach { button ->
                    val face = face(button)
                    val intent = Intent(this@RadioService, RadioService::class.java).setAction(face.action)
                    // The notification can be older than the station.
                    if (button == MediaButton.LIKE || button == MediaButton.UNLIKE) intent.putExtra(EXTRA_STATION_ID, currentStationId)
                    addAction(
                        face.icon, texts.getString(face.label),
                        PendingIntent.getService(
                            this@RadioService, face.requestCode, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                        )
                    )
                }
                if (shown.recordingSince > 0) {
                    setSubText(texts.getString(R.string.set_recording_now))
                    setUsesChronometer(true)
                    setWhen(shown.recordingSince)
                } else setShowWhen(false)
            }
            .setStyle(mediaStyle)
            .setOngoing(true)
            // What must not be read while the phone is locked is not in it then, see PhoneLock.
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
        changed()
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

        // Also update the media session with new cover art
        changed()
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
        changed()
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
        this.volume = volume.coerceIn(0f, 1f)
        muted = false
        applyVolume()
        broadcastDetails()
    }

    /** Silent without losing the volume. */
    fun setMuted(muted: Boolean) {
        this.muted = muted
        // Sound again must be heard.
        if (!muted && volume == 0f) volume = 1f
        applyVolume()
        broadcastDetails()
    }

    private fun broadcastDetails() {
        changed()
        LocalBroadcastManager.getInstance(this).sendBroadcast(Intent(BROADCAST_DETAILS_CHANGED))
    }

    /**
     * Check if the player is currently playing
     */
    fun isPlaying(): Boolean = player?.isPlaying == true

    /**
     * Whether the user is waiting for sound: loading, or connecting again
     */
    fun isBuffering(): Boolean = resolutionInFlight || isReconnecting ||
        (player?.playbackState == Player.STATE_BUFFERING && player?.playWhenReady == true)

    /** The library id of the station the service plays or has paused, -1 if there is none. */
    fun getActiveStationId(): Long = if (currentStreamUrl != null) currentStationId else -1L

    /** For a screen that opens while something is being recorded. */
    fun getRunningRecording(): RecordingSession? = recording

    /** What the playback state of the new screens is made of, see RadioStates. */
    internal fun read() = ServiceReading(
        published = publishedState,
        station = requestedStation,
        failure = failure,
        reconnecting = isReconnecting,
        reconnectTry = reconnectAttempts,
        waitingForFocus = focusState.resumeOnGain,
        route = playerRoute,
        title = currentTitle,
        artist = currentArtist,
        song = currentMetadata,
        bitrate = currentBitrate,
        codec = currentCodec,
        sleepEndsAt = sleepTimerEndTime,
        playingSince = playbackStartTimeMillis,
        recording = recording?.let {
            ServiceReading.Recording(it.id, it.source.stationId, it.source.stationName, it.source.station.url, it.progress)
        },
        lastRecording = lastRecording,
        reconnectEndsAt = if (!isReconnecting) 0 else {
            val left = reconnectBudgetMillis() - (SystemClock.elapsedRealtime() - reconnectCycleStartMs)
            // In whole seconds, or it would be another time at every look.
            (System.currentTimeMillis() + left) / 1000 * 1000
        },
        stopped = stopped,
        volume = volume,
        muted = muted,
        encrypted = requests.encrypted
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
     * The user swiped the app away. The radio goes on, the notification has a stop
     * button. Without anything to go on with, e.g. while paused, the service ends.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        if (ReconnectPolicy.outlivesTask(isRecording, isTryingToPlay(), focusState.resumeOnGain)) {
            android.util.Log.d("RadioService", "App task removed, going on")
            return
        }
        android.util.Log.d("RadioService", "App task removed, nothing is playing")
        cancelSleepTimer()
        stopPlaybackAndSelf()
    }

    override fun onDestroy() {
        super.onDestroy()
        cancelPendingPlay()
        endReconnectCycle()
        // Unregister audio becoming noisy receiver
        if (becomingNoisyReceiverRegistered) {
            unregisterReceiver(becomingNoisyReceiver)
            becomingNoisyReceiverRegistered = false
        }
        audioManager.unregisterAudioDeviceCallback(outputsCallback)
        handler.removeCallbacks(outputCheck)
        unregisterNetworkCallback()
        stopRecording()
        recordingLocks.release()
        cancelSleepTimer()
        equalizerManager?.release()
        equalizerManager = null
        currentStreamUrl = null
        stopStream()
        dropArtwork()
        trackPictures.release()
        isForeground = false
        handler.removeCallbacks(refresh)
        handler.removeCallbacks(postAgain)
        phoneLock.stop()
        val app = applicationContext
        // What was counted, before the app may end.
        appScope.launch(Dispatchers.IO) { HiddenSettings.store(app) }
        HiddenSettings.release(this)
        TorManager.removeStateListener(torListener)
        I2PManager.stopHealthChecks()
        LocalBroadcastManager.getInstance(this).unregisterReceiver(likeReceiver)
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
