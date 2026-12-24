package com.opensource.i2pradio.ui.state

import android.support.v4.media.session.PlaybackStateCompat.STATE_BUFFERING
import android.support.v4.media.session.PlaybackStateCompat.STATE_ERROR
import android.support.v4.media.session.PlaybackStateCompat.STATE_NONE
import android.support.v4.media.session.PlaybackStateCompat.STATE_PAUSED
import android.support.v4.media.session.PlaybackStateCompat.STATE_PLAYING
import android.support.v4.media.session.PlaybackStateCompat.STATE_STOPPED
import com.opensource.i2pradio.RadioService
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.net.BlockReason
import com.opensource.i2pradio.net.ProxySettings
import com.opensource.i2pradio.net.SettingsSource
import com.opensource.i2pradio.net.StreamRoute
import com.opensource.i2pradio.recording.RecordingPhase
import com.opensource.i2pradio.recording.RecordingProgress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackUiStateTest {

    private val one = RadioStation(id = 1, name = "One", streamUrl = "https://one.invalid/")
    private val two = RadioStation(id = 2, name = "Two", streamUrl = "https://two.invalid/")
    private val direct = StreamRoute.Direct

    private fun PlaybackUiState.now(state: Int, route: StreamRoute? = null, station: RadioStation? = one) =
        after(ServiceReading(state, route = route), station)

    private val tor = StreamRoute.Proxied(ProxyType.TOR, ProxySettings("127.0.0.1", 9050, "SOCKS5"), SettingsSource.DEFAULT)

    private fun failed(error: PlaybackError, at: Long = 1) =
        ServiceReading(STATE_ERROR, failure = ServiceReading.Failure(error.type, at = at))

    private val playing = PlaybackUiState().now(STATE_BUFFERING).now(STATE_PLAYING, direct)

    @Test
    fun withoutAServiceNothingOrStopped() {
        assertEquals(Phase.NOTHING, PlaybackUiState().after(null, null).phase)
        assertEquals(Phase.STOPPED, PlaybackUiState().after(null, one).phase)
        assertEquals(Phase.STOPPED, PlaybackUiState().now(STATE_NONE).phase)
    }

    @Test
    fun startingIsConnectingAndADryMomentIsNot() {
        assertEquals(Phase.CONNECTING, PlaybackUiState().now(STATE_BUFFERING, direct).phase)
        assertEquals(Phase.PLAYING, playing.phase)
        assertEquals(Way.DIRECT, playing.way)
        val dry = ServiceReading(STATE_BUFFERING, route = direct, playingSince = 5)
        assertEquals(Phase.BUFFERING, playing.after(dry, one).phase)
        // Also for a screen that was not there when it began to play.
        assertEquals(Phase.BUFFERING, PlaybackUiState().after(dry, one).phase)
    }

    @Test
    fun anotherStationOrANewConnectionIsConnecting() {
        assertEquals(Phase.CONNECTING, playing.now(STATE_BUFFERING, direct, two).phase)
        assertEquals(Phase.CONNECTING, playing.now(STATE_BUFFERING, route = null).phase)
    }

    @Test
    fun reconnectingCountsItsTries() {
        val state = playing.after(ServiceReading(STATE_BUFFERING, reconnecting = true, reconnectTry = 3), one)
        assertEquals(Phase.RECONNECTING, state.phase)
        assertEquals(3, state.reconnectTry)
        assertEquals(0, state.now(STATE_PLAYING, direct).reconnectTry)
    }

    @Test
    fun aPauseSaysWhetherItGoesOnByItself() {
        assertTrue(playing.after(ServiceReading(STATE_PAUSED, waitingForFocus = true), one).waitsForSystem)
        assertEquals(false, playing.now(STATE_PAUSED).waitsForSystem)
    }

    @Test
    fun onlyAMissingRouteIsBlocked() {
        for (error in PlaybackError.entries) {
            // From nothing: a screen that comes back must see it too.
            val state = PlaybackUiState().after(failed(error), one)
            assertEquals(error, state.error)
            assertEquals("$error", if (error.blocks) Phase.BLOCKED else Phase.FAILED, state.phase)
        }
    }

    @Test
    fun everyErrorOfTheServiceIsKnown() {
        val types = RadioService::class.java.declaredFields.toList().filter { it.name.startsWith("ERROR_TYPE_") }
            .map { it.isAccessible = true; it.get(null) as String }
        assertTrue(types.size >= 11)
        assertEquals(types.toSet(), PlaybackError.entries.map { it.type }.toSet())
    }

    @Test
    fun anErrorIsWhatTheServiceSaysWhileItIsBusy() {
        val codec = ServiceReading(STATE_ERROR, failure = ServiceReading.Failure(RadioService.ERROR_TYPE_UNSUPPORTED_CODEC, "FLV", 7))
        val state = PlaybackUiState().after(codec, one)
        assertEquals("FLV", state.badCodec)
        assertEquals(7L, state.failedAt)
        assertEquals(state, state.after(codec, one))
        assertNull(state.now(STATE_BUFFERING).error)
        assertNull(state.after(codec.copy(published = STATE_STOPPED), one).error)
        assertNull(state.after(null, one).error)
    }

    @Test
    fun theI2PWarningStaysWhileItConnects() {
        val warned = PlaybackUiState().after(failed(PlaybackError.I2P_NOT_CONNECTED).copy(published = STATE_BUFFERING), one)
        assertEquals(Phase.CONNECTING, warned.phase)
        assertEquals(PlaybackError.I2P_NOT_CONNECTED, warned.error)
    }

    @Test
    fun theStationOfTheServiceCountsWhileItIsBusy() {
        val asked = RadioStation(id = 2, name = "Two", streamUrl = "https://two.invalid/")
        for (state in listOf(STATE_BUFFERING, STATE_PLAYING, STATE_PAUSED, STATE_ERROR)) {
            assertEquals("$state", asked, PlaybackUiState().after(ServiceReading(state, asked, route = direct), one).station)
        }
        for (state in listOf(STATE_NONE, STATE_STOPPED)) {
            assertEquals("$state", one, PlaybackUiState().after(ServiceReading(state, asked), one).station)
        }
        // It plays although no station is stored.
        assertEquals(asked, PlaybackUiState().after(ServiceReading(STATE_PLAYING, asked), null).station)
    }

    @Test
    fun theFullRecordOfTheStationIsPreferred() {
        val full = two.copy(genre = "Jazz")
        val asked = two.copy(name = "Old name", streamUrl = "https://old.invalid/")
        val playing = PlaybackUiState().after(ServiceReading(STATE_PLAYING, asked), full)
        assertEquals("Edited, same id", full, playing.station)
        assertEquals("The next one is stored already", full, playing.after(ServiceReading(STATE_PLAYING, asked), one).station)
        val unsaved = RadioStation(name = "Found", streamUrl = "https://found.invalid/")
        val saved = unsaved.copy(id = 9, genre = "Folk")
        assertEquals("Saved while it plays", saved, PlaybackUiState().after(ServiceReading(STATE_PLAYING, unsaved), saved).station)
    }

    @Test
    fun aRefusalEndsWithItsReason() {
        fun doing(error: PlaybackError, route: StreamRoute, torSince: Long = 0) =
            PlaybackUiState().after(failed(error, at = 100), one).routeNow(torSince) { route }!!
        fun blocked(reason: BlockReason) = StreamRoute.Blocked(reason)

        assertEquals(
            RouteNow("One", Way.BLOCKED, Doing.REFUSED, BlockReason.TOR_NOT_CONNECTED),
            doing(PlaybackError.TOR_NOT_CONNECTED, blocked(BlockReason.TOR_NOT_CONNECTED))
        )
        // Tor connected.
        assertEquals(RouteNow("One", Way.TOR, Doing.NOTHING), doing(PlaybackError.TOR_NOT_CONNECTED, tor, torSince = 200))
        // Nothing answered at its port, although it counted as connected before.
        for (since in listOf(0L, 50L)) assertEquals(
            RouteNow("One", Way.BLOCKED, Doing.REFUSED, BlockReason.TOR_NOT_CONNECTED),
            doing(PlaybackError.TOR_NOT_CONNECTED, tor, since)
        )
        // The rule is gone, and the proxies were corrected.
        assertEquals(Doing.NOTHING, doing(PlaybackError.TOR_NOT_CONNECTED, direct).doing)
        for (error in listOf(PlaybackError.PROXY_NOT_CONFIGURED, PlaybackError.STATION_PROXY_INVALID)) {
            assertEquals(Doing.REFUSED, doing(error, blocked(BlockReason.STATION_PROXY_INVALID)).doing)
            assertEquals(Doing.NOTHING, doing(error, tor).doing)
        }
    }

    @Test
    fun aLostStreamThatWaitsForItsRouteIsRefusedAndStillTried() {
        fun lost(error: PlaybackError?, route: StreamRoute? = null) = PlaybackUiState().after(
            ServiceReading(
                STATE_BUFFERING, reconnecting = true, reconnectTry = 2, route = route,
                failure = error?.let { ServiceReading.Failure(it.type, at = 100) }
            ), one
        )
        val blocked = StreamRoute.Blocked(BlockReason.TOR_NOT_CONNECTED)
        val waiting = lost(PlaybackError.TOR_NOT_CONNECTED)
        assertEquals(Phase.RECONNECTING, waiting.phase)
        assertTrue("Stop ends it", waiting.phase.active)
        assertEquals(RouteNow("One", Way.BLOCKED, Doing.REFUSED, BlockReason.TOR_NOT_CONNECTED), waiting.routeNow { blocked })
        assertEquals("Tor is back", RouteNow("One", Way.TOR, Doing.CONNECTING), waiting.routeNow(torSince = 200) { tor })
        assertEquals(Doing.CONNECTING, lost(null).routeNow { direct }?.doing)
        assertEquals("It is connecting", Doing.CONNECTING, lost(PlaybackError.TOR_NOT_CONNECTED, tor).routeNow { blocked }?.doing)
    }

    @Test
    fun aReconnectIsAtLeastTheFirstTry() {
        // A network that came back starts the count again.
        assertEquals(1, PlaybackUiState().after(ServiceReading(STATE_BUFFERING, reconnecting = true), one).reconnectTry)
    }

    private fun recording(station: RadioStation, progress: RecordingProgress = RecordingProgress()) =
        ServiceReading.Recording(77, station.id, station.name, station.streamUrl, progress)

    @Test
    fun aRecordingKnowsWhetherItIsOfTheStationThatPlays() {
        fun of(recorded: RadioStation, playing: RadioStation) = PlaybackUiState()
            .after(ServiceReading(STATE_PLAYING, playing, recording = recording(recorded)), playing).recording!!
        assertTrue(of(one, one).ofThisStation)
        assertEquals(false, of(one, two).ofThisStation)
        assertEquals("One", of(one, two).stationName)
        // From a directory, without an id.
        assertTrue(of(one.copy(id = 0), one).ofThisStation)
        assertEquals(false, of(one.copy(id = -1), two.copy(id = 0)).ofThisStation)
    }

    @Test
    fun aRecordingCountsOnlyWhileItReceives() {
        fun shown(progress: RecordingProgress) =
            PlaybackUiState().after(ServiceReading(STATE_PLAYING, one, recording = recording(one, progress)), one).recording!!
        val running = shown(RecordingProgress(RecordingPhase.RECORDING, lengthMillis = 5_000, since = 100_000, route = direct))
        assertEquals(7_000, running.lengthAt(102_000))
        assertEquals("The clock was set back", 5_000, running.lengthAt(90_000))
        assertEquals(Way.DIRECT, running.way)
        val waiting = shown(RecordingProgress(RecordingPhase.WAITING, 207_000, 100_000, BlockReason.TOR_NOT_CONNECTED, true))
        assertEquals(207_000, waiting.lengthAt(900_000))
        assertEquals(BlockReason.TOR_NOT_CONNECTED, waiting.waitsFor)
        assertEquals(true, waiting.goesOnInSameFile)
        assertNull(waiting.way)
    }

    @Test
    fun howTheLastRecordingEndedOutlivesTheService() {
        val end = RecordingEnd(77, "One", 3_000)
        val state = PlaybackUiState().after(ServiceReading(STATE_STOPPED, recording = recording(one), lastRecording = end), one)
        assertEquals("It can outlast the player", 77L, state.recording?.id)
        assertEquals(end, state.lastRecording)
        val gone = state.after(null, one)
        assertNull(gone.recording)
        assertEquals(end, gone.lastRecording)
        assertEquals(end, gone.after(ServiceReading(STATE_NONE), one).lastRecording)
    }

    @Test
    fun emptyAndUnknownValuesAreNull() {
        val state = playing.after(ServiceReading(STATE_PLAYING, title = "", codec = "Unknown", route = direct), one)
        assertNull(state.title)
        assertNull(state.codec)
        assertNull(state.playingSince)
        assertNull(state.sleepEndsAt)
    }

    @Test
    fun theRouteOfTheServiceCountsAndOnlyBeforeItTheForecast() {
        val decided = PlaybackUiState().now(STATE_BUFFERING).routeNow { tor }
        assertEquals(RouteNow("One", Way.TOR, Doing.CONNECTING), decided)
        assertEquals(RouteNow("One", Way.DIRECT, Doing.PLAYING), playing.routeNow { tor })
        assertNull(PlaybackUiState().routeNow { tor })
    }

    @Test
    fun whatThePlayerSaysIsOnlyThereInItsPhase() {
        val said = ServiceReading(
            STATE_PLAYING, reconnectEndsAt = 9, stopped = ServiceReading.Stopped(76_000, byTimer = true), volume = 0.5f, encrypted = true, playingSince = 1
        )
        val playing = PlaybackUiState().after(said, one)
        assertEquals(listOf(null, null, false, true), listOf(playing.reconnectEndsAt, playing.listenedMillis, playing.stoppedByTimer, playing.encrypted))
        val lost = playing.after(said.copy(published = STATE_BUFFERING, reconnecting = true, playingSince = 0), one)
        assertEquals(9L, lost.reconnectEndsAt)
        // It says nothing about a stream that is not there.
        assertNull(lost.encrypted)
        val stopped = playing.after(said.copy(published = STATE_STOPPED), one)
        assertEquals(76_000L, stopped.listenedMillis)
        assertTrue(stopped.stoppedByTimer)
        assertEquals(0.5f, stopped.volume)
        assertNull(playing.after(said.copy(published = STATE_STOPPED, stopped = ServiceReading.Stopped(0)), one).listenedMillis)
    }

    @Test
    fun silentIsMutedOrTurnedDown() {
        assertTrue(PlaybackUiState(muted = true).silent)
        assertTrue(PlaybackUiState(volume = 0f).silent)
        assertEquals(false, PlaybackUiState(volume = 0.1f).silent)
    }
}
