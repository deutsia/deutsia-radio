package com.opensource.i2pradio.auto

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.media.AudioAttributesCompat
import androidx.media.AudioFocusRequestCompat
import androidx.media.AudioManagerCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Metadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Player.STATE_BUFFERING
import androidx.media3.common.Player.STATE_IDLE
import androidx.media3.common.Player.STATE_READY
import androidx.media3.common.Tracks
import androidx.media3.common.util.Util
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.extractor.metadata.icy.IcyInfo
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaNotification
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.opensource.i2pradio.I2PRadioApplication
import com.opensource.i2pradio.MainActivity
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.data.RadioDao
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.net.OpenCalls
import com.opensource.i2pradio.net.StationRoute
import com.opensource.i2pradio.net.StreamHttpClient
import com.opensource.i2pradio.net.StreamRoute
import com.opensource.i2pradio.playback.LimitedLists
import com.opensource.i2pradio.playback.LiveExtractors
import com.opensource.i2pradio.playback.LockScreenNames
import com.opensource.i2pradio.playback.SongTitle
import com.opensource.i2pradio.playback.dashSource
import com.opensource.i2pradio.ui.LocaleHelper
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.util.FirstLogos
import com.opensource.i2pradio.util.StreamUserAgent
import com.opensource.i2pradio.utils.HiddenSettings
import com.opensource.i2pradio.utils.LibraryLock
import java.io.IOException
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.net.InetSocketAddress
import java.net.Socket
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Android Auto-facing media library service.
 *
 * This is an **opt-in** service: it is declared `android:enabled="false"`
 * in the manifest and only becomes active when the user explicitly enables
 * Android Auto support in Settings (see [AndroidAutoComponentManager]).
 * Until then, Android Auto cannot bind to the app and the app does not
 * appear in the car's media source list.
 *
 * Privacy constraints carried over from the rest of the app:
 *
 *  - By default, only stations with [ProxyType.NONE] (no Tor / I2P /
 *    custom proxy) are exposed in the browse tree. Privacy-routed stations
 *    stay invisible to Android Auto so that enabling AA never silently
 *    downgrades the anonymity of a station the user configured for Tor or
 *    I2P. The user can opt in to exposing proxy stations via the "Show
 *    proxy stations in Android Auto" toggle in Settings (with its own
 *    metadata-leak warning). Every station has its own client from
 *    [AndroidAutoProxyHttp], so none can be played over the route of another.
 *  - Pictures come from [CarPictures]. No address of a logo leaves the app.
 *  - A station that is edited or deleted while it waits in the queue or plays
 *    never goes on over its old route.
 *  - A rule for the whole app, or a consent that is taken back, ends what
 *    plays and empties the lists, also while a car is connected.
 *  - The AA-facing ExoPlayer is dedicated to this service and does not
 *    share state with the main [com.opensource.i2pradio.RadioService].
 *
 * Two-moment opt-in flow:
 *
 *  1. **Settings opt-in (Moment 1)** — handled on the page about Android Auto. User
 *     reads the explainer and flips the AA switch. Until they do, this
 *     service is disabled at the manifest/PackageManager level.
 *  2. **First connect (Moment 2)** — handled here. The first time Android
 *     Auto actually binds to this service (detected via the controller's
 *     package name in [LibraryCallback.onConnect]), we post a one-time
 *     notification on the phone offering to manage the proxy-stations
 *     setting. Persists until tapped or dismissed; safe defaults stay in
 *     effect either way.
 */
class DeutsiaMediaLibraryService : MediaLibraryService() {

    private var player: ExoPlayer? = null
    private var session: MediaLibrarySession? = null
    private val sources = StationSources(this) { id -> scope.launch { turnedOutHls(id) } }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val sessionId = UUID.randomUUID().toString()
    private var wasEnabled = true
    private var allowedAll = false
    private var hidNames: Boolean? = null

    /** The folders of a long list that somebody has looked at. */
    private val parts = ConcurrentHashMap.newKeySet<String>()
    private val notification by lazy { CarNotification(this) }

    /** The library is locked, and nothing that the session has names a station: all that its items say. */
    private var neutral: MediaMetadata? = null
    private val naming = Mutex()

    /** The item whose title is a song now, as it was before. */
    private var original: MediaItem? = null

    /**
     * Last raw ICY title we surfaced to the session. Used to de-duplicate
     * repeated `onMetadata` callbacks for the same track — ExoPlayer can
     * deliver the same IcyInfo multiple times, and `replaceMediaItem` on
     * every hit would thrash Android Auto's "now playing" UI.
     */
    private var currentIcyTitle: String? = null

    @Volatile private var isLiveStream: Boolean = false

    /** Waits to connect again to the station that was lost. */
    private var retry: Job? = null
    private var lostAt = 0L
    /** The user has paused, or the station of the error is gone. The player itself keeps the error until it loads again. */
    private var isErrorOver = false
    /** Another app has the sound for a moment while [waitFocus] is held. */
    private var isInterrupted = false
    private var holdsWaitFocus = false
    /** For a wait in which the player had to be stopped, because it gives the sound away then. */
    private val waitFocus by lazy {
        AudioFocusRequestCompat.Builder(AudioManagerCompat.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributesCompat.Builder()
                    .setUsage(AudioAttributesCompat.USAGE_MEDIA)
                    .setContentType(AudioAttributesCompat.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setOnAudioFocusChangeListener { change ->
                when (change) {
                    AudioManager.AUDIOFOCUS_LOSS -> if (holdsWaitFocus) player?.pause()
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> isInterrupted = true
                    AudioManager.AUDIOFOCUS_GAIN -> isInterrupted = false
                }
            }
            .build()
    }
    // Since it was chosen or play was pressed. One that never came has an error, not a loss.
    private var hasPlayed = false

    private val backgroundExecutor: Executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "DeutsiaAuto-DB").apply { isDaemon = true }
    }

