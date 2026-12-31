package com.opensource.i2pradio

import com.opensource.i2pradio.recording.HttpStatusException
import com.opensource.i2pradio.recording.PlaylistException
import com.opensource.i2pradio.recording.RecordingConnection
import com.opensource.i2pradio.recording.RecordingOutput
import com.opensource.i2pradio.recording.RecordingRetry
import com.opensource.i2pradio.recording.RecordingSession
import com.opensource.i2pradio.recording.RecordingSource
import com.opensource.i2pradio.recording.StreamReader
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.math.abs

/**
 * Records a DASH (Dynamic Adaptive Streaming over HTTP) audio stream by
 * parsing MPD manifests and downloading fMP4/CMAF segments (init + media),
 * concatenating the raw segment bytes into the output.
 *
 * Supports:
 * - Static (VOD) and dynamic (live) MPD manifests.
 * - SegmentTemplate with $Number$ and $Time$ substitution.
 * - SegmentTemplate with SegmentTimeline.
 * - Initialization segments (init templates).
 * - Live segment number calculation from availabilityStartTime.
 *
 * Selects the highest-bandwidth audio AdaptationSet/Representation.
 */
class DashRecorder(
    private var source: RecordingSource,
    private val session: RecordingSession,
    private val connection: RecordingConnection,
    private val output: RecordingOutput,
    private val retry: RecordingRetry,
) : StreamReader {
    data class Representation(
        val id: String,
        val bandwidth: Long,
        val mimeType: String,
        val codecs: String,
        val audioSamplingRate: String,
    )

    data class SegmentTemplateInfo(
        val initTemplate: String?,
        val mediaTemplate: String?,
        val startNumber: Long,
        val timescale: Long,
        val duration: Long,
        val timelineEntries: List<TimelineEntry>,
        /** The media time at which the period begins. */
        val presentationTimeOffset: Long = 0,
    )

    data class TimelineEntry(
        val time: Long?,
        val duration: Long,
        /** Negative: until the next entry, the end of the period or, if it is live, until now. */
        val repeatCount: Int,
    )

    /** So many segments of the same length, one after the other. */
    private class Run(
        val time: Long, val duration: Long, val number: Long, val count: Long, val end: Long,
        /** Only the clock says how many there are. */
        val endsNow: Boolean
    )

    data class ParsedMpd(
        val isDynamic: Boolean,
        val minUpdatePeriodSec: Double,
        val mediaPresentationDurationSec: Double,
        /** Null if it is missing or can't be read. 0 is a usual start. */
        val availabilityStartTimeMs: Long?,
        val baseUrl: String?,
        val representation: Representation?,
        val segmentTemplate: SegmentTemplateInfo?,
        val periodStartSec: Double = 0.0,
        /** How far a live station can be rewound. Null if it does not say. */
        val timeShiftBufferSec: Double? = null,
    )

    override val goesOnInSameFile = true
    override var isOnDemand = false
        private set

    private var initSegmentWritten = false
    private var manifestUrl = source.url
    private var nextNumber = -1L
    private var nextTime: Long? = null

    /** When the last segment came, or was first asked for. */
    private var heardAt = 0L

    // How far the station's newest segments are behind what the clock says.
    private var lag: Long? = null
    private var stationStartMs: Long? = null

    override fun follow(source: RecordingSource): Boolean {
        if (!source.isSameWithoutToken(this.source)) return false
        this.source = source
        return true
    }

    override fun read() {
        if (heardAt == 0L) heardAt = System.nanoTime()
        while (!session.isInterrupted) {
            val manifest = connection.fetchPlaylist(source, source.url)
            manifestUrl = manifest.url
            val mpd = parseMpd(manifest.text, manifest.url)
            if (mpd.representation == null || mpd.segmentTemplate == null) {
                throw PlaylistException("MPD has no usable audio representation or segment template")
            }
            isOnDemand = !mpd.isDynamic
            if (mpd.isDynamic) {
                if (hasStartedAgain(mpd, mpd.segmentTemplate)) {
                    initSegmentWritten = false
                    nextNumber = -1
                    nextTime = null
                    lag = null
                }
                stationStartMs = mpd.availabilityStartTimeMs ?: stationStartMs
            }
            if (!initSegmentWritten) {
                output.begin(EXTENSION, segmented = true)
                // Not yet a sound
                mpd.segmentTemplate.initTemplate?.let { write(mpd, it, 0, 0) }
                initSegmentWritten = true
            }

            val added = if (mpd.segmentTemplate.timelineEntries.isNotEmpty()) {
                appendFromTimeline(mpd, mpd.segmentTemplate)
            } else {
                appendByNumber(mpd, mpd.segmentTemplate)
            }

            // On demand, no more segments means that it is complete.
            if (!mpd.isDynamic && added == 0) return
            session.pause(
                when {
                    !mpd.isDynamic -> 1000L
                    added == 0 -> (mpd.minUpdatePeriodSec * 1000).toLong().coerceIn(500L, 10_000L)
                    else -> (mpd.minUpdatePeriodSec * 500).toLong().coerceIn(250L, 5_000L)
                }
            )
        }
    }

    private fun appendFromTimeline(mpd: ParsedMpd, template: SegmentTemplateInfo): Int {
        val media = template.mediaTemplate ?: return 0
        // Of a live station only what is new, not the hours that can be rewound.
        val runs = runsOf(mpd, template)
        if (nextTime == null) nextTime = if (mpd.isDynamic) newestTimes(runs).firstOrNull() ?: 0L else 0L
        var added = 0
        var refusal: HttpStatusException? = null
        runs@ for (run in runs) {
            // Not one by one: an open entry can begin years ago.
            val missing = (nextTime ?: 0L) - run.time
            var index = if (missing > 0) (missing - 1) / run.duration + 1 else 0L
            // After an outage it also names what is long gone.
            if (run.endsNow) mpd.timeShiftBufferSec?.let {
                index = maxOf(index, run.count - (it * template.timescale / run.duration).toLong() - MAX_BEHIND_CLOCK)
            }
            var refusedInARow = 0
            while (index < run.count) {
                if (session.isInterrupted) return added
                val time = run.time + index * run.duration
                try {
                    append(mpd, media, run.number + index, time)
                    added++
                    refusedInARow = 0
                } catch (e: HttpStatusException) {
                    // Gone for good. After any other failure it is asked for again.
                    if (!e.isRefusal) throw e
                    // Only the clock says that it is there, and the station can be a little behind.
                    if (run.endsNow && run.count - index <= MAX_BEHIND_CLOCK) break@runs
                    android.util.Log.w(TAG, "Segment left out: ${e.javaClass.simpleName}")
                    refusal = e
                    retry.refused()
                    if (run.endsNow && mpd.timeShiftBufferSec == null && ++refusedInARow == MAX_REFUSED) {
                        index = run.count - MAX_BEHIND_CLOCK - 1
                    }
                }
                index++
                nextTime = minOf(run.time + index * run.duration, run.end)
            }
        }
        refusal?.let { if (retry.isRefusedForGood) throw it }
        return added
    }

    private fun runsOf(mpd: ParsedMpd, template: SegmentTemplateInfo): List<Run> {
        val runs = mutableListOf<Run>()
        var time = 0L
        var number = template.startNumber
        template.timelineEntries.forEachIndexed { index, entry ->
            time = entry.time ?: time
            val next = template.timelineEntries.getOrNull(index + 1)?.time
            val count = if (entry.repeatCount >= 0) entry.repeatCount + 1L else {
                val end = next ?: endOf(mpd, template)
                // The last one before the next entry or the end may be cut short. A live one must be complete.
                val isCut = next != null || !mpd.isDynamic
                ((end - time + if (isCut) entry.duration - 1 else 0L) / entry.duration).coerceAtLeast(1L)
            }
            val isOpen = entry.repeatCount < 0
            // The next entry cuts the last one of an open run short.
            val runEnd = (time + count * entry.duration).let { if (isOpen && next != null) minOf(it, next) else it }
            runs += Run(time, entry.duration, number, count, runEnd, endsNow = isOpen && next == null && mpd.isDynamic)
            time = runEnd
            number += count
        }
        return runs
    }

    /** The media time of the end of the period or, if it is live, of now. 0 if that is not known. */
    private fun endOf(mpd: ParsedMpd, template: SegmentTemplateInfo): Long {
        val seconds = when {
            !mpd.isDynamic -> mpd.mediaPresentationDurationSec
            mpd.availabilityStartTimeMs != null -> (System.currentTimeMillis() - mpd.availabilityStartTimeMs) / 1000.0
            else -> 0.0
        } - mpd.periodStartSec
        return if (seconds > 0) template.presentationTimeOffset + (seconds * template.timescale).toLong() else 0L
    }

    /** When the last few segments of the list begin. */
    private fun newestTimes(runs: List<Run>): List<Long> = runs.flatMap { run ->
        ((run.count - FIRST_SEGMENTS).coerceAtLeast(0) until run.count).map { run.time + it * run.duration }
    }.takeLast(FIRST_SEGMENTS)

    /**
     * Whether times or numbers have begun again, far before what comes next. If only a
     * little is missing, it is an older copy of the manifest, or the station is behind.
     */
    private fun hasStartedAgain(mpd: ParsedMpd, template: SegmentTemplateInfo): Boolean {
        val before = stationStartMs
        val start = mpd.availabilityStartTimeMs
        val isNewStart = before != null && start != null && abs(start - before) > MIN_NEW_START_MS
        if (template.timelineEntries.isEmpty()) return isNewStart && nextNumber > firstNumber(mpd, template) + FIRST_SEGMENTS
        val next = nextTime ?: return false
        val runs = runsOf(mpd, template)
        val end = runs.last().end
        val length = maxOf(end - runs.first().time, FIRST_SEGMENTS * runs.last().duration)
        return end < next && (isNewStart || next - end > length)
    }

    /** Without a list of segments, the number says which one is next. */
    private fun appendByNumber(mpd: ParsedMpd, template: SegmentTemplateInfo): Int {
        val media = template.mediaTemplate ?: return 0
        val oldest = firstNumber(mpd, template)
        if (nextNumber < 0) nextNumber = oldest
        var added = 0
        var number = nextNumber
        while (added < SEGMENTS_PER_MANIFEST && !session.isInterrupted) {
            try {
                if (append(mpd, media, number, 0) == 0) break
                // By the clock after the answer: the station may have got it only while it
                // was asked. A lag that is too small asks for ever for what is not there yet.
                val behind = (firstNumber(mpd, template) - number).coerceAtLeast(0)
                lag = minOf(lag ?: Long.MAX_VALUE, behind)
                nextNumber = ++number
                added++
                heardAt = System.nanoTime()
            } catch (e: HttpStatusException) {
                if (!e.isRefusal) throw e
                // Not there yet, or, after an outage, not there any more. Only a
                // later one that is there tells, so until then this one stays next.
                val later = lag?.let { oldest - it }
                if (number != nextNumber || later == null || later <= number) {
                    // Then its clock and that of the phone don't fit, or it is gone
                    if (mpd.isDynamic && added == 0 && System.nanoTime() - heardAt > patienceNanos(template)) throw e
                    break
                }
                number = later
            }
        }
        return added
    }

    private fun patienceNanos(template: SegmentTemplateInfo): Long =
        maxOf(minPatienceSeconds, MAX_BEHIND_CLOCK * template.duration.toDouble() / template.timescale).times(1e9).toLong()

    /** Where to start: for a live stream a few segments behind the newest. */
    private fun firstNumber(mpd: ParsedMpd, template: SegmentTemplateInfo): Long {
        if (!mpd.isDynamic || template.duration <= 0) return template.startNumber
        val elapsedSec = (System.currentTimeMillis() - (mpd.availabilityStartTimeMs ?: 0L)) / 1000.0 - mpd.periodStartSec
        val segmentSec = template.duration.toDouble() / template.timescale.toDouble()
        val newest = (elapsedSec / segmentSec).toLong() + template.startNumber
        return (newest - 3).coerceAtLeast(template.startNumber)
    }

    /** Returns the size of the segment. */
    private fun append(mpd: ParsedMpd, template: String, number: Long, time: Long): Int =
        write(mpd, template, number, time).also {
            retry.received()
            session.received()
        }

    private fun write(mpd: ParsedMpd, template: String, number: Long, time: Long): Int {
        val representation = mpd.representation!!
        val path = PLACEHOLDER.replace(template) { match ->
            val (name, width) = match.destructured
            when (name) {
                "RepresentationID" -> representation.id
                "Bandwidth" -> representation.bandwidth.toString()
                "Number" -> number.toString()
                else -> time.toString()
            }.padStart((width.toIntOrNull() ?: 0).coerceAtMost(MAX_WIDTH), '0')
        }
        val url = resolveUrl(manifestUrl, mpd.baseUrl ?: "", path)
        val data = connection.fetchSegment(source, url)
        output.write(data)
        return data.size
    }

    companion object {
        private const val TAG = "DashRecorder"
        private const val EXTENSION = "m4a"
        private const val MAX_REPEAT_PER_ENTRY = 10_000
        private const val SEGMENTS_PER_MANIFEST = 5
        private const val FIRST_SEGMENTS = 3
        private const val MAX_BEHIND_CLOCK = 10
        internal var minPatienceSeconds = 30.0
        /** So many in a row, and the station does not have the older ones any more. */
        private const val MAX_REFUSED = 3
        /** Some stations work out their start anew each time, with small differences. */
        private const val MIN_NEW_START_MS = 10_000L
        /** No number is longer. A manifest that asks for a huge width would use up the memory. */
        private const val MAX_WIDTH = 20
        // The width is that of printf: $Number%05d$.
        private val PLACEHOLDER = Regex("""\$(RepresentationID|Bandwidth|Number|Time)(?:%0?(\d+)d)?\$""")
        private val ENTITY = Regex("""&(amp|lt|gt|quot|apos|#\d+|#x[0-9a-fA-F]+);""")
        private val DATE = Regex("""([^.Z+]+T[\d:]+)(?:\.(\d+))?(Z|[+-]\d\d:\d\d)?""")

        fun resolveUrl(mpdUrl: String, baseUrl: String, path: String): String {
            if (path.startsWith("http://", ignoreCase = true) ||
                path.startsWith("https://", ignoreCase = true)
            ) {
                return path
            }
            val fullPath = if (baseUrl.isNotEmpty() && !baseUrl.startsWith("http")) {
                "$baseUrl$path"
            } else if (baseUrl.startsWith("http")) {
                return HlsRecorder.resolveUrl(baseUrl, path)
            } else {
                path
            }
            return HlsRecorder.resolveUrl(mpdUrl, fullPath)
        }

        /**
         * Lightweight XML parser for DASH MPD manifests.
         * Extracts the highest-bandwidth audio Representation and its SegmentTemplate.
         * Does not depend on any XML library beyond basic string operations.
         */
        fun parseMpd(xml: String, mpdUrl: String): ParsedMpd {
            val isDynamic = xml.contains("type=\"dynamic\"", ignoreCase = true)

            val minUpdatePeriod = Regex("""minimumUpdatePeriod="PT([^"]+)"""", RegexOption.IGNORE_CASE)
                .find(xml)?.let { parseDuration(it.groupValues[1]) } ?: 2.0

            val mediaDuration = Regex("""mediaPresentationDuration="PT([^"]+)"""", RegexOption.IGNORE_CASE)
                .find(xml)?.let { parseDuration(it.groupValues[1]) } ?: 0.0

            // Parse availabilityStartTime for live segment number calculation
            val availabilityStartTimeMs = Regex("""availabilityStartTime="([^"]+)"""", RegexOption.IGNORE_CASE)
                .find(xml)?.let { parseIso8601ToMs(it.groupValues[1]) }

            // Extract BaseURL at MPD level
            val mpdBaseUrl = Regex("""<BaseURL\b[^>]*>([^<]+)</BaseURL>""", RegexOption.IGNORE_CASE)
                .find(xml)?.groupValues?.get(1)?.trim()?.let(::decoded)

            // Find audio AdaptationSets
            val adaptationSets = findAudioAdaptationSets(xml)

            var bestRep: Representation? = null
            var bestTemplate: SegmentTemplateInfo? = null
            var bestBandwidth = -1L

            for (adaptationXml in adaptationSets) {
                // SegmentTemplate may be at AdaptationSet or Representation level
                val setTemplate = parseSegmentTemplate(adaptationXml)

                val representations = findRepresentations(adaptationXml)
                for (repXml in representations) {
                    val id = extractAttr(repXml, "id") ?: "1"
                    val bw = extractAttr(repXml, "bandwidth")?.toLongOrNull() ?: 0L
                    val mime = extractAttr(repXml, "mimeType")
                        ?: extractAttr(adaptationXml, "mimeType") ?: "audio/mp4"
                    val codecs = extractAttr(repXml, "codecs")
                        ?: extractAttr(adaptationXml, "codecs") ?: ""
                    val sampleRate = extractAttr(repXml, "audioSamplingRate")
                        ?: extractAttr(adaptationXml, "audioSamplingRate") ?: ""

                    if (bw > bestBandwidth) {
                        bestBandwidth = bw
                        bestRep = Representation(id, bw, mime, codecs, sampleRate)
                        // Representation-level template overrides AdaptationSet-level
                        bestTemplate = parseSegmentTemplate(repXml) ?: setTemplate
                    }
                }

                // If no Representation found but AdaptationSet has template info
                if (representations.isEmpty() && setTemplate != null && bestTemplate == null) {
                    bestRep = Representation("1", 0, "audio/mp4", "", "")
                    bestTemplate = setTemplate
                }
            }

            return ParsedMpd(
                isDynamic = isDynamic,
                minUpdatePeriodSec = minUpdatePeriod,
                mediaPresentationDurationSec = mediaDuration,
                availabilityStartTimeMs = availabilityStartTimeMs,
                baseUrl = mpdBaseUrl,
                representation = bestRep,
                segmentTemplate = bestTemplate,
                periodStartSec = Regex("""<Period\b[^>]*\bstart="PT([^"]+)"""", RegexOption.IGNORE_CASE)
                    .find(xml)?.let { secondsOf(it.groupValues[1]) } ?: 0.0,
                timeShiftBufferSec = Regex("""timeShiftBufferDepth="PT([^"]+)"""", RegexOption.IGNORE_CASE)
                    .find(xml)?.let { secondsOf(it.groupValues[1]) },
            )
        }

        private fun findAudioAdaptationSets(xml: String): List<String> {
            val results = mutableListOf<String>()
            // Match <AdaptationSet ... contentType="audio" ...> blocks
            val pattern = Regex("""<AdaptationSet\b[^>]*>[\s\S]*?</AdaptationSet>""", RegexOption.IGNORE_CASE)
            for (match in pattern.findAll(xml)) {
                val block = match.value
                val tag = block.substringBefore(">")
                val contentType = extractAttr(tag, "contentType")?.lowercase()
                val mimeType = extractAttr(tag, "mimeType")?.lowercase()
                if (contentType == "audio" || mimeType?.startsWith("audio/") == true) {
                    results.add(block)
                }
            }
            // If no content type, try matching by mimeType in Representations
            if (results.isEmpty()) {
                for (match in pattern.findAll(xml)) {
                    val block = match.value
                    if (block.contains("audio/", ignoreCase = true)) {
                        results.add(block)
                    }
                }
            }
            return results
        }

        private fun findRepresentations(adaptationXml: String): List<String> {
            val results = mutableListOf<String>()
            val pattern = Regex("""<Representation\b[^>]*(?:/>|>[\s\S]*?</Representation>)""", RegexOption.IGNORE_CASE)
            for (match in pattern.findAll(adaptationXml)) {
                results.add(match.value)
            }
            return results
        }

        private fun parseSegmentTemplate(xml: String): SegmentTemplateInfo? {
            val templateMatch = Regex("""<SegmentTemplate\b([^>]*(?:/>|>[\s\S]*?</SegmentTemplate>))""", RegexOption.IGNORE_CASE)
                .find(xml) ?: return null
            val templateBlock = templateMatch.value
            val tagAttrs = templateBlock.substringBefore(">")

            val init = extractAttr(tagAttrs, "initialization")
            val media = extractAttr(tagAttrs, "media")
            val startNumber = extractAttr(tagAttrs, "startNumber")?.toLongOrNull() ?: 1L
            val timescale = extractAttr(tagAttrs, "timescale")?.toLongOrNull() ?: 1L
            val duration = extractAttr(tagAttrs, "duration")?.toLongOrNull() ?: 0L

            // Parse SegmentTimeline entries
            val timelineEntries = mutableListOf<TimelineEntry>()
            val timelineMatch = Regex("""<SegmentTimeline>([\s\S]*?)</SegmentTimeline>""", RegexOption.IGNORE_CASE)
                .find(templateBlock)
            if (timelineMatch != null) {
                val sPattern = Regex("""<S\b([^>]*)/>""", RegexOption.IGNORE_CASE)
                for (sMatch in sPattern.findAll(timelineMatch.groupValues[1])) {
                    val sAttrs = sMatch.groupValues[1]
                    val t = extractAttr(sAttrs, "t")?.toLongOrNull()
                    val d = extractAttr(sAttrs, "d")?.toLongOrNull()?.takeIf { it > 0 } ?: continue
                    val r = (extractAttr(sAttrs, "r")?.toIntOrNull() ?: 0)
                        .coerceIn(-1, MAX_REPEAT_PER_ENTRY)
                    timelineEntries.add(TimelineEntry(t, d, r))
                }
            }

            return SegmentTemplateInfo(
                initTemplate = init,
                mediaTemplate = media,
                startNumber = startNumber,
                timescale = timescale,
                duration = duration,
                timelineEntries = timelineEntries,
                presentationTimeOffset = extractAttr(tagAttrs, "presentationTimeOffset")?.toLongOrNull() ?: 0L,
            )
        }

        private fun extractAttr(xml: String, attrName: String): String? {
            val pattern = Regex("""$attrName\s*=\s*"([^"]*)"""", RegexOption.IGNORE_CASE)
            return pattern.find(xml)?.groupValues?.get(1)?.let(::decoded)
        }

        /** XML can't hold these characters as they are. */
        private fun decoded(text: String): String = ENTITY.replace(text) {
            when (val name = it.groupValues[1]) {
                "amp" -> "&"
                "lt" -> "<"
                "gt" -> ">"
                "quot" -> "\""
                "apos" -> "'"
                else -> name.drop(1).let { code -> if (code.startsWith("x")) code.drop(1).toIntOrNull(16) else code.toIntOrNull() }
                    ?.takeIf(Character::isValidCodePoint)?.let { code -> String(Character.toChars(code)) } ?: it.value
            }
        }

        private fun parseDuration(ptStr: String): Double = secondsOf(ptStr).let { if (it > 0) it else 2.0 }

        private fun secondsOf(ptStr: String): Double {
            // Parse ISO 8601 duration fragments like "4S", "2.5S", "1M30S", "1H2M3S"
            var total = 0.0
            val hours = Regex("""(\d+(?:\.\d+)?)H""").find(ptStr)
            val minutes = Regex("""(\d+(?:\.\d+)?)M""").find(ptStr)
            val seconds = Regex("""(\d+(?:\.\d+)?)S""").find(ptStr)
            if (hours != null) total += hours.groupValues[1].toDouble() * 3600
            if (minutes != null) total += minutes.groupValues[1].toDouble() * 60
            if (seconds != null) total += seconds.groupValues[1].toDouble()
            return total
        }

        /**
         * Parse ISO 8601 datetime to milliseconds since epoch, or null.
         * Handles formats like "1970-01-01T00:00:00Z", "2024-01-01T00:00:00.000Z" and "2024-01-01T01:00:00+01:00".
         */
        private fun parseIso8601ToMs(dateStr: String): Long? = try {
            val (date, fraction, zone) = DATE.matchEntire(dateStr.trim())!!.destructured
            // Without a zone it is UTC.
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).parse(date + zone.ifEmpty { "Z" })!!.time +
                fraction.take(3).padEnd(3, '0').toLong()
        } catch (e: Exception) {
            android.util.Log.w(TAG, "Failed to parse availabilityStartTime")
            null
        }
    }
}
