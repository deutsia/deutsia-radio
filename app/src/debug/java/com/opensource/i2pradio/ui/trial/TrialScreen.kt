package com.opensource.i2pradio.ui.trial

import androidx.compose.runtime.Composable
import com.opensource.i2pradio.R
import com.opensource.i2pradio.net.LogoOwner
import com.opensource.i2pradio.ui.parts.PlateLook
import com.opensource.i2pradio.ui.parts.PlatePattern
import com.opensource.i2pradio.ui.parts.StationArt
import com.opensource.i2pradio.ui.player.DialStation
import com.opensource.i2pradio.ui.player.Liking
import com.opensource.i2pradio.ui.player.MenuItem
import com.opensource.i2pradio.ui.player.PlayerActions
import com.opensource.i2pradio.ui.player.PlayerScreen
import com.opensource.i2pradio.ui.player.PlayerView
import com.opensource.i2pradio.ui.player.RouteSign
import com.opensource.i2pradio.ui.state.PlayerLook
import com.opensource.i2pradio.ui.state.PlayerUi
import com.opensource.i2pradio.ui.state.RecordLook
import com.opensource.i2pradio.ui.state.RouteStrip
import com.opensource.i2pradio.ui.state.Say
import com.opensource.i2pradio.ui.state.StripAction
import com.opensource.i2pradio.ui.state.StripLook
import com.opensource.i2pradio.ui.state.Way
import com.opensource.i2pradio.ui.state.willUse
import com.opensource.i2pradio.ui.theme.Look
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.ui.theme.StationColor

/** The player of the app with invented stations. */
@Composable
fun TrialScreen(
    player: TrialPlayer,
    dark: Boolean,
    hint: Boolean,
    onTurned: () -> Unit,
    onDark: () -> Unit,
    onClose: () -> Unit,
    limited: Boolean = true
) = RadioTheme(Look(), dark) {
    val station = player.station
    PlayerScreen(
        PlayerView(
            ui = player.words(),
            queue = player.stations.map { DialStation(it.name, it.route) },
            index = player.index,
            pending = player.pending,
            about = station.about,
            color = StationColor.entries[station.cabinet],
            liking = if (player.liked) Liking.YES else Liking.NO,
            hint = hint
        ) { size ->
            StationArt(
                uri = null, owner = LogoOwner(isHidden = false),
                plate = PlateLook(station.initials, StationColor.entries[station.cabinet], PlatePattern.entries[station.pattern]),
                size = size
            )
        },
        PlayerActions(
            close = onClose,
            centre = player::centre,
            fix = { player.centre() },
            release = { onTurned(); player.release(it) },
            skip = player::skip,
            drop = player::dropPending,
            find = { player.show(TrialPhase.PLAYING) },
            like = { player.like(!player.liked) },
            menu = player.menu(onDark)
        ),
        limited = limited
    )
}

private fun TrialPlayer.menu(onDark: () -> Unit) = listOf(5, 38, 200).map { n ->
    MenuItem(Say(R.string.trial_menu_list, n)) { show(TrialPhase.PLAYING, n) }
} + listOf(
    MenuItem(Say(R.string.trial_menu_state, Say(R.string.route_tor_failed))) { show(TrialPhase.BLOCKED) },
    MenuItem(Say(R.string.trial_menu_state, Say(R.string.player_i2p_missing))) { show(TrialPhase.I2P_DOWN) },
    MenuItem(Say(R.string.trial_menu_state, Say(R.string.player_pick))) { show(TrialPhase.NOTHING) },
    MenuItem(Say(R.string.trial_menu_colours), onDark),
    MenuItem(Say(R.string.trial_menu_counts, stops, plays, questions, kept)) {}
)

private fun plain(text: String) = Say(R.string.sheet_name, text)

private fun TrialPlayer.words(): PlayerUi {
    val way = station.route
    val name = plain(station.name)
    val off = PlayerUi(
        PlayerLook.OFF, RouteStrip(StripLook.QUIET, way.sign, way.willUse, Say(R.string.player_not_connected)), way = way,
        title = name, named = true, live = Say(R.string.player_stopped), codec = station.codec
    )
    val nothingSent = Say(R.string.route_nothing_sent)
    return when (phase) {
        TrialPhase.PLAYING -> off.copy(
            look = PlayerLook.ON_AIR,
            route = RouteStrip(
                if (way == Way.DIRECT) StripLook.DIRECT else StripLook.QUIET, way.sign,
                Say(
                    when (way) {
                        Way.TOR -> R.string.sheet_through_tor
                        Way.I2P -> R.string.sheet_through_i2p
                        Way.PROXY -> R.string.sheet_through_proxy
                        else -> R.string.way_direct
                    }
                ),
                Say(if (way.hides) R.string.player_hidden else if (way == Way.PROXY) R.string.player_proxy else R.string.player_direct),
                signHides = way.hides
            ),
            title = if (station.title.isEmpty()) name else plain(station.title), named = station.title.isEmpty(),
            detail = station.artist.ifEmpty { null }?.let(::plain), song = station.title.ifEmpty { null },
            live = Say(R.string.player_live), facts = Say(R.string.player_listening, "1:16:04"),
            stops = true, record = RecordLook.READY
        )
        TrialPhase.CONNECTING -> off.copy(
            look = PlayerLook.CONNECTING,
            route = RouteStrip(StripLook.CONNECTING, RouteSign.CONNECTING, Say(R.string.row_connecting), Say(R.string.route_connecting_detail)),
            detail = Say(R.string.player_waits_station), live = Say(R.string.row_connecting), stops = true
        )
        TrialPhase.STOPPED -> off
        TrialPhase.BLOCKED -> off.copy(
            look = PlayerLook.BLOCKED, showsStrip = true, named = false, live = Say(R.string.way_blocked),
            route = RouteStrip(StripLook.BLOCKED, RouteSign.BLOCKED, Say(R.string.trial_tor_required), nothingSent, StripAction.START_TOR),
            title = Say(R.string.route_tor_failed), detail = Say(R.string.player_rule_waits, Say(R.string.route_all_tor)),
            fix = StripAction.START_TOR
        )
        TrialPhase.I2P_DOWN -> off.copy(
            route = RouteStrip(StripLook.QUIET, RouteSign.I2P, Say(R.string.way_needs_i2p), nothingSent), named = false,
            title = Say(R.string.player_i2p_missing), detail = Say(R.string.player_i2p_missing_detail, "127.0.0.1:4444"),
            fix = StripAction.TRY_AGAIN
        )
        TrialPhase.NOTHING -> PlayerUi(
            PlayerLook.NOTHING, RouteStrip(StripLook.QUIET, RouteSign.OWN, Say(R.string.route_own)), showsStrip = true, way = Way.DIRECT,
            title = Say(R.string.player_pick), detail = Say(R.string.player_pick_detail)
        )
    }
}