    override fun onCreate() {
        super.onCreate()
        I2PRadioApplication.startUp(this)
        // Android drops the service of a component that is switched off without onDestroy. Its
        // session would still be there, and a second one with the same id is a crash.
        running?.close()
        running = this
        HiddenSettings.hold(this)
        allowedAll = PreferencesHelper.isAndroidAutoProxyStationsAllowed(this)
        ensureNotificationChannel()

        val exoPlayer = ExoPlayer.Builder(this)
            .setMediaSourceFactory(sources)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .setUsage(C.USAGE_MEDIA)
                    .build(),
                /* handleAudioFocus = */ true
            )
            .setHandleAudioBecomingNoisy(true)
            // Or Android gets a report of everything that is played.
            .setUsePlatformDiagnostics(false)
            .build()
        val sessionPlayer = LiveAwarePlayer(
            exoPlayer, ::explained, isLost = { retry != null }, isErrorOver = { isErrorOver }, endWait = ::endWait,
            isBare = LibraryLock.isEncrypted(this), words = { neutral }
        ) { isLiveStream }
        exoPlayer.addListener(object : Player.Listener {
            override fun onMetadata(metadata: Metadata) {
                for (i in 0 until metadata.length()) {
                    val entry = metadata.get(i)
                    if (entry is IcyInfo) {
                        val raw = entry.title?.trim().orEmpty()
                        if (raw.isBlank() || raw == currentIcyTitle) continue
                        currentIcyTitle = raw
                        showSong()
                    }
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (!isPlaying) return
                hasPlayed = true
                lostAt = 0L
                showSong()
            }

            override fun onPlayerErrorChanged(error: PlaybackException?) {
                isErrorOver = false
                if (error == null) return
                val isLoss = error.errorCode in 2000..2999 || error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW
                val missesProxy = exoPlayer.currentMediaItem?.mediaId?.let(sources::missesProxy) == true
                if (isLoss && hasPlayed && exoPlayer.playWhenReady && !missesProxy) reconnect()
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                endWay()
                // As it is now: it may connect again already.
                if (exoPlayer.playbackState == Player.STATE_IDLE) sources.hangUp()
            }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                endWay()
                if (playWhenReady) return
                if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) return itemEnded()
                if (retry != null) isErrorOver = true
                // Another app took the sound during a new try, which would go on and end with an error.
                // Or it took it from a live station, or the cable was pulled: play goes on live, not with old sound.
                else if (lostAt != 0L || isLiveNow()) exoPlayer.stop()
                giveUp()
                hasPlayed = false
            }

            /** A call is over. As on the phone, a live station goes on live and not with what came before the call. */
            override fun onPlaybackSuppressionReasonChanged(reason: Int) {
                if (reason != Player.PLAYBACK_SUPPRESSION_REASON_NONE || !exoPlayer.playWhenReady || retry != null) return
                if (exoPlayer.playbackState != Player.STATE_READY || !isLiveNow()) return
                // As a wait, so that the notification stays.
                retry = scope.launch { connectAgain(exoPlayer) }
                exoPlayer.stop()
            }

            private fun isLiveNow() = exoPlayer.isCurrentMediaItemLive || isLiveStream && exoPlayer.duration == C.TIME_UNSET

            override fun onEvents(player: Player, events: Player.Events) = sessionPlayer.tellOfLoss()

            /** "Through Tor" is only true while it plays. The words come back with the sound. */
            private fun endWay() {
                val state = exoPlayer.playbackState
                val isOver = state == Player.STATE_IDLE || state == Player.STATE_ENDED
                if (exoPlayer.playWhenReady && !isOver) return
                // After a pause that keeps the connection the station does not say its song again.
                if (isOver) currentIcyTitle = null
                restoreOriginal(playing = null)
            }

            override fun onMediaItemTransition(
                mediaItem: androidx.media3.common.MediaItem?,
                reason: Int
            ) {
                currentIcyTitle = null
                val waited = retry != null
                giveUp()
                hasPlayed = false
                // Skipped away from a station that was lost or never came. The player does not load by itself then.
                if (mediaItem != null && exoPlayer.playWhenReady && (waited || exoPlayer.playerError != null)) exoPlayer.prepare()
                restoreOriginal(playing = mediaItem?.mediaId)
                val url = mediaItem?.let(sources::addressOf)?.toString().orEmpty().lowercase()
                val path = url.substringBefore('?')
                isLiveStream = !path.endsWith(".m3u8") && !path.contains(".m3u8") &&
                               !path.endsWith(".mpd")  && !path.contains(".mpd")
            }
        })
        // Wrap around at the ends of the queue when skipping.
        exoPlayer.repeatMode = Player.REPEAT_MODE_ALL
        // A station that hangs up looks like a file that is over, and the next one would play.
        exoPlayer.pauseAtEndOfMediaItems = true
        player = exoPlayer

        val sessionActivity = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        session = MediaLibrarySession.Builder(this, sessionPlayer, LibraryCallback())
            // Nobody can guess it, see onStartCommand.
            .setId(sessionId)
            .setSessionActivity(sessionActivity)
            .build()
        setMediaNotificationProvider(notification)
        scope.launch { PreferencesHelper.changes(this@DeutsiaMediaLibraryService).drop(1).collect { settingsChanged() } }
        scope.launch { RadioDatabase.changes.collect { libraryChanged() } }
        scope.launch { namesChanged() }
    }

    /**
     * The player chose from the address alone how to read this station, and now it has answered.
     * Another item with the same station is read in the right way.
     */
    private fun turnedOutHls(mediaId: String) {
        val player = player ?: return
        val current = player.currentMediaItemIndex
        // The next station is loaded before it plays.
        val index = if (player.currentMediaItem?.mediaId == mediaId) current
            else (0 until player.mediaItemCount).firstOrNull { player.getMediaItemAt(it).mediaId == mediaId } ?: return
        val item = player.getMediaItemAt(index)
        if (!sources.isHls(mediaId) || item.localConfiguration?.mimeType == MimeTypes.APPLICATION_M3U8) return
        val hls = (original?.takeIf { it.mediaId == mediaId } ?: item).buildUpon().setMimeType(MimeTypes.APPLICATION_M3U8).build()
        // Before the old one goes, or the next station would play for a moment.
        player.addMediaItem(index + 1, hls)
        if (index == current) {
            original = null
            player.seekToDefaultPosition(index + 1)
        }
        player.removeMediaItem(index)
    }

    /** The station has hung up, or a file is over. */
    private fun itemEnded() {
        val player = player ?: return
        if (player.duration == C.TIME_UNSET || player.isCurrentMediaItemLive) return reconnect()
        player.seekToNextMediaItem()
        player.play()
    }

    /** Connects to the same station again after a moment, for as long as the phone would do it. */
    private fun reconnect() {
        val player = player ?: return
        endWait()
        val now = SystemClock.elapsedRealtime()
        val isFirst = lostAt == 0L
        if (isFirst) lostAt = now
        val lasts = PreferencesHelper.getReconnectDurationMinutes(this).coerceAtLeast(1) * 60_000L
        if (!PreferencesHelper.isAutoReconnectEnabled(this) || now - lostAt > lasts) {
            // At the end of what came, play would have nothing to go on with.
            if (player.playerError == null) player.stop()
            return giveUp()
        }
        val wait = if (isFirst) FIRST_RETRY_MS else PreferencesHelper.getReconnectIntervalSeconds(this).coerceAtLeast(1) * 1000L
        // First, so that the car hears of a wait and not of an end.
        retry = scope.launch {
            delay(wait)
            // To ask for the sound now would cut off a call or the navigation.
            while (isInterrupted || player.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE) delay(FIRST_RETRY_MS)
            connectAgain(player)
        }
        // After an error the player keeps the sound, and hears itself who else wants it.
        if (player.playerError != null) return
        player.stop()
        player.play()
        isInterrupted = false
        holdsWaitFocus = AudioManagerCompat.requestAudioFocus(getSystemService(AudioManager::class.java), waitFocus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (!holdsWaitFocus) player.pause()
    }

    /** The end of [retry]. */
    private fun connectAgain(player: ExoPlayer) {
        // Still as a part of the wait, or the car hears of the old error or of an end.
        player.seekToDefaultPosition()
        retry = null
        endWait()
        player.prepare()
        // Another call has the sound. It would load all the same, and play would go on with that later.
        if (!player.playWhenReady) player.stop()
    }

    private fun giveUp() {
        endWait()
        lostAt = 0L
    }

    private fun endWait() {
        retry?.cancel()
        retry = null
        isInterrupted = false
        if (!holdsWaitFocus) return
        holdsWaitFocus = false
        AudioManagerCompat.abandonAudioFocusRequest(getSystemService(AudioManager::class.java), waitFocus)
    }

    /** The notification that stands there has the names, or not, until it is made anew. */
    private suspend fun namesChanged() {
        sessionNamesChanged()
        val hides = withContext(Dispatchers.IO) { LockScreenNames.areHidden(this@DeutsiaMediaLibraryService) }
        val before = hidNames
        hidNames = hides
        val session = session ?: return
        if (before == null || before == hides) return
        val player = session.player
        val runs = player.playWhenReady && (player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_BUFFERING)
        try {
            onUpdateNotification(session, runs)
        } catch (e: IllegalStateException) {
            // Android 12 and later: not from the background. It is not in the foreground then, and has no names to lose.
            android.util.Log.w("DeutsiaMediaLibrary", "The notification could not be made anew: ${e.javaClass.simpleName}")
        }
    }

    /**
     * The car, a headset and every app that may see what plays read the session. While an encrypted library is locked it
     * names nothing. The stations play on: only the words of the items change. All at once, because every change sends the
     * whole queue to everybody.
     */
    private suspend fun sessionNamesChanged() = naming.withLock {
        val isLocked = isLocked()
        if (player == null || isLocked == (neutral != null)) return@withLock
        // Until the names are there nothing else is said, or a song would come to stand on an item without a name.
        val known = if (isLocked) emptyMap() else withContext(Dispatchers.IO) { stations().associate { mediaIdOf(it) to stationToMediaItem(it).mediaMetadata } }
        // It may have been locked again
        if (!isLocked && isLocked()) return@withLock
        val player = player ?: return@withLock
        neutral = if (isLocked) neutralWords() else null
        original = null
        val items = (0 until player.mediaItemCount).map { index ->
            val item = player.getMediaItemAt(index)
            (neutral ?: known[item.mediaId])?.let { item.buildUpon().setMediaMetadata(it).build() } ?: item
        }
        if (items.isNotEmpty()) player.replaceMediaItems(0, items.size, items)
        // The car would keep its lists. After a login the library itself tells of them.
        if (isLocked) tellOfLists()
        if (player.isPlaying) showSong()
    }

    private suspend fun isLocked() = withContext(Dispatchers.IO) { LibraryLock.isLocked(this@DeutsiaMediaLibraryService) }

    private fun neutralWords(): MediaMetadata = MediaMetadata.Builder()
        .setTitle(words(R.string.media_hidden_playing))
        .setIsBrowsable(false)
        .setIsPlayable(true)
        .setMediaType(MediaMetadata.MEDIA_TYPE_RADIO_STATION)
        .build()

    /** The one with names and the neutral one are two notifications, see [CarNotification]. Only the last one made stays. */
    override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) {
        try {
            super.onUpdateNotification(session, startInForegroundRequired)
        } finally {
            // Afterwards, because Android does not let go of the one that holds the service in the foreground.
            notification.other?.let(getSystemService(NotificationManager::class.java)::cancel)
        }
    }

    /**
     * What waits or plays has the address and the route that its station had. One that has another
     * now goes on with that, as on the phone. One that is gone, or not for the car any more, ends.
     */
    private suspend fun libraryChanged() {
        sessionNamesChanged()
        // Also after a login: until then the car had empty lists.
        tellOfLists()
        // What plays comes first.
        val ids = player?.run { listOfNotNull(currentMediaItem?.mediaId) + (0 until mediaItemCount).map { getMediaItemAt(it).mediaId } }.orEmpty()
        if (ids.isEmpty()) return
        val changed = withContext(Dispatchers.IO) {
            ids.distinct().mapNotNull { id ->
                try {
                    if (sources.isAsPrepared(id)) null else id to findStation(id)?.let { it to playable(it) }
                } catch (e: IllegalStateException) {
                    // Locked in between. It stays in the queue, but connects no more until this is asked again after the next login.
                    sources.doubt(id)
                    null
                }
            }.toMap()
        }
        player?.run {
            if (currentMediaItem?.mediaId?.let(sources::isDoubted) != true) return@run
            // It may have been moved to Tor.
            pause()
            stop()
        }
        if (changed.isEmpty()) return
        val player = player ?: return
        if (original?.mediaId in changed) original = null
        // Skipping never leads from a direct station to one with a proxy.
        val waiting = changed.mapValues { (_, now) -> now?.takeUnless { AndroidAutoProxyHttp.needsProxy(it.first) }?.second }
        val index = player.currentMediaItemIndex
        // First what waits, or a station that is gone or is on Tor now would come next. The later ones first, so that the index stays.
        replaceWaiting(player, index + 1, player.mediaItemCount, waiting)
        replaceWaiting(player, 0, index, waiting)
        val id = player.currentMediaItem?.mediaId
        if (id !in changed) return
        val now = changed[id]
        val current = player.currentMediaItemIndex
        if (now == null) {
            giveUp()
            // Or the next station would start.
            player.pause()
            player.stop()
            isErrorOver = true
            return player.removeMediaItem(current)
        }
        // One that has failed, maybe hours ago, does not start by itself.
        if (player.playerError != null && retry == null) {
            player.pause()
            isErrorOver = true
        }
        if (!player.playWhenReady) player.stop()
        if (waiting[id] != null) {
            // Before the old one goes, or the next station would play for a moment.
            player.addMediaItem(current + 1, now.second.named())
            player.seekToDefaultPosition(current + 1)
            player.removeMediaItem(current)
        } else player.setMediaItem(now.second.named())
    }

    /** All at once, because every change sends the whole queue to everybody. @param news by the id, null for one that has to go */
    private fun replaceWaiting(player: ExoPlayer, from: Int, to: Int, news: Map<String, MediaItem?>) {
        val changed = (from until to).filter { player.getMediaItemAt(it).mediaId in news }
        val first = changed.firstOrNull() ?: return
        val end = changed.last() + 1
        val items = (first until end).mapNotNull { index -> player.getMediaItemAt(index).let { if (it.mediaId in news) news[it.mediaId]?.named() else it } }
        if (items.isEmpty()) player.removeMediaItems(first, end) else player.replaceMediaItems(first, end, items)
    }

    private fun MediaItem.named() = neutral?.let { buildUpon().setMediaMetadata(it).build() } ?: this

    /** The component is switched off then too, but that does not end a service that a car holds. */
    private suspend fun settingsChanged() {
        namesChanged()
        val player = player ?: return
        val allowsAll = PreferencesHelper.isAndroidAutoProxyStationsAllowed(this)
        val enabled = AndroidAutoComponentManager.isEffectivelyEnabled(this)
        val playsProxied = player.currentMediaItem?.mediaId?.let(sources::isProxied) == true
        if (!enabled || (playsProxied && !allowsAll)) {
            giveUp()
            player.stop()
            player.clearMediaItems()
        }
        if (enabled == wasEnabled && allowsAll == allowedAll) return
        wasEnabled = enabled
        allowedAll = allowsAll
        session?.notifyChildrenChanged(ROOT_ID, Int.MAX_VALUE, null)
        tellOfLists()
        if (!enabled) stopSelf()
    }

    /** A station that is not playing any more has its own name again, not that of its last song. */
    private fun restoreOriginal(playing: String?) {
        val item = original?.takeIf { it.mediaId != playing } ?: return
        original = null
        val player = player ?: return
        val index = (0 until player.mediaItemCount).firstOrNull { player.getMediaItemAt(it).mediaId == item.mediaId } ?: return
        player.replaceMediaItem(index, item)
    }

    /** The words for the driver, who otherwise reads only "Source error". */
    private fun explained(error: PlaybackException): PlaybackException {
        val item = player?.currentMediaItem ?: return error
        val name = (original?.takeIf { it.mediaId == item.mediaId } ?: item).mediaMetadata.albumTitle ?: return error
        val texts = LocaleHelper.applyLanguage(this)
        // A station that is gone is not the fault of Tor, which may well be one that this app does not run.
        if (!sources.missesProxy(item.mediaId)) return error
        val words = when (sources.wayOf(item.mediaId)) {
            // It stays in the session when the library is locked.
            ProxyType.TOR -> if (LibraryLock.isEncrypted(this)) texts.getString(R.string.route_tor_failed) else texts.getString(R.string.mini_needs_tor, name)
            ProxyType.I2P -> texts.getString(R.string.player_i2p_missing)
            else -> return error
        }
        return PlaybackException(words, error, error.errorCode)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? =
        session

    /** Every app can send the intent of a media button here. Those of the notification and of the system name the session. */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val known = intent?.takeIf { it.data?.pathSegments?.contains(sessionId) == true }
        if (intent != null && known == null && !isInForeground()) answerStart(startId)
        return super.onStartCommand(known, flags, startId)
    }

    @Suppress("DEPRECATION") // Android still tells an app about its own services.
    private fun isInForeground() = getSystemService(ActivityManager::class.java).getRunningServices(Int.MAX_VALUE)
        .any { it.foreground && it.service.className == javaClass.name && it.service.packageName == packageName }

    /** Android ends the app if a service that was started like this never comes to the foreground, as by the button of an old notification. */
    private fun answerStart(startId: Int) {
        val texts = LocaleHelper.applyLanguage(this)
        val shortly = NotificationCompat.Builder(this, AA_NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_media_radio)
            .setContentTitle(texts.getString(R.string.app_name))
            .setSilent(true)
            .build()
        try {
            startForeground(NOTIFICATION_ID_START, shortly)
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        } catch (e: IllegalStateException) {
            // Android 12 and later: it was started in the usual way, from the background. Nothing is expected then.
            android.util.Log.w("DeutsiaMediaLibrary", "Not started for the foreground: ${e.javaClass.simpleName}")
        }
        // A paused station stays.
        if (player?.mediaItemCount == 0) stopSelf(startId)
    }

    override fun onDestroy() {
        close()
        super.onDestroy()
    }

    private fun close() {
        if (running === this) running = null
        HiddenSettings.release(this)
        scope.cancel()
        giveUp()
        CarPictures.guests.clear()
        session?.run {
            player.release()
            release()
        }
        sources.hangUp()
        session = null
        player = null
    }

    private inner class LibraryCallback : MediaLibrarySession.Callback {

        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            val guest = CarGuests.of(this@DeutsiaMediaLibraryService, controller.packageName, controller.uid)
            if (guest == CarGuest.EVERYTHING) CarPictures.guests += controller.uid
            return when (guest) {
                CarGuest.NOBODY -> MediaSession.ConnectionResult.reject()
                CarGuest.CONTROLS -> MediaSession.ConnectionResult.accept(
                    MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS, MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS
                )
                CarGuest.EVERYTHING -> super.onConnect(session, controller)
            }
        }

        /**
         * The first thing Android Auto does after binding is request the
         * library root, so this is the cleanest hook for "AA just connected
         * for the first time". We piggy-back the Moment-2 notification on
         * it. Identifying the caller by package name distinguishes AA from
         * the in-app player, the DHU test harness, etc.
         */
        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<MediaItem>> {
            if (browser.packageName == CarGuests.ANDROID_AUTO) {
                maybePostFirstConnectNotification()
            }
            return Futures.immediateFuture(LibraryResult.ofItem(buildRoot(), params))
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val callable = Callable<LibraryResult<MediaItem>> {
                val item = when {
                    mediaId == ROOT_ID -> buildRoot()
                    mediaId == NODE_FAVORITES -> buildBrowsableFolder(
                        id = NODE_FAVORITES,
                        title = words(R.string.auto_node_favorites)
                    )
                    mediaId == NODE_ALL -> buildBrowsableFolder(
                        id = NODE_ALL,
                        title = words(R.string.auto_node_all_stations)
                    )
                    mediaId.startsWith(STATION_PREFIX) -> loadStationItem(mediaId)
                    '/' in mediaId -> childrenOf(mediaId.substringBefore('/')).firstOrNull { it.mediaId == mediaId }
                    else -> null
                }
                if (item == null) {
                    LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE)
                } else {
                    LibraryResult.ofItem(item, null)
                }
            }
            return Futures.submit(callable, backgroundExecutor)
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val callable = Callable<LibraryResult<ImmutableList<MediaItem>>> {
                val children = childrenOf(parentId)
                // More than a page ends the app. As a Long, because the size is often the largest number there is.
                val before = (page.toLong() * pageSize).coerceAtMost(children.size.toLong()).toInt()
                LibraryResult.ofItemList(ImmutableList.copyOf(children.drop(before).take(pageSize)), params)
            }
            return Futures.submit(callable, backgroundExecutor)
        }

        /**
         * Android Auto hands us back the items of the browse tree. Only their station id counts:
         * the address and the route come from the library, and the consents are asked again.
         */
        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>
        ): ListenableFuture<MutableList<MediaItem>> = Futures.submit(
            Callable { mediaItems.mapNotNull { item -> loadStation(item.mediaId)?.let(::playable) }.toMutableList() },
            backgroundExecutor
        )

        /**
         * When a station is chosen to play, expand it into the full custom-order
         * queue (direct stations only) so the car's next/previous buttons skip
         * through the library. Stations with a proxy play on their own.
         */
        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val callable = Callable<MediaSession.MediaItemsWithStartPosition> {
                val chosen = (mediaItems.getOrNull(startIndex) ?: mediaItems.firstOrNull())?.let { loadStation(it.mediaId) }
                if (chosen == null) {
                    // An empty list ends what plays. A car may ask for this after a spoken wish, or while the library
                    // is locked. Newer controllers show their own list at once, and crash if it is refused.
                    if (controller.controllerVersion == MediaSession.ControllerInfo.LEGACY_CONTROLLER_VERSION) throw IllegalArgumentException("No such station")
                    return@Callable MediaSession.MediaItemsWithStartPosition(emptyList(), 0, startPositionMs)
                }
                FirstLogos.played(this@DeutsiaMediaLibraryService, chosen.coverArtUri)
                val queue = queueStations()
                val index = queue.indexOfFirst { it.id == chosen.id }
                val stations = if (index >= 0) queue else listOf(chosen)
                MediaSession.MediaItemsWithStartPosition(stations.map(::playable), maxOf(index, 0), startPositionMs)
            }
            return Futures.submit(callable, backgroundExecutor)
        }
    }

    // -----------------------------------------------------------------------
    // Browse tree construction
    // -----------------------------------------------------------------------

    /** In the language that was chosen in the app. */
    private fun words(id: Int) = LocaleHelper.applyLanguage(this).getString(id)

    private fun buildRoot(): MediaItem {
        val metadata = MediaMetadata.Builder()
            .setTitle(getString(R.string.app_name))
            .setIsBrowsable(true)
            .setIsPlayable(false)
            .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
            .build()
        return MediaItem.Builder()
            .setMediaId(ROOT_ID)
            .setMediaMetadata(metadata)
            .build()
    }

    private fun buildBrowsableFolder(id: String, title: String): MediaItem {
        val metadata = MediaMetadata.Builder()
            .setTitle(title)
            .setIsBrowsable(true)
            .setIsPlayable(false)
            .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_RADIO_STATIONS)
            .build()
        return MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(metadata)
            .build()
    }

    private fun rootChildren(): List<MediaItem> = listOf(
        buildBrowsableFolder(NODE_FAVORITES, words(R.string.auto_node_favorites)),
        buildBrowsableFolder(NODE_ALL, words(R.string.auto_node_all_stations))
    )

    /** Null while it is locked or can't be opened. The car then sees empty lists. */
    private fun libraryOrNull(): RadioDao? = try {
        // It is locked a moment before it is closed, and the car asks at once.
        if (LibraryLock.isLocked(this)) null else RadioDatabase.getDatabase(this).radioDao()
    } catch (e: IllegalStateException) {
        android.util.Log.w("DeutsiaMediaLibrary", "The library is not open: ${e.javaClass.simpleName}")
        null
    }

    /** In the order of the library, which is also that of the skip queue. */
    private fun stations(): List<RadioStation> {
        val dao = libraryOrNull() ?: return emptyList()
        return kotlinx.coroutines.runBlocking { dao.getStationsByCustomOrderSync() }
            .filter { AndroidAutoProxyHttp.isAllowed(this, it) }
    }

    private fun childrenOf(node: String): List<MediaItem> = when (node.substringBefore('/')) {
        ROOT_ID -> rootChildren()
        NODE_FAVORITES -> stationsAsItems(node, stations().filter { it.isLiked })
        NODE_ALL -> stationsAsItems(node, stations())
        else -> emptyList()
    }

    /** A list that is too large for Android is cut off without a word, so a long one has folders, such as "301 – 600". */
    private fun stationsAsItems(node: String, all: List<RadioStation>): List<MediaItem> {
        val first = node.substringAfter('/', "").toIntOrNull()
        if (first != null) {
            parts += node
            return all.drop(first - 1).take(FOLDER_SIZE).map(::stationToMediaItem)
        }
        if (all.size <= FOLDER_SIZE) return all.map(::stationToMediaItem)
        return (1..all.size step FOLDER_SIZE).map { buildBrowsableFolder("$node/$it", "$it – ${minOf(it + FOLDER_SIZE - 1, all.size)}") }
    }

    private fun tellOfLists() {
        for (node in listOf(NODE_FAVORITES, NODE_ALL) + parts) session?.notifyChildrenChanged(node, Int.MAX_VALUE, null)
    }

    /**
     * The station of a media id, if it may be shown and played now. Asked again for every play
     * request, because the car can still have an item from before a consent was taken back.
     */
    private fun loadStation(mediaId: String): RadioStation? = try {
        findStation(mediaId)
    } catch (e: IllegalStateException) {
        android.util.Log.w("DeutsiaMediaLibrary", "The library is not open: ${e.javaClass.simpleName}")
        null
    }

    /** @throws IllegalStateException while the library is locked or can't be opened */
    private fun findStation(mediaId: String): RadioStation? {
        if (!mediaId.startsWith(STATION_PREFIX)) return null
        val id = mediaId.removePrefix(STATION_PREFIX).toLongOrNull()?.let(CarNumbers::stationOf) ?: return null
        val dao = RadioDatabase.getDatabase(this).radioDao()
        return kotlinx.coroutines.runBlocking { dao.getStationById(id) }?.takeIf { AndroidAutoProxyHttp.isAllowed(this, it) }
    }

    private fun mediaIdOf(station: RadioStation) = "$STATION_PREFIX${CarNumbers.of(this, station.id)}"

    private fun loadStationItem(mediaId: String): MediaItem? = loadStation(mediaId)?.let(::stationToMediaItem)

    /** Without those that need a proxy: skipping never leads from a direct station to Tor or back. */
    private fun queueStations(): List<RadioStation> = stations().filterNot(AndroidAutoProxyHttp::needsProxy)

    /** An item to play, with its route ready. */
    private fun playable(station: RadioStation): MediaItem {
        return stationToMediaItem(station, sources.prepare(mediaIdOf(station), station))
    }

    /** @param uri for one to play. With an encrypted library the others have no address. */
    private fun stationToMediaItem(station: RadioStation, uri: Uri? = null): MediaItem {
        val metadata = MediaMetadata.Builder()
            .setTitle(station.name)
            .setSecondLine(station.genre.ifBlank { null })
            .setAlbumTitle(station.name)
            .setIsBrowsable(false)
            .setIsPlayable(true)
            .setMediaType(MediaMetadata.MEDIA_TYPE_RADIO_STATION)
            .setArtworkUri(CarPictures.uriOf(this, station))
        return MediaItem.Builder()
            .setMediaId(mediaIdOf(station))
            .setUri(uri ?: Uri.parse(station.streamUrl).takeUnless { LibraryLock.isEncrypted(this) })
            // Not every address of such a station ends in .m3u8.
            .setMimeType(MimeTypes.APPLICATION_M3U8.takeIf { station.hlsHint })
            .setMediaMetadata(metadata.build())
            .build()
    }

    // -----------------------------------------------------------------------
    // ICY → MediaMetadata plumbing
    // -----------------------------------------------------------------------

    /** Whoever reads the title from the session's description gets the subtitle under it, and never the artist. */
    private fun MediaMetadata.Builder.setSecondLine(text: String?) = setArtist(text).setSubtitle(text)

    private fun showSong() {
        val (artist, title) = currentIcyTitle?.let(SongTitle::split) ?: (null to null)
        updateMediaMetadata(artist, title)
    }

    /**
     * Show the song and how the station comes in, in the words of the notification: the song, and
     * under it the artist, the station and the route. Only called while the station really plays.
     */
    private fun updateMediaMetadata(artist: String?, song: String?) {
        if (neutral != null) return
        val exo = player ?: return
        val index = exo.currentMediaItemIndex
        if (index == C.INDEX_UNSET) return
        val current = exo.currentMediaItem ?: return
        if (original?.mediaId != current.mediaId) original = current
        val base = current.mediaMetadata
        val station = base.albumTitle?.toString().orEmpty()
        val texts = LocaleHelper.applyLanguage(this)
        val way = texts.getString(
            when (sources.wayOf(current.mediaId)) {
                ProxyType.TOR -> R.string.sheet_through_tor
                ProxyType.I2P -> R.string.sheet_through_i2p
                ProxyType.CUSTOM -> R.string.sheet_through_proxy
                ProxyType.NONE -> R.string.way_direct
                null -> return
            }
        )
        val updated = base.buildUpon()
            .setTitle(song ?: station)
            .setSecondLine(
                when {
                    song == null -> way
                    artist.isNullOrBlank() -> texts.getString(R.string.media_two, station, way)
                    else -> texts.getString(R.string.media_three, artist, station, way)
                }
            )
            .build()
        if (updated == base) return
        val newItem = current.buildUpon()
            .setMediaMetadata(updated)
            .build()
        exo.replaceMediaItem(index, newItem)
    }

    // -----------------------------------------------------------------------
    // First-connect notification (Moment 2)
    // -----------------------------------------------------------------------

    private fun maybePostFirstConnectNotification() {
        val ctx = applicationContext
        if (PreferencesHelper.hasAndroidAutoFirstConnectBeenHandled(ctx)) return
        // Mark as handled *before* posting so that even if the post fails
        // (notifications disabled, etc.) we don't keep trying every connect.
        PreferencesHelper.setAndroidAutoFirstConnectHandled(ctx, true)
        postFirstConnectNotification()
    }

    private fun postFirstConnectNotification() {
        ensureNotificationChannel()
        val tapIntent = Intent(this, MainActivity::class.java).apply {
            putExtra(MainActivity.EXTRA_SCROLL_TO_TAB, MainActivity.TAB_SETTINGS)
            putExtra(MainActivity.EXTRA_SETTINGS_SECTION, MainActivity.SETTINGS_SECTION_ANDROID_AUTO)
            // Bring an existing MainActivity to the front rather than stacking.
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            FIRST_CONNECT_REQUEST_CODE,
            tapIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification = NotificationCompat.Builder(this, AA_NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_media_radio)
            .setContentTitle(getString(R.string.aa_first_connect_title))
            .setContentText(getString(R.string.aa_first_connect_text))
            .setStyle(
                NotificationCompat.BigTextStyle()
                    .bigText(getString(R.string.aa_first_connect_text))
            )
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()

        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIFICATION_ID_FIRST_CONNECT, notification)
        } catch (e: SecurityException) {
            // POST_NOTIFICATIONS denied (Android 13+). Nothing to do — the
            // safe defaults (proxy stations hidden) already apply.
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(AA_NOTIFICATION_CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            AA_NOTIFICATION_CHANNEL_ID,
            getString(R.string.aa_notification_channel_name),
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = getString(R.string.aa_notification_channel_description)
        }
        nm.createNotificationChannel(channel)
    }

    companion object {
        /** Only used on the main thread. */
        @SuppressLint("StaticFieldLeak")
        private var running: DeutsiaMediaLibraryService? = null

        private const val ROOT_ID = "root"
        private const val NODE_FAVORITES = "favorites"
        private const val NODE_ALL = "all_stations"
        private const val STATION_PREFIX = "station:"
        /** Some hundred more fit into one answer, but the names can be long. */
        private const val FOLDER_SIZE = 300

        private const val AA_NOTIFICATION_CHANNEL_ID = "deutsia_android_auto"
        private const val NOTIFICATION_ID_FIRST_CONNECT = 4101
        private const val FIRST_CONNECT_REQUEST_CODE = 4102
        // 4102 is the neutral one of CarNotification.
        private const val NOTIFICATION_ID_START = 4103
        private const val FIRST_RETRY_MS = 1_000L

    }
}

