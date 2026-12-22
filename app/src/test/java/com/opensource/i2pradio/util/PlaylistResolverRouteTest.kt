package com.opensource.i2pradio.util

import com.opensource.i2pradio.net.StreamRouter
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
