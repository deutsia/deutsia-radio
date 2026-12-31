package com.opensource.i2pradio.playback

import android.net.Uri
import androidx.media3.common.ParserException
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSpec
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** A list is read as a whole, and a hostile one would use up all the memory. */
class ListLimitTest {
    private fun read(size: Int, flags: Int): Int {
        val source = LimitedLists { ByteArrayDataSource(ByteArray(size)) }.createDataSource()
        source.open(DataSpec.Builder().setUri("http://radio.example/live.mpd").setFlags(flags).build())
        val buffer = ByteArray(8192)
        return generateSequence { source.read(buffer, 0, buffer.size).takeIf { it >= 0 } }.sum()
    }

    @Test
    fun onlyAListHasALimit() {
        val most = LimitedLists.MAX_BYTES.toInt()
        assertEquals(most, read(most, DataSpec.FLAG_ALLOW_GZIP))
        assertThrows(IOException::class.java) { read(most + 1, DataSpec.FLAG_ALLOW_GZIP) }
        assertEquals(2 * most, read(2 * most, 0))
    }

    private fun parse(parser: PhoneClockParser, repeats: Int) = parser.parse(
        Uri.parse("http://radio.example/live.mpd"),
        """<MPD type="static" mediaPresentationDuration="PT60S"><Period><AdaptationSet mimeType="audio/mp4"><SegmentTemplate media="${'$'}Time${'$'}.m4s" timescale="1">
            <SegmentTimeline><S t="0" d="2" r="$repeats"/></SegmentTimeline></SegmentTemplate><Representation id="a" bandwidth="1"/></AdaptationSet></Period></MPD>""".byteInputStream()
    )

    @Test
    fun aShortLineCannotStandForAnyNumberOfParts() {
        val parser = PhoneClockParser()
        assertThrows(ParserException::class.java) { parse(parser, 2_000_000_000) }
        // The same one reads the list again and again.
        repeat(30) { assertEquals(1, parse(parser, 50_000).periodCount) }
    }
}
