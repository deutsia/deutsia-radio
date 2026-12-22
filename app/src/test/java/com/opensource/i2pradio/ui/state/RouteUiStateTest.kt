package com.opensource.i2pradio.ui.state

import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.net.ForceFlags
import com.opensource.i2pradio.net.ProxySettings
import com.opensource.i2pradio.net.RouteInputs
import com.opensource.i2pradio.net.StreamRoute
import com.opensource.i2pradio.net.TorSnapshot
import com.opensource.i2pradio.tor.TorManager.TorState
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
                shown == NEEDS_I2P -> assertTrue(what, route.way == TOR || route.way == BLOCKED)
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
                "$rule $tor", strip.title.id == R.string.route_direct || strip.detail?.id == R.string.route_now_direct
            )
        }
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
        val badStation = state(AppRule.NONE, torUp = true, RouteNow("S", BLOCKED, Doing.REFUSED)).strip()
        assertEquals(StripAction.EDIT_STATION, badStation.action)
        assertEquals(StripLook.CONNECTING, state(AppRule.TOR, torUp = false, tor = TorState.STARTING).strip().look)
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
}
