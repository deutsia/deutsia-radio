package com.opensource.i2pradio.ui

import androidx.media3.exoplayer.util.SntpClient
import java.net.DatagramSocket
import java.net.DatagramSocketImplFactory
import java.net.SocketException
import java.util.concurrent.atomic.AtomicInteger

/**
 * Counts how often this process asks a time server, and lets none of it out. The player library
 * does so by itself, past every proxy. OkHttp never uses this kind of socket.
 */
object TimeQuestions {
    private val asked = AtomicInteger()

    init {
        DatagramSocket.setDatagramSocketImplFactory(DatagramSocketImplFactory {
            asked.incrementAndGet()
            throw SocketException("No datagrams in a test")
        })
    }

    val count get() = asked.get()

    /** The library asks only once in a process that had an answer. Another server makes it forget that. */
    fun begin() {
        SntpClient.setNtpHost("time.invalid")
        // A number, so that no name is looked up before the socket is opened.
        SntpClient.setNtpHost("127.0.0.1")
        asked.set(0)
    }

    /** A live DASH station that says nothing of its clock, or [timing]. Its parts do not exist. */
    fun station(timing: String = "") = LocalServer(page = { path ->
        if (!path.endsWith(".mpd")) null else """<?xml version="1.0" encoding="utf-8"?>
            <MPD xmlns="urn:mpeg:dash:schema:mpd:2011" profiles="urn:mpeg:dash:profile:isoff-live:2011" type="dynamic"
              availabilityStartTime="2024-01-01T00:00:00Z" minimumUpdatePeriod="PT30S" timeShiftBufferDepth="PT60S" minBufferTime="PT2S">
              <Period id="0" start="PT0S"><AdaptationSet contentType="audio" mimeType="audio/mp4" codecs="mp4a.40.2">
                <SegmentTemplate media="part-${'$'}Number${'$'}.m4s" initialization="part-init.mp4" duration="2" startNumber="1"/>
                <Representation id="a" bandwidth="64000" audioSamplingRate="44100"/>
              </AdaptationSet></Period>$timing
            </MPD>""".trimIndent().toByteArray()
    }) { it.getOutputStream().write("HTTP/1.1 404 No\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()) }

    const val NTP = """<UTCTiming schemeIdUri="urn:mpeg:dash:utc:ntp:2014" value="time.example"/>"""

    /** The library knows what time it is by then, or gave up. */
    val LocalServer.wasAskedForAPart get() = paths.any { "part-" in it }
}
