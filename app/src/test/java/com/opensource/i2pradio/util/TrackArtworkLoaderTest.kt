package com.opensource.i2pradio.util

import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.net.BlockReason
import com.opensource.i2pradio.net.ForceFlags
import com.opensource.i2pradio.net.ProxySettings
import com.opensource.i2pradio.net.PublicAddress
import com.opensource.i2pradio.net.StationRoute
import com.opensource.i2pradio.net.StreamRoute
import com.opensource.i2pradio.net.StreamRouter
import com.opensource.i2pradio.net.TorSnapshot
import com.opensource.i2pradio.util.TrackArtworkLoader.Result
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Dns
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

class TrackArtworkLoaderTest {

    private val server = MockWebServer()
    private val proxy = MockWebServer()
    private val asked = CopyOnWriteArrayList<String>()

    private val image = byteArrayOf(1, 2, 3)
    private val ordinary = StationRoute("http://radio.example/live", ProxyType.NONE, ProxySettings())
    private val tor = StationRoute("http://abc.onion/live", ProxyType.TOR, ProxySettings())

    @Before fun setUp() { server.start(); proxy.start() }
    @After fun tearDown() { server.shutdown(); proxy.shutdown() }

    private fun route(station: StationRoute, url: String, force: ForceFlags = ForceFlags()) = StreamRouter.decide(
        force, TorSnapshot(false, "127.0.0.1", 0), true, station.type, station.proxy, url, null
    )

