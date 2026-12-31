package com.opensource.i2pradio.ui.player

import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.net.BlockReason
import com.opensource.i2pradio.ui.RealAppTest
import com.opensource.i2pradio.ui.state.Phase
import com.opensource.i2pradio.ui.state.PlaybackError
import org.junit.Assert.assertEquals
import org.junit.Test

/** The first try of a Tor or I2P station on a phone where nothing leads there. It must not say "Reconnecting" for minutes. */
class HelperMissingTest : RealAppTest() {
    private val onion = hidden.copy(streamUrl = "http://radioinvalidradioinvalidradioinvalidradioinvalidradioin.onion/live.mp3")

    /** The route follows a moment after the phase. */
    private fun asksForTor() = wait("The refusal") { states.route.value.now?.refusal == BlockReason.TOR_NOT_CONNECTED }

    @Test
    fun aTorStationAsksForTorAtOnce() {
        play(onion, Phase.BLOCKED)
        asksForTor()
        // Its address says nothing about what it is, so it is asked first.
        play(onion.copy(streamUrl = onion.streamUrl.removeSuffix("live.mp3")), Phase.BLOCKED)
        asksForTor()
    }

    @Test
    fun anI2pStationSaysThatNothingAnswers() {
        val eep = onion.copy(proxyType = ProxyType.I2P.name, proxyPort = 4444, streamUrl = "http://radioinvalid.b32.i2p/live.mp3")
        play(eep, Phase.FAILED)
        assertEquals(PlaybackError.I2P_NOT_CONNECTED, states.playback.value.error)
        play(eep.copy(streamUrl = "http://radioinvalid.b32.i2p/live"), Phase.FAILED)
        assertEquals(PlaybackError.I2P_NOT_CONNECTED, states.playback.value.error)
    }
}
