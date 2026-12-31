package com.opensource.i2pradio.alarm

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.sin

/**
 * The alarm sound of the phone, again and again. If there is none, or it does not begin soon, a beep
 * that the app makes itself: that needs no file and no decoder. Main thread only.
 */
internal class PhoneSound(private val context: Context, private val sound: Uri = Settings.System.DEFAULT_ALARM_ALERT_URI) {

    private val handler = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var beep: AudioTrack? = null
    private var isOver = false

    var volume = 0f
        set(value) {
            field = value
            player?.setVolume(value, value)
            beep?.setVolume(value)
        }

    /** For the case that the sound of the phone fails later. */
    private val watch = object : Runnable {
        override fun run() {
            if (player?.isPlaying != true) startBeep() else handler.postDelayed(this, PATIENCE_MILLIS)
        }
    }

    val isPlaying: Boolean get() = player?.isPlaying == true || beep?.playState == AudioTrack.PLAYSTATE_PLAYING
    val beeps: Boolean get() = beep != null

    init {
        // Looking for the sound can take long, for example if it is not on the phone.
        thread(name = "AlarmSound") {
            val loaded = load()
            handler.post {
                when {
                    isOver || beep != null -> loaded?.release()
                    loaded == null -> startBeep()
                    else -> start(loaded)
                }
            }
        }
        handler.postDelayed(watch, PATIENCE_MILLIS)
    }

    private fun load(): MediaPlayer? {
        val made = MediaPlayer()
        return try {
            made.setAudioAttributes(ATTRIBUTES)
            made.setDataSource(context, sound)
            made.isLooping = true
            made.prepare()
            made
        } catch (e: Exception) {
            Log.w(TAG, "The phone has no alarm sound: ${e.javaClass.simpleName}")
            made.release()
            null
        }
    }

    private fun start(loaded: MediaPlayer) {
        player = loaded
        loaded.setVolume(volume, volume)
        loaded.setOnErrorListener { _, _, _ ->
            startBeep()
            true
        }
        loaded.start()
    }

    private fun startBeep() {
        if (isOver || beep != null) return
        handler.removeCallbacks(watch)
        player?.release()
        player = null
        val samples = beepSamples()
        beep = AudioTrack.Builder()
            .setAudioAttributes(ATTRIBUTES)
            .setAudioFormat(
                AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(samples.size * 2)
            .build().apply {
                write(samples, 0, samples.size)
                setLoopPoints(0, samples.size, -1)
                setVolume(volume)
                play()
            }
    }

    fun stop() {
        isOver = true
        handler.removeCallbacks(watch)
        player?.release()
        player = null
        beep?.release()
        beep = null
    }

    companion object {
        const val PATIENCE_MILLIS = 3_000L
        private const val TAG = "PhoneSound"

        private val ATTRIBUTES = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
    }
}

private const val RATE = 22_050

/** One second: three short beeps and a pause. */
internal fun beepSamples(): ShortArray = ShortArray(RATE) { i ->
    val inBeep = i % (RATE / 5)
    val length = RATE / 10
    if (i >= RATE * 3 / 5 || inBeep >= length) return@ShortArray 0
    // Without a soft edge it clicks.
    val edge = minOf(inBeep, length - inBeep, RATE / 200) / (RATE / 200f)
    (sin(2 * PI * 880 * i / RATE) * edge * Short.MAX_VALUE * 0.8).toInt().toShort()
}
