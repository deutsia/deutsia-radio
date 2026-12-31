package com.opensource.i2pradio.auto

import android.content.Context
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.data.RadioStationPasswordHelper
import com.opensource.i2pradio.net.ProxySettings
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.util.StreamResolver
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit

class AndroidAutoProxyHttpTest {

    private val context = mockk<Context>()

    @Before
    fun setUp() {
        mockkObject(PreferencesHelper, RadioStationPasswordHelper)
        every { PreferencesHelper.isAndroidAutoEnabled(any()) } returns true
        every { PreferencesHelper.isForceTorAll(any()) } returns false
        every { PreferencesHelper.isForceTorExceptI2P(any()) } returns false
        every { PreferencesHelper.isForceCustomProxy(any()) } returns false
        every { PreferencesHelper.isForceCustomProxyExceptTorI2P(any()) } returns false
        every { PreferencesHelper.isEmbeddedTorEnabled(any()) } returns false
        every { RadioStationPasswordHelper.getDecryptedPassword(any(), any()) } returns ""
        every { PreferencesHelper.addBandwidthUsage(any(), any()) } returns Unit
    }

    @After fun tearDown() = unmockkAll()

    private fun client(type: ProxyType, url: String = "http://radio.example/x.mp3", host: String = "", port: Int = 4444) =
        AndroidAutoProxyHttp.buildClient(
            context,
            RadioStation(name = "s", streamUrl = url, proxyType = type.name, proxyHost = host, proxyPort = port)
        )

    private fun assertProxy(proxy: Proxy?, type: Proxy.Type, port: Int) {
        assertEquals(type, proxy?.type())
        assertEquals("127.0.0.1:$port", (proxy?.address() as InetSocketAddress).let { "${it.hostString}:${it.port}" })
    }

    @Test
    fun `hidden service with type NONE goes through its proxy`() {
        assertProxy(client(ProxyType.NONE, "http://abc.onion/x").proxy, Proxy.Type.SOCKS, 9050)
        assertProxy(client(ProxyType.NONE, "http://abc.i2p/x").proxy, Proxy.Type.HTTP, 4444)
    }

    @Test
    fun `tor station saved with the I2P preset uses the tor port`() =
        assertProxy(client(ProxyType.TOR, host = "127.0.0.1", port = 4444).proxy, Proxy.Type.SOCKS, 9050)

    @Test
    fun `ordinary station is direct`() = assertNull(client(ProxyType.NONE).proxy)

    @Test
    fun `custom station without a proxy cannot connect`() {
        val blocked = client(ProxyType.CUSTOM)
        assertThrows(IOException::class.java) {
            blocked.newCall(Request.Builder().url("http://127.0.0.1:1/").build()).execute()
        }.also { assertEquals("Stream blocked: no permitted route", it.message) }
    }

    /** OkHttp takes no more than 2147483 seconds. */
    @Test
    fun `a proxy with a very long time to wait does not end the app`() {
        val station = RadioStation(name = "s", streamUrl = "http://radio.example/x.mp3", proxyType = "CUSTOM", useProxy = true, proxyHost = "10.0.0.1", proxyPort = 8080, proxyConnectionTimeout = 9_999_999)
        assertEquals(3_600_000, AndroidAutoProxyHttp.buildClient(context, station).connectTimeoutMillis)
        // The phone and the alarm have the number as it was saved.
        assertEquals(3600L, ProxySettings(connectionTimeoutSeconds = 9_999_999).connectSeconds)
        assertEquals(60L, ProxySettings().connectSeconds)
    }

    @Test
    fun `no client while a force mode is on`() {
        every { PreferencesHelper.isForceTorAll(any()) } returns true
        assertThrows(IllegalStateException::class.java) { client(ProxyType.NONE) }
    }

