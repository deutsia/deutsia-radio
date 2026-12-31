package com.opensource.i2pradio.alarm

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Metadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import androidx.media3.extractor.metadata.icy.IcyHeaders
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.net.BlockReason
import com.opensource.i2pradio.net.OpenCalls
import com.opensource.i2pradio.net.StreamHttpClient
import com.opensource.i2pradio.net.StreamRoute
import com.opensource.i2pradio.net.StreamRouteInputs
import com.opensource.i2pradio.playback.NoThirdPartyApps
import com.opensource.i2pradio.playback.SongTitle
import com.opensource.i2pradio.playback.isFlvCodec
import com.opensource.i2pradio.playback.streamSource
import com.opensource.i2pradio.recording.ScheduleCopyMark
import com.opensource.i2pradio.recording.ScheduledRun
import com.opensource.i2pradio.recording.StoredRoute
import com.opensource.i2pradio.tor.TorManager
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.util.BandwidthTrackingInterceptor
import com.opensource.i2pradio.util.PlaylistResolver
import com.opensource.i2pradio.util.ResolvedStream
import com.opensource.i2pradio.util.StreamResolver
import com.opensource.i2pradio.util.StreamUserAgent
import com.opensource.i2pradio.util.appScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.OkHttpClient
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.math.abs

/** Why the phone sounds and not the station. */
enum class AlarmTrouble {
    /** The alarm has no station. */
    NO_STATION,
    /** It was deleted. */
    STATION_GONE,
    /** The phone was not unlocked since its start, so nothing can be read. */
    PHONE_NOT_UNLOCKED,
    /** The copy of the station can't be read or is behind the library. Nothing is sent then. */
    STATION_UNKNOWN,
    TOR_MISSING,
    I2P_MISSING,
    PROXY_MISSING,
    NOT_ANSWERING
}

/**
 * Keeps the station of an alarm running until [stop], as quietly as [volume] says. The way to it is
 * always that of [StreamRouteInputs]. If there is none, or it fails, this only waits and tries
 * again. Main thread only.
 *
 * @param mayGoDirectAt when to connect to a station that needs neither Tor, I2P nor a proxy, to not use data for nothing
 */
