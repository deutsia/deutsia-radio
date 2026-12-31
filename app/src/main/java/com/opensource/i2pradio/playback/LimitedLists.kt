package com.opensource.i2pradio.playback

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.IOException

/**
 * Ends an HLS or DASH list that is larger than any real one. It is read as a whole, so an endless
 * one, or a small one that was packed, would use up all the memory. The sound itself has no limit.
 */
@OptIn(UnstableApi::class)
internal class LimitedLists(private val requests: DataSource.Factory) : DataSource.Factory {
    override fun createDataSource(): DataSource = Limited(requests.createDataSource())

    private class Limited(private val source: DataSource) : DataSource by source {
        private var left = Long.MAX_VALUE

        override fun open(dataSpec: DataSpec): Long {
            // The library asks only for lists like this.
            left = if (dataSpec.isFlagSet(DataSpec.FLAG_ALLOW_GZIP)) MAX_BYTES else Long.MAX_VALUE
            return source.open(dataSpec)
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val count = source.read(buffer, offset, length)
            if (count > 0) left -= count
            if (left < 0) throw IOException("The list of the stream is too long")
            return count
        }

        override fun getResponseHeaders(): Map<String, List<String>> = source.responseHeaders
    }

    companion object {
        /** After it was unpacked. */
        const val MAX_BYTES = 4 * 1024 * 1024L
    }
}
