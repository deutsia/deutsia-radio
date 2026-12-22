package com.opensource.i2pradio.util

import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.net.ForceFlags
import com.opensource.i2pradio.net.ProxySettings
import com.opensource.i2pradio.net.StreamRoute
import com.opensource.i2pradio.net.StreamRouter
import com.opensource.i2pradio.net.TorSnapshot
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList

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
}