/** Gives every station its own client, with its own route. One without a route plays nothing. */
private class StationSources(private val context: Context, private val onHls: (mediaId: String) -> Unit) : MediaSource.Factory {
    private class Prepared(val station: RadioStation, val settings: StationRoute, val route: StreamRoute, val client: OkHttpClient) {
        /** Nobody was at the address of the proxy at the last try. */
        @Volatile var missesProxy = false
        /** The library changed and was locked before this station was looked up. */
        @Volatile var isDoubted = false
        /** The address looks like that of a playlist, but it is the stream, which is asked for again and again. */
        @Volatile var isStreamItself = false
        /** It has answered with HLS, whatever its address looks like. */
        @Volatile var isHls = false
        /** What the item has. Everybody who may see what plays can read that, so with an encrypted library it is a number. */
        var uri: Uri = Uri.parse(station.streamUrl)
    }

    private val prepared = ConcurrentHashMap<String, Prepared>()
    private val calls = OpenCalls()

    /** The player cannot end a wait for a station that has gone silent. */
    fun hangUp() = calls.cancelAll()

    fun isProxied(mediaId: String) = prepared[mediaId]?.station?.let(AndroidAutoProxyHttp::needsProxy) == true
    fun isDoubted(mediaId: String) = prepared[mediaId]?.isDoubted == true
    fun doubt(mediaId: String) { prepared[mediaId]?.isDoubted = true }
    fun isHls(mediaId: String) = prepared[mediaId]?.isHls == true
    fun missesProxy(mediaId: String) = prepared[mediaId]?.missesProxy == true

