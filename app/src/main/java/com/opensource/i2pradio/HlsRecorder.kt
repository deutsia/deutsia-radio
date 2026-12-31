package com.opensource.i2pradio

import com.opensource.i2pradio.recording.HttpStatusException
import com.opensource.i2pradio.recording.PlaylistException
import com.opensource.i2pradio.recording.RecordingConnection
import com.opensource.i2pradio.recording.RecordingOutput
import com.opensource.i2pradio.recording.RecordingRetry
import com.opensource.i2pradio.recording.RecordingSession
import com.opensource.i2pradio.recording.RecordingSource
import com.opensource.i2pradio.recording.RouteBlockedException
import com.opensource.i2pradio.recording.StreamReader
import java.io.IOException
import java.net.URI
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Records an HLS (HTTP Live Streaming) audio stream by repeatedly fetching
 * the media playlist and downloading new segments, concatenating the raw
 * segment bytes into the output.
 *
 * Supports:
 * - Master playlists (selects the highest-bandwidth variant, or its sound if that has a playlist of its own).
 * - Media playlists, both VOD (#EXT-X-ENDLIST) and live.
 *
 * Segments are recognised by their media sequence number, so that
 * re-polling a live playlist, also after an outage, only appends new ones.
 */
class HlsRecorder(
    private var source: RecordingSource,
    private val session: RecordingSession,
    private val connection: RecordingConnection,
    private val output: RecordingOutput,
    private val retry: RecordingRetry,
) : StreamReader {
    data class Variant(val uri: String, val bandwidth: Long, /** The group of its sound. */ val audio: String? = null)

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
        /** By their group, the playlists of sound that is not in the variants themselves. */
        val audio: Map<String, String> = emptyMap(),
        /** For each segment which bytes of its address it is. Null if all of them. */
        val ranges: List<LongRange?> = emptyList(),
        val initSegmentRange: LongRange? = null,
    )

    override val goesOnInSameFile = true
    override var isOnDemand = false
        private set

    private val knownSegments = LinkedHashSet<String>()
    private var newestSegment = -1L
    private var lastSequence = -1L
    private var lastNames = emptyList<String>()
    /** How many segments have left a list whose sequence number does not say so. */
    private var uncounted = 0L
    private var format: String? = null
    private var writtenInitSegment: String? = null
    private var variantUrl: String? = null
    /** Whether [variantUrl] is from an earlier look at the master playlist, which may name another one by now. */
    private var isVariantKept = false
    private var newestAt = 0L
    private var hasEnded = false
    /** Whether the list that has ended still had segments that were refused. */
    private var isIncomplete = false
    /** The address is another one, and nothing of its list was seen yet. */
    private var isMoved = false

    override fun follow(source: RecordingSource): Boolean {
        if (!source.isSameWithoutToken(this.source)) isMoved = true
        this.source = source
        return true
    }

    override fun read() {
        // After a failure the master playlist may name another one.
        variantUrl = null
        newestAt = System.nanoTime()
        while (!session.isInterrupted) {
            val (playlistUrl, playlist) = try {
                fetchMediaPlaylist()
            } catch (e: IOException) {
                // The server may go away together with the programme. Asked twice, as it may just be starting again.
                val isGone = e is HttpStatusException && e.isRefusal || retry.failures > 0
                if (hasEnded && isGone && e !is RouteBlockedException) return
                throw e
            }
            if (!playlist.hasEndList) hasEnded = false
            isOnDemand = playlist.hasEndList
            val newSegments = appendNewSegments(playlistUrl, playlist)
            // An encoder that starts again may leave its old list behind, ended or as it was.
            if (playlist.hasEndList && !isVariantKept) return
            hasEnded = playlist.hasEndList
            isIncomplete = hasEnded && variantUrl == null
            if (newSegments > 0) newestAt = System.nanoTime()
            val patience = playlist.targetDurationSec.coerceAtLeast(1.0) * 3e9
            if (hasEnded || System.nanoTime() - newestAt > patience) {
                variantUrl = null
                newestAt = System.nanoTime()
            }

            val halfTarget = (playlist.targetDurationSec * 500).toLong()
            session.pause(if (newSegments == 0) halfTarget.coerceIn(500L, 10_000L) else halfTarget.coerceIn(250L, 5_000L))
        }
    }

    private fun fetchMediaPlaylist(): Pair<String, ParsedPlaylist> {
        // Some stations give out a new session, with new names, for each look at the master playlist.
        isVariantKept = variantUrl != null
        variantUrl?.let {
            variantUrl = null
            try {
                return fetchPlaylist(it).also { _ -> variantUrl = it }
            } catch (e: HttpStatusException) {
                // The session has ended.
                if (!e.isRefusal) throw e
                isVariantKept = false
            }
        }
        val (masterUrl, first) = fetchPlaylist(source.url)
        if (!first.isMaster) return masterUrl to first
        val variant = first.variants.maxByOrNull { it.bandwidth }
            ?: throw PlaylistException("Master playlist has no variants")
        val url = resolveUrl(masterUrl, first.audio[variant.audio] ?: variant.uri)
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
        val names = namesOf(playlist)
        var sequence = sequenceOf(playlist, names)
        // The same segments under another address go on. Anything else may not fit into the file.
        val isOther = isMoved && format != null && names.withIndex().none { (index, name) -> "${sequence + index}:$name" in knownSegments }
        isMoved = false
        if (isOther) {
            format = null
            writtenInitSegment = null
            hasEnded = false
        }
        val startsAgain = isOther || hasStartedAgain(sequence, names)
        // The programme was over, so this is its archive and not a new start.
        if (hasEnded && playlist.hasEndList && (startsAgain || !isIncomplete)) return 0
        // Not an IOException: trying again would not help.
        playlist.encryption?.let { throw UnsupportedOperationException("Encrypted stream ($it)") }
        if (startsAgain) {
            knownSegments.clear()
            newestSegment = -1
            uncounted = 0
            sequence = playlist.mediaSequence
        }
        // Of a live station only what is new, not the hours that can be rewound.
        if ((format == null || startsAgain) && !playlist.hasEndList) {
            names.dropLast(FIRST_SEGMENTS).forEachIndexed { index, name ->
                knownSegments.add("${sequence + index}:$name")
                newestSegment = sequence + index
            }
        }
        begin(playlist)
        playlist.initSegmentUri?.let { appendInitSegment(resolveUrl(playlistUrl, it), playlist.initSegmentRange) }

        var added = 0
        var refusal: HttpStatusException? = null
        playlist.segments.forEachIndexed { index, uri ->
            if (session.isInterrupted) return added
            val number = sequence + index
            // Recorded, from before the recording began, or the same under the name of a new session.
            if (number <= newestSegment) return@forEachIndexed
            try {
                output.write(fetchSegment(resolveUrl(playlistUrl, uri), playlist.ranges.getOrNull(index)))
                retry.received()
                session.received()
                added++
            } catch (e: HttpStatusException) {
                // Gone for good: go on with the next one. After any other failure
                // this one is asked for again first, to keep them in order.
                if (!e.isRefusal) throw e
                if (isVariantKept) {
                    // The session may have ended. In a new one this segment has another name.
                    variantUrl = null
                    return added
                }
                android.util.Log.w(TAG, "Segment left out: ${e.javaClass.simpleName}")
                refusal = e
                retry.refused()
            }
            knownSegments.add("$number:${names[index]}")
            newestSegment = number
        }
        forgetOldSegments(playlist.segments.size)
        refusal?.let { if (retry.isRefusedForGood) throw it }
        return added
    }

    /** The part after the ? is often a token that changes each time. Sometimes only it tells the segments apart. */
    private fun namesOf(playlist: ParsedPlaylist): List<String> {
        fun List<String>.withPlace() = mapIndexed { i, name -> playlist.ranges.getOrNull(i)?.let { "$name@${it.first}" } ?: name }
        val names = playlist.segments.map { it.substringBefore('?') }.withPlace()
        return if (names.toSet().size == names.size) names else playlist.segments.withPlace()
    }

    /**
     * The number of the first segment. Some stations send none, or always the same. Then
     * it is counted here, by how far the names have moved since the list before.
     */
    private fun sequenceOf(playlist: ParsedPlaylist, names: List<String>): Long {
        if (playlist.mediaSequence != lastSequence) {
            uncounted = 0
        } else {
            val gone = lastNames.indexOf(names.first())
            uncounted += when {
                gone >= 0 -> gone
                // An older copy.
                names.indexOf(lastNames.firstOrNull()) > 0 -> -names.indexOf(lastNames.first())
                // All of them have left, if they ever do. Else it is a new session.
                uncounted > 0 -> lastNames.size
                else -> 0
            }
        }
        lastSequence = playlist.mediaSequence
        lastNames = names
        return playlist.mediaSequence + uncounted
    }

    /**
     * Whether a playlist that ends before the newest segment comes from a station that
     * has started again, maybe with the same names. If not, it is just an older
     * copy of the same playlist, as some servers of a large station lag behind.
     */
    private fun hasStartedAgain(sequence: Long, names: List<String>): Boolean {
        val behind = newestSegment - (sequence + names.size - 1)
        return behind > MAX_LAG &&
            (behind > names.size || names.withIndex().none { (index, name) -> "${sequence + index}:$name" in knownSegments })
    }

    private fun begin(playlist: ParsedPlaylist) {
        if (format != null) return
        val isFmp4 = playlist.initSegmentUri != null ||
            detectSegmentExtension(playlist.segments.first()) in listOf("m4s", "mp4", "m4a")
        format = (if (isFmp4) "m4a" else DEFAULT_EXTENSION).also { output.begin(it, segmented = true) }
    }

    /** The start of an fMP4/CMAF stream (#EXT-X-MAP), without which nothing after it can be read. */
    private fun appendInitSegment(url: String, range: LongRange?) {
        // The part after the ? is often a token that changes each time.
        val name = url.substringBefore('?') + (range?.let { "@${it.first}" } ?: "")
        if (name == writtenInitSegment) return
        val data = fetchSegment(url, range)
        // A new one means other codec settings, which don't fit into the same file.
        if (writtenInitSegment != null) output.begin(format ?: "m4a", segmented = true, codecChanged = true)
        output.write(data)
        writtenInitSegment = name
    }

    private fun fetchSegment(url: String, range: LongRange?): ByteArray =
        connection.fetchSegment(source, url, range)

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
        /** So many segments an older copy may be behind, whatever their names are. */
        private const val MAX_LAG = 3

        fun parsePlaylist(text: String): ParsedPlaylist {
            val lines = text.lines()
            val segments = mutableListOf<String>()
            val variants = mutableListOf<Variant>()
            var isMaster = false
            var targetDuration = 6.0
            var mediaSequence = 0L
            var hasEndList = false
            var pendingBandwidth: Long? = null
            var pendingAudio: String? = null
            val sounds = mutableListOf<String>()
            var initSegmentUri: String? = null
            var encryption: String? = null
            val ranges = mutableListOf<LongRange?>()
            var pendingRange: String? = null
            var initSegmentRange: LongRange? = null

            for (raw in lines) {
                val line = raw.trim()
                when {
                    line.isEmpty() -> {}
                    line.startsWith("#EXT-X-STREAM-INF") -> {
                        isMaster = true
                        val bwMatch = Regex("BANDWIDTH=(\\d+)").find(line)
                        pendingBandwidth = bwMatch?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                        pendingAudio = quoted(line, "AUDIO")
                    }
                    line.startsWith("#EXT-X-MEDIA:") && "TYPE=AUDIO" in line -> sounds.add(line)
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
                        initSegmentRange = quoted(line, "BYTERANGE")?.let { rangeOf(it, 0) }
                    }
                    line.startsWith("#EXT-X-BYTERANGE:") -> pendingRange = line.substringAfter(":")
                    line.startsWith("#") -> {
                        // Other tags - ignored
                    }
                    else -> {
                        if (pendingBandwidth != null) {
                            variants.add(Variant(line, pendingBandwidth!!, pendingAudio))
                            pendingBandwidth = null
                        } else {
                            // Without a place it follows the one before
                            val next = ranges.lastOrNull()?.takeIf { segments.last() == line }?.let { it.last + 1 } ?: 0
                            ranges.add(pendingRange?.let { rangeOf(it, next) })
                            pendingRange = null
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
                // The usual one of each group. Without an address its sound is in the variant.
                audio = sounds.groupBy { quoted(it, "GROUP-ID").orEmpty() }
                    .mapNotNull { (group, all) -> quoted(all.firstOrNull { "DEFAULT=YES" in it } ?: all.first(), "URI")?.let { group to it } }.toMap(),
                ranges = ranges,
                initSegmentRange = initSegmentRange,
            )
        }

        /** From "length@start". */
        private fun rangeOf(text: String, next: Long): LongRange? {
            val length = text.substringBefore('@').trim().toLongOrNull()?.takeIf { it > 0 } ?: return null
            val start = text.substringAfter('@', "").trim().toLongOrNull() ?: next
            return start until start + length
        }

        private fun quoted(line: String, name: String): String? = Regex("""[:,]\s*$name="([^"]*)"""").find(line)?.groupValues?.get(1)

        fun resolveUrl(baseUrl: String, relativeUri: String): String {
            if (relativeUri.startsWith("http://", ignoreCase = true) ||
                relativeUri.startsWith("https://", ignoreCase = true)
            ) {
                return relativeUri
            }
            // Not java.net.URI, which refuses a space or a | that players accept
            return baseUrl.toHttpUrlOrNull()?.resolve(relativeUri)?.toString() ?: relativeUri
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
