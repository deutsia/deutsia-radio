package com.opensource.i2pradio.ui.state

import androidx.compose.runtime.Immutable
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.net.BlockReason
import com.opensource.i2pradio.net.StreamRoute
import com.opensource.i2pradio.recording.RecordingPhase
import com.opensource.i2pradio.tor.TorManager.TorState
import com.opensource.i2pradio.ui.player.RouteSign

/** Which kind of on or off the radio is: its colour, its edge, its aerial. */
enum class PlayerLook { ON_AIR, CONNECTING, OFF, BLOCKED, NOTHING }

enum class RecordLook {
    /** Nothing plays that could be recorded. */
    NOT_NOW,
    READY, RUNNING, WAITING
}

/** What is written on the radio in one state. Without a Context, so that every state can be tested. */
@Immutable
data class PlayerUi(
    val look: PlayerLook,
    /** The way of the station, or what is in its way. It says "through" only while that is true. */
    val route: RouteStrip,
    /** The strip stands above the radio instead of the words beside the aerial. */
    val showsStrip: Boolean = false,
    /** Whose sign the aerial has. */
    val way: Way,
    val title: Say,
    val detail: Say? = null,
    /** The title is the name of the station, so the place of the name says what it is about. */
    val named: Boolean = false,
    /** The artist and the song, for the clipboard. */
    val song: String? = null,
    val live: Say? = null,
    val facts: Say? = null,
    /** Since when it plays, wall clock. The facts count from here when they have nothing to say. */
    val since: Long? = null,
    val codec: String? = null,
    /** An open or closed padlock, or none: Tor and I2P are said by their name. */
    val encrypted: Boolean? = null,
    /** What a tap on the centre does when it does not stop or play. */
    val fix: StripAction? = null,
    /** The centre stops. */
    val stops: Boolean = false,
    val record: RecordLook = RecordLook.NOT_NOW,
    val silent: Boolean = false
)

private fun plain(text: String) = Say(R.string.sheet_name, text)

/** Whether the station can go on when Tor runs. False once the reason for its refusal has ended. */
fun RouteUiState.waitsForTor() = now?.doing == Doing.REFUSED && now.refusal == BlockReason.TOR_NOT_CONNECTED

/** What becomes of a station that should play when Tor runs. */
enum class TorWish { WAITS, PLAYS, ENDS }

/**
 * The user started Tor in order to hear the station with the address [wanted]. Only that starts it:
 * if its refusal ends in another way, such as a rule that was taken back, it would connect in a way
 * that nobody asked for. [wasStarting]: Tor has begun to start since then.
 */
fun torWish(wanted: String, wasStarting: Boolean, playback: PlaybackUiState, route: RouteUiState): TorWish {
    val station = playback.station
    return when {
        station?.streamUrl != wanted || playback.phase != Phase.BLOCKED || route.tor == TorState.INVIZIBLE_NOT_INSTALLED -> TorWish.ENDS
        !route.waitsForTor() -> if (route.tor == TorState.CONNECTED && route.wayOf(station) == Way.TOR) TorWish.PLAYS else TorWish.ENDS
        // The state is still that of before while Tor has not begun to start.
        wasStarting && route.tor != TorState.STARTING -> TorWish.ENDS
        else -> TorWish.WAITS
    }
}

/**
 * The words of the player. [startsWithTor]: the user asked for Tor in order to hear this station,
 * so it begins by itself as soon as Tor runs. [hasNext]: the list has another station.
 */
