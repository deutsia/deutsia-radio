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
import android.graphics.Bitmap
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
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.Metadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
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
import kotlinx.coroutines.withContext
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
import com.opensource.i2pradio.playback.ArtworkSlot
import com.opensource.i2pradio.playback.HttpFailure
import com.opensource.i2pradio.playback.LiveExtractors
import com.opensource.i2pradio.playback.ReconnectLocks
import com.opensource.i2pradio.playback.ReconnectPolicy
import com.opensource.i2pradio.recording.RecordingConnection
import com.opensource.i2pradio.recording.RecordingError
import com.opensource.i2pradio.recording.RecordingOutput
import com.opensource.i2pradio.recording.RecordingResult
import com.opensource.i2pradio.recording.RecordingRetry
import com.opensource.i2pradio.recording.RecordingSession
import com.opensource.i2pradio.recording.RecordingSource
import com.opensource.i2pradio.recording.RecordingStorage
import com.opensource.i2pradio.recording.RetrySettings
import com.opensource.i2pradio.recording.SavedRecording
import com.opensource.i2pradio.recording.StreamKind
import com.opensource.i2pradio.recording.StreamRecorder
import com.opensource.i2pradio.tor.TorManager
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.state.RecordingEnd
import com.opensource.i2pradio.ui.state.ServiceReading
import com.opensource.i2pradio.util.BandwidthTrackingInterceptor
import com.opensource.i2pradio.util.QueueNavigator
import com.opensource.i2pradio.util.SecureImageLoader
import com.opensource.i2pradio.util.SleepTimerUtils
import com.opensource.i2pradio.util.StreamUserAgent
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import java.io.IOException
import java.net.InetSocketAddress
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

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
    private val isReconnecting: Boolean get() = reconnectCycleStartMs != 0L
    private val reconnectLocks by lazy { ReconnectLocks(this) }
    // Attempts in a row that the server refused, see HttpFailure.
    private var refusalsInARow = 0
    // The user was told that the proxy app is missing. Once is enough per cycle.
    private var proxyWarningShown = false
    // When a stream was given up without any network, which may then bring it back.
    private var gaveUpOfflineAtMs = 0L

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
    private val okHttpClientLock = Any()

    private val isStartingNewStream = AtomicBoolean(false)

    // The newest play request. Raised by everything that makes an older one
    // unwanted: play, stop, pause, losing audio focus for good, shutdown.
    private val playRequests = RequestGuard()
    private var playJob: Job? = null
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

    private var mediaSession: MediaSessionCompat? = null
    private var currentCoverArtUri: String? = null

    /** What the media session shows. System media controls prefer it to the notification. */
    private data class SessionTrack(val station: String, val title: String?, val artist: String?, val artwork: Bitmap?)
    private var publishedTrack: SessionTrack? = null
    private val artworkSlot = ArtworkSlot<Artwork, Bitmap>()
    private data class Artwork(val uri: String, val isHiddenStation: Boolean)
    private var artworkJob: Job? = null
    // The notification shows it unless a song is playing.
    private var notificationStatus = ""

    private val sessionDeactivateHandler = Handler(Looper.getMainLooper())
    private var sessionDeactivateRunnable: Runnable? = null
    private val SESSION_DEACTIVATE_DELAY = 5 * 60 * 1000L // 5 minutes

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

    // The recording the user can stop. An earlier one may still be finishing its
    // file. Changed only on the main thread.
    private var recording: RecordingSession? = null
    private val isRecording: Boolean get() = recording != null

    // From the station and not from the player, which is gone during an interruption.
    private val isLiveStream: Boolean
        get() = currentStreamUrl?.let { !isHlsStream(it) && !currentHlsHint && !isDashStream(it) } ?: false
    // How the player connects. Its buffer must not be used on another route.
    private var playerRoute: StreamRoute? = null

    private var sleepTimerRunnable: Runnable? = null
    private var sleepTimerEndTime: Long = 0L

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
    }

    private var requests = Requests()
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
        // It started, lost its stream, found it again or switched to another station.
        const val BROADCAST_RECORDING_PROGRESS = "com.opensource.i2pradio.RECORDING_PROGRESS"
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

    /**
     * Bring the media session up to date with the station, song and logo. The text
     * never waits for the logo.
     */
    private fun publishTrack() {
        loadArtwork()
        val track = SessionTrack(
            currentStationName, currentTitle?.ifBlank { null }, currentArtist?.ifBlank { null }, artworkSlot.artwork
        )
        if (track == publishedTrack) return
        publishedTrack = track
        // Prefer the live ICY title/artist when we have one so the system
        // media controls match what the Now Playing view shows. Fall back to
        // the station name otherwise.
        val title = track.title ?: track.station
        val metadata = MediaMetadataCompat.Builder()
            .putString(MediaMetadataCompat.METADATA_KEY_TITLE, title)
            .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_TITLE, title)
            .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, track.artist ?: track.station)
            // Always keep the station name visible as the subtitle/album so the
            // user still knows which station is playing on the lockscreen.
            .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_SUBTITLE, track.station)
            .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, track.station)
        // Only ever the image and never its address, which the system would load
        // itself: past Tor and every proxy.
        track.artwork?.let {
            metadata.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, it)
            metadata.putBitmap(MediaMetadataCompat.METADATA_KEY_DISPLAY_ICON, it)
        }
        mediaSession?.setMetadata(metadata.build())
        refreshNotification()
    }

    private fun loadArtwork() {
        val uri = currentCoverArtUri?.takeUnless {
            it.isEmpty() || (SecureImageLoader.isRemoteUrl(it) && SecureImageLoader.isCoverArtDisabled(this))
        }
        // The playlist of a Tor or I2P station can lead to an ordinary address.
        val isHiddenStation = StreamRouter.isHiddenServiceStation(currentProxyType, currentStationUrl) ||
            StreamRouter.isHiddenServiceStation(currentProxyType, currentStreamUrl.orEmpty())
        val artwork = uri?.let { Artwork(it, isHiddenStation) }
        val loadId = artworkSlot.request(artwork)
        // Only a load that is wanted may go on.
        if (artwork == null || loadId != null) artworkJob?.cancel()
        if (artwork == null || loadId == null) return
        artworkJob = serviceScope.launch {
            val bitmap = withContext(Dispatchers.IO) { loadBitmap(artwork) }
            if (artworkSlot.finish(loadId, bitmap)) publishTrack()
        }
    }

    private suspend fun loadBitmap(artwork: Artwork): Bitmap? = try {
        val request = ImageRequest.Builder(this)
            .data(artwork.uri)
            .allowHardware(false)
            .build()
        val result = SecureImageLoader.execute(this, request, artwork.isHiddenStation)
        ((result as? SuccessResult)?.drawable as? BitmapDrawable)?.bitmap
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        android.util.Log.e("RadioService", "Failed to load cover art for media session: ${e.javaClass.simpleName}")
        null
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
    private fun stopPlaybackAndSelf(byTimer: Boolean = false) {
        // A second stop has nothing to tell.
        if (currentStreamUrl != null) stopped = ServiceReading.Stopped(
            if (playbackStartTimeMillis > 0) System.currentTimeMillis() - playbackStartTimeMillis else 0, byTimer
        )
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
        dropArtwork()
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
            startRecording(intent)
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
        showNotification(getString(R.string.notification_connecting))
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

    /**
     * A library station was edited. The UI shows its new proxy from now on, so
     * nothing may stay connected, or reconnect, the way it was before.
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
        if (currentStreamUrl == null || currentStationId != stationId || currentStation().connectsLike(edited)) return

        when {
            !focusState.resumeOnGain && isTryingToPlay() -> startPlaying(intent)
            // Paused or failed. The next press on play sends the new settings.
            isRecording -> dropPlayback()
            else -> stopPlaybackAndSelf()
        }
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
        sleepTimerRunnable = Runnable {
            android.util.Log.d("RadioService", "Sleep timer triggered, stopping playback")
            sleepTimerRunnable = null
            sleepTimerEndTime = 0L
            // Clear the persisted "last selected duration" so the toggle no longer
            // appears active after the timer has fired (fixes stale-state bug).
            PreferencesHelper.setSleepTimerMinutes(this, 0)
            broadcastSleepTimerState()
            stopPlaybackAndSelf(byTimer = true)
        }
        handler.postDelayed(sleepTimerRunnable!!, millis)
        android.util.Log.d("RadioService", "Sleep timer set for ${millis / 60_000} minutes")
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
        if (decideRecordingRoute(source) is StreamRoute.Blocked) {
            refuse(R.string.recording_error_proxy_blocked)
            return
        }
        val session = RecordingSession(id, stationName, source) { handler.post { broadcastRecordingProgress() } }
        recording = session
        broadcastRecordingProgress()
        android.util.Log.d("RadioService", "Starting recording ${session.id}")

        val name = stationName.replace(Regex("[^a-zA-Z0-9\\s]"), "").replace(Regex("\\s+"), "_")
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
        val recorder = StreamRecorder(
            session = session,
            connection = RecordingConnection(session, ::decideRecordingRoute, BandwidthTrackingInterceptor(this)),
            output = RecordingOutput("${name}_$timestamp", RecordingStorage(this)) {
                handler.post { if (recording === session) refreshPlayingNotification() }
            },
            retry = RecordingRetry(::recordingRetrySettings, SystemClock::elapsedRealtime),
            resolve = { resolveForRecording(session, it) }
        )
        Thread({
            val result = recorder.run()
            handler.post { onRecordingEnded(session, result) }
        }, "Recording-${session.id}").apply {
            priority = Thread.MIN_PRIORITY
            start()
        }
    }

    /** The recording has closed its files: the user stopped it or it ended by itself. */
    private fun onRecordingEnded(session: RecordingSession, result: RecordingResult) {
        android.util.Log.d("RadioService", "Recording ${session.id} ended with ${result.files.size} file(s)")
        if (recording === session) recording = null
        lastRecording = RecordingEnd(
            session.id, session.source.stationName, session.recordedMillis(), result.files, result.error
        )
        result.error?.let { broadcastRecordingError(session.id, it) }
        if (result.files.isNotEmpty()) broadcastRecordingComplete(session.id, result.files)
        refreshPlayingNotification()
        // Playback was given up earlier and only the recording kept the service.
        if (!isRecording && currentStreamUrl == null && !isStopped) stopPlaybackAndSelf()
    }

    /** On the station's own route, whatever is playing. Also called by the recording thread. */
    private fun decideRecordingRoute(source: RecordingSource): StreamRoute =
        StreamRouteInputs.decide(this, source.station.type, source.station.proxy, source.url)

    private fun recordingRetrySettings() = RetrySettings(
        enabled = PreferencesHelper.isAutoReconnectEnabled(this),
        windowMillis = PreferencesHelper.getReconnectDurationMinutes(this).coerceAtLeast(1) * 60_000L,
        intervalMillis = PreferencesHelper.getReconnectIntervalSeconds(this) * 1000L
    )

    private fun resolveForRecording(session: RecordingSession, source: RecordingSource): RecordingSource? {
        val station = source.station
        val resolved = resolveStreamUrlBlocking(
            station.url, station.type, station.proxy, source.hlsHint, source.codecHint
        ) { !session.isInterrupted }
        if (resolved == null || !resolved.wasResolved) return null
        return source.copy(
            url = resolved.url,
            kind = streamKind(resolved.url, source.hlsHint || resolved.hlsDetected)
        )
    }

    private fun streamKind(url: String, hlsHint: Boolean): StreamKind = when {
        isHlsStream(url) || hlsHint -> StreamKind.HLS
        isDashStream(url) -> StreamKind.DASH
        else -> StreamKind.PROGRESSIVE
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
     * Whether a codec hint identifies an FLV stream (audio- or AV-container
     * FLV). Checked before playback - ExoPlayer's default
     * renderers cannot decode FLV so we surface a clear error to the user
     * instead of a generic decoder failure.
     */
    private fun isFlvCodec(codecHint: String): Boolean {
        if (codecHint.isBlank()) return false
        val upper = codecHint.uppercase()
        return upper == "FLV" || upper.startsWith("FLV,")
    }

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
        showNotification(getString(R.string.notification_unsupported_codec, codecName))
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

    /** Returns at once. [onRecordingEnded] follows when the files are finished. */
    private fun stopRecording() {
        recording?.stop() ?: return
        recording = null
        broadcastRecordingProgress()
    }

    private fun refreshPlayingNotification() {
        if (player?.isPlaying == true) {
            showNotification(playingStatus())
        }
    }

    private fun playingStatus(): String =
        getString(if (isRecording) R.string.notification_playing_recording else R.string.notification_playing)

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
                    if (isReconnecting) {
                        // Tor or the playlist's server can be back at the next retry.
                        if (torMissing) warnProxyMissing(ERROR_TYPE_TOR_NOT_CONNECTED)
                        scheduleReconnect(if (torMissing) R.string.notification_tor_blocked else R.string.notification_reconnecting)
                    } else if (torMissing) {
                        failBeforeStart(ERROR_TYPE_TOR_NOT_CONNECTED, R.string.notification_tor_blocked)
                    } else {
                        failBeforeStart(ERROR_TYPE_PLAYLIST_UNREADABLE, R.string.notification_playlist_unreadable)
                    }
                    return@post
                }
                val resolved = resolution.url
                currentUrlIsResolved = resolution.wasResolved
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
     * [wasResolved] is false if the route was blocked: [url] can then still be a
     * playlist, which must be read before the next attempt to play it.
     */
    private data class ResolvedStream(
        val url: String, val hlsDetected: Boolean, val wasResolved: Boolean = true
    )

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
                return ResolvedStream(streamUrl, hlsDetected = false, wasResolved = false)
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
                warnProxyMissing(ERROR_TYPE_I2P_NOT_CONNECTED)
            }
            warnIfTorProxyUnreachable(route)

            if (!gainAudioFocus()) return
            isStartingNewStream.set(true)

            releasePlayer()
            playerRoute = route

            connectTimeoutSeconds = when {
                route !is StreamRoute.Proxied -> 30L
                route.type == ProxyType.CUSTOM && route.proxy.connectionTimeoutSeconds > 0 ->
                    route.proxy.connectionTimeoutSeconds.toLong()
                else -> 60L
            }
            stallTimeoutProxied = route is StreamRoute.Proxied
            connectedAtMs = SystemClock.elapsedRealtime()

            val requests = requests
            val okHttpClient = synchronized(okHttpClientLock) {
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
                        ProgressiveMediaSource.Factory(dataSourceFactory, LiveExtractors())
                            .createMediaSource(MediaItem.fromUri(streamUrl))
                    }
                }

                setMediaSource(mediaSource)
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
                        android.util.Log.e("RadioService", "Playback error: ${error.message}")
                        // Loading ahead failed while paused. Play connects again.
                        if (!playWhenReady) return
                        reportHttpError(error, failedSegment)
                        scheduleReconnect()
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
                                if (playWhenReady) startPlaybackTimeUpdates()
                                android.util.Log.d("RadioService", "Stream ready")
                            }
                            // A paused player may go on loading, but stays paused.
                            Player.STATE_BUFFERING -> if (playWhenReady) {
                                publishLoading(R.string.notification_buffering)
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
                            showNotification(playingStatus())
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
                                        publishTrack()
                                        android.util.Log.d("RadioService", "ICY metadata: $trimmedTitle (Artist: $artist, Title: $title)")
                                    }
                                }
                            }
                        }
                    }
                })
            }

            // The listener came too late to hear that the player began to load.
            watchForStall()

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
        when (onFocusEvent(FocusEvent.Requested(result, isReconnecting))) {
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
        resolutionInFlight || isReconnecting || (player?.playWhenReady == true && isPlayerLoaded())

    /** Paused until the user presses play, not just until a call ends. */
    private fun isPaused(): Boolean =
        publishedState == PlaybackStateCompat.STATE_PAUSED && !focusState.resumeOnGain

    /** The player holds the stream: it is neither missing, failed nor at the end. */
    private fun isPlayerLoaded(): Boolean =
        player?.playbackState.let { it == Player.STATE_BUFFERING || it == Player.STATE_READY }

    private fun publishPaused(notificationText: Int = R.string.notification_paused) {
        updatePlaybackState(PlaybackStateCompat.STATE_PAUSED)
        broadcastPlaybackStateChanged(isBuffering = false, isPlaying = false)
        showNotification(getString(notificationText))
    }

    private fun publishLoading(notificationText: Int) {
        updatePlaybackState(PlaybackStateCompat.STATE_BUFFERING)
        broadcastPlaybackStateChanged(isBuffering = true, isPlaying = false)
        showNotification(getString(notificationText))
    }

    private fun blockStream(reason: BlockReason) {
        android.util.Log.e("RadioService", "Stream blocked: $reason")
        if (reason == BlockReason.TOR_NOT_CONNECTED && isReconnecting) {
            // Still blocked, but Tor often needs longer than the network to come back.
            releasePlayer()
            warnProxyMissing(ERROR_TYPE_TOR_NOT_CONNECTED)
            scheduleReconnect(R.string.notification_tor_blocked)
            return
        }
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
     * Ends a reconnect cycle too: nothing retries any more once this is shown.
     */
    private fun failBeforeStart(errorType: String, notificationText: Int) {
        endReconnectCycle()
        isStartingNewStream.set(false)
        stopStream()
        updatePlaybackState(PlaybackStateCompat.STATE_ERROR)
        broadcastPlaybackStateChanged(isBuffering = false, isPlaying = false)
        broadcastStreamError(errorType)
        showNotification(getString(notificationText))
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

    private fun onNetworkAvailable(network: Network) {
        // The callback starts with the network we already know.
        if (network == defaultNetwork) return
        defaultNetwork = network
        networkChangedAtMs = SystemClock.elapsedRealtime()
        val offlineForMs = gaveUpOfflineAtMs.takeIf { it != 0L }?.let { networkChangedAtMs - it }
        gaveUpOfflineAtMs = 0L
        if (!PreferencesHelper.isAutoReconnectEnabled(this) || currentStreamUrl == null) return
        // Pause, stop and a call end the cycle, so this won't resume a silenced stream.
        val revive = ReconnectPolicy.revives(offlineForMs, audioManager.isMusicActive)
        if (!isReconnecting && !revive) {
            // The player may be waiting for data on a connection of the old network.
            watchForStall()
            return
        }
        if (player?.isPlaying == true) return
        android.util.Log.d("RadioService", "Network available - retrying stream immediately")
        // Connectivity is back, so grant a fresh retry window from now.
        reconnectCycleStartMs = networkChangedAtMs
        reconnectAttempts = 0
        cancelRetry()
        if (revive) {
            failure = null
            activateMediaSession()
            publishLoading(R.string.notification_reconnecting)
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
        playCurrentStream()
    }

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
        if (!currentUrlIsResolved) {
            startPlayAfterResolve(
                currentStationUrl, currentProxyType, currentStationProxy(), currentHlsHint, currentCodecHint
            )
            return
        }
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
        val noI2P = requests.proxyRefused && (playerRoute as? StreamRoute.Proxied)?.type == ProxyType.I2P
        failBeforeStart(
            if (noI2P) ERROR_TYPE_I2P_NOT_CONNECTED else ERROR_TYPE_MAX_RETRIES, R.string.notification_connection_failed
        )
        if (refusal != null) failure = refusal
    }

    private fun scheduleReconnect(
        notificationText: Int = R.string.notification_reconnecting,
        delayMs: Long = reconnectIntervalMillis()
    ) {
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
            if (defaultNetwork == null) gaveUpOfflineAtMs = now
            return
        }

        reconnectAttempts++
        android.util.Log.d("RadioService", "Reconnecting in ${delayMs}ms (attempt $reconnectAttempts)")
        reconnectLocks.hold(lockTimeoutMillis())
        // Keep buffering state while reconnecting
        publishLoading(notificationText)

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
    // The queue follows the current library view: its persisted sort order and genre
    // filter. Skipping replays the neighbouring station through the normal ACTION_PLAY
    // path, so each station's proxy is set up exactly as a manual play would.

    /** Null if the library cannot be read, e.g. because it is encrypted and locked. */
    private suspend fun loadQueue(): List<RadioStation>? = withContext(Dispatchers.IO) {
        val sortOrder = try {
            SortOrder.valueOf(PreferencesHelper.getSortOrder(this@RadioService))
        } catch (e: IllegalArgumentException) {
            SortOrder.DEFAULT
        }
        try {
            // Not kept: locking an encrypted library closes its database.
            RadioRepository(this@RadioService)
                .getQueueStations(sortOrder, PreferencesHelper.getGenreFilter(this@RadioService))
        } catch (e: CancellationException) {
            throw e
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
                // A player that was loading all along does not report that again.
                watchForStall()
            }
            // Live streams go on at the live edge instead of in an old buffer.
            ResumeWay.RECONNECT -> {
                failure = null
                // The user's press gets the whole retry time, not the rest of an old one.
                endReconnectCycle()
                activateMediaSession()
                publishLoading(R.string.notification_connecting)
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
        // The song is over. After stop there is no station to show either.
        if (currentStreamUrl != null) publishTrack()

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

    private fun showNotification(status: String) {
        notificationStatus = status
        startForeground(NOTIFICATION_ID, createNotification())
    }

    /**
     * Post the notification again because the song or logo changed. The system's media
     * controls read the media session only then. Not without a player: a late post
     * after stop would leave a notification that nobody removes.
     */
    private fun refreshNotification() {
        if (player == null || currentStreamUrl == null) return
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, createNotification())
    }

    private fun createNotification(): Notification {
        val song = currentTitle?.ifBlank { null }?.takeIf { publishedState == PlaybackStateCompat.STATE_PLAYING }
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
            .setContentTitle(song ?: currentStationName)
            .setContentText(
                if (song == null) notificationStatus
                else listOfNotNull(currentArtist?.ifBlank { null }, currentStationName).joinToString(" • ")
            )
            // The song takes the place of the status, but a recording stays visible.
            .setSubText(notificationStatus.takeIf { song != null && isRecording })
            .setOnlyAlertOnce(true)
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
        publishTrack()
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
        unregisterNetworkCallback()
        stopRecording()
        cancelSleepTimer()
        equalizerManager?.release()
        equalizerManager = null
        currentStreamUrl = null
        stopStream()
        dropArtwork()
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