    /** Null if nothing was let through. */
    fun wayOf(mediaId: String): ProxyType? = when (val route = prepared[mediaId]?.route) {
        is StreamRoute.Proxied -> route.type
        is StreamRoute.Direct -> ProxyType.NONE
        is StreamRoute.Blocked, null -> null
    }

    /** Where the station of [item] is. */
    fun addressOf(item: MediaItem): Uri? {
        val uri = item.localConfiguration?.uri
        return if (uri?.scheme == HIDDEN) prepared[item.mediaId]?.station?.streamUrl?.let(Uri::parse) else uri
    }

    /** Reads the library's passwords, so not on the main thread. @return the address for the item */
    fun prepare(mediaId: String, station: RadioStation): Uri = prepare(mediaId, station, AndroidAutoProxyHttp.settingsOf(context, station)).uri

    private fun prepare(mediaId: String, station: RadioStation, settings: StationRoute): Prepared {
        val route = AndroidAutoProxyHttp.routeOf(context, settings)
        val client = try {
            AndroidAutoProxyHttp.buildClient(context, station, route).newBuilder().eventListener(calls).build()
        } catch (e: IllegalStateException) {
            // A rule for the whole app came in between.
            StreamHttpClient.blocked()
        }
        val new = Prepared(station, settings, route, client)
        // Another one for another address, or the player would go on with what it has loaded
        if (LibraryLock.isEncrypted(context)) new.uri = prepared[mediaId]?.takeIf { it.station.streamUrl == station.streamUrl }?.uri
            ?: Uri.parse("$HIDDEN://station/${UUID.randomUUID()}")
        return new.also { prepared[mediaId] = it }
    }

