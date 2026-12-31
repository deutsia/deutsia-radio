package com.opensource.i2pradio.playback

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.ogg.OggExtractor
import com.opensource.i2pradio.utils.SealedFile
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Reads a [SealedFile] from any place. The [reader] stays open. */
@OptIn(UnstableApi::class)
internal class SealedDataSource(private val reader: SealedFile.Reader) : BaseDataSource(false) {
    private var uri: Uri? = null
    private var position = 0L
    private var left = 0L

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        if (dataSpec.position > reader.size) throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        uri = dataSpec.uri
        position = dataSpec.position
        left = (reader.size - position).let { if (dataSpec.length == C.LENGTH_UNSET.toLong()) it else minOf(it, dataSpec.length) }
        transferStarted(dataSpec)
        return left
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (left == 0L) return C.RESULT_END_OF_INPUT
        val count = reader.readAt(position, buffer, offset, minOf(length.toLong(), left).toInt())
        if (count < 0) return C.RESULT_END_OF_INPUT
        position += count
        left -= count
        bytesTransferred(count)
        return count
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        if (uri == null) return
        uri = null
        transferEnded()
    }
}

/** Played from its start only, because the places that the format tells are wrong. It counts from its first sound. */
@OptIn(UnstableApi::class)
private class FromStart(private val output: ExtractorOutput) : ExtractorOutput {
    private var start: Long? = null
    private var hasMap = false

    override fun track(id: Int, type: Int): TrackOutput {
        val track = output.track(id, type)
        return object : TrackOutput by track {
            override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) =
                track.sampleMetadata(timeUs - (start ?: timeUs.also { start = it }), flags, size, offset, cryptoData)
        }
    }

    override fun endTracks() = output.endTracks()

    override fun seekMap(seekMap: SeekMap) {
        if (!hasMap) output.seekMap(SeekMap.Unseekable(C.TIME_UNSET))
        hasMap = true
    }
}

/** A fragmented MP4 knows the places of its newest piece only, and counts from when the station began. */
@OptIn(UnstableApi::class)
private class PiecesExtractor : FragmentedMp4Extractor() {
    override fun init(output: ExtractorOutput) = super.init(FromStart(output))
}

/** Its pages count from when the station began. The player takes that for the length, and would go on in silence for hours. */
@OptIn(UnstableApi::class)
private class LateOggExtractor : OggExtractor() {
    override fun init(output: ExtractorOutput) = super.init(FromStart(output))
}

/**
 * Plays one sealed recording. It has no media session and no notification, so nobody outside the app hears of it. For the main thread.
 * @param reader is closed by [close]
 * @param millis how long it is, 0 if nobody knows
 */
@OptIn(UnstableApi::class)
internal class RecordingPlayer(context: Context, private val reader: SealedFile.Reader, private val millis: Long) {
    var isPlaying by mutableStateOf(false)
        private set
    var hasFailed by mutableStateOf(false)
        private set
    /** False if the format has no way to find a place in it. */
    var canJump by mutableStateOf(false)
        private set
    var position by mutableLongStateOf(0L)
        private set
    var length by mutableLongStateOf(millis)
        private set

    private val player = ExoPlayer.Builder(context.applicationContext)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
        .setHandleAudioBecomingNoisy(true)
        // Or Android gets a report of everything that is played.
        .setUsePlatformDiagnostics(false)
        .build()

    init {
        player.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) = look()
            override fun onPlayerError(error: PlaybackException) {
                hasFailed = true
            }
        })
        // A recording of a station has no length in its header
        val usual = DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true)
        val isLate = isLateOgg(reader)
        val extractors = ExtractorsFactory {
            usual.createExtractors().map {
                when {
                    it is FragmentedMp4Extractor -> PiecesExtractor()
                    it is OggExtractor && isLate -> LateOggExtractor()
                    else -> it
                }
            }.toTypedArray()
        }
        player.setMediaSource(ProgressiveMediaSource.Factory({ SealedDataSource(reader) }, extractors).createMediaSource(MediaItem.fromUri("sealed:recording")))
        player.prepare()
        player.play()
    }

    /** Now and then while it plays. */
    fun look() {
        isPlaying = player.isPlaying
        canJump = player.isCurrentMediaItemSeekable && player.duration > 0
        // Pieces of a stream can count from when the station began
        val start = if (canJump) 0 else (firstPosition ?: player.currentPosition.also { if (player.isPlaying) firstPosition = it })
        position = (player.currentPosition - start).coerceAtLeast(0)
        length = player.duration.takeIf { it > 0 } ?: millis
    }

    private var firstPosition: Long? = null

    fun toggle() {
        if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
        if (player.isPlaying) player.pause() else player.play()
    }

    fun jump(to: Long) {
        player.seekTo(to)
        look()
    }

    fun close() {
        player.release()
        reader.close()
    }

    private companion object {
        /** More samples than the first page with sound can have. */
        const val LATE = 480_000L

        fun isLateOgg(reader: SealedFile.Reader): Boolean = try {
            val start = ByteArray(SealedFile.DATA)
            val size = reader.readAt(0, start)
            val pages = ByteBuffer.wrap(start).order(ByteOrder.LITTLE_ENDIAN)
            var at = 0
            var samples = 0L
            // Those of the header have none, and a page in which no packet ends has -1
            while (samples <= 0 && at + 27 <= size && pages.getInt(at) == OGG) {
                samples = pages.getLong(at + 6)
                val parts = start[at + 26].toInt() and 0xFF
                if (at + 27 + parts > size) break
                at += 27 + parts + (0 until parts).sumOf { start[at + 27 + it].toInt() and 0xFF }
            }
            samples > LATE
        } catch (_: IOException) {
            false
        }

        /** "OggS" */
        const val OGG = 0x5367674F
    }
}
