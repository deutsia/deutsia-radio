package com.opensource.i2pradio.util

import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.net.ForceFlags
import com.opensource.i2pradio.net.ProxySettings
import com.opensource.i2pradio.net.StreamRoute
import com.opensource.i2pradio.net.StreamRouter
import com.opensource.i2pradio.net.TorSnapshot
import android.util.Log
import com.opensource.i2pradio.net.SettingsSource
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

class PlaylistResolverRouteTest {

    private val server = MockWebServer()
    private val lookups = CopyOnWriteArrayList<String>()
    private val client = OkHttpClient.Builder().dns(object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            lookups += hostname
            return Dns.SYSTEM.lookup(hostname)
        }
    }).build()

    @Before fun setUp() = server.start()
    @After fun tearDown() = server.shutdown()

    private fun pls(target: String) = MockResponse()
        .setHeader("Content-Type", "audio/x-scpls").setBody("[playlist]\nFile1=$target\n")

    @Test
    fun `target on another route is returned without being contacted`() {
        val target = "http://abcdef.onion/stream"
        server.enqueue(pls(target))
        val result = PlaylistResolver.resolve(server.url("/a.pls").toString(), client) {
            !StreamRouter.isHiddenServiceUrl(it)
        }
        assertEquals(PlaylistResolver.Result.Resolved(target), result)
        assertEquals(1, server.requestCount)
        assertEquals(emptyList<String>(), lookups.filter { it.endsWith(".onion") })
    }

    @Test
    fun `an m3u with names is a playlist and not hls`() {
        val text = "#EXTM3U\n#EXTINF:-1,Some Radio\nhttp://abcdef.onion/stream\n"
        for (type in listOf("audio/x-mpegurl", "audio/mpegurl", "text/plain")) {
            server.enqueue(MockResponse().setHeader("Content-Type", type).setBody(text))
            val result = PlaylistResolver.resolve(server.url("/$type/a.m3u").toString(), client) { false }
            assertEquals(PlaylistResolver.Result.Resolved("http://abcdef.onion/stream"), result)
        }
        server.enqueue(MockResponse().setBody("#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\na.ts\n"))
        val hls = server.url("/b.m3u").toString()
        assertEquals(PlaylistResolver.Result.Resolved(hls, hlsDetected = true), PlaylistResolver.resolve(hls, client) { false })
    }

    @Test
    fun `the known address stays until the playlist names another one`() {
        fun choose() = PlaylistResolver.resolve(server.url("/kept.pls").toString(), client) { false }
        val old = PlaylistResolver.Result.Resolved("http://old.example/stream")
        val new = PlaylistResolver.Result.Resolved("http://new.example/stream")
        server.enqueue(pls(old.url))
        assertEquals(old, choose())
        PlaylistResolver.forget(server.url("/kept.pls").toString())
        repeat(2) {
            server.enqueue(MockResponse().setResponseCode(503))
            assertEquals(old, choose())
        }
        server.enqueue(pls(new.url))
        assertEquals(new, choose())
        // Asked each time until there was an answer, and not again after that.
        assertEquals(new, choose())
        assertEquals(4, server.requestCount)
    }

    @Test
    fun `a playlist is one whatever sound type the server gives it`() {
        val target = "http://abcdef.onion/stream"
        for (type in listOf("audio/scpls", "audio/mpeg")) {
            server.enqueue(pls(target).setHeader("Content-Type", type))
            assertEquals(type, PlaylistResolver.Result.Resolved(target), PlaylistResolver.resolve(server.url("/$type/c.pls").toString(), client) { false })
        }
        val sound = server.url("/sound.pls").toString()
        server.enqueue(MockResponse().setHeader("Content-Type", "audio/mpeg").setBody(Buffer().write(ByteArray(2000) { (it % 256).toByte() })))
        assertEquals(PlaylistResolver.Result.Resolved(sound), PlaylistResolver.resolve(sound, client) { false })
    }

    @Test
    fun `a live stream of an unknown type is not read for long`() {
        // 1 KB a second: the whole limit would take minutes, and the client gives up after 10 seconds.
        val quick = client.newBuilder().callTimeout(10, TimeUnit.SECONDS).build()
        server.enqueue(MockResponse().setHeader("Content-Type", "application/octet-stream")
            .setBody(Buffer().write(ByteArray(300_000) { -1 })).throttleBody(1024, 1, TimeUnit.SECONDS))
        val live = server.url("/live-unknown").toString()
        assertEquals(PlaylistResolver.Result.Resolved(live), PlaylistResolver.resolve(live, quick) { false })

        server.enqueue(MockResponse().setBody("\n#EXTM3U\n#EXTINF:6,${"a".repeat(2000)}\na.ts\n#EXT-X-TARGETDURATION:6\n"))
        val hls = server.url("/hls-unknown").toString()
        assertEquals(PlaylistResolver.Result.Resolved(hls, hlsDetected = true), PlaylistResolver.resolve(hls, client) { false })
    }

    /** The release version keeps its warnings, and they end up in bug reports. */
    @Test
    fun `no address goes to the log, whatever fails`() {
        val logged = CopyOnWriteArrayList<String>()
        mockkStatic(Log::class)
        try {
            every { Log.w(any<String>(), any<String>()) } answers { logged += secondArg<String>(); 0 }
            every { Log.w(any<String>(), any<String>(), any()) } answers { logged += secondArg<String>() + thirdArg<Throwable>(); 0 }
            every { Log.e(any<String>(), any<String>()) } answers { logged += secondArg<String>(); 0 }
            server.enqueue(MockResponse().setHeader("Content-Type", "text/html").setBody("<html>"))
            repeat(PlaylistResolver.MAX_DEPTH + 1) { server.enqueue(pls(server.url("/secret$it.pls").toString())) }
            val results = listOf(server.url("/secret").toString(), server.url("/secret.pls").toString(), "http://secret.invalid/a.pls")
                .map { url -> PlaylistResolver.resolve(url, client) { true } }
            assertEquals(3, results.filterIsInstance<PlaylistResolver.Result.Failed>().onEach { logged += it.reason }.size)
        } finally {
            unmockkStatic(Log::class)
        }
        assertEquals(6, logged.size)
        assertEquals(emptyList<String>(), logged.filter { "secret" in it || server.hostName in it || "127.0.0.1" in it })
    }

    @Test
    fun `tor and i2p may take as long as for the stream`() {
        assertEquals(6L, StreamResolver.timeoutSeconds(StreamRoute.Direct))
        for (type in ProxyType.values()) assertEquals(60L, StreamResolver.timeoutSeconds(StreamRoute.Proxied(type, ProxySettings(), SettingsSource.DEFAULT)))
    }

    /** What RadioService does with a station, up to the route the stream itself gets. */
    private fun routeAfterResolving(stationUrl: String, entry: String, type: ProxyType): StreamRoute {
        server.enqueue(pls(entry))
        server.enqueue(MockResponse().setHeader("Content-Type", "audio/mpeg"))
        val (pinnedType, pinnedProxy) = StreamRouter.pinToNetwork(type, ProxySettings("127.0.0.1", 4444), stationUrl)
        fun route(url: String) = StreamRouter.decide(
            ForceFlags(), TorSnapshot(false, "", 0), false, pinnedType, pinnedProxy, url, null
        )
        // Stands in for the Tor or I2P proxy: every name leads to the test server.
        val proxied = OkHttpClient.Builder().proxy(server.toProxyAddress()).build()
        val result = PlaylistResolver.resolve(stationUrl, proxied) { route(it) == route(stationUrl) }
        assertEquals(PlaylistResolver.Result.Resolved(entry), result)
        return route(entry)
    }

    @Test
    fun `playlist of a hidden service never leads to a direct connection`() {
        for ((host, expected) in listOf("abc.onion" to ProxyType.TOR, "abc.i2p" to ProxyType.I2P)) {
            val route = routeAfterResolving("http://$host/listen.pls", "http://tracker.example/s", ProxyType.NONE)
            assertEquals(expected, (route as StreamRoute.Proxied).type)
            assertEquals(expected.getDefaultPort(), route.proxy.port)
        }
        assertEquals(4, server.requestCount)
    }

    @Test
    fun `target on the same route is still probed`() {
        val target = server.url("/live").toString()
        server.enqueue(pls(target))
        server.enqueue(MockResponse().setHeader("Content-Type", "audio/mpeg"))
        val result = PlaylistResolver.resolve(server.url("/b.pls").toString(), client) {
            !StreamRouter.isHiddenServiceUrl(it)
        }
        assertEquals(PlaylistResolver.Result.Resolved(target), result)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `a playlist that is sent as html is read, and a page is not`() {
        val target = "http://abcdef.onion/stream"
        val lists = mapOf(
            "pls" to "[playlist]\nFile1=$target\n", "m3u" to "\uFEFF#EXTM3U\n$target\n",
            "asx" to "<asx version=\"3.0\"><entry><ref href=\"$target\"/></entry></asx>",
            "xspf" to "<?xml version=\"1.0\"?><playlist><trackList><track><location>$target</location></track></trackList></playlist>"
        )
        for ((ending, text) in lists) {
            server.enqueue(MockResponse().setHeader("Content-Type", "text/html; charset=UTF-8").setBody(text))
            val list = PlaylistResolver.resolve(server.url("/html.$ending").toString(), client) { false }
            // There is no XML parser here, but it gets as far as that.
            if (text.startsWith("<")) assertEquals("no entries in ${ending.uppercase()} playlist", (list as PlaylistResolver.Result.Failed).reason)
            else assertEquals(ending, PlaylistResolver.Result.Resolved(target), list)
            for (page in listOf("\n<!DOCTYPE html>\n<html>\nhttp://ads.example/\n</html>", "<HTML>\nhttp://ads.example/\n<ref href=\"$target\"/></HTML>")) {
                server.enqueue(MockResponse().setHeader("Content-Type", "text/html").setBody(page))
                val result = PlaylistResolver.resolve(server.url("/page${page.length}.$ending").toString(), client) { false }
                assertTrue("$ending $result", (result as PlaylistResolver.Result.Failed).reason.startsWith("got HTML"))
            }
        }
    }
}