@OptIn(UnstableApi::class)
internal class AlarmStream(
    private val context: Context,
    scope: CoroutineScope,
    private var copy: AlarmStation,
    private val mayGoDirectAt: () -> Long,
    private val onChange: () -> Unit
) {
    var sound = StationSound.CONNECTING
        private set
    /** Since when [sound] is so. */
    var since = now()
        private set
    var trouble: AlarmTrouble? = null
        private set
    /** Where the station belongs. Null until that is known. */
    var network: ProxyType? = null
        private set
    /** The last one of this connection, as artist and title. The artist may be null. */
    var song: Pair<String?, String>? = null
        private set
    /** As the station itself calls it. */
    var genre: String? = null
        private set
    val name: String get() = copy.name
    val plateId: String get() = copy.plateId
    val stationId: Long get() = copy.id

    var volume = 0f
        set(value) {
            field = value
            player?.volume = value
        }

    private var player: ExoPlayer? = null
    private val calls = OpenCalls()
    private val news = Channel<Unit>(Channel.CONFLATED)
    private var torAskedAt: Long? = null
    private var isFromPlaylist = false
    private val job: Job = scope.launch { run() }

    private fun now() = SystemClock.elapsedRealtime()

    fun stop() {
        job.cancel()
        release()
    }

    /** Not once it has given up for good and [newCopy] is another station, or that one after an edit. */
    fun canFollow(newCopy: AlarmStation) = newCopy.id == copy.id && (job.isActive || newCopy == copy)

    /** The station may have been edited, or a rule for the route has changed. */
    fun look(newCopy: AlarmStation) {
        copy = newCopy
        news.trySend(Unit)
    }

    private fun show(sound: StationSound, trouble: AlarmTrouble? = this.trouble) {
        if (sound == this.sound && trouble == this.trouble) return
        if (sound != this.sound) since = now()
        this.sound = sound
        this.trouble = trouble
        onChange()
    }

    private suspend fun run() {
        var failures = 0
        while (true) {
            val station = copy
            if (isFlvCodec(station.codecHint)) return show(StationSound.MISSING, AlarmTrouble.NOT_ANSWERING)
            val route = decide(station, station.station.url)
            network = networkOf(station, route)
            wakeTorFor(route)
            if (route is StreamRoute.Blocked) {
                show(StationSound.MISSING, troubleOf(route))
                sleep(LOOK_MILLIS)
                continue
            }
            val early = mayGoDirectAt() - now()
            if (route == StreamRoute.Direct && early > 0) {
                sleep(minOf(early, LOOK_MILLIS))
                continue
            }
            // After a failure it has to be heard first.
            if (failures == 0) show(StationSound.CONNECTING, null)
            val begun = now()
            val wasCut = try {
                play(station)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Nothing about a station may end the alarm.
                Log.w(TAG, "The station cannot be played: ${e.javaClass.simpleName}")
                false
            }
            release()
            if (wasCut) {
                failures = 0
                show(StationSound.CONNECTING, null)
                continue
            }
            failures = if (sound == StationSound.HEARD || now() - begun > LONG_MILLIS) 1 else failures + 1
            val missing = if (route is StreamRoute.Proxied && !withContext(Dispatchers.IO) { StoredRoute.answers(route) }) troubleOf(route) else null
            show(StationSound.MISSING, missing ?: AlarmTrouble.NOT_ANSWERING)
            // It may name another address since. The known one stays until it does.
            if (isFromPlaylist) PlaylistResolver.forget(station.station.url)
            // It does not want this app, so it is not asked again and again.
            if (missing == null && NoThirdPartyApps.owns(station.station.url)) return
            sleep((FIRST_WAIT_MILLIS shl (failures - 1).coerceIn(0, 3)).coerceAtMost(MAX_WAIT_MILLIS))
        }
    }

    /** Returns when it ends. @return whether it was cut because the way or the station is another now */
    private suspend fun play(station: AlarmStation): Boolean {
        // What an unread playlist leads to is not known.
        val stream = resolve(station)?.takeIf { it.wasResolved } ?: return false
        isFromPlaylist = stream.url != station.station.url
        val route = decide(station, stream.url)
        if (route is StreamRoute.Blocked) return false
        val meter = SoundMeter()
        var hasFailed = false
        val player = build(station, stream.url, stream.hlsDetected || station.hlsHint, route, meter).also { player = it }
        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                // Not the error itself, it can name the address.
                Log.w(TAG, "The station failed: ${error.errorCodeName}")
                hasFailed = true
                news.trySend(Unit)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) {
                    hasFailed = true
                    news.trySend(Unit)
                }
            }

            override fun onMetadata(metadata: Metadata) {
                song = SongTitle.split(SongTitle.linesOf(metadata).lastOrNull() ?: return)
                onChange()
            }

            override fun onTracksChanged(tracks: Tracks) {
                genre = tracks.groups.flatMap { group -> (0 until group.length).mapNotNull { group.getTrackFormat(it).metadata } }
                    .flatMap { sent -> (0 until sent.length()).map(sent::get) }
                    .firstNotNullOfOrNull { (it as? IcyHeaders)?.genre?.trim()?.ifEmpty { null } } ?: return
                onChange()
            }
        })
        player.prepare()
        val patience = if (route is StreamRoute.Proxied) PROXIED_PATIENCE_MILLIS else DIRECT_PATIENCE_MILLIS
        var heardAt = now()
        var lookedAt = now()
        while (true) {
            val hasNews = withTimeoutOrNull(TICK_MILLIS) { news.receive() } != null
            if (hasFailed) return false
            if (hasNews || now() - lookedAt >= LOOK_MILLIS) {
                lookedAt = now()
                if (!copy.station.connectsLike(station.station)) return true
                if (!ScheduledRun.mayStayOpen(route, decide(station, stream.url))) return true
            }
            val lastSound = meter.lastSound
            if (player.isPlaying && lastSound != null && now() - lastSound < SILENCE_MILLIS) {
                heardAt = now()
                show(StationSound.HEARD, null)
            } else {
                if (sound == StationSound.HEARD) show(StationSound.CONNECTING)
                if (now() - heardAt > patience) return false
            }
        }
    }

    private suspend fun resolve(station: AlarmStation): ResolvedStream? = suspendCancellableCoroutine { waiting ->
        val call = AtomicReference<Call>()
        waiting.invokeOnCancellation { call.get()?.cancel() }
        // Not in our scope, which would wait for the answer when it is cancelled.
        appScope.launch(Dispatchers.IO) {
            val stream = StreamResolver.resolveBlocking(
                context, station.station.url, station.station.type, station.station.proxy, station.hlsHint, station.codecHint,
                track = {
                    call.set(it)
                    if (!waiting.isActive) it.cancel()
                }
            ) { waiting.isActive }
            waiting.resume(stream)
        }
    }

    private fun build(station: AlarmStation, url: String, hls: Boolean, route: StreamRoute, meter: SoundMeter): ExoPlayer {
        val timeout = when {
            route !is StreamRoute.Proxied -> 30L
            route.type == ProxyType.CUSTOM -> route.proxy.connectSeconds
            else -> 60L
        }
        val client = OkHttpClient.Builder()
            .eventListener(calls)
            .addInterceptor(BandwidthTrackingInterceptor(context))
            // The rule may change between two pieces of a stream.
            .addInterceptor { chain ->
                if (!ScheduledRun.mayStayOpen(route, decideNow(station, url))) throw IOException("Blocked: the route changed")
                chain.proceed(chain.request())
            }
            .connectTimeout(timeout, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
        val requests = OkHttpDataSource.Factory(StreamHttpClient.apply(client, route).build())
            .setUserAgent(StreamUserAgent.VALUE)
            .setDefaultRequestProperties(mapOf("Icy-MetaData" to "1"))
        val renderers = object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink =
                DefaultAudioSink.Builder(context).setAudioProcessors(arrayOf(TeeAudioProcessor(meter))).build()
        }
        return ExoPlayer.Builder(context, renderers)
            .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(5_000, 15_000, 1_000, 2_000).build())
            // The service sees to the focus. Losing it must not make the alarm silent.
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_ALARM).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), false)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            // Or Android gets a report of everything that is played.
            .setUsePlatformDiagnostics(false)
            .build().apply {
                setMediaSource(streamSource(url, hls, requests))
                volume = this@AlarmStream.volume
                playWhenReady = true
            }
    }

    private fun release() {
        player?.release()
        player = null
        // The player cannot end a wait for a station that has gone silent.
        calls.cancelAll()
        song = null
        genre = null
    }

    private suspend fun decide(station: AlarmStation, url: String): StreamRoute = withContext(Dispatchers.IO) { decideNow(station, url) }

    /** Blocks. A failure to find out is no reason to go another way. */
    private fun decideNow(station: AlarmStation, url: String): StreamRoute = try {
        StoredRoute.check(
            StreamRouteInputs.decide(context, station.station.type, station.station.proxy, url),
            isCurrent = { ScheduleCopyMark.ofAlarms(context).awaitCurrent(StoredRoute.COPY_MILLIS) },
            isStillStored = { AlarmStations.get(context).all().any { it.id == station.id && it.station.connectsLike(station.station) } }
        )
    } catch (e: Exception) {
        Log.w(TAG, "The route is unknown: ${e.javaClass.simpleName}")
        StoredRoute.OUT_OF_DATE
    }

    private fun wakeTorFor(route: StreamRoute) {
        val last = torAskedAt
        if (!StoredRoute.lacksTor(route) || (last != null && now() - last < TOR_MILLIS)) return
        torAskedAt = now()
        // Without the integration the app has nothing to do with Tor. Never opens InviZible's screen.
        if (PreferencesHelper.isEmbeddedTorEnabled(context)) TorManager.start(context) { news.trySend(Unit) }
    }

    private suspend fun sleep(millis: Long) {
        withTimeoutOrNull(millis) { news.receive() }
    }

    /** Where it belongs, also while that can't be reached. */
    private fun networkOf(station: AlarmStation, route: StreamRoute): ProxyType = when {
        route is StreamRoute.Proxied -> route.type
        route === StoredRoute.OUT_OF_DATE -> station.station.type
        route is StreamRoute.Blocked -> when (route.reason) {
            BlockReason.TOR_NOT_CONNECTED -> ProxyType.TOR
            BlockReason.I2P_NEEDED -> ProxyType.I2P
            BlockReason.GLOBAL_PROXY_NOT_CONFIGURED, BlockReason.STATION_PROXY_INVALID -> ProxyType.CUSTOM
            BlockReason.MALFORMED_URL -> station.station.type
        }
        else -> ProxyType.NONE
    }

    private fun troubleOf(route: StreamRoute): AlarmTrouble = when {
        route === StoredRoute.OUT_OF_DATE -> AlarmTrouble.STATION_UNKNOWN
        route is StreamRoute.Blocked -> when (route.reason) {
            BlockReason.TOR_NOT_CONNECTED -> AlarmTrouble.TOR_MISSING
            BlockReason.I2P_NEEDED -> AlarmTrouble.I2P_MISSING
            BlockReason.GLOBAL_PROXY_NOT_CONFIGURED, BlockReason.STATION_PROXY_INVALID -> AlarmTrouble.PROXY_MISSING
            BlockReason.MALFORMED_URL -> AlarmTrouble.NOT_ANSWERING
        }
        route is StreamRoute.Proxied -> when (route.type) {
            ProxyType.TOR -> AlarmTrouble.TOR_MISSING
            ProxyType.I2P -> AlarmTrouble.I2P_MISSING
            else -> AlarmTrouble.PROXY_MISSING
        }
        else -> AlarmTrouble.NOT_ANSWERING
    }

    private companion object {
        const val TAG = "AlarmStream"
        const val TICK_MILLIS = 250L
        const val LOOK_MILLIS = 5_000L
        const val TOR_MILLIS = 60_000L
        const val FIRST_WAIT_MILLIS = 5_000L
        const val MAX_WAIT_MILLIS = 30_000L
        const val LONG_MILLIS = 60_000L
        /** A pause in the programme. After that and [RingSound.GAP_MILLIS] the phone takes over. */
        const val SILENCE_MILLIS = 12_000L
        /** How long to go on with a connection that brings nothing. */
        const val DIRECT_PATIENCE_MILLIS = 30_000L
        const val PROXIED_PATIENCE_MILLIS = 75_000L
    }
}

/** Notices whether there is anything to hear in what is played, before it is turned down. */
@OptIn(UnstableApi::class)
internal class SoundMeter(private val clock: () -> Long = SystemClock::elapsedRealtime) : TeeAudioProcessor.AudioBufferSink {
    @Volatile
    var lastSound: Long? = null
        private set
    private var encoding = C.ENCODING_PCM_16BIT

    override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
        this.encoding = encoding
    }

    override fun handleBuffer(buffer: ByteBuffer) {
        if (isAudible(buffer.duplicate().order(ByteOrder.nativeOrder()))) lastSound = clock()
    }

    private fun isAudible(data: ByteBuffer): Boolean {
        if (encoding != C.ENCODING_PCM_16BIT) {
            // The player only gives 16 bits today. For anything else, all but true silence counts.
            while (data.hasRemaining()) if (data.get() != 0.toByte()) return true
            return false
        }
        while (data.remaining() >= 2) if (abs(data.short.toInt()) >= AUDIBLE) return true
        return false
    }

    companion object {
        /** About -46 dB. Below is the noise of an empty line. */
        const val AUDIBLE = 164
    }
}