fun playerUi(playback: PlaybackUiState, route: RouteUiState, startsWithTor: Boolean = false, hasNext: Boolean = true): PlayerUi {
    val record = when (playback.recording?.phase) {
        null -> if (playback.phase.onAir) RecordLook.READY else RecordLook.NOT_NOW
        RecordingPhase.WAITING -> RecordLook.WAITING
        else -> RecordLook.RUNNING
    }
    val station = playback.station ?: return PlayerUi(
        PlayerLook.NOTHING, route.strip(), showsStrip = true, way = Way.DIRECT,
        title = Say(R.string.player_pick), detail = Say(R.string.player_pick_detail),
        record = record, silent = playback.silent
    )
    val phase = playback.phase
    val way = route.wayOf(station, current = true).takeUnless { it == Way.BLOCKED } ?: route.wayOf(station)
    val name = plain(station.name)
    val refusal = route.now?.takeIf { it.doing == Doing.REFUSED }?.refusal
    val ui = PlayerUi(
        PlayerLook.OFF, route.willUse(way, playback), way = way, title = name, named = true,
        codec = codecText(station.codec, station.bitrate * 1000),
        record = record, silent = playback.silent, stops = phase.active
    )

    if (phase.onAir) return playing(ui, playback, route, station)

    // Also while Tor is down: starting it would not help.
    val lost = (refusal != null || phase == Phase.FAILED) && way == Way.NEEDS_I2P
    if (lost && !phase.active) return ui.copy(
        route = route.needsI2P(Say(R.string.player_tor_cannot)), title = Say(R.string.player_needs_i2p), named = false,
        live = Say(R.string.player_stopped), facts = playback.recording?.let(::aside),
        detail = Say(R.string.player_needs_i2p_detail, Say(route.rule.title)), fix = StripAction.TRY_AGAIN
    )

    if (phase == Phase.RECONNECTING) {
        val recording = playback.recording?.takeIf { it.phase == RecordingPhase.WAITING && it.ofThisStation }
        return ui.copy(
            look = PlayerLook.CONNECTING, route = if (refusal != null && !lost) route.strip() else route.connecting(way),
            showsStrip = refusal != null && !lost && route.strip().look == StripLook.BLOCKED,
            title = Say(R.string.player_lost), named = false, live = Say(R.string.player_reconnecting),
            detail = when {
                recording != null -> Say(
                    when (recording.goesOnInSameFile) {
                        true -> R.string.player_recording_same_file
                        false -> R.string.player_recording_second_file
                        null -> R.string.player_recording_waits_at
                    },
                    lengthText(recording.lengthAt(0))
                )
                lost -> Say(R.string.player_needs_i2p_detail, Say(route.rule.title))
                refusal == BlockReason.TOR_NOT_CONNECTED -> Say(R.string.mini_waits_for_tor, station.name)
                playback.reconnectEndsAt != null ->
                    Say(R.string.player_try, playback.reconnectTry.toString(), At(playback.reconnectEndsAt))
                else -> Say(R.string.mini_reconnecting_try, playback.reconnectTry.toString())
            }
        )
    }

    if (phase == Phase.CONNECTING) return ui.copy(
        look = PlayerLook.CONNECTING, route = route.connecting(way),
        live = Say(R.string.row_connecting), detail = Say(R.string.player_waits_station)
    )

    if (refusal != null) return refused(ui, refusal, route, station, startsWithTor)

    val others = playback.recording?.let(::aside)
    return when (phase) {
        Phase.PAUSED -> ui.copy(
            live = Say(R.string.mini_paused), facts = others,
            detail = if (playback.waitsForSystem) Say(R.string.player_paused_system) else null
        )
        Phase.FAILED -> failed(ui, playback, route, station, hasNext)
        // A refusal whose reason is gone is a station that waits to be played, like a stopped one.
        else -> ui.copy(
            live = Say(R.string.player_stopped), facts = others,
            detail = playback.listenedMillis?.let {
                Say(if (playback.stoppedByTimer) R.string.player_timer_stopped_after else R.string.player_stopped_after, lengthText(it))
            } ?: if (playback.stoppedByTimer) Say(R.string.player_timer_stopped) else null
        )
    }
}

