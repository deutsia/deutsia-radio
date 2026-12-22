package com.opensource.i2pradio.ui.state

import android.support.v4.media.session.PlaybackStateCompat
import androidx.compose.runtime.Immutable
import com.opensource.i2pradio.RadioService
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.net.StreamRoute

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
    GAVE_UP(RadioService.ERROR_TYPE_MAX_RETRIES),
    FAILED(RadioService.ERROR_TYPE_STREAM_FAILED),
    UNSUPPORTED_CODEC(RadioService.ERROR_TYPE_UNSUPPORTED_CODEC),
    PLAYLIST_UNREADABLE(RadioService.ERROR_TYPE_PLAYLIST_UNREADABLE),
    GEOBLOCKED(RadioService.ERROR_TYPE_STATION_GEOBLOCKED),
    GONE(RadioService.ERROR_TYPE_STATION_GONE),
    LOGIN_REQUIRED(RadioService.ERROR_TYPE_STATION_AUTH_REQUIRED);

    companion object {
        fun of(type: String?) = entries.firstOrNull { it.type == type } ?: FAILED
    }
}

/** What [RadioService] says about itself at one moment. */
internal data class ServiceReading(
    /** One of the states of [PlaybackStateCompat], as the media session shows it. */
    val published: Int,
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
    val playingSince: Long = 0
)

/**
 * All that the screens know about the radio. Recording is not in here yet: only the
 * RadioViewModel knows about it, until the service reports it itself.
 */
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
    val badCodec: String? = null
) {
    /** The state after the service, null if there is none, and the chosen station were looked at again. */
    internal fun after(service: ServiceReading?, station: RadioStation?): PlaybackUiState {
        val sameStation = station?.streamUrl == this.station?.streamUrl && station?.id == this.station?.id
        val before = if (sameStation) phase else Phase.STOPPED
        val published = service?.published ?: PlaybackStateCompat.STATE_NONE
        val next = when (published) {
            PlaybackStateCompat.STATE_PLAYING -> Phase.PLAYING
            PlaybackStateCompat.STATE_BUFFERING -> when {
                service?.reconnecting == true -> Phase.RECONNECTING
                // Without a route the service connects again, also to the same station.
                before.onAir && service?.route != null -> Phase.BUFFERING
                else -> Phase.CONNECTING
            }
            PlaybackStateCompat.STATE_PAUSED -> Phase.PAUSED
            PlaybackStateCompat.STATE_ERROR -> if (error?.blocks == true) Phase.BLOCKED else Phase.FAILED
            else -> if (station == null) Phase.NOTHING else Phase.STOPPED
        }
        val fresh = !sameStation || next == Phase.PLAYING || next == Phase.STOPPED || next == Phase.NOTHING ||
            (next.connecting && !before.active)
        return PlaybackUiState(
            station = station,
            phase = next,
            way = service?.route?.way,
            title = service?.title?.ifBlank { null },
            artist = service?.artist?.ifBlank { null },
            song = service?.song?.ifBlank { null },
            bitrate = service?.bitrate ?: 0,
            codec = service?.codec?.takeUnless { it.isBlank() || it == "Unknown" },
            reconnectTry = if (next == Phase.RECONNECTING) service?.reconnectTry ?: 0 else 0,
            waitsForSystem = next == Phase.PAUSED && service?.waitingForFocus == true,
            playingSince = service?.playingSince?.takeIf { it > 0 && next.onAir },
            sleepEndsAt = service?.sleepEndsAt?.takeIf { it > 0 },
            error = if (fresh) null else error,
            badCodec = if (fresh) null else badCodec
        )
    }

    /** The service reported [error]. If it already gave up, this says whether it was blocked. */
    internal fun failed(error: PlaybackError, badCodec: String? = null): PlaybackUiState = copy(
        error = error, badCodec = badCodec,
        phase = if (phase == Phase.FAILED || phase == Phase.BLOCKED) {
            if (error.blocks) Phase.BLOCKED else Phase.FAILED
        } else phase
    )

    internal fun routeNow(decide: (RadioStation) -> Way): RouteNow? = station?.let {
        val doing = when {
            phase.onAir -> Doing.PLAYING
            phase.connecting -> Doing.CONNECTING
            phase == Phase.BLOCKED -> Doing.REFUSED
            else -> Doing.NOTHING
        }
        RouteNow(it.name, way ?: decide(it), doing)
    }
}
