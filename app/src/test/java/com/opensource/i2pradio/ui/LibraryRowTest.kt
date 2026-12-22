package com.opensource.i2pradio.ui

import com.opensource.i2pradio.data.RadioStation
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryRowTest {

    private val station = RadioStation(id = 7, name = "One", streamUrl = "http://a.example/live", addedTimestamp = 1)

    @Test
    fun `whatever a tap on the row uses makes it a different row`() {
        listOf(
            station.copy(streamUrl = "http://b.example/live"),
            station.copy(proxyHost = "10.0.0.1"),
            station.copy(proxyPort = 1080),
            station.copy(customProxyProtocol = "SOCKS5"),
            station.copy(proxyUsername = "user"),
            station.copy(proxyPassword = "secret"),
            station.copy(proxyAuthType = "DIGEST"),
            station.copy(proxyConnectionTimeout = 60),
            station.copy(hlsHint = true),
            station.copy(codecHint = "AAC"),
            station.copy(name = "Two"),
            station.copy(isLiked = true)
        ).forEach { assertFalse(it.toString(), isSameRow(station, it)) }
    }

    @Test
    fun `playing or moving a station does not redraw its row`() {
        assertTrue(isSameRow(station, station.copy(lastPlayedAt = 5, displayOrder = 3)))
    }
}
