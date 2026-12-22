package com.opensource.i2pradio.ui.state

import android.support.v4.media.session.PlaybackStateCompat.STATE_BUFFERING
import android.support.v4.media.session.PlaybackStateCompat.STATE_ERROR
import android.support.v4.media.session.PlaybackStateCompat.STATE_NONE
import android.support.v4.media.session.PlaybackStateCompat.STATE_PAUSED
import android.support.v4.media.session.PlaybackStateCompat.STATE_PLAYING
import android.support.v4.media.session.PlaybackStateCompat.STATE_STOPPED
import com.opensource.i2pradio.RadioService
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.net.StreamRoute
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
        val dry = playing.now(STATE_BUFFERING, direct)
        assertEquals(Phase.BUFFERING, dry.phase)
        assertEquals(Phase.BUFFERING, dry.now(STATE_BUFFERING, direct).phase)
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
            val before = PlaybackUiState().now(STATE_BUFFERING).failed(error)
            // The broadcast can come before or after the state of the service.
            val expected = if (error.blocks) Phase.BLOCKED else Phase.FAILED
            assertEquals("$error first", expected, before.now(STATE_ERROR).phase)
            assertEquals("$error last", expected, PlaybackUiState().now(STATE_ERROR).failed(error).phase)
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
    fun anErrorStaysUntilTheNextStart() {
        val blocked = PlaybackUiState().now(STATE_BUFFERING).failed(PlaybackError.TOR_NOT_CONNECTED).now(STATE_ERROR)
        assertEquals(PlaybackError.TOR_NOT_CONNECTED, blocked.now(STATE_ERROR).error)
        assertNull(blocked.now(STATE_BUFFERING).error)
        assertNull(blocked.now(STATE_STOPPED).error)
        assertNull(blocked.now(STATE_ERROR, station = two).error)
    }

    @Test
    fun theI2PWarningStaysWhileItConnects() {
        val warned = PlaybackUiState().now(STATE_BUFFERING).failed(PlaybackError.I2P_NOT_CONNECTED)
        assertEquals(Phase.CONNECTING, warned.phase)
        assertEquals(PlaybackError.I2P_NOT_CONNECTED, warned.now(STATE_BUFFERING).error)
        assertNull(warned.now(STATE_PLAYING, direct).error)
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
        val decided = PlaybackUiState().now(STATE_BUFFERING).routeNow { Way.TOR }
        assertEquals(RouteNow("One", Way.TOR, Doing.CONNECTING), decided)
        assertEquals(RouteNow("One", Way.DIRECT, Doing.PLAYING), playing.routeNow { Way.TOR })
        assertNull(PlaybackUiState().routeNow { Way.TOR })
    }
}