    /** Every name leads to this computer, which counts as the internet here. */
    private fun loader(
        force: ForceFlags = ForceFlags(),
        isPublic: (InetAddress) -> Boolean = { true },
        timeoutMillis: Long = 5_000,
        dns: Dns = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                asked += hostname
                return listOf(InetAddress.getByName("127.0.0.1"))
            }
        },
        routeOf: (StationRoute, String) -> StreamRoute = { station, url -> route(station, url, force) }
    ) = TrackArtworkLoader(routeOf, isPublic, dns, timeoutMillis)

    private fun picture(type: String = "image/png") =
        MockResponse().setHeader("Content-Type", type).setBody(Buffer().write(image))

    private fun address(path: String = "/a.png", host: String = "pictures.example") = "http://$host:${server.port}$path"

    private fun load(loader: TrackArtworkLoader, address: String, station: StationRoute = ordinary) =
        runBlocking { loader.load(station, address) }

    @Test
    fun `loads a picture and says who asks but not for whom`() {
        server.enqueue(picture())
        val result = load(loader(), " ${address()} ")
        assertArrayEquals(image, (result as Result.Image).bytes)
        val request = server.takeRequest()
        assertEquals(StreamUserAgent.VALUE, request.getHeader("User-Agent"))
        assertNull(request.getHeader("Referer"))
        assertNull(request.getHeader("Cookie"))
    }

    @Test
    fun `refuses other schemes and local addresses without a request`() {
        val loader = loader(isPublic = PublicAddress::isPublic)
        listOf(
            "", "cover.jpg", "file:///sdcard/a.png", "content://media/1", "ftp://pictures.example/a.png",
            "http://127.0.0.1:${server.port}/a", "http://localhost:${server.port}/a", "http://[::1]:${server.port}/a",
            "http://192.168.1.1/a", "http://router/a", "http://pictures.example/" + "a".repeat(3000)
        ).forEach { assertSame(it, Result.NotAnImage, load(loader, it)) }
        assertTrue(asked.isEmpty())
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `a public name with a local address is refused before connecting`() {
        assertSame(Result.Failed, load(loader(isPublic = PublicAddress::isPublic), address()))
        assertEquals(listOf("pictures.example"), asked)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `one local address among public ones is enough to refuse`() {
        val dns = object : Dns {
            override fun lookup(hostname: String) = listOf("8.8.8.8", "127.0.0.1").map(InetAddress::getByName)
        }
        assertSame(Result.Failed, load(loader(isPublic = PublicAddress::isPublic, dns = dns), address()))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `follows a redirect but checks where it leads`() {
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", address("/b.png", "cdn.example")))
        server.enqueue(picture())
        assertTrue(load(loader(), address()) is Result.Image)
        assertEquals(listOf("pictures.example", "cdn.example"), asked)
    }

    @Test
    fun `a redirect into the local network or a hidden service is not followed`() {
        val isPublic = { address: InetAddress -> address.hostAddress != "127.0.0.2" }
        listOf("http://127.0.0.2:${server.port}/b", "http://router/b", "file:///b", "http://abc.onion/b").forEach {
            server.enqueue(MockResponse().setResponseCode(301).setHeader("Location", it))
            assertSame(it, Result.NotAnImage, load(loader(isPublic = isPublic), address()))
        }
        assertEquals(4, server.requestCount)
    }

    @Test
    fun `gives up on endless redirects`() {
        repeat(10) { server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/next")) }
        assertSame(Result.Failed, load(loader(), address()))
        assertEquals(5, server.requestCount)
    }

    @Test
    fun `the route is decided again for each redirect`() {
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/next"))
        var decisions = 0
        val loader = loader(routeOf = { _, _ ->
            // Force Tor was switched on meanwhile.
            if (decisions++ == 0) StreamRoute.Direct else StreamRoute.Blocked(BlockReason.TOR_NOT_CONNECTED)
        })
        assertSame(Result.Failed, load(loader, address()))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `only images are read`() {
        listOf("text/html", "image/svg+xml", "application/octet-stream").forEach {
            server.enqueue(picture(it))
            assertSame(it, Result.NotAnImage, load(loader(), address()))
        }
        server.enqueue(picture().removeHeader("Content-Type"))
        assertSame(Result.NotAnImage, load(loader(), address()))
        server.enqueue(picture("Image/JPEG; charset=x"))
        assertTrue(load(loader(), address()) is Result.Image)
    }

    @Test
    fun `a missing picture may be there for the next song`() {
        server.enqueue(MockResponse().setResponseCode(404))
        assertSame(Result.Failed, load(loader(), address()))
    }

    @Test
    fun `too large pictures are refused with and without a length`() {
        val large = Buffer().write(ByteArray(TrackArtworkLoader.MAX_BYTES.toInt() + 1))
        server.enqueue(MockResponse().setHeader("Content-Type", "image/png").setBody(large.clone()))
        assertSame(Result.NotAnImage, load(loader(), address()))
        server.enqueue(MockResponse().setHeader("Content-Type", "image/png").setChunkedBody(large, 65536))
        assertSame(Result.NotAnImage, load(loader(), address()))
    }

    @Test
    fun `the time limit covers all requests together`() {
        repeat(5) {
            server.enqueue(
                MockResponse().setResponseCode(302).setHeader("Location", "/next").setHeadersDelay(400, TimeUnit.MILLISECONDS)
            )
        }
        val start = System.nanoTime()
        assertSame(Result.Failed, load(loader(timeoutMillis = 700), address()))
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 1_500)
        assertTrue(server.requestCount <= 2)
    }

    @Test
    fun `a cancelled load ends at once`() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val started = CompletableDeferred<Unit>()
        val loader = loader(timeoutMillis = 60_000, routeOf = { _, _ -> started.complete(Unit); StreamRoute.Direct })
        val job = launch(Dispatchers.IO) { loader.load(ordinary, address()) }
        started.await()
        withTimeout(5_000) { job.cancelAndJoin() }
    }

    @Test
    fun `a Tor station without Tor sends nothing at all`() {
        val noTor = ServerSocket(0).use { it.localPort }
        val station = tor.copy(proxy = ProxySettings("127.0.0.1", noTor))
        listOf(address(), "http://abc.onion:${server.port}/a").forEach {
            assertSame(it, Result.Failed, load(loader(), it, station))
        }
        assertEquals(0, server.requestCount)
        assertTrue("looked up $asked", asked.isEmpty())
    }

    @Test
    fun `Force Tor without Tor sends nothing for any station`() {
        val loader = loader(force = ForceFlags(torAll = true))
        listOf(ordinary, tor).forEach { assertSame(Result.Failed, load(loader, address(), it)) }
        assertEquals(0, server.requestCount)
        assertTrue(asked.isEmpty())
    }

    @Test
    fun `a station's proxy gets the request and the name`() {
        proxy.enqueue(picture())
        val station = StationRoute("http://radio.example/", ProxyType.CUSTOM, ProxySettings("127.0.0.1", proxy.port))
        assertTrue(load(loader(isPublic = PublicAddress::isPublic), address(), station) is Result.Image)
        assertEquals("GET ${address()} HTTP/1.1", proxy.takeRequest().requestLine)
        assertEquals(0, server.requestCount)
        assertTrue(asked.isEmpty())
    }

    @Test
    fun `an I2P station loads from I2P and an ordinary one does not`() {
        proxy.enqueue(picture())
        val i2p = StationRoute("http://radio.i2p/", ProxyType.I2P, ProxySettings("127.0.0.1", proxy.port))
        assertTrue(load(loader(), "http://pictures.i2p/a.png", i2p) is Result.Image)
        assertEquals("pictures.i2p", proxy.takeRequest().getHeader("Host"))
        assertSame(Result.NotAnImage, load(loader(), "http://pictures.i2p/a.png"))
        assertEquals(1, proxy.requestCount)
        assertTrue(asked.isEmpty())
    }
}
