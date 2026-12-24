package com.opensource.i2pradio.playback

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.annotation.OptIn
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Metadata
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.metadata.icy.IcyInfo
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.net.ProxySettings
import com.opensource.i2pradio.net.StationRoute
import com.opensource.i2pradio.net.StreamRouteInputs
import com.opensource.i2pradio.net.StreamRouter
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.util.BandwidthTrackingInterceptor
import com.opensource.i2pradio.util.TrackArtworkLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/** The picture of the song that is playing. [stationUrl] is the address in the play request. */
data class TrackPicture(val stationUrl: String, val bitmap: Bitmap) {
    // The generated version would print the address of a Tor or I2P station.
    override fun toString() = "TrackPicture(${bitmap.width}x${bitmap.height})"
}

/**
 * The pictures that stations send with their songs, for the media session and the
 * screens. Only in memory, and never the logo of the station.
 *
 * Made and fed by the radio service, on the main thread.
 */
@OptIn(UnstableApi::class)
class TrackPictures(private val context: Context, scope: CoroutineScope, private val onChanged: () -> Unit) {

    private val loader by lazy {
        TrackArtworkLoader(
            routeOf = { station, url -> StreamRouteInputs.decide(context, station.type, station.proxy, url) },
            interceptor = BandwidthTrackingInterceptor(context)
        )
    }
    private var stationUrl = ""
    private val artwork = TrackArtwork(
        scope,
        linksAllowed = { PreferencesHelper.isStreamArtworkEnabled(context) && !PreferencesHelper.isCoverArtDisabled(context) },
        fetch = { station, url -> loader.load(station, url) },
        decode = { bytes -> withContext(Dispatchers.Default) { TrackPictureDecoder.decode(bytes) } },
        show = { bitmap ->
            _current.value = bitmap?.let { TrackPicture(stationUrl, it) }
            android.util.Log.d("TrackPictures", "Now: ${_current.value}")
            onChanged()
        }
    )
    private var stopObserving: (() -> Unit)? = null

    fun start() {
        stopObserving = PreferencesHelper.observeTrackArtworkRules(context) { artwork.settingsChanged() }
    }

    fun release() {
        stopObserving?.invoke()
        stopObserving = null
        artwork.clear()
    }

    /**
     * @param stationUrl the station's own address
     * @param streamUrl what is played. A playlist can lead an ordinary station to a
     *   hidden service, whose pictures must then stay in that network.
     */
    fun begin(stationUrl: String, streamUrl: String, proxyType: ProxyType, proxy: ProxySettings) {
        val (type, settings) = StreamRouter.pinToNetwork(proxyType, proxy, streamUrl)
        artwork.begin(StationRoute(streamUrl, type, settings))
        this.stationUrl = stationUrl
    }

    fun clear() = artwork.clear()

    fun onMetadata(metadata: Metadata) {
        // Not Player.mediaMetadata, which keeps the picture of an earlier song.
        val parsed = MediaMetadata.Builder().populateFromMetadata(metadata).build()
        val link = (0 until metadata.length()).firstNotNullOfOrNull { (metadata.get(it) as? IcyInfo)?.url }
        artwork.add(parsed.title?.toString(), parsed.artworkData, link)
    }

    /** For pictures at the very start of a stream. */
    fun onTracksChanged(tracks: Tracks) {
        for (group in tracks.groups) for (i in 0 until group.length) {
            if (group.isTrackSelected(i)) group.getTrackFormat(i).metadata?.let(::onMetadata)
        }
    }

    companion object {
        private val _current = MutableStateFlow<TrackPicture?>(null)

        /** Null whenever the logo or the drawn plate of the station is to be shown instead. */
        val current: StateFlow<TrackPicture?> = _current.asStateFlow()
    }
}

/** Turns the bytes of a stranger into a picture of a harmless size. */
internal object TrackPictureDecoder {
    const val MAX_SIDE = 1024
    // Smaller ones are tracking pixels and not covers.
    private const val MIN_SIDE = 48
    private const val MAX_PIXELS = 50_000_000L

    fun decode(bytes: ByteArray): Bitmap? = try {
        if (bytes.size > TrackArtworkLoader.MAX_BYTES) null else decodeSmall(bytes)
    } catch (e: OutOfMemoryError) {
        null
    } catch (e: RuntimeException) {
        null
    }

    private fun decodeSmall(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val width = bounds.outWidth
        val height = bounds.outHeight
        if (minOf(width, height) < MIN_SIDE || width.toLong() * height > MAX_PIXELS) return null

        val options = BitmapFactory.Options().apply {
            inSampleSize = 1
            while (maxOf(width, height) / (inSampleSize * 2) >= MAX_SIDE) inSampleSize *= 2
        }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
        val longest = maxOf(decoded.width, decoded.height)
        if (longest <= MAX_SIDE) return decoded
        return Bitmap.createScaledBitmap(
            decoded,
            (decoded.width * MAX_SIDE / longest).coerceAtLeast(1),
            (decoded.height * MAX_SIDE / longest).coerceAtLeast(1),
            true
        )
    }
}
