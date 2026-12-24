package com.opensource.i2pradio.ui.state

import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import com.opensource.i2pradio.R
import com.opensource.i2pradio.tor.TorManager.TorState
import com.opensource.i2pradio.ui.player.RouteSign

/** What a button of the route sheet does. */
enum class SheetAction(@param:StringRes val label: Int) {
    START_TOR(R.string.route_start_tor),
    TRY_AGAIN(R.string.sheet_try_again),
    /** Give up waiting for Tor to start. */
    CANCEL(R.string.button_cancel),
    /** Under a Tor rule it asks first. */
    STOP_TOR(R.string.cd_stop),
    GET_INVIZIBLE(R.string.sheet_get_invizible),
    OPEN_INVIZIBLE(R.string.sheet_open_invizible),
    SET_UP_PROXY(R.string.sheet_set_up_proxy),
    EDIT_STATION(R.string.sheet_edit_station)
}

@Immutable
data class SheetLine(val title: Say, val detail: Say? = null, val action: SheetAction? = null)

/** What the strip opens: the same fact in more words, and what can be done about it. */
@Immutable
data class RouteSheet(
    val sign: RouteSign,
    val title: Say,
    val body: List<Say>,
    /** The first one is the way out. */
    val actions: List<SheetAction> = emptyList(),
    /** How the app stands with Tor, unless the title is about that. */
    val tor: SheetLine? = null,
    /** InviZible Pro itself, which opens when it is touched. */
    val invizible: SheetLine? = null,
    /** What the stations that do not play would do. Only without a rule. */
    val others: Boolean = false,
    /** A recording has its own connection, which is named whenever it differs. */
    val recording: Say? = null,
    /** Green, and only while the sign stands for a station or an app that is hidden. */
    val signHides: Boolean = false
)

/** The parts of the sheet that only the phone knows. Times are ready to be shown. */
@Immutable
data class TorFacts(
    /** What the installed app calls itself, null if there is none. */
    val invizible: String? = null,
    val lastConnected: String? = null,
    val startingSince: String? = null,
    /** Tor was there and stopped answering. */
    val wasLost: Boolean = false
)

/** Whether stopping Tor stops everything that the rule sends through it. Then the app asks first. */
val RouteUiState.needsTor get() = rule.needsTor

val AppRule.title
    get() = when (this) {
        AppRule.NONE -> R.string.route_own
        AppRule.TOR -> R.string.route_all_tor
        AppRule.TOR_AND_I2P -> R.string.conn_tor_i2p
        AppRule.PROXY -> R.string.route_all_proxy
        AppRule.PROXY_TOR_AND_I2P -> R.string.route_all_proxy_except
    }

private val RUNNING = setOf(R.string.route_now_tor, R.string.route_now_i2p, R.string.route_now_proxy, R.string.route_now_direct)

