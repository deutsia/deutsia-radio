package com.opensource.i2pradio.auto

import androidx.media3.common.C
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import io.mockk.verifyOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class LiveAwarePlayerTest {

    private var isLost = false
    private var isErrorOver = false
    private var waitsEnded = 0
    private val error = mockk<ExoPlaybackException>()
    private val inner = mockk<ExoPlayer>(relaxed = true) {
        every { playbackState } returns Player.STATE_IDLE
        every { playWhenReady } returns true
        every { mediaItemCount } returns 3
        every { playerError } returns error
        every { duration } returns C.TIME_UNSET
    }
    private val player = LiveAwarePlayer(inner, { it }, { isLost }, { isErrorOver }, { waitsEnded++; isLost = false }) { true }

    @Test
    fun `a pause during the wait is a pause and no error`() {
        isLost = true
        assertEquals(Player.STATE_BUFFERING, player.playbackState)
        assertNull(player.playerError)
        // What the service does when the inner player has paused.
        every { inner.playWhenReady } returns false
        isLost = false
        isErrorOver = true
        assertEquals(Player.STATE_READY, player.playbackState)
        assertNull(player.playerError)
        // A new one is told again.
        isErrorOver = false
        assertEquals(Player.STATE_IDLE, player.playbackState)
        assertSame(error, player.playerError)
    }

    @Test
    fun `stop during the wait is a pause too, or it would connect again`() {
        isLost = true
        player.stop()
        verifyOrder { inner.pause(); inner.stop() }
    }

    @Test
    fun `stop without a wait only stops`() {
        player.stop()
        verify(exactly = 0) { inner.pause() }
        verify { inner.stop() }
    }

    @Test
    fun `play and prepare end the wait before they connect`() {
        isLost = true
        every { inner.prepare() } answers { assertEquals(1, waitsEnded) }
        player.play()
        verify(exactly = 1) { inner.prepare() }
        assertEquals(1, waitsEnded)

        waitsEnded = 0
        player.prepare()
        assertEquals(1, waitsEnded)
    }

    @Test
    fun `the session hears of a wait and not of an end`() {
        val told = mutableListOf<Int>()
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) { told += playbackState }
        }
        player.addListener(listener)
        player.tellOfLoss()
        assertEquals(emptyList<Int>(), told)
        isLost = true
        player.tellOfLoss()
        isLost = false
        player.tellOfLoss()
        player.tellOfLoss()
        assertEquals(listOf(Player.STATE_BUFFERING, Player.STATE_IDLE), told)
        player.removeListener(listener)
        isLost = true
        player.tellOfLoss()
        assertEquals(2, told.size)
    }

    @Test
    fun `with an encrypted library nothing says where the sound comes from`() {
        val neutral = MediaMetadata.Builder().setTitle("Radio").build()
        val stream = MediaMetadata.Builder().setTitle("Song").setStation("Eins").setGenre("News").setArtist("Somebody").build()
        val failed = PlaybackException("Source error", java.net.UnknownHostException("radio.example"), PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)
        every { inner.mediaMetadata } returns stream
        every { inner.playerError } returns null
        var words: MediaMetadata? = null
        val events = slot<Player.Listener>()
        every { inner.addListener(capture(events)) } returns Unit
        val player = LiveAwarePlayer(inner, { it }, { false }, { false }, {}, isBare = true, words = { words }) { true }
        val seen = mutableListOf<Any?>()
        val listener = object : Player.Listener {
            override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) { seen += mediaMetadata }
            override fun onPlayerErrorChanged(error: PlaybackException?) { seen += error }
            override fun onIsPlayingChanged(isPlaying: Boolean) { seen += isPlaying }
        }
        player.addListener(listener)
        fun tell() {
            seen.clear()
            events.captured.onMediaMetadataChanged(stream)
            events.captured.onPlayerErrorChanged(failed)
            events.captured.onPlayerErrorChanged(null)
            events.captured.onIsPlayingChanged(true)
        }
        tell()
        assertEquals(listOf(stream, null, true), seen.filterNot { it is PlaybackException })
        assertEquals(stream, player.mediaMetadata)
        words = neutral
        tell()
        assertEquals(listOf(neutral, null, true), seen.filterNot { it is PlaybackException })
        assertEquals(neutral, player.mediaMetadata)
        (seen[1] as PlaybackException).let { assertEquals(listOf("Source error", null, failed.errorCode), listOf(it.message, it.cause, it.errorCode)) }
        every { inner.playerError } returns mockk<ExoPlaybackException> { every { message } returns "Source error" }
        assertNull(player.playerError!!.cause)
        verify { inner.addListener(any()) }
        player.removeListener(listener)
        verify { inner.removeListener(any()) }
    }

    @Test
    fun `a live station has no length, also after it hung up once`() {
        every { inner.duration } returns 180_000
        every { inner.contentDuration } returns 180_000
        every { inner.currentPosition } returns 600_000
        every { inner.isCurrentMediaItemLive } returns true
        assertEquals(C.TIME_UNSET, player.duration)
        assertEquals(C.TIME_UNSET, player.contentDuration)
        assertEquals(-1L, player.currentPosition)
        // A file has one.
        every { inner.isCurrentMediaItemLive } returns false
        assertEquals(180_000L, player.duration)
        assertEquals(600_000L, player.currentPosition)
    }
}
