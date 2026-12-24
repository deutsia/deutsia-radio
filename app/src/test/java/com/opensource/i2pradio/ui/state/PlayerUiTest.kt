package com.opensource.i2pradio.ui.state

import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.net.BlockReason
import com.opensource.i2pradio.net.ForceFlags
import com.opensource.i2pradio.net.ProxySettings
import com.opensource.i2pradio.net.RouteInputs
import com.opensource.i2pradio.net.TorSnapshot
import com.opensource.i2pradio.recording.RecordingPhase
import com.opensource.i2pradio.tor.TorManager.TorState
import com.opensource.i2pradio.ui.player.RouteSign
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerUiTest {
    private val open = RadioStation(id = 1, name = "Harbour", streamUrl = "https://radio.invalid/", codec = "MP3", bitrate = 128)
    private val onion = RadioStation(
        id = 2, name = "Onion", streamUrl = "http://${"a".repeat(56)}.onion/live", proxyType = ProxyType.TOR.name,
        useProxy = true, proxyHost = "127.0.0.1", proxyPort = 9050
    )
    private val garlic = RadioStation(id = 3, name = "Garlic", streamUrl = "http://garlic.i2p/live", proxyType = ProxyType.I2P.name, useProxy = true, proxyHost = "127.0.0.1", proxyPort = 4444)

    private fun inputs(rule: AppRule, tor: TorState, proxy: Boolean = true) = RouteInputs(
        ForceFlags(rule == AppRule.TOR, rule == AppRule.TOR_AND_I2P, rule == AppRule.PROXY, rule == AppRule.PROXY_TOR_AND_I2P),
        if (tor == TorState.CONNECTED) TorSnapshot(true, "127.0.0.1", 9050) else TorSnapshot(false, "", -1), true,
        ProxySettings("192.168.1.20", 1080, "SOCKS5").takeIf { proxy }
    )

    private fun route(playback: PlaybackUiState, rule: AppRule = AppRule.NONE, tor: TorState = TorState.STOPPED, proxy: Boolean = true) =
        inputs(rule, tor, proxy).let { RouteUiState(it, tor, playback.routeNow(if (tor == TorState.CONNECTED) 5 else 0, it::decide), playback.recording?.way) }

    private fun ui(playback: PlaybackUiState, rule: AppRule = AppRule.NONE, tor: TorState = TorState.STOPPED, waits: Boolean = false) =
        playerUi(playback, route(playback, rule, tor), waits)

    private fun recording(phase: RecordingPhase, way: Way? = Way.TOR, own: Boolean = true, waitsFor: BlockReason? = null, same: Boolean? = null) =
        RecordingUiState(7, "Other", own, phase, waitsFor, same, way, lengthBefore = 207_000)

    /** Every state that the service and the settings can make together. */
    private val every = buildList {
        for (rule in AppRule.entries) for (tor in TorState.entries) for (proxy in listOf(true, false))
            for (station in listOf(null, open, onion, garlic)) for (phase in Phase.entries) for (error in listOf(null) + PlaybackError.entries) {
                if ((station == null) != (phase == Phase.NOTHING)) continue
                if (error != null && phase != Phase.FAILED && phase != Phase.BLOCKED && phase != Phase.RECONNECTING) continue
                if (phase == Phase.BLOCKED && error?.blocks != true || phase == Phase.FAILED && error?.blocks != false) continue
                for (way in listOf(null, Way.DIRECT, Way.TOR, Way.I2P, Way.PROXY)) {
                    if (phase.onAir == (way == null) || way != null && !phase.onAir && phase != Phase.PAUSED && phase != Phase.CONNECTING) continue
                    for (rec in listOf(null, recording(RecordingPhase.RECORDING, Way.DIRECT), recording(RecordingPhase.WAITING, null, waitsFor = BlockReason.TOR_NOT_CONNECTED))) {
                        val playback = PlaybackUiState(station, phase, way, error = error, failedAt = 1, recording = rec, reconnectTry = 2)
                        add(playback to route(playback, rule, tor, proxy))
                    }
                }
            }
    }

    private fun Say.all(): List<Int> = listOf(id) + args.filterIsInstance<Say>().flatMap { it.all() }
    private fun PlayerUi.words() = listOfNotNull(route.title, route.detail, title, detail, live, facts).flatMap { it.all() }

    @Test
    fun nothingClaimsAProtectionThatIsNotInEffect() {
        val claims = setOf(R.string.sheet_through_tor, R.string.sheet_through_i2p, R.string.sheet_through_proxy, R.string.player_hidden, R.string.player_proxy)
        assertTrue(every.size > 5_000)
        for ((playback, route) in every) for (waits in listOf(false, true)) {
            val ui = playerUi(playback, route, waits)
            val at = "$playback $route"
            if (!playback.phase.onAir) {
                assertTrue(at, ui.words().none { it in claims })
                assertFalse(at, ui.route.signHides)
                assertFalse(at, ui.look == PlayerLook.ON_AIR)
            } else {
                assertEquals(at, PlayerLook.ON_AIR, ui.look)
                assertEquals(at, playback.way?.hides, ui.route.signHides)
                assertEquals(at, playback.way?.hides == true && playback.recording?.way != Way.DIRECT, R.string.player_hidden in ui.words())
            }
            // The way that something really goes is never behind the way of the station.
            if (playback.recording?.way == Way.DIRECT && playback.way != Way.DIRECT)
                assertTrue(
                    at, R.string.route_recording_direct in ui.words() ||
                        // Both go the same way, and the header says that of the station.
                        playback.phase.connecting && ui.way == Way.DIRECT && R.string.route_direct in ui.words() ||
                        // Without a rule and a station it is the usual thing, and only the sheet names it.
                        playback.station == null && route.rule == AppRule.NONE && R.string.route_recording_on in ui.words()
                )
        }
    }

    @Test
    fun theEdgeAndTheCentreBelongToTheState() {
        for ((playback, route) in every) for (waits in listOf(false, true)) {
            val ui = playerUi(playback, route, waits)
            val at = "$playback $route"
            // Whatever goes on can be stopped, and nothing else.
            if (playback.phase.active) assertTrue(at, ui.stops && ui.fix == null)
            assertFalse(at, ui.stops && ui.fix != null)
            if (ui.look == PlayerLook.BLOCKED) assertTrue(at, ui.fix != null && route.now?.refusal != null)
            if (ui.look == PlayerLook.CONNECTING) assertTrue(at, playback.phase.connecting || route.tor == TorState.STARTING)
            // A strip with a button and the centre agree, except when the whole app is blocked and the station has its own reason.
            if (ui.showsStrip && ui.fix != null && ui.route.action != null) assertEquals(at, ui.route.action, ui.fix)
            if (playback.station != null) assertNotNull(at, ui.live)
        }
    }

    @Test
    fun aRefusalWhoseReasonEndedIsAStationThatWaits() {
        val refused = PlaybackUiState(onion, Phase.BLOCKED, error = PlaybackError.TOR_NOT_CONNECTED)
        val blocked = ui(refused, AppRule.TOR)
        assertEquals(PlayerLook.BLOCKED, blocked.look)
        assertEquals(StripAction.START_TOR, blocked.fix)
        assertTrue(blocked.showsStrip)
        val starting = ui(refused, AppRule.TOR, TorState.STARTING)
        assertEquals(PlayerLook.CONNECTING, starting.look)
        assertFalse(starting.stops)
        val waiting = ui(refused, AppRule.TOR, TorState.STARTING, waits = true)
        assertTrue(waiting.stops)
        assertEquals(R.string.player_waits_tor, waiting.detail?.id)
        val ready = ui(refused, AppRule.TOR, TorState.CONNECTED)
        assertEquals(PlayerLook.OFF, ready.look)
        assertNull(ready.fix)
        assertEquals(R.string.player_will_tor, ready.route.title.id)
        assertEquals(R.string.player_not_connected, ready.route.detail?.id)
    }

    @Test
    fun aTorStationWithoutARuleSaysThatItAloneWaits() {
        val ui = ui(PlaybackUiState(onion, Phase.BLOCKED, error = PlaybackError.TOR_NOT_CONNECTED))
        assertEquals(PlayerLook.BLOCKED, ui.look)
        assertEquals(R.string.sheet_station_needs_tor, ui.detail?.id)
        assertEquals(StripAction.START_TOR, ui.fix)
    }

    @Test
    fun torIsNotOfferedToAnI2PStation() {
        for (tor in TorState.entries) {
            val ui = ui(PlaybackUiState(garlic, Phase.BLOCKED, error = PlaybackError.TOR_NOT_CONNECTED), AppRule.TOR, tor)
            if (tor == TorState.CONNECTED) continue // That error is over then. It is the next one that says why.
            assertEquals("$tor", R.string.player_needs_i2p, ui.title.id)
            assertEquals("$tor", R.string.way_needs_i2p, ui.route.title.id)
            assertEquals("$tor", StripAction.TRY_AGAIN, ui.fix)
        }
    }

    @Test
    fun whatNeedsI2PSaysSoAlsoWhileTorRuns() {
        for (tor in TorState.entries) {
            val ui = ui(PlaybackUiState(garlic, Phase.BLOCKED, error = PlaybackError.NEEDS_I2P), AppRule.TOR, tor)
            assertEquals("$tor", R.string.player_needs_i2p, ui.title.id)
            assertEquals("$tor", R.string.way_needs_i2p, ui.route.title.id)
            assertFalse("$tor", ui.showsStrip)
        }
        // An ordinary station whose playlist leads to I2P.
        val led = ui(PlaybackUiState(open, Phase.BLOCKED, error = PlaybackError.NEEDS_I2P), AppRule.TOR, TorState.CONNECTED)
        assertEquals(R.string.player_needs_i2p, led.title.id)
        assertEquals(StripAction.TRY_AGAIN, led.fix)
    }

    @Test
    fun aMissingI2PAppIsNamedWithItsAddress() {
        val ui = ui(PlaybackUiState(garlic, Phase.FAILED, error = PlaybackError.I2P_NOT_CONNECTED))
        assertEquals(PlayerLook.OFF, ui.look)
        assertEquals(Say(R.string.player_i2p_missing_detail, "127.0.0.1:4444"), ui.detail)
        assertEquals(R.string.way_needs_i2p, ui.route.title.id)
        assertEquals(RouteSign.I2P, ui.route.sign)
        assertEquals(StripAction.TRY_AGAIN, ui.fix)
    }

    @Test
    fun everyErrorHasItsOwnWordsAndOneWayOut() {
        fun failed(error: PlaybackError, station: RadioStation = open) = ui(PlaybackUiState(station, Phase.FAILED, error = error, badCodec = "FLV"))
        val fixes = mapOf(
            PlaybackError.GAVE_UP to StripAction.TRY_AGAIN, PlaybackError.FAILED to StripAction.TRY_AGAIN,
            PlaybackError.UNSUPPORTED_CODEC to StripAction.NEXT_STATION, PlaybackError.PLAYLIST_UNREADABLE to StripAction.TRY_AGAIN,
            PlaybackError.GEOBLOCKED to StripAction.TRY_AGAIN, PlaybackError.GONE to StripAction.EDIT_STATION,
            PlaybackError.LOGIN_REQUIRED to StripAction.EDIT_STATION, PlaybackError.NO_APPS to StripAction.NEXT_STATION
        )
        for ((error, fix) in fixes) assertEquals("$error", fix, failed(error).fix)
        assertEquals(fixes.size, fixes.keys.map { failed(it).title }.toSet().size)
        assertEquals(Say(R.string.player_bad_codec, "FLV"), failed(PlaybackError.UNSUPPORTED_CODEC).title)
        // One from a directory can neither be edited nor has it a next one.
        for (error in fixes.keys) assertEquals(StripAction.TRY_AGAIN, failed(error, open.copy(id = 0)).fix)
    }

    @Test
    fun anUnplayableCodecLeadsToTheNextStationOnlyIfThereIsOne() {
        val bad = PlaybackUiState(open, Phase.FAILED, error = PlaybackError.UNSUPPORTED_CODEC, badCodec = "FLV")
        assertEquals(StripAction.NEXT_STATION, playerUi(bad, route(bad), hasNext = true).fix)
        assertEquals(StripAction.TRY_AGAIN, playerUi(bad, route(bad), hasNext = false).fix)
    }

    @Test
    fun startingTorPlaysTheStationOnlyThroughTor() {
        val refused = PlaybackUiState(open, Phase.BLOCKED, error = PlaybackError.TOR_NOT_CONNECTED, failedAt = 1)
        fun wish(rule: AppRule, tor: TorState, started: Boolean = true, playback: PlaybackUiState = refused, wanted: String = open.streamUrl) =
            torWish(wanted, started, playback, route(playback, rule, tor))
        assertEquals(TorWish.WAITS, wish(AppRule.TOR, TorState.STOPPED, started = false))
        assertEquals(TorWish.WAITS, wish(AppRule.TOR, TorState.STARTING))
        assertEquals(TorWish.PLAYS, wish(AppRule.TOR, TorState.CONNECTED))
        assertEquals(TorWish.PLAYS, wish(AppRule.TOR_AND_I2P, TorState.CONNECTED))
        for (tor in listOf(TorState.STOPPED, TorState.ERROR)) assertEquals(TorWish.ENDS, wish(AppRule.TOR, tor))
        // The refusal ends with the rule too, but nobody asked for a direct connection.
        for (tor in TorState.entries) for (rule in listOf(AppRule.NONE, AppRule.PROXY, AppRule.PROXY_TOR_AND_I2P))
            assertEquals("$rule $tor", TorWish.ENDS, wish(rule, tor))
        assertEquals(TorWish.ENDS, wish(AppRule.TOR, TorState.CONNECTED, wanted = "https://other.invalid/"))
        assertEquals(TorWish.ENDS, wish(AppRule.TOR, TorState.STARTING, playback = PlaybackUiState(open, Phase.STOPPED)))
        for ((playback, route) in every) if (playback.station != null && torWish(playback.station.streamUrl, true, playback, route) == TorWish.PLAYS)
            assertEquals("$playback $route", Way.TOR, route.inputs.decide(playback.station).way)
    }

    @Test
    fun whatOthersSeeNeverFolds() {
        for ((playback, route) in every) {
            val strip = playerUi(playback, route).route
            val exposes = setOf(R.string.player_proxy, R.string.player_direct, R.string.route_recording_direct, R.string.route_recording_on)
            if (strip.detail?.id in exposes) assertFalse("$playback $route", strip.folds)
        }
        val playing = PlaybackUiState(open, Phase.PLAYING, Way.TOR)
        assertTrue(ui(playing).route.folds)
        assertFalse(ui(playing.copy(way = Way.PROXY)).route.folds)
        assertFalse(ui(playing.copy(recording = recording(RecordingPhase.RECORDING, Way.I2P))).route.folds)
    }

    @Test
    fun aLostStreamSaysHowLongItTriesAndWhatTheRecordingDoes() {
        val lost = PlaybackUiState(open, Phase.RECONNECTING, reconnectTry = 2, reconnectEndsAt = 5_000)
        assertEquals(Say(R.string.player_try, "2", At(5_000)), ui(lost).detail)
        assertEquals(PlayerLook.CONNECTING, ui(lost).look)
        for ((same, words) in listOf(true to R.string.player_recording_same_file, false to R.string.player_recording_second_file, null to R.string.player_recording_waits_at)) {
            val ui = ui(lost.copy(recording = recording(RecordingPhase.WAITING, null, same = same)))
            assertEquals(Say(words, "03:27"), ui.detail)
            assertEquals(RecordLook.WAITING, ui.record)
        }
    }

    @Test
    fun theRecordingOfAnotherStationIsNamed() {
        val playing = PlaybackUiState(open, Phase.PLAYING, Way.DIRECT, title = "Song", artist = "Band")
        assertEquals(RecordLook.READY, ui(playing).record)
        assertEquals(Say(R.string.player_recording_other, "Other"), ui(playing.copy(recording = recording(RecordingPhase.RECORDING, own = false))).facts)
        val waits = ui(playing.copy(recording = recording(RecordingPhase.WAITING, null, own = false, waitsFor = BlockReason.TOR_NOT_CONNECTED)))
        assertEquals(R.string.player_recording_waits_tor, waits.facts?.id)
        assertEquals(RecordLook.WAITING, waits.record)
        assertNull(ui(playing.copy(recording = recording(RecordingPhase.RECORDING, Way.DIRECT))).facts)
        assertEquals(RecordLook.NOT_NOW, ui(PlaybackUiState(open, Phase.STOPPED)).record)
    }

    @Test
    fun theSongIsTheTitleAndTheNameWithoutOne() {
        val playing = PlaybackUiState(open, Phase.PLAYING, Way.DIRECT, codec = "mp4a.40.2", bitrate = 96_000, playingSince = 4)
        val named = ui(playing)
        assertTrue(named.named)
        assertNull(named.song)
        assertEquals("AAC 96", named.codec)
        assertEquals(4L, named.since)
        val song = ui(playing.copy(title = "Song", artist = "Band"))
        assertFalse(song.named)
        assertEquals("Band - Song", song.song)
        assertEquals(Say(R.string.sheet_name, "Band"), song.detail)
        assertEquals("MP3 128", ui(PlaybackUiState(open, Phase.STOPPED)).codec)
        assertNull(ui(PlaybackUiState(open.copy(codec = "", bitrate = 0), Phase.STOPPED)).codec)
    }

    @Test
    fun aHiddenServiceHasNoPadlock() {
        fun lock(way: Way, encrypted: Boolean?) = ui(PlaybackUiState(open, Phase.PLAYING, way, encrypted = encrypted)).encrypted
        assertEquals(true, lock(Way.DIRECT, true))
        assertEquals(false, lock(Way.DIRECT, false))
        assertEquals(true, lock(Way.PROXY, true))
        assertNull(lock(Way.TOR, true))
        // The exit can read it.
        assertEquals(false, lock(Way.TOR, false))
        assertNull(lock(Way.I2P, false))
        assertNull(lock(Way.DIRECT, null))
    }

    @Test
    fun howItEndedIsSaid() {
        val stopped = PlaybackUiState(open, Phase.STOPPED, listenedMillis = 4_564_000)
        assertEquals(Say(R.string.player_stopped_after, "1:16:04"), ui(stopped).detail)
        assertEquals(R.string.player_timer_stopped_after, ui(stopped.copy(stoppedByTimer = true)).detail?.id)
        assertEquals(R.string.player_timer_stopped, ui(stopped.copy(stoppedByTimer = true, listenedMillis = null)).detail?.id)
        assertNull(ui(stopped.copy(listenedMillis = null)).detail)
        assertEquals(R.string.player_paused_system, ui(PlaybackUiState(open, Phase.PAUSED, waitsForSystem = true)).detail?.id)
    }

    @Test
    fun nothingLessProtectedWithoutAQuestion() {
        assertTrue(Way.DIRECT.isLessProtectedThan(Way.PROXY) && Way.PROXY.isLessProtectedThan(Way.TOR))
        assertFalse(Way.TOR.isLessProtectedThan(Way.I2P) || Way.I2P.isLessProtectedThan(Way.TOR))
        // A station that is refused sends nothing, so it needs no question. After it everything open does.
        assertFalse(Way.NEEDS_I2P.isLessProtectedThan(Way.TOR))
        assertTrue(Way.DIRECT.isLessProtectedThan(Way.BLOCKED))
    }
}