private fun playing(ui: PlayerUi, playback: PlaybackUiState, route: RouteUiState, station: RadioStation): PlayerUi {
    val title = playback.title ?: playback.song
    val way = ui.way
    val dry = playback.phase == Phase.BUFFERING
    return ui.copy(
        look = PlayerLook.ON_AIR,
        route = RouteStrip(
            if (way == Way.DIRECT && route.rule != AppRule.NONE) StripLook.DIRECT else StripLook.QUIET, way.sign,
            Say(
                when (way) {
                    Way.TOR -> R.string.sheet_through_tor
                    Way.I2P -> R.string.sheet_through_i2p
                    Way.PROXY -> R.string.sheet_through_proxy
                    else -> R.string.way_direct
                }
            ),
            route.exposed(way) ?: when (way) {
                Way.TOR, Way.I2P -> Say(R.string.player_hidden)
                Way.PROXY -> Say(R.string.player_proxy)
                // Without a rule it is the usual thing, and the sheet says it.
                else -> if (route.rule == AppRule.NONE) null else Say(R.string.player_direct)
            },
            signHides = way.hides
        ),
        title = title?.let(::plain) ?: ui.title, named = title == null,
        detail = playback.artist?.takeIf { title != null }?.let(::plain),
        song = title?.let { listOfNotNull(playback.artist, it).joinToString(" - ") },
        live = Say(if (dry) R.string.mini_buffering else R.string.player_live),
        facts = playback.recording?.let(::aside) ?: if (playback.silent) Say(R.string.player_muted_here) else null,
        since = playback.playingSince.takeUnless { dry },
        codec = codecText(playback.codec, playback.bitrate) ?: ui.codec,
        encrypted = playback.encrypted.takeUnless { it == true && way.hides || way == Way.I2P }
    )
}

/** What a recording does that the bar cannot say: it waits, or it is of another station. */
private fun aside(recording: RecordingUiState): Say? = when {
    recording.phase == RecordingPhase.WAITING -> Say(
        when (recording.waitsFor) {
            BlockReason.TOR_NOT_CONNECTED -> R.string.player_recording_waits_tor
            else -> R.string.player_recording_waits
        }
    )
    !recording.ofThisStation -> Say(R.string.player_recording_other, recording.stationName)
    else -> null
}

private fun refused(
    ui: PlayerUi, refusal: BlockReason, route: RouteUiState, station: RadioStation, startsWithTor: Boolean
): PlayerUi {
    val strip = route.strip()
    val waits = if (route.rule == AppRule.NONE || route.rule == AppRule.PROXY_TOR_AND_I2P) {
        Say(R.string.sheet_station_needs_tor, station.name)
    } else Say(R.string.player_rule_waits, Say(route.rule.title))
    val blocked = ui.copy(
        look = PlayerLook.BLOCKED, route = strip, showsStrip = strip.look == StripLook.BLOCKED, named = false,
        live = Say(R.string.way_blocked), fix = strip.action ?: StripAction.TRY_AGAIN
    )
    return when (refusal) {
        BlockReason.TOR_NOT_CONNECTED -> when (route.tor) {
            TorState.STARTING -> ui.copy(
                look = PlayerLook.CONNECTING, route = strip, live = Say(R.string.row_connecting),
                detail = if (startsWithTor) Say(R.string.player_waits_tor) else waits, stops = startsWithTor
            )
            TorState.INVIZIBLE_NOT_INSTALLED -> blocked.copy(title = Say(R.string.sheet_missing), detail = Say(R.string.sheet_what_invizible_is))
            else -> blocked.copy(title = Say(R.string.route_tor_failed), detail = waits)
        }
        BlockReason.GLOBAL_PROXY_NOT_CONFIGURED -> blocked.copy(
            title = Say(R.string.sheet_proxy_missing), detail = Say(R.string.player_rule_waits, Say(route.rule.title))
        )
        BlockReason.I2P_NEEDED -> blocked.copy(
            route = route.needsI2P(Say(R.string.player_tor_cannot)), showsStrip = false, live = Say(R.string.player_stopped),
            title = Say(R.string.player_needs_i2p), detail = Say(R.string.player_needs_i2p_detail, Say(route.rule.title))
        )
        else -> blocked.copy(
            title = Say(R.string.route_station_invalid), fix = if (station.id > 0) StripAction.EDIT_STATION else StripAction.TRY_AGAIN
        )
    }
}

