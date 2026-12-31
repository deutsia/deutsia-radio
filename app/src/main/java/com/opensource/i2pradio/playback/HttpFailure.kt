package com.opensource.i2pradio.playback

import com.opensource.i2pradio.RadioService
import com.opensource.i2pradio.util.PlaylistResolver

/** What to tell the user when a server answers a stream request with an error. */
object HttpFailure {

    /** What [errorType] can answer. */
    val errorTypes = setOf(
        RadioService.ERROR_TYPE_STATION_AUTH_REQUIRED, RadioService.ERROR_TYPE_STATION_GEOBLOCKED,
        RadioService.ERROR_TYPE_STATION_GONE, RadioService.ERROR_TYPE_STREAM_FAILED
    )

    /** What to tell when [url] could not be looked at before it plays. Only a playlist is one that cannot be read. */
    fun beforePlaying(url: String, failure: PlaylistResolver.Result.Failed?): String = when {
        failure == null || PlaylistResolver.namesPlaylist(url) -> RadioService.ERROR_TYPE_PLAYLIST_UNREADABLE
        failure.status != null -> errorType(failure.status, isSegment = false, refusalsInARow = 1, retries = false) ?: RadioService.ERROR_TYPE_STREAM_FAILED
        failure.isUnreachable -> RadioService.ERROR_TYPE_STREAM_FAILED
        else -> RadioService.ERROR_TYPE_PLAYLIST_UNREADABLE
    }

    /**
     * The [RadioService] error type to show, or null to show nothing (yet).
     *
     * A single refusal says little about a station: servers and CDNs have short
     * faults, and a segment can simply be too old. So the user only hears of it when
     * it happens again, or when nothing will be tried again.
     *
     * @param isSegment a piece of an HLS or DASH stream, whose playlist was found
     * @param refusalsInARow attempts in a row that ended like this, with this one
     */
    fun errorType(status: Int, isSegment: Boolean, refusalsInARow: Int, retries: Boolean): String? {
        // Trying again does not help, the user has to act.
        if (status == 401) return RadioService.ERROR_TYPE_STATION_AUTH_REQUIRED
        val type = when (status) {
            403, 451 -> RadioService.ERROR_TYPE_STATION_GEOBLOCKED
            404, 410 -> RadioService.ERROR_TYPE_STATION_GONE
            else -> return null
        }
        return when {
            retries && refusalsInARow < 2 -> null
            isSegment -> RadioService.ERROR_TYPE_STREAM_FAILED
            else -> type
        }
    }
}