/** It starts from the strip, so that the two never say different things. */
fun RouteUiState.sheet(facts: TorFacts = TorFacts()): RouteSheet {
    val strip = strip()
    val ruleName = Say(rule.title)
    val recordingApart = recording?.takeUnless { it != Way.DIRECT && (rule == AppRule.NONE || rule.covers(it)) }
        ?.let { Say(if (it == Way.DIRECT) R.string.route_recording_direct else R.string.route_recording_on) }
    val base = RouteSheet(strip.sign, strip.title, emptyList(), recording = recordingApart)

    val stationNeedsTor = listOfNotNull(now?.let { Say(R.string.sheet_station_needs_tor, it.station) })
    // Who waits because of the rule. Without one it is only the station.
    val waiting = when (rule) {
        AppRule.TOR, AppRule.PROXY -> listOf(Say(R.string.sheet_rule_waits, ruleName), Say(R.string.sheet_no_fallback))
        AppRule.TOR_AND_I2P -> listOf(Say(R.string.sheet_rule_waits_except, ruleName, "I2P"), Say(R.string.sheet_no_fallback))
        // Without the proxy the others wait. Without Tor it is the Tor station, and the others can play.
        AppRule.PROXY_TOR_AND_I2P -> (
            if (strip.action == StripAction.SET_UP_PROXY) listOf(Say(R.string.sheet_rule_waits_except, ruleName, "Tor / I2P"))
            else stationNeedsTor
        ) + Say(R.string.sheet_no_fallback)
        AppRule.NONE -> stationNeedsTor
    }
    // The strip names what goes on although the rest is blocked. A recording has its own line.
    val goesOn = strip.detail?.takeIf {
        it.id in RUNNING || recordingApart == null && (it.id == R.string.route_recording_on || it.id == R.string.route_recording_direct)
    }
    val invizible = facts.invizible?.let {
        SheetLine(
            Say(R.string.sheet_name, it),
            when {
                tor == TorState.STARTING && facts.startingSince != null -> Say(R.string.sheet_started_at, facts.startingSince)
                facts.lastConnected != null -> Say(R.string.sheet_last_connected, facts.lastConnected)
                else -> Say(R.string.sheet_installed)
            }
        )
    }
    val open = if (facts.invizible != null) listOf(SheetAction.OPEN_INVIZIBLE) else emptyList()
    val failure = when {
        tor != TorState.ERROR -> null
        facts.wasLost -> Say(R.string.sheet_tor_lost)
        else -> Say(R.string.sheet_tor_no_answer)
    }

    when (strip.action) {
        StripAction.INSTALL_INVIZIBLE -> return base.copy(
            title = Say(R.string.sheet_missing), body = listOfNotNull(goesOn, Say(R.string.sheet_what_invizible_is)) + waiting,
            actions = listOf(SheetAction.GET_INVIZIBLE)
        )
        StripAction.START_TOR -> return base.copy(
            title = Say(if (failure != null && !facts.wasLost) R.string.sheet_did_not_start else R.string.route_tor_failed),
            body = listOfNotNull(goesOn, failure) + waiting,
            actions = listOf(if (failure != null) SheetAction.TRY_AGAIN else SheetAction.START_TOR) + open,
            invizible = invizible
        )
        StripAction.SET_UP_PROXY -> return base.copy(
            title = Say(R.string.sheet_proxy_missing), body = listOfNotNull(goesOn) + waiting, actions = listOf(SheetAction.SET_UP_PROXY),
            tor = if (rule == AppRule.PROXY_TOR_AND_I2P) torLine(facts) else null
        )
        StripAction.EDIT_STATION -> return base.copy(
            body = listOfNotNull(now?.let { Say(R.string.sheet_station_invalid, it.station) }), actions = listOf(SheetAction.EDIT_STATION)
        )
        // strip() never has the last two, which only the player offers.
        null, StripAction.TRY_AGAIN, StripAction.NEXT_STATION -> Unit
    }
    // A Tor station also finds a Tor that this app does not follow. "Not connected" beside it would puzzle.
    val torOnItsOwn = tor != TorState.CONNECTED && now?.doing == Doing.PLAYING && now.way == Way.TOR
    val torLine = if (rule == AppRule.PROXY || torOnItsOwn) null else torLine(facts)
    if (strip.title.id == R.string.route_tor_starting) return base.copy(
        title = Say(R.string.sheet_starting), body = listOfNotNull(goesOn, Say(R.string.sheet_starting_detail)) + waiting,
        actions = listOf(SheetAction.CANCEL), invizible = invizible
    )
    if (strip.look == StripLook.CONNECTING) return base.copy(
        body = listOf(Say(R.string.route_connecting_detail)), tor = torLine, others = rule == AppRule.NONE
    )
    if (now?.doing == Doing.PLAYING) return base.copy(
        sign = now.way.sign,
        title = Say(
            when (now.way) {
                Way.TOR -> R.string.sheet_through_tor
                Way.I2P -> R.string.sheet_through_i2p
                Way.PROXY -> R.string.sheet_through_proxy
                else -> if (rule == AppRule.NONE) R.string.route_direct else R.string.route_now_direct
            }
        ),
        body = listOf(
            when (now.way) {
                Way.TOR -> Say(R.string.sheet_hidden, now.station, "Tor")
                Way.I2P -> Say(R.string.sheet_hidden, now.station, "I2P")
                Way.PROXY -> Say(R.string.sheet_proxy_sees, now.station)
                else -> Say(R.string.sheet_direct_sees, now.station)
            }
        ),
        tor = torLine, others = rule == AppRule.NONE, signHides = now.way.hides
    )
    val failed = strip.title.id == R.string.route_tor_failed
    return base.copy(
        body = listOfNotNull(
            if (failed) failure else null,
            when (rule) {
                AppRule.NONE -> Say(R.string.sheet_own)
                AppRule.TOR -> Say(R.string.sheet_all_tor)
                AppRule.TOR_AND_I2P -> Say(R.string.sheet_all_tor_i2p)
                AppRule.PROXY -> Say(R.string.sheet_all_proxy)
                AppRule.PROXY_TOR_AND_I2P -> Say(R.string.sheet_all_proxy_except)
            }
        ),
        actions = if (failed) listOf(SheetAction.TRY_AGAIN) + open else emptyList(),
        tor = if (failed) null else torLine, others = rule == AppRule.NONE,
        signHides = strip.look == StripLook.PROTECTED
    )
}

/**
 * How the app stands with Tor, and what can be done about it. [answersAt] is where a Tor was found
 * that the app does not follow. Tor stations play through that, unless a rule needs the one that it follows.
 */
fun RouteUiState.torLine(facts: TorFacts, answersAt: String? = null): SheetLine {
    val title = facts.invizible?.let { Say(R.string.sheet_tor_by, it) } ?: Say(R.string.way_tor)
    if (answersAt != null && !needsTor && (tor == TorState.STOPPED || tor == TorState.INVIZIBLE_NOT_INSTALLED)) {
        return SheetLine(title, Say(R.string.conn_i2p_answers, answersAt), SheetAction.START_TOR)
    }
    return when (tor) {
        TorState.CONNECTED -> SheetLine(
            title, Say(R.string.sheet_tor_running, "${inputs.tor.host}:${inputs.tor.port}"), SheetAction.STOP_TOR
        )
        TorState.STARTING -> SheetLine(title, Say(R.string.route_tor_starting), SheetAction.CANCEL)
        TorState.ERROR -> SheetLine(
            title, Say(if (facts.wasLost) R.string.sheet_tor_lost else R.string.sheet_tor_no_answer), SheetAction.TRY_AGAIN
        )
        TorState.INVIZIBLE_NOT_INSTALLED -> SheetLine(title, Say(R.string.route_invizible_missing), SheetAction.GET_INVIZIBLE)
        TorState.STOPPED -> SheetLine(title, Say(R.string.sheet_tor_not_connected), SheetAction.START_TOR)
    }
}

/** What the person agrees to before Tor stops under a rule. Playback of an I2P station can go on. */
fun RouteUiState.stopQuestion(playing: Boolean): RouteSheet {
    val stops = playing && now?.way != Way.I2P
    return RouteSheet(
        RouteSign.TOR, Say(R.string.sheet_stop_title),
        listOf(
            Say(if (rule == AppRule.TOR) R.string.sheet_stop_all else R.string.sheet_stop_except, Say(rule.title)),
            Say(R.string.sheet_no_fallback), Say(R.string.sheet_invizible_goes_on)
        ),
        signHides = true, actions = if (stops) listOf(SheetAction.STOP_TOR) else emptyList()
    )
}