    /**
     * Whether the library still has the station with this address and proxy.
     *
     * @throws IllegalStateException while an encrypted library is closed
     */
    private fun isInLibrary(was: Prepared): Boolean {
        val now = runBlocking { RadioDatabase.getDatabase(context).radioDao().getStationById(was.station.id) } ?: return false
        return AndroidAutoProxyHttp.settingsOf(context, now).connectsLike(was.settings)
    }

    /** This is asked after a change. Not on the main thread. Throws like [isInLibrary]. */
    fun isAsPrepared(mediaId: String): Boolean {
        val was = prepared[mediaId] ?: return false
        return isInLibrary(was).also { if (it) was.isDoubted = false }
    }

    /** On the thread that loads. Asks anew before every connection, because the queue can be hours old. */
    private fun newCall(mediaId: String, request: Request, readsHls: Boolean): Call {
        val was = prepared[mediaId] ?: return StreamHttpClient.blocked().newCall(request)
        val isSame = try {
            isInLibrary(was)
        } catch (e: IllegalStateException) {
            // Nobody can edit a closed library, and libraryChanged() saw what came before, or doubts it.
            !was.isDoubted
        }
        if (!isSame) return StreamHttpClient.blocked().newCall(request)
        val now = if (AndroidAutoProxyHttp.routeOf(context, was.settings) == was.route) was else prepare(mediaId, was.station, was.settings)
        val proxy = (now.route as? StreamRoute.Proxied)?.proxy ?: return streamCall(mediaId, now, now.client, request, readsHls)
        val client = now.client.newBuilder().apply {
            // The first of all, so that it sees every failure as the player does.
            interceptors().add(0) { chain ->
                try {
                    chain.proceed(chain.request()).also { now.missesProxy = false }
                } catch (e: IOException) {
                    // Java says the same of a proxy that is not there and of one that cannot reach the station.
                    if (!chain.call().isCanceled()) now.missesProxy = !answers(proxy.host, proxy.port)
                    throw e
                }
            }
        }.build()
        return streamCall(mediaId, now, client, request, readsHls)
    }

