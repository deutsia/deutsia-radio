package com.opensource.i2pradio.ui.state

import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.net.BlockReason
import com.opensource.i2pradio.net.ForceFlags
import com.opensource.i2pradio.net.RouteInputs
import com.opensource.i2pradio.tor.TorManager.TorState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MiniPlayerTest {

    private val station = RadioStation(name = "Harbour", streamUrl = "https://radio.invalid/", proxyType = "NONE")
    private fun playback(phase: Phase) = PlaybackUiState(station = station, phase = phase)
    private fun mini(playback: PlaybackUiState, route: RouteUiState = RouteUiState()) = miniPlayer(playback, route)!!
    private fun refused(tor: TorState, why: BlockReason = BlockReason.TOR_NOT_CONNECTED) = RouteUiState(
        RouteInputs(ForceFlags(torAll = true)), tor, RouteNow("Harbour", Way.BLOCKED, Doing.REFUSED, why)
    )

    @Test
    fun withoutAStationThereIsNone() = assertNull(miniPlayer(PlaybackUiState(), RouteUiState()))

    @Test
    fun theSongComesFirstAndTheStationWithoutOne() {
        val song = mini(playback(Phase.PLAYING).copy(title = "Slow Light"))
        assertEquals(listOf("Slow Light"), song.title.args)
        assertEquals(listOf("Harbour"), song.detail?.args)
        val none = mini(playback(Phase.PLAYING))
        assertEquals(listOf("Harbour"), none.title.args)
        assertNull(none.detail)
    }

    @Test
    fun theButtonStopsWhateverIsGoingOnAndPlaysOtherwise() {
        for (phase in Phase.entries) assertEquals(
            "$phase", if (phase.active) MiniButton.STOP else MiniButton.PLAY, mini(playback(phase)).button
        )
    }

    @Test
    fun aBlockedStationStartsTor() {
        val mini = mini(playback(Phase.BLOCKED), refused(TorState.STOPPED))
        assertEquals(R.string.mini_tor_required, mini.title.id)
        assertEquals(R.string.mini_needs_tor, mini.detail?.id)
        assertEquals(MiniButton.START_TOR, mini.button)
        assertEquals(MiniButton.PLAY, mini(playback(Phase.BLOCKED), refused(TorState.INVIZIBLE_NOT_INSTALLED)).button)
        assertEquals(R.string.route_tor_starting, mini(playback(Phase.BLOCKED), refused(TorState.STARTING)).title.id)
    }

    @Test
    fun torIsNotOfferedToAStationThatNeedsI2P() {
        val i2p = station.copy(streamUrl = "http://harbour.i2p/", proxyType = "I2P")
        for (tor in TorState.entries.filter { it != TorState.CONNECTED }) {
            val mini = mini(playback(Phase.BLOCKED).copy(station = i2p), refused(tor))
            assertEquals("$tor", listOf("Harbour"), mini.title.args)
            assertEquals("$tor", Way.NEEDS_I2P, mini.way)
            assertEquals("$tor", MiniButton.PLAY, mini.button)
        }
        assertEquals(MiniButton.STOP, mini(playback(Phase.RECONNECTING).copy(station = i2p), refused(TorState.STOPPED)).button)
    }

    @Test
    fun aLostStreamWaitsAndCanBeStopped() {
        val mini = mini(playback(Phase.RECONNECTING), refused(TorState.STOPPED))
        assertEquals(R.string.mini_waits_for_tor, mini.detail?.id)
        assertEquals(MiniButton.STOP, mini.button)
    }

    @Test
    fun errorsAreSaid() {
        for (error in PlaybackError.entries - PlaybackError.UNSUPPORTED_CODEC) assertEquals(error.text, mini(playback(Phase.FAILED).copy(error = error)).title.id)
        // Nobody knows which one it was.
        assertEquals(Say(R.string.error_stream_failed), mini(playback(Phase.FAILED).copy(error = PlaybackError.UNSUPPORTED_CODEC)).title)
        assertEquals(
            Say(R.string.error_unsupported_codec, "AC-3"),
            mini(playback(Phase.FAILED).copy(error = PlaybackError.UNSUPPORTED_CODEC, badCodec = "AC-3")).title
        )
    }

    @Test
    fun timesAreRoundedAndPadded() {
        assertEquals(42, minutesLeft(42 * 60_000L, 0))
        assertEquals(1, minutesLeft(1, 0))
        assertEquals(0, minutesLeft(0, 5))
        assertEquals("03:27", lengthText(207_900))
        assertEquals("1:03:27", lengthText(3_807_000))
    }
}
