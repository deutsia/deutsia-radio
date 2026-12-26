package com.opensource.i2pradio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What counts as other music for a late start, with real but silent tracks. */
@SdkSuppress(minSdkVersion = 26)
class OtherSoundTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val audio = context.getSystemService(AudioManager::class.java)

    private fun await(active: Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (audio.isMusicActive != active && System.currentTimeMillis() < end) Thread.sleep(50)
        assertEquals("Music for Android", active, audio.isMusicActive)
    }

    private fun during(usage: Int, look: (LateStart) -> Unit) {
        await(false)
        val start = LateStart(context)
        val silence = ByteArray(5 * 16_000)
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(usage).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(8000).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(silence.size).build()
        try {
            track.write(silence, 0, silence.size)
            track.play()
            await(true)
            look(start)
        } finally {
            track.release()
        }
    }

    @Test
    fun aSpokenDirectionIsNoMusic() = during(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE) { assertFalse(it.otherMusicBegan()) }

    @Test
    fun theSoundOfAGameIsNoMusic() = during(AudioAttributes.USAGE_GAME) { assertFalse(it.otherMusicBegan()) }

    @Test
    fun musicIsMusic() = during(AudioAttributes.USAGE_MEDIA) { assertTrue(it.otherMusicBegan()) }
}
