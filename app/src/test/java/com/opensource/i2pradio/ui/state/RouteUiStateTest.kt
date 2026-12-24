package com.opensource.i2pradio.ui.state

import android.support.v4.media.session.PlaybackStateCompat.STATE_ERROR
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.net.BlockReason
import com.opensource.i2pradio.net.ForceFlags
import com.opensource.i2pradio.net.ProxySettings
import com.opensource.i2pradio.net.RouteInputs
import com.opensource.i2pradio.net.StreamRoute
import com.opensource.i2pradio.net.TorSnapshot
import com.opensource.i2pradio.tor.TorManager.TorState
import com.opensource.i2pradio.ui.player.RouteSign
import com.opensource.i2pradio.ui.state.Way.BLOCKED
import com.opensource.i2pradio.ui.state.Way.DIRECT
import com.opensource.i2pradio.ui.state.Way.I2P
import com.opensource.i2pradio.ui.state.Way.NEEDS_I2P
import com.opensource.i2pradio.ui.state.Way.PROXY
import com.opensource.i2pradio.ui.state.Way.TOR
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteUiStateTest {

    private val up = TorSnapshot(true, "127.0.0.1", 9050)
    private val proxy = ProxySettings("192.168.1.20", 1080, "SOCKS5")

    private fun flags(rule: AppRule) = ForceFlags(
        torAll = rule == AppRule.TOR, torExceptI2P = rule == AppRule.TOR_AND_I2P,
        customProxy = rule == AppRule.PROXY, customProxyExceptTorI2P = rule == AppRule.PROXY_TOR_AND_I2P
    )

    private fun state(rule: AppRule, torUp: Boolean, now: RouteNow? = null, tor: TorState? = null, global: ProxySettings? = proxy) = RouteUiState(
        RouteInputs(flags(rule), if (torUp) up else TorSnapshot(false, "", -1), torIntegrationEnabled = true, global),
        tor ?: if (torUp) TorState.CONNECTED else TorState.STOPPED, now
    )

    private fun station(url: String, type: ProxyType, host: String = "", port: Int = 0) =
        RadioStation(name = "S", streamUrl = url, proxyType = type.name, useProxy = host.isNotEmpty(), proxyHost = host, proxyPort = port)

    private val web = station("https://radio.invalid/", ProxyType.NONE)
    private val onion = station("http://abc.onion/", ProxyType.TOR)
    private val onionByName = station("http://abc.onion/", ProxyType.NONE)
    private val torWeb = station("https://radio.invalid/", ProxyType.TOR)
    private val i2p = station("http://abc.i2p/", ProxyType.I2P)
    private val i2pByName = station("http://abc.i2p/", ProxyType.NONE)
    private val i2pWeb = station("https://radio.invalid/", ProxyType.I2P)
    private val ownProxy = station("https://radio.invalid/", ProxyType.CUSTOM, "10.0.0.1", 8080)
    private val badProxy = station("https://radio.invalid/", ProxyType.CUSTOM)

    private val stations = listOf(web, onion, onionByName, torWeb, i2p, i2pByName, i2pWeb, ownProxy, badProxy)

    /** What a list says, for each rule in the order of [stations]. */
    private val table = mapOf(
        AppRule.NONE to listOf(DIRECT, TOR, TOR, TOR, I2P, I2P, I2P, PROXY, BLOCKED),
        AppRule.TOR to listOf(TOR, TOR, TOR, TOR, NEEDS_I2P, NEEDS_I2P, TOR, TOR, TOR),
        AppRule.TOR_AND_I2P to listOf(TOR, TOR, TOR, TOR, I2P, I2P, I2P, TOR, TOR),
        AppRule.PROXY to List(9) { PROXY },
        AppRule.PROXY_TOR_AND_I2P to listOf(PROXY, TOR, TOR, TOR, I2P, I2P, I2P, PROXY, PROXY)
    )

    @Test
    fun everyRuleWithEveryStationWithTorUpAndDown() {
        for (rule in AppRule.entries) for (torUp in listOf(true, false)) {
            val state = state(rule, torUp)
            assertEquals("$rule, Tor up: $torUp", table.getValue(rule), stations.map { state.wayOf(it) })
        }
    }

    @Test
    fun whatIsShownIsWhatTheRouterDoes() {
        for (rule in AppRule.entries) for (torUp in listOf(true, false)) for (station in stations) {
            val state = state(rule, torUp)
            val route = state.inputs.decide(station)
            val shown = state.wayOf(station)
            val what = "$rule, Tor up: $torUp, ${station.proxyType} ${station.streamUrl}"
            assertEquals(what, route is StreamRoute.Direct, shown == DIRECT)
            when {
                shown == NEEDS_I2P -> assertEquals(what, StreamRoute.Blocked(BlockReason.I2P_NEEDED), route)
                route is StreamRoute.Blocked -> assertTrue(what, !torUp && shown == TOR || shown == BLOCKED)
                else -> assertEquals(what, route.way, shown)
            }
        }
    }

    @Test
    fun aTorStationWithoutARuleTriesAnotherTorAppWhileInviZibleIsDown() {
        val state = state(AppRule.NONE, torUp = false, tor = TorState.ERROR)
        assertEquals(TOR, state.wayOf(onion))
        assertEquals(R.string.route_tor_failed, state.strip().title.id)
        assertEquals(DIRECT, state.directory)
    }

    @Test
    fun theDirectoriesGoTheWayOfTheRule() {
        assertEquals(
            listOf(DIRECT, TOR, TOR, PROXY, PROXY), AppRule.entries.map { state(it, torUp = true).directory }
        )
        assertEquals(
            listOf(DIRECT, BLOCKED, BLOCKED, PROXY, PROXY), AppRule.entries.map { state(it, torUp = false).directory }
        )
        assertEquals(BLOCKED, state(AppRule.PROXY, torUp = true, global = null).directory)
    }

    @Test
    fun theCurrentStationSaysBlockedAndTheOthersKeepTheirWay() {
        val state = state(AppRule.TOR, torUp = false, RouteNow("S", BLOCKED, Doing.REFUSED))
        assertEquals(BLOCKED, state.wayOf(web, current = true))
        assertEquals(TOR, state.wayOf(web))
        // A rule from after the start does not change how the station that plays is reached.
        val old = state(AppRule.TOR, torUp = true, RouteNow("S", DIRECT, Doing.PLAYING))
        assertEquals(DIRECT, old.wayOf(web, current = true))
    }

    @Test
    fun theMenuOfAStationClaimsNothingThatIsNotInEffect() {
        fun RouteUiState.says(station: RadioStation, current: Boolean = false) = told(station, current).run { listOf(title.id, works, hidden, encrypted) }
        val open = station("http://radio.invalid/", ProxyType.I2P)
        val free = state(AppRule.NONE, torUp = true)
        assertEquals(listOf(R.string.player_will_tor, true, false, true), free.says(onion))
        assertEquals(listOf(R.string.player_will_i2p, true, false, false), free.says(open))
        assertEquals(listOf(R.string.way_direct, true, false, true), free.says(web))
        assertEquals(listOf(R.string.way_blocked, false, false, null), free.says(badProxy))
        // Only what plays goes through Tor.
        val plays = state(AppRule.NONE, torUp = true, RouteNow("S", TOR, Doing.PLAYING))
        assertEquals(listOf(R.string.sheet_through_tor, true, true, true), plays.says(onion, current = true))
        assertEquals(listOf(R.string.player_will_tor, true, false, true), plays.says(torWeb))
        val connects = state(AppRule.NONE, torUp = true, RouteNow("S", TOR, Doing.CONNECTING))
        assertEquals(listOf(R.string.player_will_tor, true, false, true), connects.says(onion, current = true))
        // Without Tor or the proxy that a rule asks for.
        val down = state(AppRule.TOR, torUp = false)
        for (station in listOf(web, onion, torWeb)) assertEquals(listOf(R.string.route_tor_required, false, false, null), down.says(station))
        assertEquals(listOf(R.string.player_needs_i2p, false, false, null), down.says(i2p))
        assertEquals(listOf(R.string.route_proxy_required, false, false, null), state(AppRule.PROXY, torUp = true, global = null).says(web))
        for (rule in AppRule.entries) for (torUp in listOf(true, false)) for (station in stations) {
            val state = state(rule, torUp)
            assertEquals("$rule, Tor up: $torUp, $station", state.inputs.decide(station) !is StreamRoute.Blocked && state.wayOf(station) != NEEDS_I2P, state.told(station, false).works)
        }
    }

    @Test
    fun greenOnlyWhenARuleHidesEverythingIncludingWhatPlays() {
        for (rule in AppRule.entries) for (tor in TorState.entries) for (doing in Doing.entries) for (way in Way.entries) {
            val torUp = tor == TorState.CONNECTED
            val state = state(rule, torUp, RouteNow("S", way, doing), tor)
            for (browsing in listOf(true, false)) if (state.strip(browsing).look == StripLook.PROTECTED) {
                val what = "$rule $tor $doing $way"
                assertTrue(what, rule == AppRule.TOR || rule == AppRule.TOR_AND_I2P)
                assertTrue(what, torUp)
                if (doing == Doing.PLAYING) assertTrue(what, way.hides)
            }
        }
    }

    @Test
    fun aDirectStationIsAlwaysSaid() {
        for (rule in AppRule.entries) for (tor in TorState.entries) {
            val strip = state(rule, tor == TorState.CONNECTED, RouteNow("S", DIRECT, Doing.PLAYING), tor).strip()
            assertTrue(
                "$rule $tor", if (rule == AppRule.NONE) strip.title.id == R.string.route_direct && strip.look == StripLook.QUIET
                else strip.title.id == R.string.route_now_direct && strip.look == StripLook.DIRECT || strip.detail?.id == R.string.route_now_direct
            )
        }
    }

    @Test
    fun aRecordingOnAnotherRouteIsNeverHiddenByTheRule() {
        val ways = listOf(TOR, I2P, PROXY, DIRECT)
        for (rule in AppRule.entries) for (tor in TorState.entries) for (doing in Doing.entries) for (way in ways) for (recording in ways) {
            val what = "$rule $tor $doing $way, recording $recording"
            val strip = state(rule, tor == TorState.CONNECTED, RouteNow("S", way, doing), tor).copy(recording = recording).strip()
            if (strip.look == StripLook.PROTECTED) assertTrue(what, rule.covers(recording) && recording.hides)
            assertNotEquals(what, R.string.route_nothing_sent, strip.detail?.id)
            if (recording == DIRECT) {
                val said = listOf(strip.title.id, strip.detail?.id)
                assertTrue(what, said.any { it == R.string.route_recording_direct || it == R.string.route_now_direct ||
                    // Without a rule nothing is wrong, and the sheet names it.
                    rule == AppRule.NONE && way == DIRECT && (it == R.string.route_direct || it == R.string.route_recording_on) })
                if (rule != AppRule.NONE || way != DIRECT) assertEquals(what, false, strip.folds)
            }
        }
    }

    /** Its rule came later. New stations follow the rule, so nothing may say that they choose. */
    @Test
    fun underARuleARecordingOnAnotherRouteIsNamedAndNoStationHasItsOwnRoute() {
        val ways = listOf(TOR, I2P, PROXY, DIRECT)
        val own = listOf(R.string.route_own, R.string.route_others_own)
        for (rule in AppRule.entries - AppRule.NONE) for (tor in TorState.entries) for (doing in Doing.entries) {
            for (way in ways) for (recording in ways + null) for (browsing in listOf(true, false)) {
                val what = "$rule $tor $doing $way, recording $recording"
                val strip = state(rule, tor == TorState.CONNECTED, RouteNow("S", way, doing), tor).copy(recording = recording).strip(browsing)
                assertTrue("$what: $strip", strip.title.id !in own && strip.detail?.id !in own)
            }
        }
        val silent = state(AppRule.TOR, torUp = true).copy(recording = I2P).strip()
        assertEquals(StripLook.QUIET, silent.look)
        assertEquals(R.string.route_recording_on, silent.title.id)
        assertEquals(I2P.sign, silent.sign)
        val playing = state(AppRule.TOR, torUp = true, RouteNow("S", TOR, Doing.PLAYING)).copy(recording = PROXY).strip()
        assertEquals(StripLook.QUIET, playing.look)
        assertEquals(R.string.route_now_tor, playing.title.id)
        assertEquals(R.string.route_recording_on, playing.detail?.id)
        val proxied = state(AppRule.PROXY, torUp = true, RouteNow("S", PROXY, Doing.PLAYING)).copy(recording = TOR).strip()
        assertEquals(R.string.route_now_proxy, proxied.title.id)
        assertEquals(R.string.route_recording_on, proxied.detail?.id)
    }

    @Test
    fun aRecordingOnTheRouteOfTheRuleChangesNothing() {
        val now = RouteNow("S", TOR, Doing.PLAYING)
        for (rule in listOf(AppRule.NONE, AppRule.TOR, AppRule.TOR_AND_I2P)) {
            assertEquals(state(rule, true, now).strip(), state(rule, true, now).copy(recording = TOR).strip())
        }
        // The usual case: the station that plays is also recorded.
        val direct = state(AppRule.NONE, true, RouteNow("S", DIRECT, Doing.PLAYING))
        assertEquals(direct.strip(), direct.copy(recording = DIRECT).strip())
    }

    @Test
    fun nothingWasSentIsNotSaidWhileSomethingPlays() {
        val playing = state(AppRule.TOR_AND_I2P, torUp = false, RouteNow("S", I2P, Doing.PLAYING)).strip()
        assertEquals(StripLook.BLOCKED, playing.look)
        assertEquals(R.string.route_tor_required_others, playing.title.id)
        assertEquals(R.string.route_now_i2p, playing.detail?.id)
        val silent = state(AppRule.TOR_AND_I2P, torUp = false).strip()
        assertEquals(R.string.route_nothing_sent, silent.detail?.id)
        assertEquals(StripAction.START_TOR, silent.action)
    }

    @Test
    fun eachBlockHasItsFix() {
        val noInviZible = state(AppRule.TOR, torUp = false, tor = TorState.INVIZIBLE_NOT_INSTALLED).strip()
        assertEquals(StripAction.INSTALL_INVIZIBLE, noInviZible.action)
        assertEquals(StripAction.SET_UP_PROXY, state(AppRule.PROXY, torUp = true, global = null).strip().action)
        val badStation = state(AppRule.NONE, torUp = true, RouteNow("S", BLOCKED, Doing.REFUSED, BlockReason.STATION_PROXY_INVALID)).strip()
        assertEquals(StripAction.EDIT_STATION, badStation.action)
        assertEquals(StripLook.CONNECTING, state(AppRule.TOR, torUp = false, tor = TorState.STARTING).strip().look)
    }

    @Test
    fun aStationThatWasRefusedIsAlwaysABlockedStrip() {
        val now = RouteNow("S", BLOCKED, Doing.REFUSED, BlockReason.TOR_NOT_CONNECTED)
        // Nothing answered at the port of Tor. No rule, and a rule whose Tor still counts as connected.
        for (tor in listOf(TorState.STOPPED, TorState.ERROR, TorState.CONNECTED)) {
            val strip = state(AppRule.NONE, tor == TorState.CONNECTED, now, tor).strip()
            assertEquals(StripLook.BLOCKED, strip.look)
            assertEquals(R.string.route_tor_failed, strip.title.id)
            assertEquals(StripAction.START_TOR, strip.action)
        }
        for (rule in listOf(AppRule.TOR, AppRule.TOR_AND_I2P)) {
            val strip = state(rule, torUp = true, now).strip()
            assertEquals(StripLook.BLOCKED, strip.look)
            assertEquals(R.string.route_tor_required, strip.title.id)
        }
        val missing = state(AppRule.NONE, torUp = false, now, TorState.INVIZIBLE_NOT_INSTALLED)
        assertEquals(StripAction.INSTALL_INVIZIBLE, missing.strip().action)
        assertEquals(BLOCKED, missing.wayOf(onion, current = true))
        assertEquals(R.string.route_searches_direct, missing.strip(browsing = true).detail?.id)
        // Only a Tor that starts looks different.
        for (rule in AppRule.entries) for (tor in TorState.entries) for (why in BlockReason.entries - BlockReason.I2P_NEEDED) {
            val look = state(rule, tor == TorState.CONNECTED, now.copy(refusal = why), tor).strip().look
            assertTrue("$rule $tor $why", look == StripLook.BLOCKED || look == StripLook.CONNECTING && tor == TorState.STARTING)
        }
    }

    /** Nothing of it was sent, and everything else still goes through Tor. */
    @Test
    fun aStationThatNeedsI2PDoesNotBlockTheApp() {
        val now = RouteNow("S", BLOCKED, Doing.REFUSED, BlockReason.I2P_NEEDED)
        val strip = state(AppRule.TOR, torUp = true, now).strip()
        assertEquals(StripLook.PROTECTED, strip.look)
        assertEquals(R.string.route_all_tor, strip.title.id)
        // Without Tor that is what the strip says, also then.
        assertEquals(R.string.route_tor_required, state(AppRule.TOR, torUp = false, now).strip().title.id)
    }

    @Test
    fun aTorThatTheAppDoesNotFollowIsNamed() {
        val at = "127.0.0.1:9050"
        for (tor in listOf(TorState.STOPPED, TorState.INVIZIBLE_NOT_INSTALLED)) {
            val state = state(AppRule.NONE, torUp = false, tor = tor)
            assertEquals(Say(R.string.conn_i2p_answers, at), state.torLine(TorFacts(), at).detail)
            assertEquals(SheetAction.START_TOR, state.torLine(TorFacts(), at).action)
            assertNotEquals(R.string.conn_i2p_answers, state.torLine(TorFacts()).detail?.id)
        }
        // These rules block without the one that the app follows.
        for (rule in listOf(AppRule.TOR, AppRule.TOR_AND_I2P)) {
            val state = state(rule, torUp = false, tor = TorState.STOPPED)
            assertEquals(state.torLine(TorFacts()), state.torLine(TorFacts(), at))
        }
        // What the app follows says more.
        for (tor in listOf(TorState.STARTING, TorState.CONNECTED, TorState.ERROR)) {
            val state = state(AppRule.NONE, torUp = tor == TorState.CONNECTED, tor = tor)
            assertEquals(state.torLine(TorFacts()), state.torLine(TorFacts(), at))
        }
    }

    @Test
    fun theRowStopsSayingBlockedWhenTorConnects() {
        val refused = PlaybackUiState().after(
            ServiceReading(STATE_ERROR, failure = ServiceReading.Failure(PlaybackError.TOR_NOT_CONNECTED.type, at = 100)), web
        )
        fun seen(torUp: Boolean, since: Long) = state(AppRule.TOR, torUp).let { it.copy(now = refused.routeNow(since, it.inputs::decide)) }
        assertEquals(BLOCKED, seen(false, 0).wayOf(web, current = true))
        assertEquals(StripLook.BLOCKED, seen(false, 0).strip().look)
        assertEquals(TOR, seen(true, 200).wayOf(web, current = true))
        assertEquals(StripLook.PROTECTED, seen(true, 200).strip().look)
    }

    @Test
    fun browseSaysThatSearchesConnectDirectlyAndNeverFoldsIt() {
        val state = state(AppRule.NONE, torUp = true, RouteNow("S", TOR, Doing.PLAYING))
        val strip = state.strip(browsing = true)
        assertEquals(R.string.route_searches_direct, strip.detail?.id)
        assertEquals(false, strip.folds)
        assertEquals(true, state.strip().folds)
        assertNotEquals(R.string.route_searches_direct, state(AppRule.TOR, torUp = true).strip(browsing = true).detail?.id)
    }

    @Test
    fun theProxyLineShowsTheAddress() {
        val detail = state(AppRule.PROXY, torUp = true).strip().detail
        assertEquals(listOf("192.168.1.20", "1080"), detail?.args)
        assertNull(state(AppRule.TOR, torUp = true).strip().detail)
    }

    @Test
    fun ofSeveralRecordingsTheOneThatBreaksTheRuleIsNamed() {
        assertNull(AppRule.TOR.toBeNamed(emptyList()))
        assertEquals(DIRECT, AppRule.TOR.toBeNamed(listOf(TOR, DIRECT)))
        assertEquals(PROXY, AppRule.TOR.toBeNamed(listOf(PROXY, TOR)))
        assertEquals(TOR, AppRule.PROXY.toBeNamed(listOf(PROXY, TOR)))
        assertEquals(DIRECT, AppRule.NONE.toBeNamed(listOf(TOR, I2P, DIRECT)))
        assertEquals(TOR, AppRule.NONE.toBeNamed(listOf(TOR)))
    }

    @Test
    fun theStripIsOnlySeenForARuleOrTrouble() {
        for (torUp in listOf(true, false)) for (way in listOf(DIRECT, TOR, I2P, PROXY)) for (doing in listOf(Doing.NOTHING, Doing.CONNECTING, Doing.PLAYING))
            assertEquals("$way, $doing", false, state(AppRule.NONE, torUp, RouteNow("S", way, doing)).needsStrip)
        assertEquals(true, state(AppRule.NONE, false, RouteNow("S", BLOCKED, Doing.REFUSED, BlockReason.TOR_NOT_CONNECTED)).needsStrip)
        for (rule in AppRule.entries - AppRule.NONE) for (torUp in listOf(true, false)) assertEquals("$rule", true, state(rule, torUp).needsStrip)
        // Beside a station that hides the address, a recording that shows it has to be seen.
        for (way in listOf(DIRECT, TOR, I2P)) for (doing in listOf(Doing.CONNECTING, Doing.PLAYING))
            assertEquals("Recording beside $way, $doing", way != DIRECT, state(AppRule.NONE, true, RouteNow("S", way, doing)).copy(recording = DIRECT).needsStrip)
    }

    @Test
    fun besideTheRadioTheStripOnlyLeavesOutWhatTheRadioSays() {
        val calm = listOf(Doing.PLAYING, Doing.CONNECTING)
        for (rule in AppRule.entries) for (torUp in listOf(true, false)) for (doing in Doing.entries) for (way in Way.entries) for (browsing in listOf(true, false)) {
            val state = state(rule, torUp, RouteNow("S", way, doing))
            val whole = state.strip(browsing)
            val beside = state.stripBesidePlayer(browsing)
            val case = "$rule, Tor up: $torUp, $doing, $way, browsing: $browsing"
            // What breaks the rule or is refused is said in both places.
            if (doing !in calm || rule != AppRule.NONE && !rule.covers(way)) assertEquals(case, whole, beside)
            // No other protection is claimed than what the app has without the station.
            if (beside != whole) assertEquals(case, state.copy(now = null).strip(browsing).run { look to title }, beside.look to beside.title)
            if (doing in calm) assertNotEquals(case, R.string.route_nothing_playing, beside.detail?.id)
        }
    }

    @Test
    fun besideTheRadioAStationWithItsOwnRouteDoesNotNameItTwice() {
        val strip = state(AppRule.NONE, torUp = true, RouteNow("S", TOR, Doing.PLAYING)).stripBesidePlayer()
        assertEquals(RouteStrip(StripLook.QUIET, RouteSign.OWN, Say(R.string.route_own), null), strip)
        val none = state(AppRule.NONE, torUp = true)
        assertEquals(none.strip(), none.stripBesidePlayer())
    }
}
