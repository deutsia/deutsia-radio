package com.opensource.i2pradio.ui.state

import android.support.v4.media.session.PlaybackStateCompat
import androidx.compose.runtime.Immutable
import com.opensource.i2pradio.RadioService
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.net.BlockReason
import com.opensource.i2pradio.net.StreamRoute
import com.opensource.i2pradio.recording.RecordingError
import com.opensource.i2pradio.recording.RecordingPhase
import com.opensource.i2pradio.recording.RecordingProgress
import com.opensource.i2pradio.recording.SavedRecording

enum class Phase {
    /** No station was ever chosen. */
    NOTHING,
    STOPPED,
    /** Also paused by the system, see [PlaybackUiState.waitsForSystem]. */
    PAUSED,
    CONNECTING,
    PLAYING,
    /** The sound ran dry for a moment. The radio keeps its colour. */
    BUFFERING,
    RECONNECTING,
    /** Nothing was sent, because the route is not there. */
    BLOCKED,
    FAILED;

    val onAir get() = this == PLAYING || this == BUFFERING
    val connecting get() = this == CONNECTING || this == RECONNECTING

    /** The main button says Stop. */
    val active get() = onAir || connecting
}

enum class PlaybackError(val type: String, val blocks: Boolean = false) {
    TOR_NOT_CONNECTED(RadioService.ERROR_TYPE_TOR_NOT_CONNECTED, blocks = true),
    I2P_NOT_CONNECTED(RadioService.ERROR_TYPE_I2P_NOT_CONNECTED),
    PROXY_NOT_CONFIGURED(RadioService.ERROR_TYPE_CUSTOM_PROXY_NOT_CONFIGURED, blocks = true),
    STATION_PROXY_INVALID(RadioService.ERROR_TYPE_STATION_PROXY_INVALID, blocks = true),
    NEEDS_I2P(RadioService.ERROR_TYPE_NEEDS_I2P, blocks = true),
    GAVE_UP(RadioService.ERROR_TYPE_MAX_RETRIES),
    FAILED(RadioService.ERROR_TYPE_STREAM_FAILED),
    UNSUPPORTED_CODEC(RadioService.ERROR_TYPE_UNSUPPORTED_CODEC),
    PLAYLIST_UNREADABLE(RadioService.ERROR_TYPE_PLAYLIST_UNREADABLE),
    GEOBLOCKED(RadioService.ERROR_TYPE_STATION_GEOBLOCKED),
    GONE(RadioService.ERROR_TYPE_STATION_GONE),
    LOGIN_REQUIRED(RadioService.ERROR_TYPE_STATION_AUTH_REQUIRED),
    NO_APPS(RadioService.ERROR_TYPE_NO_THIRD_PARTY_APPS);

    companion object {
        fun of(type: String?) = entries.firstOrNull { it.type == type } ?: FAILED
    }
}

/** What [RadioService] says about itself at one moment. */
internal data class ServiceReading(
    /** One of the states of [PlaybackStateCompat], as the media session shows it. */
    val published: Int,
    /** What was last asked to play. It has only what the play request says about it. */
    val station: RadioStation? = null,
    /** Until the next start, or until it plays or is stopped. */
    val failure: Failure? = null,
    val reconnecting: Boolean = false,
    val reconnectTry: Int = 0,
    val waitingForFocus: Boolean = false,
    val route: StreamRoute? = null,
    val title: String? = null,
    val artist: String? = null,
    val song: String? = null,
    val bitrate: Int = 0,
    val codec: String? = null,
    val sleepEndsAt: Long = 0,
    /** Wall clock. 0 once the connection is gone, but not while it only ran dry. */
    val playingSince: Long = 0,
    val recording: Recording? = null,
    val lastRecording: RecordingEnd? = null,
    /** Wall clock, 0 while it does not reconnect. */
    val reconnectEndsAt: Long = 0,
    val stopped: Stopped? = null,
    val volume: Float = 1f,
    val muted: Boolean = false,
    /** Whether all requests of this player were encrypted. Null before the first one. */
    val encrypted: Boolean? = null
) {
    data class Failure(val type: String, val codec: String? = null, val at: Long = 0)

    /** How long the last connection had played, 0 if it did not. */
    data class Stopped(val listenedMillis: Long, val byTimer: Boolean = false)
    data class Recording(
        val id: Long, val stationId: Long, val stationName: String, val stationUrl: String, val progress: RecordingProgress
    )
}