    @Test
    fun `the consents decide what the car gets`() {
        fun allowed(type: ProxyType, url: String = "http://radio.example/x.mp3") =
            AndroidAutoProxyHttp.isAllowed(context, RadioStation(name = "s", streamUrl = url, proxyType = type.name))
        every { PreferencesHelper.isAndroidAutoProxyStationsAllowed(any()) } returns false
        assertTrue(allowed(ProxyType.NONE))
        for (type in listOf(ProxyType.TOR, ProxyType.I2P, ProxyType.CUSTOM)) assertFalse(allowed(type))
        // The type alone does not say it.
        assertFalse(allowed(ProxyType.NONE, "http://abc.onion/x"))
        assertFalse(allowed(ProxyType.NONE, "http://abc.i2p/x"))

        every { PreferencesHelper.isAndroidAutoProxyStationsAllowed(any()) } returns true
        for (type in ProxyType.entries) assertTrue(allowed(type))
        every { PreferencesHelper.isForceCustomProxy(any()) } returns true
        for (type in ProxyType.entries) assertFalse(allowed(type))
        every { PreferencesHelper.isForceCustomProxy(any()) } returns false
        every { PreferencesHelper.isAndroidAutoEnabled(any()) } returns false
        for (type in ProxyType.entries) assertFalse(allowed(type))
    }

    @Test
    fun `a client made before a rule was chosen connects no more`() {
        val client = client(ProxyType.NONE)
        every { PreferencesHelper.isForceTorAll(any()) } returns true
        assertThrows(IOException::class.java) {
            client.newCall(Request.Builder().url("http://127.0.0.1:1/").build()).execute()
        }.also { assertEquals("Stream blocked: not allowed in Android Auto", it.message) }
    }