    /** Over the same route, whether the address is that of the stream or of a playlist. */
    private fun streamCall(mediaId: String, now: Prepared, client: OkHttpClient, request: Request, readsHls: Boolean): Call {
        // Ends this try. The next one is made by who hears of it.
        fun turnsOutHls(): Nothing {
            now.isHls = true
            onHls(mediaId)
            throw IOException("The station sends HLS")
        }
        if (!readsHls && now.isHls) turnsOutHls()
        if (request.url != now.settings.url.toHttpUrlOrNull() || now.isStreamItself) return client.newCall(request)
        val stream = AndroidAutoProxyHttp.streamOf(context, now.settings, now.route, client)
        now.isStreamItself = stream.isHls && stream.url == request.url
        if (readsHls) return client.newCall(request.newBuilder().url(stream.url).build())
        if (stream.isHls) turnsOutHls()
        val watched = client.newBuilder().apply {
            interceptors().add(0) { chain ->
                val response = chain.proceed(chain.request())
                val isHls = try {
                    AndroidAutoProxyHttp.isHls(response)
                } catch (e: IOException) {
                    response.close()
                    throw e
                }
                if (isHls) {
                    response.close()
                    turnsOutHls()
                }
                response
            }
        }.build()
        return watched.newCall(request.newBuilder().url(stream.url).build())
    }

