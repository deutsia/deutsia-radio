package com.opensource.i2pradio.playback

import com.opensource.i2pradio.net.StationRoute
import com.opensource.i2pradio.util.TrackArtworkLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Shows the picture of the current song, if the stream has one. A picture belongs to one
 * connection and one song: one that arrives after either is over is never shown.
 *
 * Not thread-safe: every call belongs on the main thread, where [scope] runs too.
 *
 * @param A the decoded picture
 * @param linksAllowed whether the user lets stations name an address to load from
 * @param show called with each new picture, and with null when it is gone
 */
class TrackArtwork<A : Any>(
    private val scope: CoroutineScope,
    private val linksAllowed: () -> Boolean,
    private val fetch: suspend (StationRoute, String) -> TrackArtworkLoader.Result,
    private val decode: suspend (ByteArray) -> A?,
    private val show: (A?) -> Unit
) {
    private val pictures = StreamPictures()
    // Many stations put the address of their website where the picture should be.
    private val notImages = mutableSetOf<String>()
    private var station: StationRoute? = null
    private var wanted: PictureSource? = null
    private var isShown = false
    private var job: Job? = null

    /** A new connection. [station] says how its stream is reached, and so how its pictures are. */
    fun begin(station: StationRoute) {
        clear()
        this.station = station
    }

    fun add(title: String?, picture: ByteArray?, url: String?) {
        if (station == null) return
        pictures.add(title, picture, url)
        refresh()
    }

    /** What the user allows has changed, or the rules for the route. */
    fun settingsChanged() {
        // A request that is on its way was allowed under the old rules.
        if (job?.isActive == true) drop()
        refresh()
    }

    /** The connection is over. */
    fun clear() {
        station = null
        pictures.clear()
        notImages.clear()
        drop()
    }

    private fun drop() {
        job?.cancel()
        job = null
        wanted = null
        if (isShown) {
            isShown = false
            show(null)
        }
    }

    private fun refresh() {
        val station = station ?: return
        val source = pictures.current { linksAllowed() && it !in notImages }
        // Also true for one that has failed: it is not asked for again during the same song.
        if (source == wanted) return
        drop()
        wanted = source ?: return
        job = scope.launch {
            val picture = load(station, source)
            if (wanted !== source || picture == null) return@launch
            isShown = true
            show(picture)
        }
    }

    private suspend fun load(station: StationRoute, source: PictureSource): A? = when (source) {
        is PictureSource.Embedded -> decode(source.bytes)
        is PictureSource.Linked -> when (val result = fetch(station, source.url)) {
            is TrackArtworkLoader.Result.Image -> decode(result.bytes)
            TrackArtworkLoader.Result.NotAnImage -> {
                if (wanted === source) notImages += source.url
                null
            }
            TrackArtworkLoader.Result.Failed -> null
        }
    }
}
