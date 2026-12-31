package com.opensource.i2pradio.ui.state

import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.net.BlockReason
import com.opensource.i2pradio.net.ForceFlags
import com.opensource.i2pradio.net.RouteInputs
import com.opensource.i2pradio.recording.RecordingPhase
import com.opensource.i2pradio.tor.TorManager.TorState
import com.opensource.i2pradio.ui.state.MediaButton.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class MediaWordsTest {
    private val station = RadioStation(name = "Harbour", streamUrl = "https://radio.invalid/", proxyType = "NONE")
    private fun playback(phase: Phase) = PlaybackUiState(station = station, phase = phase)
    private fun words(
        playback: PlaybackUiState, route: RouteUiState = RouteUiState(), canSkip: Boolean = true, liked: Boolean? = false, hidden: Boolean = false
    ) = mediaWords(playback, route, canSkip, liked, hidden)!!

    private fun blocked(tor: TorState) = RouteUiState(
        RouteInputs(ForceFlags(torAll = true)), tor, RouteNow("Harbour", Way.BLOCKED, Doing.REFUSED, BlockReason.TOR_NOT_CONNECTED)
    )

    /** Everything that could be read, however deep. */
    private fun Say?.all(): List<Any> = this?.args.orEmpty().flatMap { if (it is Say) it.all() else listOf(it) }

    @Test
    fun nothingWithoutAStation() = assertNull(mediaWords(PlaybackUiState(), RouteUiState(), true, null, false))

    @Test
    fun theSongThenTheArtistTheStationAndTheRoute() {
        val words = words(playback(Phase.PLAYING).copy(artist = "Ida", title = "Slow Light"))
        assertEquals(listOf("Slow Light"), words.title.args)
        assertEquals(listOf("Ida", "Harbour", Say(R.string.way_direct)), words.detail?.args)
        assertEquals(listOf(PREVIOUS, STOP, NEXT, LIKE), words.buttons)
    }

    @Test
    fun withoutASongTheStationIsTheTitle() {
        val words = words(playback(Phase.PLAYING), canSkip = false, liked = true)
        assertEquals(listOf("Harbour"), words.title.args)
        assertEquals(Say(R.string.way_direct), words.detail)
        assertEquals(listOf(STOP, UNLIKE), words.buttons)
        // The library is locked, or the station is not in it.
        assertEquals(listOf(STOP), words(playback(Phase.PLAYING), canSkip = false, liked = null).buttons)
    }

    @Test
    fun throughIsOnlySaidOfASoundThatCameThatWay() {
        val tor = station.copy(proxyType = "TOR", useProxy = true)
        val route = RouteUiState(tor = TorState.CONNECTED, now = RouteNow("Harbour", Way.TOR, Doing.PLAYING))
        assertEquals(Say(R.string.sheet_through_tor), words(playback(Phase.PLAYING).copy(station = tor), route).detail)
        for (phase in Phase.entries.filter { !it.onAir }) {
            val said = words(playback(phase).copy(station = tor), RouteUiState())
            assertFalse("$phase", said.title.id == R.string.sheet_through_tor || said.detail?.id == R.string.sheet_through_tor)
        }
    }

    @Test
    fun aBlockedStreamOffersTorAndAWayOut() {
        val words = words(playback(Phase.BLOCKED), blocked(TorState.STOPPED))
        assertEquals(R.string.mini_tor_required, words.title.id)
        assertEquals(listOf(START_TOR, CLOSE), words.buttons)
        assertEquals(listOf(CLOSE), words(playback(Phase.BLOCKED), blocked(TorState.STARTING)).buttons)
    }

    @Test
    fun whatIsStoppedCanBePlayedOrClosed() = assertEquals(
        listOf(PREVIOUS, PLAY, NEXT, CLOSE), words(playback(Phase.PAUSED)).buttons
    )

    @Test
    fun aRecordingIsStoppedInPlaceOfTheHeart() {
        val words = words(playback(Phase.PLAYING).copy(recording = RecordingUiState(1, "Harbour", true, RecordingPhase.RECORDING)))
        assertEquals(listOf(PREVIOUS, STOP, NEXT, STOP_RECORDING), words.buttons)
    }

    /** The state is still told, in every one of them, but never what plays. */
    @Test
    fun hiddenMeansWithoutAnyName() {
        val refusals = BlockReason.entries.map { RouteNow("Harbour", Way.BLOCKED, Doing.REFUSED, it) }
        for (phase in Phase.entries) for (tor in TorState.entries) for (type in listOf("NONE", "TOR", "I2P")) for (
            route in listOf(RouteUiState(tor = tor), blocked(tor)) + refusals.map { RouteUiState(tor = tor, now = it) }
        ) {
            val words = words(playback(phase).copy(station = station.copy(proxyType = type), artist = "Ida", title = "Slow Light", song = "Ida - Slow Light"), route, liked = true, hidden = true)
            // A number may be there: how often it has tried.
            val said = (words.title.all() + words.detail.all()).filter { it is String && it.toIntOrNull() == null }
            assertEquals("$phase $tor $type ${route.now}", emptyList<Any>(), said)
            assertEquals(R.string.media_hidden, words.detail?.id)
            // It would tell whether the station is a favourite.
            assertFalse(LIKE in words.buttons || UNLIKE in words.buttons)
        }
        assertEquals(R.string.media_hidden_playing, words(playback(Phase.PLAYING), hidden = true).title.id)
        val encrypted = mediaWords(playback(Phase.PLAYING), RouteUiState(), canSkip = true, liked = null, hidden = true, isEncrypted = true)!!
        assertEquals("the phone may be unlocked already", R.string.media_hidden_encrypted, encrypted.detail?.id)
    }
}