    private fun answers(host: String, port: Int) = try {
        Socket().use { it.connect(InetSocketAddress(host, port), PROXY_ANSWERS_MS) }
        true
    } catch (e: IOException) {
        false
    }

    override fun createMediaSource(mediaItem: MediaItem): MediaSource {
        val uri = addressOf(mediaItem)
        val readsHls = uri != null && Util.inferContentTypeForUriAndMimeType(uri, mediaItem.localConfiguration?.mimeType) == C.CONTENT_TYPE_HLS
        val requests = OkHttpDataSource.Factory(Call.Factory { newCall(mediaItem.mediaId, it, readsHls) })
            .setUserAgent(StreamUserAgent.VALUE)
            .setDefaultRequestProperties(mapOf("Icy-MetaData" to "1"))
        val isHidden = mediaItem.localConfiguration?.uri?.scheme == HIDDEN
        // The source shows its item to everybody too, so only the request gets the address.
        val source = if (!isHidden) requests else ResolvingDataSource.Factory(requests) { if (it.uri.scheme == HIDDEN) it.withUri(uri ?: Uri.EMPTY) else it }
        if (uri != null && Util.inferContentType(uri) == C.CONTENT_TYPE_DASH) return dashSource(source, mediaItem)
        if (readsHls) return HlsMediaSource.Factory(LimitedLists(source)).createMediaSource(mediaItem)
        // Also for a kind that nothing here can play. All direct stations are in the queue, and the library's own choice would end the app.
        return ProgressiveMediaSource.Factory(source, LiveExtractors(uri.takeIf { isHidden })).createMediaSource(mediaItem)
    }

    override fun getSupportedTypes(): IntArray = DefaultMediaSourceFactory(context).supportedTypes
    override fun setDrmSessionManagerProvider(provider: DrmSessionManagerProvider) = this
    override fun setLoadErrorHandlingPolicy(policy: LoadErrorHandlingPolicy) = this

