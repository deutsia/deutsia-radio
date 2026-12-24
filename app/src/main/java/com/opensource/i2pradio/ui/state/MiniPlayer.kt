package com.opensource.i2pradio.ui.state

import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import com.opensource.i2pradio.R
import com.opensource.i2pradio.net.BlockReason
import com.opensource.i2pradio.tor.TorManager.TorState

enum class MiniButton(@param:StringRes val label: Int) {
    STOP(R.string.cd_stop), PLAY(R.string.notification_action_play), START_TOR(R.string.route_start_tor)
}

/** The words of the mini player. */
@Immutable
data class MiniPlayer(
    /** The song, the state or the station. */
    val title: Say,
    /** Null: what the station is about, its genre and country. */
    val detail: Say?,
    /** Before [detail], with its sign. */
    val way: Way?,
    val button: MiniButton
)

private fun plain(text: String) = Say(R.string.sheet_name, text)

@get:StringRes
val PlaybackError.text
    get() = when (this) {
        PlaybackError.TOR_NOT_CONNECTED -> R.string.error_tor_not_connected
        PlaybackError.I2P_NOT_CONNECTED -> R.string.error_i2p_not_connected
        PlaybackError.PROXY_NOT_CONFIGURED -> R.string.error_custom_proxy_not_configured
        PlaybackError.NEEDS_I2P -> R.string.player_needs_i2p
        PlaybackError.STATION_PROXY_INVALID -> R.string.error_station_proxy_invalid
        PlaybackError.GAVE_UP -> R.string.error_stream_max_retries
        PlaybackError.FAILED -> R.string.error_stream_failed
        PlaybackError.UNSUPPORTED_CODEC -> R.string.error_unsupported_codec
        PlaybackError.PLAYLIST_UNREADABLE -> R.string.error_playlist_unreadable
        PlaybackError.GEOBLOCKED -> R.string.error_station_geoblocked
        PlaybackError.GONE -> R.string.error_station_gone
        PlaybackError.LOGIN_REQUIRED -> R.string.error_station_auth_required
        PlaybackError.NO_APPS -> R.string.error_station_no_apps
    }

fun PlaybackError.say(codec: String?) =
    if (this == PlaybackError.UNSUPPORTED_CODEC) codec?.let { Say(text, it) } ?: Say(R.string.error_stream_failed) else Say(text)

/** Null while no station is chosen. */
fun miniPlayer(playback: PlaybackUiState, route: RouteUiState): MiniPlayer? {
    val station = playback.station ?: return null
    val name = plain(station.name)
    val way = route.wayOf(station, current = true)
    val button = if (playback.phase.active) MiniButton.STOP else MiniButton.PLAY
    val refusal = route.now?.takeIf { it.doing == Doing.REFUSED }?.refusal
    // Tor would not help an I2P station that the rule sends there, so "Start" is not offered.
    if (refusal != null && way == Way.NEEDS_I2P) return MiniPlayer(name, null, way, button)
    if (refusal != null) return when (refusal) {
        BlockReason.TOR_NOT_CONNECTED -> MiniPlayer(
            Say(if (route.tor == TorState.STARTING) R.string.route_tor_starting else R.string.mini_tor_required),
            // Only a stream that was lost goes on by itself.
            Say(if (playback.phase.active) R.string.mini_waits_for_tor else R.string.mini_needs_tor, station.name), null,
            if (!playback.phase.active && route.strip().action == StripAction.START_TOR) MiniButton.START_TOR else button
        )
        BlockReason.GLOBAL_PROXY_NOT_CONFIGURED -> MiniPlayer(Say(R.string.mini_proxy_required), name, null, button)
        BlockReason.I2P_NEEDED -> MiniPlayer(Say(R.string.player_needs_i2p), name, null, button)
        else -> MiniPlayer(Say(R.string.route_station_invalid), name, null, button)
    }
    val song = (playback.title ?: playback.song)?.let(::plain)
    return when (playback.phase) {
        Phase.PLAYING -> MiniPlayer(song ?: name, if (song != null) name else null, way, button)
        Phase.BUFFERING -> MiniPlayer(Say(R.string.mini_buffering), name, way, button)
        Phase.CONNECTING -> MiniPlayer(Say(R.string.row_connecting), name, way, button)
        Phase.RECONNECTING -> MiniPlayer(Say(R.string.mini_reconnecting_try, playback.reconnectTry.toString()), name, way, button)
        Phase.PAUSED -> MiniPlayer(Say(R.string.mini_paused), name, way, button)
        Phase.FAILED -> MiniPlayer((playback.error ?: PlaybackError.FAILED).say(playback.badCodec), name, way, button)
        // A refusal whose reason is gone is a station that waits to be played, like a stopped one.
        Phase.BLOCKED, Phase.STOPPED, Phase.NOTHING -> MiniPlayer(name, null, way, button)
    }
}

/** Minutes until the radio stops, rounded up so that the last one is not 0. */
fun minutesLeft(endsAt: Long, now: Long): Long = ((endsAt - now).coerceAtLeast(0) + 59_999) / 60_000

/** 03:27 or 1:03:27, with digits that every language of the app shows the same way. */
fun lengthText(millis: Long): String {
    val s = millis / 1000
    val head = if (s >= 3600) "${s / 3600}:" else ""
    return head + (s / 60 % 60).toString().padStart(2, '0') + ":" + (s % 60).toString().padStart(2, '0')
}
