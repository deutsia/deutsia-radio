package com.opensource.i2pradio

import com.opensource.i2pradio.recording.HttpStatusException
import com.opensource.i2pradio.recording.PlaylistException
import com.opensource.i2pradio.recording.RecordingConnection
import com.opensource.i2pradio.recording.RecordingOutput
import com.opensource.i2pradio.recording.RecordingRetry
import com.opensource.i2pradio.recording.RecordingSession
import com.opensource.i2pradio.recording.RecordingSource
import com.opensource.i2pradio.recording.StreamReader
import java.net.URI

/**
 * Records an HLS (HTTP Live Streaming) audio stream by repeatedly fetching
 * the media playlist and downloading new segments, concatenating the raw
 * segment bytes into the output.
 *
 * Supports:
 * - Master playlists (selects the highest-bandwidth variant).
 * - Media playlists, both VOD (#EXT-X-ENDLIST) and live.
 *
 * Segments are recognised by their media sequence number and address, so that
 * re-polling a live playlist, also after an outage, only appends new ones.
 */
class HlsRecorder(
    private val source: RecordingSource,
    private val session: RecordingSession,
    private val connection: RecordingConnection,
    private val output: RecordingOutput,
    private val retry: RecordingRetry,
) : StreamReader {
    data class Variant(val uri: String, val bandwidth: Long)

    data class ParsedPlaylist(
        val isMaster: Boolean,
        val variants: List<Variant>,
        val segments: List<String>,
        val targetDurationSec: Double,
        val mediaSequence: Long,
        val hasEndList: Boolean,
        val initSegmentUri: String? = null,
        /** The method, if the segments cannot be read without a key. */
        val encryption: String? = null,
    )

    override val goesOnInSameFile = true

    private val knownSegments = LinkedHashSet<String>()
    private var lastMediaSequence = 0L
    private var newestSegment = -1L
    private var format: String? = null
    private var writtenInitSegment: String? = null
    private var variantUrl: String? = null

    override fun read() {
        while (!session.isInterrupted) {
            val (playlistUrl, playlist) = fetchMediaPlaylist()
            val newSegments = appendNewSegments(playlistUrl, playlist)
            if (playlist.hasEndList) return

            val halfTarget = (playlist.targetDurationSec * 500).toLong()
            session.pause(if (newSegments == 0) halfTarget.coerceIn(500L, 10_000L) else halfTarget.coerceIn(250L, 5_000L))
        }
    }

    private fun fetchMediaPlaylist(): Pair<String, ParsedPlaylist> {
        // Some stations give out a new session, with new names, for each look at the master playlist.
        variantUrl?.let {
            variantUrl = null
            try {
                return fetchPlaylist(it).also { _ -> variantUrl = it }
            } catch (e: HttpStatusException) {
                // The session has ended.
                if (!e.isRefusal) throw e
            }
        }
        val (masterUrl, first) = fetchPlaylist(source.url)
        if (!first.isMaster) return masterUrl to first
        val variant = first.variants.maxByOrNull { it.bandwidth }
            ?: throw PlaylistException("Master playlist has no variants")
        val url = resolveUrl(masterUrl, variant.uri)
        return fetchPlaylist(url).also { variantUrl = url }
    }

    private fun fetchPlaylist(url: String): Pair<String, ParsedPlaylist> {
        // Anything else, e.g. an error page, would be read as a list of segments.
        val playlist = connection.fetchPlaylist(source, url, startsWith = "#EXTM3U")
        return playlist.url to parsePlaylist(playlist.text)
    }

    /** Returns how many segments were added. */
    private fun appendNewSegments(playlistUrl: String, playlist: ParsedPlaylist): Int {
        if (playlist.segments.isEmpty()) return 0
        // Not an IOException: trying again would not help.
        playlist.encryption?.let { throw UnsupportedOperationException("Encrypted stream ($it)") }
        // Of a live station only what is new, not the hours that can be rewound.
        if (format == null && !playlist.hasEndList) {
            playlist.segments.dropLast(FIRST_SEGMENTS).forEachIndexed { index, uri ->
                knownSegments.add("${playlist.mediaSequence + index}:$uri")
                newestSegment = playlist.mediaSequence + index
            }
        }
        if (playlist.mediaSequence < lastMediaSequence && hasStartedAgain(playlist)) {
            knownSegments.clear()
            newestSegment = -1
            lastMediaSequence = 0
        }
        lastMediaSequence = maxOf(lastMediaSequence, playlist.mediaSequence)
        begin(playlist)
        playlist.initSegmentUri?.let { appendInitSegment(resolveUrl(playlistUrl, it)) }

        var added = 0
        var refusal: HttpStatusException? = null
        playlist.segments.forEachIndexed { index, uri ->
            if (session.isInterrupted) return added
            val number = playlist.mediaSequence + index
            val key = "$number:$uri"
            if (key in knownSegments) return@forEachIndexed
            // From before the recording began, or the same under the name of a new session.
            // Without a sequence all playlists begin at 0, and only the names tell.
            if (number <= newestSegment && lastMediaSequence > 0) return@forEachIndexed
            try {
                output.write(fetchSegment(resolveUrl(playlistUrl, uri)))
                retry.received()
                session.received()
                added++
            } catch (e: HttpStatusException) {
                // Gone for good: go on with the next one. After any other failure
                // this one is asked for again first, to keep them in order.
                if (!e.isRefusal) throw e
                android.util.Log.w(TAG, "Segment left out: ${e.message}")
                refusal = e
                retry.refused()
            }
            knownSegments.add(key)
            newestSegment = maxOf(newestSegment, number)
        }
        forgetOldSegments(playlist.segments.size)
        refusal?.let { if (retry.isRefusedForGood) throw it }
        return added
    }

    /**
     * Whether a playlist with a lower number than before comes from a station that
     * has started again, maybe with the same names. If not, it is just an older
     * copy of the same playlist, as some servers of a large station lag behind.
     */
    private fun hasStartedAgain(playlist: ParsedPlaylist): Boolean =
        lastMediaSequence - playlist.mediaSequence > playlist.segments.size ||
            playlist.segments.withIndex().none { (index, uri) -> "${playlist.mediaSequence + index}:$uri" in knownSegments }

    private fun begin(playlist: ParsedPlaylist) {
        if (format != null) return
        val isFmp4 = playlist.initSegmentUri != null ||
            detectSegmentExtension(playlist.segments.first()) in listOf("m4s", "mp4", "m4a")
        format = (if (isFmp4) "m4a" else DEFAULT_EXTENSION).also { output.begin(it, segmented = true) }
    }

    /** The start of an fMP4/CMAF stream (#EXT-X-MAP), without which nothing after it can be read. */
    private fun appendInitSegment(url: String) {
        // The part after the ? is often a token that changes each time.
        val name = url.substringBefore('?')
        if (name == writtenInitSegment) return
        val data = fetchSegment(url)
        // A new one means other codec settings, which don't fit into the same file.
        if (writtenInitSegment != null) output.begin(format ?: "m4a", segmented = true, codecChanged = true)
        output.write(data)
        writtenInitSegment = name
    }

    private fun fetchSegment(url: String): ByteArray =
        connection.fetchSegment(source, url)

    private fun forgetOldSegments(inPlaylist: Int) {
        var surplus = knownSegments.size - maxOf(MAX_KNOWN_SEGMENTS, inPlaylist)
        val iterator = knownSegments.iterator()
        while (surplus-- > 0) {
            iterator.next()
            iterator.remove()
        }
    }

    companion object {
        private const val TAG = "HlsRecorder"
        private const val MAX_KNOWN_SEGMENTS = 1000
        private const val DEFAULT_EXTENSION = "ts"
        // Where players begin too.
        private const val FIRST_SEGMENTS = 3

        fun parsePlaylist(text: String): ParsedPlaylist {
            val lines = text.lines()
            val segments = mutableListOf<String>()
            val variants = mutableListOf<Variant>()
            var isMaster = false
            var targetDuration = 6.0
            var mediaSequence = 0L
            var hasEndList = false
            var pendingBandwidth: Long? = null
            var initSegmentUri: String? = null
            var encryption: String? = null

            for (raw in lines) {
                val line = raw.trim()
                when {
                    line.isEmpty() -> {}
                    line.startsWith("#EXT-X-STREAM-INF") -> {
                        isMaster = true
                        val bwMatch = Regex("BANDWIDTH=(\\d+)").find(line)
                        pendingBandwidth = bwMatch?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                    }
                    line.startsWith("#EXT-X-TARGETDURATION:") -> {
                        targetDuration = line.substringAfter(":").trim().toDoubleOrNull() ?: 6.0
                    }
                    line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> {
                        mediaSequence = line.substringAfter(":").trim().toLongOrNull() ?: 0L
                    }
                    line.startsWith("#EXT-X-ENDLIST") -> {
                        hasEndList = true
                    }
                    line.startsWith("#EXT-X-KEY:") -> {
                        encryption = Regex("METHOD=([^,]+)").find(line)?.groupValues?.get(1)?.takeUnless { it == "NONE" }
                    }
                    line.startsWith("#EXT-X-MAP:") -> {
                        // fMP4/CMAF init segment - extract URI from #EXT-X-MAP:URI="..."
                        val uriMatch = Regex("""URI="([^"]+)"""").find(line)
                        initSegmentUri = uriMatch?.groupValues?.get(1)
                    }
                    line.startsWith("#") -> {
                        // Other tags - ignored
                    }
                    else -> {
                        if (pendingBandwidth != null) {
                            variants.add(Variant(line, pendingBandwidth!!))
                            pendingBandwidth = null
                        } else {
                            segments.add(line)
                        }
                    }
                }
            }

            return ParsedPlaylist(
                isMaster = isMaster,
                variants = variants,
                segments = segments,
                targetDurationSec = targetDuration,
                mediaSequence = mediaSequence,
                hasEndList = hasEndList,
                initSegmentUri = initSegmentUri,
                encryption = encryption,
            )
        }

        fun resolveUrl(baseUrl: String, relativeUri: String): String {
            if (relativeUri.startsWith("http://", ignoreCase = true) ||
                relativeUri.startsWith("https://", ignoreCase = true)
            ) {
                return relativeUri
            }
            return try {
                URI(baseUrl).resolve(relativeUri).toString()
            } catch (e: Exception) {
                relativeUri
            }
        }

        fun detectSegmentExtension(segmentUri: String): String {
            val path = try {
                val uri = URI(segmentUri)
                uri.path ?: segmentUri
            } catch (e: Exception) {
                segmentUri.substringBefore('?')
            }
            val lower = path.lowercase()
            return when {
                lower.endsWith(".ts") -> "ts"
                lower.endsWith(".aac") -> "aac"
                lower.endsWith(".mp3") -> "mp3"
                lower.endsWith(".m4s") -> "m4s"
                lower.endsWith(".mp4") -> "mp4"
                lower.endsWith(".m4a") -> "m4a"
                else -> DEFAULT_EXTENSION
            }
        }
    }
}