private fun failed(ui: PlayerUi, playback: PlaybackUiState, route: RouteUiState, station: RadioStation, hasNext: Boolean): PlayerUi {
    val error = playback.error ?: PlaybackError.FAILED
    val sorry = ui.copy(named = false, live = Say(R.string.player_stopped), facts = playback.recording?.let(::aside))
    if (error == PlaybackError.I2P_NOT_CONNECTED) return sorry.copy(
        route = route.needsI2P(Say(R.string.player_nowhere_else)), title = Say(R.string.player_i2p_missing),
        detail = Say(R.string.player_i2p_missing_detail, route.proxyOf(station)), fix = StripAction.TRY_AGAIN
    )
    return sorry.copy(
        title = when (error) {
            PlaybackError.GAVE_UP -> Say(R.string.player_gave_up)
            PlaybackError.UNSUPPORTED_CODEC ->
                playback.badCodec?.let { Say(R.string.player_bad_codec, it) } ?: Say(R.string.player_no_answer)
            PlaybackError.PLAYLIST_UNREADABLE -> Say(R.string.player_bad_playlist)
            PlaybackError.GEOBLOCKED -> Say(R.string.player_refused)
            PlaybackError.GONE -> Say(R.string.error_station_gone)
            PlaybackError.LOGIN_REQUIRED -> Say(R.string.player_wants_login)
            PlaybackError.NO_APPS -> Say(R.string.error_station_no_apps)
            else -> Say(R.string.player_no_answer)
        },
        fix = when (error) {
            PlaybackError.UNSUPPORTED_CODEC, PlaybackError.NO_APPS -> StripAction.NEXT_STATION.takeIf { hasNext }
            PlaybackError.GONE, PlaybackError.LOGIN_REQUIRED -> StripAction.EDIT_STATION
            else -> StripAction.TRY_AGAIN
        // Only a saved station can be edited, and only it has neighbours.
        }.takeIf { station.id > 0 } ?: StripAction.TRY_AGAIN
    )
}

/** A recording can have another way than the station, and must not hide behind its words. */
private fun RouteUiState.exposed(way: Way?): Say? = when {
    recording == null || recording == way -> null
    recording == Way.DIRECT -> Say(R.string.route_recording_direct)
    else -> Say(R.string.route_recording_on)
}

/** What is said about a station that does not play: in the header, on Previous and Next, and while the dial turns. */
val Way.willUse: Say
    get() = Say(
        when (this) {
            Way.TOR -> R.string.player_will_tor
            Way.I2P -> R.string.player_will_i2p
            Way.PROXY -> R.string.player_will_proxy
            Way.DIRECT -> R.string.route_direct
            Way.BLOCKED -> R.string.way_blocked
            Way.NEEDS_I2P -> R.string.way_needs_i2p
        }
    )

/** The same where a less protected station waits for a yes. Then it has to be said who sees the address. */
val Way.asked: Say
    get() = if (this == Way.DIRECT) Say(R.string.player_direct) else willUse

private fun RouteUiState.willUse(way: Way, playback: PlaybackUiState) = RouteStrip(
    StripLook.QUIET, if (way == Way.NEEDS_I2P) Way.I2P.sign else way.sign,
    // Nothing sees the address while nothing is connected.
    if (way == Way.DIRECT) Say(R.string.way_direct) else way.willUse,
    // A paused player can keep its connection.
    exposed(null) ?: if (playback.way == null) Say(R.string.player_not_connected) else null
)

private fun RouteUiState.connecting(way: Way) =
    RouteStrip(StripLook.CONNECTING, RouteSign.CONNECTING, Say(R.string.row_connecting), exposed(way) ?: way.willUse)

private fun RouteUiState.needsI2P(detail: Say) =
    RouteStrip(StripLook.QUIET, Way.I2P.sign, Say(R.string.way_needs_i2p), exposed(null) ?: detail)

/** Where the I2P app of this station should answer. */
private fun RouteUiState.proxyOf(station: RadioStation): String =
    (inputs.decide(station) as? StreamRoute.Proxied)?.proxy?.let { "${it.host}:${it.port}" }.orEmpty()

/** "MP3 128". Null while nothing is known. The player names some codecs by their parts. */
private fun codecText(codec: String?, bitsPerSecond: Int): String? {
    val name = codec?.trim()?.uppercase()?.let {
        when {
            it.isEmpty() || it == "UNKNOWN" -> null
            it.startsWith("MPEG") -> "MP3"
            it.startsWith("MP4A") -> "AAC"
            it == "RAW" -> "WAV"
            else -> it
        }
    }
    return listOfNotNull(name, (bitsPerSecond / 1000).takeIf { it > 0 }?.toString()).joinToString(" ").ifEmpty { null }
}
