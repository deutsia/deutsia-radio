package com.opensource.i2pradio.ui.state

import com.opensource.i2pradio.R
import com.opensource.i2pradio.net.BlockReason
import com.opensource.i2pradio.net.ForceFlags
import com.opensource.i2pradio.net.ProxySettings
import com.opensource.i2pradio.net.RouteInputs
import com.opensource.i2pradio.net.TorSnapshot
import com.opensource.i2pradio.tor.TorManager.TorState
import com.opensource.i2pradio.ui.player.RouteSign
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteSheetTest {

    private val proxy = ProxySettings("192.168.1.20", 1080, "SOCKS5")
    private val here = TorFacts("InviZible Pro", "21:32", "21:40")

    private fun state(
        rule: AppRule, tor: TorState, now: RouteNow? = null, global: ProxySettings? = proxy, recording: Way? = null
    ) = RouteUiState(
        RouteInputs(
            ForceFlags(rule == AppRule.TOR, rule == AppRule.TOR_AND_I2P, rule == AppRule.PROXY, rule == AppRule.PROXY_TOR_AND_I2P),
            if (tor == TorState.CONNECTED) TorSnapshot(true, "127.0.0.1", 9050) else TorSnapshot(false, "", -1), true, global
        ), tor, now, recording
    )

    private fun playing(way: Way) = RouteNow("S", way, Doing.PLAYING)

    private val every = buildList {
        for (rule in AppRule.entries) for (tor in TorState.entries) for (global in listOf(proxy, null))
            for (recording in listOf(null, Way.DIRECT, Way.TOR)) {
                add(state(rule, tor, null, global, recording))
                for (way in listOf(Way.TOR, Way.I2P, Way.PROXY, Way.DIRECT)) for (doing in listOf(Doing.PLAYING, Doing.CONNECTING, Doing.NOTHING))
                    add(state(rule, tor, RouteNow("S", way, doing), global, recording))
                for (why in BlockReason.entries) add(state(rule, tor, RouteNow("S", Way.BLOCKED, Doing.REFUSED, why), global, recording))
            }
    }

    @Test
    fun aWarningOfTheStripIsAWarningInTheSheetWithTheSameWayOut() {
        for (state in every) {
            val strip = state.strip()
            val sheet = state.sheet(here)
            assertEquals("$state", strip.look == StripLook.BLOCKED, sheet.sign == RouteSign.BLOCKED)
            val out = when (strip.action) {
                StripAction.START_TOR -> setOf(SheetAction.START_TOR, SheetAction.TRY_AGAIN)
                StripAction.INSTALL_INVIZIBLE -> setOf(SheetAction.GET_INVIZIBLE)
                StripAction.SET_UP_PROXY -> setOf(SheetAction.SET_UP_PROXY)
                StripAction.EDIT_STATION -> setOf(SheetAction.EDIT_STATION)
                // Only the player offers these. The strip never does.
                StripAction.TRY_AGAIN, StripAction.NEXT_STATION -> throw AssertionError("$state")
                null -> continue
            }
            assertTrue("$state", sheet.actions.first() in out)
        }
    }

    @Test
    fun greenOnlyForAHiddenStationOrARuleThatProtectsEverything() {
        for (state in every) if (state.sheet(here).signHides) {
            val hidden = state.now?.let { it.doing == Doing.PLAYING && it.way.hides } == true
            assertTrue("$state", hidden || state.strip().look == StripLook.PROTECTED)
        }
    }

    @Test
    fun aDirectRecordingIsAlwaysNamed() {
        for (state in every.filter { it.recording == Way.DIRECT }) {
            val sheet = state.sheet(here)
            assertEquals("$state", R.string.route_recording_direct, sheet.recording?.id)
        }
    }

    @Test
    fun whatStillPlaysIsNamedWhileTheRestIsBlocked() {
        val sheet = state(AppRule.TOR, TorState.STOPPED, playing(Way.DIRECT)).sheet(here)
        assertEquals(R.string.route_now_direct, sheet.body.first().id)
    }

    @Test
    fun torDownUnderARule() {
        val sheet = state(AppRule.TOR, TorState.STOPPED).sheet(here)
        assertEquals(R.string.route_tor_failed, sheet.title.id)
        assertEquals(listOf(SheetAction.START_TOR, SheetAction.OPEN_INVIZIBLE), sheet.actions)
        assertEquals(Say(R.string.sheet_last_connected, "21:32"), sheet.invizible?.detail)
        assertEquals(listOf(SheetAction.START_TOR), state(AppRule.TOR, TorState.STOPPED).sheet(TorFacts()).actions)
    }

    @Test
    fun lostAndNeverStartedAreNotTheSame() {
        val state = state(AppRule.TOR, TorState.ERROR)
        assertEquals(R.string.sheet_did_not_start, state.sheet(here).title.id)
        val lost = state.sheet(here.copy(wasLost = true))
        assertEquals(R.string.route_tor_failed, lost.title.id)
        assertEquals(R.string.sheet_tor_lost, lost.body.first().id)
        assertEquals(SheetAction.TRY_AGAIN, lost.actions.first())
    }

    @Test
    fun startingCanBeCancelledAndMissingCanBeInstalled() {
        val starting = state(AppRule.TOR_AND_I2P, TorState.STARTING).sheet(here)
        assertEquals(listOf(SheetAction.CANCEL), starting.actions)
        assertEquals(Say(R.string.sheet_started_at, "21:40"), starting.invizible?.detail)
        assertEquals(listOf(SheetAction.GET_INVIZIBLE), state(AppRule.TOR, TorState.INVIZIBLE_NOT_INSTALLED).sheet().actions)
    }

    @Test
    fun theProxyRuleSaysWhoWaitsForWhat() {
        val refused = RouteNow("S", Way.BLOCKED, Doing.REFUSED, BlockReason.TOR_NOT_CONNECTED)
        for (tor in listOf(TorState.STOPPED, TorState.STARTING, TorState.INVIZIBLE_NOT_INSTALLED, TorState.ERROR)) {
            val body = state(AppRule.PROXY_TOR_AND_I2P, tor, refused).sheet(here).body
            assertEquals("$tor", listOf(Say(R.string.sheet_station_needs_tor, "S"), Say(R.string.sheet_no_fallback)), body.takeLast(2))
            assertFalse("$tor", body.any { it.id == R.string.sheet_rule_waits_except })
        }
        val noProxy = state(AppRule.PROXY_TOR_AND_I2P, TorState.CONNECTED, global = null).sheet(here).body
        assertEquals(listOf(R.string.sheet_rule_waits_except, R.string.sheet_no_fallback), noProxy.map { it.id })
    }

    @Test
    fun runningTorCanBeStoppedAndTheProxyRuleDoesNotSpeakOfIt() {
        val line = state(AppRule.TOR, TorState.CONNECTED, playing(Way.TOR)).sheet(here).tor
        assertEquals(SheetAction.STOP_TOR, line?.action)
        assertEquals(Say(R.string.sheet_tor_running, "127.0.0.1:9050"), line?.detail)
        assertNull(state(AppRule.NONE, TorState.STOPPED, playing(Way.TOR)).sheet(here).tor)
        assertNull(state(AppRule.PROXY, TorState.CONNECTED, playing(Way.PROXY)).sheet(here).tor)
    }

    @Test
    fun onlyATorRuleAsksBeforeTorStops() {
        assertEquals(
            listOf(AppRule.TOR, AppRule.TOR_AND_I2P),
            AppRule.entries.filter { state(it, TorState.CONNECTED).needsTor }
        )
    }

    @Test
    fun theQuestionNamesWhatStops() {
        assertTrue(state(AppRule.TOR, TorState.CONNECTED, playing(Way.TOR)).stopQuestion(true).actions.isNotEmpty())
        assertTrue(state(AppRule.TOR, TorState.CONNECTED).stopQuestion(false).actions.isEmpty())
        // This one goes on without Tor.
        val i2p = state(AppRule.TOR_AND_I2P, TorState.CONNECTED, playing(Way.I2P)).stopQuestion(true)
        assertTrue(i2p.actions.isEmpty())
        assertEquals(R.string.sheet_stop_except, i2p.body.first().id)
    }

    @Test
    fun otherStationsOnlyWithoutARule() {
        for (state in every.filter { it.rule != AppRule.NONE }) assertFalse("$state", state.sheet(here).others)
    }
}