    private companion object {
        const val PROXY_ANSWERS_MS = 3_000
        const val HIDDEN = "hidden"
    }
}

/**
 * The notification on the phone while the car plays. Where names must not be on the lock screen it
 * says only that the radio plays, and without the session: Android shows that on the lock screen
 * with its titles. The car has the names from the session itself.
 */
private class CarNotification(private val service: MediaLibraryService) : MediaNotification.Provider {
    private val usual = DefaultMediaNotificationProvider(service).apply { setSmallIcon(R.drawable.ic_media_radio) }

    /** The id that the last notification did not have. Main thread only. */
    var other: Int? = null
        private set

    override fun createNotification(
        session: MediaSession, customLayout: ImmutableList<CommandButton>,
        actionFactory: MediaNotification.ActionFactory, onChanged: MediaNotification.Provider.Callback
    ): MediaNotification {
        // The picture comes later, with a whole new notification that has the names. By then they may be hidden.
        val normal = usual.createNotification(session, customLayout, actionFactory) {
            if (!LockScreenNames.areHidden(service)) onChanged.onNotificationChanged(it)
        }
        if (!LockScreenNames.areHidden(service)) return normal.also { other = NEUTRAL_ID }
        val texts = LocaleHelper.applyLanguage(service)
        val channel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) normal.notification.channelId else ""
        val plain = NotificationCompat.Builder(service, channel)
            .setSmallIcon(R.drawable.ic_media_radio)
            .setContentTitle(texts.getString(R.string.media_hidden_playing))
            .setContentIntent(session.sessionActivity)
            .setOngoing(true)
            .setShowWhen(false)
            .build()
        other = normal.notificationId
        return MediaNotification(NEUTRAL_ID, plain)
    }

    override fun handleCustomCommand(session: MediaSession, action: String, extras: Bundle) =
        usual.handleCustomCommand(session, action, extras)

    private companion object {
        /**
         * The neutral one is not for media. Android's media panel dismisses a notification that was one
         * for media and is not any more, so under the same id the station would play on without any.
         */
        const val NEUTRAL_ID = 4102
    }
}

internal class LiveAwarePlayer(
    private val inner: ExoPlayer,
    private val explained: (PlaybackException) -> PlaybackException,
    private val isLost: () -> Boolean,
    private val isErrorOver: () -> Boolean,
    private val endWait: () -> Unit,
    /** The library is encrypted: nothing says where the sound comes from. */
    private val isBare: Boolean = false,
    /** All that may be said now. Null if the names may be. */
    private val words: () -> MediaMetadata? = { null },
    private val isLive: () -> Boolean
) : androidx.media3.common.ForwardingPlayer(inner) {
    /** What the session gave, and what listens for it. */
    private val listeners = ConcurrentHashMap<Player.Listener, Player.Listener>()
    private var toldOfLoss = false

    override fun addListener(listener: Player.Listener) = super.addListener(listeners.getOrPut(listener) { if (isBare) quiet(listener) else listener })

    override fun removeListener(listener: Player.Listener) {
        listeners.remove(listener)?.let { super.removeListener(it) }
    }

    /**
     * The session believes what the events say, also what the stream says about itself. Told apart by what they bring, because there
     * are many, and a later version of the library may have more.
     */
    private fun quiet(listener: Player.Listener) = Proxy.newProxyInstance(Player.Listener::class.java.classLoader, arrayOf(Player.Listener::class.java)) { proxy, method, args ->
        when {
            method.name == "equals" -> proxy === args[0]
            method.name == "hashCode" -> System.identityHashCode(proxy)
            else -> try {
                method.invoke(listener, *args.orEmpty().map(::quiet).toTypedArray())
            } catch (e: InvocationTargetException) {
                throw e.targetException
            }
        }
    } as Player.Listener

    private fun quiet(it: Any?): Any? = when {
        !isBare -> it
        // The first name of the cause is that of a server
        it is PlaybackException -> PlaybackException(explained(it).message, null, it.errorCode)
        it is Tracks -> Tracks.EMPTY
        // Not the one of the list, which is always empty
        it is MediaMetadata && it != MediaMetadata.EMPTY -> words() ?: it
        else -> it
    }

    override fun getMediaMetadata() = quiet(inner.mediaMetadata) as MediaMetadata
    override fun getCurrentTracks() = quiet(inner.currentTracks) as Tracks

    /**
     * The session believes what the events say, and for the inner player a wait is an end: the
     * notification would go, and with it the foreground. To be called after every event.
     */
    fun tellOfLoss() {
        val lost = isLost()
        if (!lost && !toldOfLoss) return
        toldOfLoss = lost
        val state = if (lost) STATE_BUFFERING else inner.playbackState
        for (listener in listeners.keys) listener.onPlaybackStateChanged(state)
    }

    override fun getPlayerError(): PlaybackException? = inner.playerError?.takeUnless { isLost() || isErrorOver() }?.let { if (isBare) quiet(it) as PlaybackException else explained(it) }

    /** Without a length there is none. The car would show how long it was heard, of 0:00, also after the pause. */
    override fun getCurrentPosition(): Long = if (hasNoTime()) PlaybackStateCompat.PLAYBACK_POSITION_UNKNOWN else inner.currentPosition
    override fun getBufferedPosition(): Long = if (hasNoTime()) 0 else inner.bufferedPosition
    override fun getDuration(): Long = if (hasNoTime()) C.TIME_UNSET else inner.duration
    override fun getContentDuration(): Long = if (hasNoTime()) C.TIME_UNSET else inner.contentDuration
    // A station that hung up once has the length of what came until then.
    private fun hasNoTime() = inner.duration == C.TIME_UNSET || inner.isCurrentMediaItemLive

    /** A paused live station is stopped. Told as idle, the car closes the player, and its play button is gone. */
    override fun getPlaybackState(): Int {
        val state = inner.playbackState
        if (isLost()) return STATE_BUFFERING
        val isPaused = state == STATE_IDLE && !inner.playWhenReady && inner.mediaItemCount > 0 && playerError == null
        return if (isPaused) STATE_READY else state
    }

    override fun pause() {
        inner.pause()
        if (isLive() || inner.isCurrentMediaItemLive) inner.stop()
    }

    /** The inner player is stopped already while it waits, so nobody would hear of it. */
    override fun stop() {
        if (isLost()) inner.pause()
        inner.stop()
    }

    override fun prepare() {
        endWait()
        inner.prepare()
    }

    override fun play() {
        if (inner.playbackState == STATE_IDLE &&
            inner.mediaItemCount > 0
        ) {
            // From where it was heard to it would connect twice.
            if (hasNoTime()) inner.seekToDefaultPosition()
            prepare()
        }
        inner.play()
    }
}
