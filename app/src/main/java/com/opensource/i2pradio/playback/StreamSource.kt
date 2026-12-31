package com.opensource.i2pradio.playback

import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.opensource.i2pradio.recording.StreamKind
import com.opensource.i2pradio.recording.streamKind

/**
 * What the player gets for a station, with all requests through [requests]. [hlsHint] is what the catalog or a look
 * at the stream said: an address without an ending can lead to HLS as well.
 */
@OptIn(UnstableApi::class)
internal fun streamSource(url: String, hlsHint: Boolean, requests: DataSource.Factory): MediaSource {
    val item = MediaItem.fromUri(url)
    return when (streamKind(url, hlsHint)) {
        StreamKind.HLS -> HlsMediaSource.Factory(LimitedLists(requests)).createMediaSource(item)
        StreamKind.DASH -> dashSource(requests, item)
        StreamKind.PROGRESSIVE -> ProgressiveMediaSource.Factory(requests, LiveExtractors()).createMediaSource(item)
    }
}

/**
 * Whether a codec hint identifies an FLV stream (audio- or AV-container FLV). Checked before
 * playback - ExoPlayer's default renderers cannot decode it.
 */
internal fun isFlvCodec(codecHint: String): Boolean {
    if (codecHint.isBlank()) return false
    val upper = codecHint.uppercase()
    return upper == "FLV" || upper.startsWith("FLV,")
}