/** The running recording. It has its own connection and can be of another station than the player. */
@Immutable
data class RecordingUiState(
    val id: Long,
    val stationName: String,
    /** Whether it is of the station in [PlaybackUiState.station]. */
    val ofThisStation: Boolean,
    val phase: RecordingPhase,
    /** Why it waits, if a route is missing. */
    val waitsFor: BlockReason? = null,
    /** While waiting. Null if that is not known. */
    val goesOnInSameFile: Boolean? = null,
    /** How it is connected. Null when it is not. */
    val way: Way? = null,
    private val lengthBefore: Long = 0,
    private val since: Long = 0
) {
    /** Without the gaps, so it stands still while it waits. [now] is the wall clock. */
    fun lengthAt(now: Long): Long =
        if (phase == RecordingPhase.RECORDING) lengthBefore + (now - since).coerceAtLeast(0) else lengthBefore
}

/** How a recording ended, or that it was refused. With files and an [error] it was cut short. */
@Immutable
data class RecordingEnd(
    val id: Long,
    val stationName: String,
    val lengthMillis: Long = 0,
    val files: List<SavedRecording> = emptyList(),
    val error: RecordingError? = null
)

/** All that the screens know about the radio. */
@Immutable
data class PlaybackUiState(
    val station: RadioStation? = null,
    val phase: Phase = Phase.NOTHING,
    /** The way the service really connected. Null when it is not connected. */
    val way: Way? = null,
    val title: String? = null,
    val artist: String? = null,
    /** The song as the station sent it, when it could not be taken apart. */
    val song: String? = null,
    /** In bits per second, 0 when unknown. */
    val bitrate: Int = 0,
    val codec: String? = null,
    /** Which try of a reconnect this is, from 1. 0 when it is none. */
    val reconnectTry: Int = 0,
    /** Paused for a call or another app, and going on afterwards. */
    val waitsForSystem: Boolean = false,
    /** Wall clock, null when nothing plays. */
    val playingSince: Long? = null,
    /** Wall clock, null without a timer. */
    val sleepEndsAt: Long? = null,
    /** Stays until the next start. While connecting it is only a warning. */
    val error: PlaybackError? = null,
    val badCodec: String? = null,
    /** When [error] came, wall clock. */
    val failedAt: Long = 0,
    /** Null as soon as the user stops it, although its file may not be finished then. */
    val recording: RecordingUiState? = null,
    /** The last one that ended. A screen that shows it as a message must remember its id. */
    val lastRecording: RecordingEnd? = null,
    /** Wall clock, null while it does not reconnect. */
    val reconnectEndsAt: Long? = null,
    /** While [phase] is STOPPED: how long it had played. Null if that is not known. */
    val listenedMillis: Long? = null,
    /** The sleep timer stopped it, not the user. */
    val stoppedByTimer: Boolean = false,
    /** Of this app only, from 0 to 1. It is kept while [muted]. */
    val volume: Float = 1f,
    val muted: Boolean = false,
    /** Whether nobody on the way can read the stream. Null while nothing plays. */
    val encrypted: Boolean? = null
) {
    val silent get() = muted || volume == 0f

    /**
     * The state after the service, null if there is none, and the [stored] station were looked at
     * again. While the service is busy, its own station counts: it can change it by itself.
     */
    internal fun after(service: ServiceReading?, stored: RadioStation?): PlaybackUiState {
        val busy = when (service?.published) {
            null, PlaybackStateCompat.STATE_NONE, PlaybackStateCompat.STATE_STOPPED -> null
            else -> service
        }
        val station = busy?.station?.let { asked ->
            // The one from the service lacks the genre and more, so it is the last choice.
            listOfNotNull(stored, this.station).firstOrNull { it.isSameAs(asked) } ?: asked
        } ?: stored
        val error = busy?.failure?.let { PlaybackError.of(it.type) }
        val next = when (busy?.published) {
            PlaybackStateCompat.STATE_PLAYING -> Phase.PLAYING
            PlaybackStateCompat.STATE_BUFFERING -> when {
                busy.reconnecting -> Phase.RECONNECTING
                busy.playingSince > 0 -> Phase.BUFFERING
                else -> Phase.CONNECTING
            }
            PlaybackStateCompat.STATE_PAUSED -> Phase.PAUSED
            PlaybackStateCompat.STATE_ERROR -> if (error?.blocks == true) Phase.BLOCKED else Phase.FAILED
            else -> if (station == null) Phase.NOTHING else Phase.STOPPED
        }
        return PlaybackUiState(
            station = station,
            phase = next,
            way = service?.route?.way,
            title = service?.title?.ifBlank { null },
            artist = service?.artist?.ifBlank { null },
            song = service?.song?.ifBlank { null },
            bitrate = service?.bitrate ?: 0,
            codec = service?.codec?.takeUnless { it.isBlank() || it == "Unknown" },
            reconnectTry = if (next == Phase.RECONNECTING) (service?.reconnectTry ?: 0).coerceAtLeast(1) else 0,
            waitsForSystem = next == Phase.PAUSED && service?.waitingForFocus == true,
            playingSince = service?.playingSince?.takeIf { it > 0 && next.onAir },
            sleepEndsAt = service?.sleepEndsAt?.takeIf { it > 0 },
            error = error,
            badCodec = busy?.failure?.codec,
            failedAt = busy?.failure?.at ?: 0,
            // Also without a player: a recording can outlast it.
            recording = service?.recording?.let { it.shownBeside(station) },
            lastRecording = service?.lastRecording ?: lastRecording,
            reconnectEndsAt = service?.reconnectEndsAt?.takeIf { it > 0 && next == Phase.RECONNECTING },
            listenedMillis = service?.stopped?.listenedMillis?.takeIf { it > 0 && next == Phase.STOPPED },
            stoppedByTimer = next == Phase.STOPPED && service?.stopped?.byTimer == true,
            volume = service?.volume ?: 1f,
            muted = service?.muted == true,
            encrypted = service?.encrypted?.takeIf { next.onAir }
        )
    }

    /**
     * What the route strip needs. A refusal ends when its reason does, not only at the next start:
     * when [decide] finds a way again, or, if nothing answered at Tor's port, when Tor connected
     * after that. The same goes for a stream that is lost and waits for its route. [torSince] is [com.opensource.i2pradio.tor.TorManager.connectedSince].
     */
    internal fun routeNow(torSince: Long = 0, decide: (RadioStation) -> StreamRoute): RouteNow? = station?.let {
        val route = if (way == null) decide(it) else null
        val refusal = if (phase != Phase.BLOCKED && phase != Phase.RECONNECTING) null else when {
            route is StreamRoute.Blocked -> route.reason
            // The playlist of an ordinary station can lead to I2P.
            error == PlaybackError.NEEDS_I2P && route?.way == Way.TOR -> BlockReason.I2P_NEEDED
            error == PlaybackError.TOR_NOT_CONNECTED && route?.way == Way.TOR && torSince <= failedAt ->
                BlockReason.TOR_NOT_CONNECTED
            else -> null
        }
        val doing = when {
            phase.onAir -> Doing.PLAYING
            refusal != null -> Doing.REFUSED
            phase.connecting -> Doing.CONNECTING
            else -> Doing.NOTHING
        }
        RouteNow(it.name, if (refusal != null) Way.BLOCKED else way ?: route!!.way, doing, refusal)
    }
}

private fun ServiceReading.Recording.shownBeside(station: RadioStation?) = RecordingUiState(
    id = id,
    stationName = stationName,
    ofThisStation = station != null &&
        if (stationId > 0 && station.id > 0) stationId == station.id else stationUrl == station.streamUrl,
    phase = progress.phase,
    waitsFor = progress.waitsFor,
    goesOnInSameFile = progress.goesOnInSameFile,
    way = progress.route?.way,
    lengthBefore = progress.lengthMillis,
    since = progress.since
)

/** A saved station keeps its id when it is edited. One from a directory may not have one yet. */
private fun RadioStation.isSameAs(other: RadioStation) =
    if (id > 0 && other.id > 0) id == other.id else streamUrl == other.streamUrl
