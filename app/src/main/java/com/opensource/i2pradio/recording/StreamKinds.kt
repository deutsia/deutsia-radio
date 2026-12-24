package com.opensource.i2pradio.recording

import android.net.Uri

internal fun streamKind(url: String, hlsHint: Boolean): StreamKind = when {
    isHlsStream(url) || hlsHint -> StreamKind.HLS
    isDashStream(url) -> StreamKind.DASH
    else -> StreamKind.PROGRESSIVE
}

internal fun isHlsStream(streamUrl: String): Boolean {
    val path = try {
        Uri.parse(streamUrl).path?.lowercase() ?: ""
    } catch (e: Exception) {
        streamUrl.substringBefore('?').lowercase()
    }
    return path.endsWith(".m3u8") || path.contains(".m3u8")
}

internal fun isDashStream(streamUrl: String): Boolean {
    val path = try {
        Uri.parse(streamUrl).path?.lowercase() ?: ""
    } catch (e: Exception) {
        streamUrl.substringBefore('?').lowercase()
    }
    return path.endsWith(".mpd") || path.contains(".mpd")
}
