package com.opensource.i2pradio.playback

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.ParserException
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.dash.manifest.DashManifest
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.media3.exoplayer.dash.manifest.Period
import androidx.media3.exoplayer.dash.manifest.ProgramInformation
import androidx.media3.exoplayer.dash.manifest.SegmentBase
import androidx.media3.exoplayer.dash.manifest.ServiceDescriptionElement
import androidx.media3.exoplayer.dash.manifest.UtcTimingElement
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * The only way to play DASH in this app.
 *
 * A live station without a clock of its own makes the library ask time.android.com what time it
 * is, with a socket of its own: past Tor, I2P, every proxy and every rule. So it always gets a
 * clock, that of this phone, unless the station names one that is asked through [requests].
 */
fun dashSource(requests: DataSource.Factory, item: MediaItem): DashMediaSource =
    DashMediaSource.Factory(LimitedLists(requests)).setManifestParser(PhoneClockParser()).createMediaSource(item)

internal class PhoneClockParser : DashManifestParser() {
    private var parts = 0

    override fun parse(uri: Uri, inputStream: InputStream): DashManifest {
        parts = 0
        return super.parse(uri, inputStream)
    }

    /** One short line can stand for thousands of millions of them. */
    override fun buildSegmentTimelineElement(startTime: Long, duration: Long): SegmentBase.SegmentTimelineElement {
        if (++parts > MAX_PARTS) throw ParserException.createForMalformedManifest("Too many parts", null)
        return super.buildSegmentTimelineElement(startTime, duration)
    }

    override fun buildMediaPresentationDescription(
        availabilityStartTime: Long, durationMs: Long, minBufferTimeMs: Long, dynamic: Boolean, minUpdateTimeMs: Long,
        timeShiftBufferDepthMs: Long, suggestedPresentationDelayMs: Long, publishTimeMs: Long, programInformation: ProgramInformation?,
        utcTiming: UtcTimingElement?, serviceDescription: ServiceDescriptionElement?, location: Uri?, periods: MutableList<Period>
    ): DashManifest = super.buildMediaPresentationDescription(
        availabilityStartTime, durationMs, minBufferTimeMs, dynamic, minUpdateTimeMs,
        timeShiftBufferDepthMs, suggestedPresentationDelayMs, publishTimeMs, programInformation,
        utcTiming?.takeIf { it.schemeIdUri in OVER_OUR_ROUTE } ?: phoneClock(), serviceDescription, location, periods
    )

    private companion object {
        const val MAX_PARTS = 1_000_000

        /** Everything else is refused, also what a later version of the library may learn. */
        val OVER_OUR_ROUTE = listOf("direct", "http-iso", "http-xsdate").flatMap { listOf("urn:mpeg:dash:utc:$it:2012", "urn:mpeg:dash:utc:$it:2014") }

        fun phoneClock(): UtcTimingElement {
            val format = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }
            return UtcTimingElement("urn:mpeg:dash:utc:direct:2014", format.format(Date()))
        }
    }
}
