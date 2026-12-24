package com.opensource.i2pradio.ui.player

import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.dash.DashMediaSource
import com.opensource.i2pradio.PlayIntentFactory
import com.opensource.i2pradio.RadioService
import com.opensource.i2pradio.ui.RealAppTest
import com.opensource.i2pradio.ui.TimeQuestions
import com.opensource.i2pradio.ui.TimeQuestions.wasAskedForAPart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Live DASH needs the time. The player library would ask Google's server for it, directly. */
class DashClockTest : RealAppTest() {

    /** Without this the other tests prove nothing. */
    @Test
    fun theLibraryAloneAsksATimeServer() {
        TimeQuestions.begin()
        TimeQuestions.station().use { station ->
            var player: ExoPlayer? = null
            main {
                player = ExoPlayer.Builder(context).build().apply {
                    setMediaSource(DashMediaSource.Factory(DefaultHttpDataSource.Factory()).createMediaSource(MediaItem.fromUri("${station.url}/live.mpd")))
                    prepare()
                }
            }
            try {
                wait("A part") { station.wasAskedForAPart }
            } finally {
                main { player!!.release() }
            }
        }
        assertTrue(TimeQuestions.count > 0)
    }

    @Test
    fun aLiveStationPlaysByTheClockOfThePhone() {
        for (timing in listOf("", TimeQuestions.NTP)) {
            TimeQuestions.begin()
            TimeQuestions.station(timing).use { station ->
                val live = near.copy(streamUrl = "${station.url}/live.mpd")
                main { ContextCompat.startForegroundService(context, PlayIntentFactory.play(context, live)) }
                wait("A part") { station.wasAskedForAPart }
                tell(RadioService.ACTION_STOP)
            }
            assertEquals("Asked a time server: $timing", 0, TimeQuestions.count)
        }
    }
}