    private fun playlist(target: (MockWebServer) -> String, type: ProxyType = ProxyType.NONE, name: String = "a.pls", look: (MockWebServer, () -> String) -> Unit) =
        MockWebServer().use { server ->
            server.start()
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest) = MockResponse().setHeader("Content-Type", "audio/x-scpls").setBody("[playlist]\nFile1=${target(server)}\n")
            }
            val station = RadioStation(name = "s", streamUrl = server.url("/$name").toString(), proxyType = type.name)
            val settings = AndroidAutoProxyHttp.settingsOf(context, station)
            val route = AndroidAutoProxyHttp.routeOf(context, settings)
            look(server) { AndroidAutoProxyHttp.streamOf(context, settings, route, AndroidAutoProxyHttp.buildClient(context, station, route)).url.toString() }
        }

    @Test
    fun `a playlist leads to its stream, and is read anew every time`() =
        playlist({ "http://radio.example/${it.requestCount}.mp3" }) { _, stream ->
            assertEquals("http://radio.example/1.mp3", stream())
            assertEquals("http://radio.example/2.mp3", stream())
        }

    @Test
    fun `an address that is no playlist is not asked`() =
        playlist({ "http://radio.example/x.mp3" }, name = "live") { server, stream ->
            assertEquals(server.url("/live").toString(), stream())
            assertEquals(0, server.requestCount)
        }

    @Test
    fun `a playlist that is the stream itself says so`() {
        for ((body, isHls) in listOf(HLS to true, "#EXTM3U\n#EXTINF:-1,Radio\nhttp://radio.example/x.mp3\n" to false)) MockWebServer().use { server ->
            server.enqueue(MockResponse().setHeader("Content-Type", "application/vnd.apple.mpegurl").setBody(body))
            val station = RadioStation(name = "s", streamUrl = server.url("/a.m3u").toString(), proxyType = ProxyType.NONE.name)
            val settings = AndroidAutoProxyHttp.settingsOf(context, station)
            val route = AndroidAutoProxyHttp.routeOf(context, settings)
            val stream = AndroidAutoProxyHttp.streamOf(context, settings, route, AndroidAutoProxyHttp.buildClient(context, station, route))
            assertEquals(isHls, stream.isHls)
            assertEquals(isHls, stream.url == server.url("/a.m3u"))
        }
    }

    @Test
    fun `a playlist that names HLS says so`() = MockWebServer().use { server ->
        server.enqueue(MockResponse().setHeader("Content-Type", "audio/x-scpls").setBody("[playlist]\nFile1=http://radio.example/live.m3u8\n"))
        val station = RadioStation(name = "s", streamUrl = server.url("/a.pls").toString(), proxyType = ProxyType.NONE.name)
        val settings = AndroidAutoProxyHttp.settingsOf(context, station)
        val route = AndroidAutoProxyHttp.routeOf(context, settings)
        val stream = AndroidAutoProxyHttp.streamOf(context, settings, route, AndroidAutoProxyHttp.buildClient(context, station, route))
        assertEquals("http://radio.example/live.m3u8", stream.url.toString())
        assertTrue(stream.isHls)
    }

    @Test
    fun `HLS is known by its first words, and a stream is not waited for`() {
        var looked = 0L
        fun look(answer: MockResponse) = MockWebServer().use { server ->
            server.enqueue(answer)
            val station = RadioStation(name = "s", streamUrl = server.url("/live").toString(), proxyType = ProxyType.NONE.name)
            AndroidAutoProxyHttp.buildClient(context, station).newCall(Request.Builder().url(server.url("/live")).build()).execute().use {
                AndroidAutoProxyHttp.isHls(it).also { looked = System.nanoTime() } to it.body!!.source().readUtf8(5)
            }
        }
        assertEquals(true to "#EXTM", look(MockResponse().setBody(HLS)))
        assertEquals(false to "#EXTM", look(MockResponse().setBody("#EXTM3U\n#EXTINF:-1,Radio\nhttp://radio.example/x.mp3\n")))
        assertEquals(false to "#EXTM", look(MockResponse().setResponseCode(404).setBody(HLS)))
        // The next bytes come after three seconds.
        val start = System.nanoTime()
        assertEquals(false to "sound", look(MockResponse().setBody("sound".repeat(40)).throttleBody(100, 3, TimeUnit.SECONDS)))
        assertTrue(looked - start < TimeUnit.SECONDS.toNanos(2))
    }

    private fun slowly(body: MockResponse.() -> Unit, look: (() -> String) -> Unit) {
        mockkObject(StreamResolver)
        every { StreamResolver.timeoutSeconds(any()) } returns 1
        playlist({ "http://radio.example/x.mp3" }) { server, stream ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest) =
                    MockResponse().setHeader("Content-Type", "audio/x-scpls").setBody("[playlist]\nFile1=http://radio.example/x.mp3\n").apply(body)
            }
            look(stream)
        }
    }

    @Test
    fun `a playlist may take longer than one wait, as on the phone`() =
        slowly({ throttleBody(12, 500, TimeUnit.MILLISECONDS) }) { assertEquals("http://radio.example/x.mp3", it()) }

    @Test
    fun `a playlist that says nothing is given up`() =
        slowly({ setSocketPolicy(SocketPolicy.NO_RESPONSE) }) { stream ->
            assertEquals("The playlist cannot be read", assertThrows(IOException::class.java) { stream() }.message)
        }

    @Test
    fun `a playlist never leads to another route`() {
        for (hidden in listOf("http://abc.onion/x.mp3", "http://abc.i2p/x.mp3")) playlist({ hidden }) { server, stream ->
            assertEquals("Stream blocked: the playlist leads to another route", assertThrows(IOException::class.java) { stream() }.message)
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun `the playlist of a hidden service leads to an ordinary address through its proxy`() {
        every { PreferencesHelper.isAndroidAutoProxyStationsAllowed(any()) } returns true
        for ((host, type, port) in listOf(Triple("abc.onion", Proxy.Type.SOCKS, 9050), Triple("abc.i2p", Proxy.Type.HTTP, 4444))) {
            // What is stored was not chosen for this network.
            val station = RadioStation(name = "s", streamUrl = "http://$host/a.pls", proxyType = ProxyType.NONE.name, proxyHost = "10.0.0.1", proxyPort = 1)
            val settings = AndroidAutoProxyHttp.settingsOf(context, station)
            val route = AndroidAutoProxyHttp.routeOf(context, settings)
            val client = AndroidAutoProxyHttp.buildClient(context, station, route)
            assertProxy(client.proxy, type, port)
            // Nobody is at the proxy here.
            val answered = client.newBuilder().addInterceptor {
                Response.Builder().request(it.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body("[playlist]\nFile1=http://radio.example/x.mp3\n".toResponseBody("audio/x-scpls".toMediaType())).build()
            }.build()
            assertEquals("http://radio.example/x.mp3", AndroidAutoProxyHttp.streamOf(context, settings, route, answered).url.toString())
        }
    }

    @Test
    fun `the playlist of a station with a proxy is never read past it`() {
        for (type in listOf(ProxyType.TOR, ProxyType.I2P, ProxyType.CUSTOM)) playlist({ "http://radio.example/x.mp3" }, type) { server, stream ->
            assertThrows(type.name, IOException::class.java) { stream() }
            assertEquals(type.name, 0, server.requestCount)
        }
    }

    private companion object {
        const val HLS = "#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXT-X-MEDIA-SEQUENCE:7\n#EXTINF:4,\npart7.aac\n"
    }
}
