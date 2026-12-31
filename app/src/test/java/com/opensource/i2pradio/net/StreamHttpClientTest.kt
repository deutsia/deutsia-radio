package com.opensource.i2pradio.net

import com.opensource.i2pradio.data.ProxyType
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ProxySelector
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.net.URI
import java.net.UnknownHostException
import java.security.KeyStore
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlin.concurrent.thread

class StreamHttpClientTest {

    private val target = MockWebServer()
    private val socks = FakeSocks5()

    @Before fun setUp() = target.start()
    @After fun tearDown() { target.shutdown(); socks.close() }

    private fun client(route: StreamRoute) = StreamHttpClient.apply(OkHttpClient.Builder(), route).build()

    private fun custom(port: Int, protocol: String, user: String = "", pass: String = "", auth: String = "NONE") =
        StreamRoute.Proxied(
            ProxyType.CUSTOM, ProxySettings("127.0.0.1", port, protocol, user, pass, auth), SettingsSource.STATION
        )

    private fun OkHttpClient.fetch(url: String) =
        newCall(Request.Builder().url(url).build()).execute().use { it.code to it.body!!.string() }

    @Test
    fun `socks proxy gets the station's login and the unresolved host name`() {
        target.enqueue(MockResponse().setBody("audio"))
        val result = client(custom(socks.port, "SOCKS5", "st", "secret")).fetch("http://abc.onion/x")
        assertEquals(200 to "audio", result)
        assertEquals(listOf("st:secret"), socks.logins)
        assertEquals(listOf("abc.onion"), socks.hosts)
    }

    @Test
    fun `two socks logins do not mix`() {
        repeat(2) { target.enqueue(MockResponse()) }
        val a = client(custom(socks.port, "SOCKS5", "a", "1"))
        val b = client(custom(socks.port, "SOCKS5", "b", "2"))
        a.fetch("http://one.example/")
        b.fetch("http://two.example/")
        assertEquals(listOf("a:1", "b:2"), socks.logins)
    }

    @Test
    fun `http proxy gets the login only after it asks`() {
        target.enqueue(MockResponse().setResponseCode(407).addHeader("Proxy-Authenticate", "Basic realm=\"p\""))
        target.enqueue(MockResponse().setBody("audio"))
        assertEquals(200 to "audio", client(custom(target.port, "HTTP", "st", "secret")).fetch("http://radio.example/x"))
        assertNull(target.takeRequest().getHeader("Proxy-Authorization"))
        assertEquals(okhttp3.Credentials.basic("st", "secret"), target.takeRequest().getHeader("Proxy-Authorization"))
    }

    @Test
    fun `a name without a password is a login too`() {
        target.enqueue(MockResponse().setResponseCode(407).addHeader("Proxy-Authenticate", "Basic realm=\"p\""))
        repeat(2) { target.enqueue(MockResponse().setBody("audio")) }
        assertEquals(200 to "audio", client(custom(target.port, "HTTP", "st")).fetch("http://radio.example/x"))
        assertNull(target.takeRequest().getHeader("Proxy-Authorization"))
        assertEquals(okhttp3.Credentials.basic("st", ""), target.takeRequest().getHeader("Proxy-Authorization"))
        assertEquals(200 to "audio", client(custom(socks.port, "SOCKS5", "st")).fetch("http://radio.example/x"))
        assertEquals(listOf("st:"), socks.logins)
    }

    @Test
    fun `http proxy login does not follow a redirect into a tunnel`() {
        for (auth in listOf("BASIC" to "Basic realm=\"p\"", "DIGEST" to "Digest realm=\"p\", nonce=\"n\", qop=\"auth\"")) {
            target.enqueue(MockResponse().setResponseCode(407).addHeader("Proxy-Authenticate", auth.second))
            target.enqueue(MockResponse().setResponseCode(302).addHeader("Location", "https://cdn.example/live"))
            withTlsOrigin { origin, proxy, trust ->
                origin.enqueue(MockResponse().setBody("audio"))
                val route = custom(proxy.port, "HTTP", "st", "secret", auth.first)
                assertEquals(200 to "audio", trust(client(route)).fetch("http://radio.example/live"))
                target.takeRequest()
                assertNotNull(target.takeRequest().getHeader("Proxy-Authorization"))
                assertNull(origin.takeRequest().getHeader("Proxy-Authorization"))
            }
        }
    }

    /** The proxy takes a login only for the address it was made for. */
    @Test
    fun `digest login is made anew after a redirect, and refused only once`() {
        target.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                // The path that the proxy sees is a whole address, and request.path does not have it.
                val path = "/" + request.requestLine.substringBeforeLast(' ').substringAfterLast('/')
                val login = request.getHeader("Proxy-Authorization").orEmpty()
                return when {
                    path == "/never" || "uri=\"$path\"" !in login -> MockResponse().setResponseCode(407)
                        .setHeader("Proxy-Authenticate", "Digest realm=\"a, b\", nonce=\"n\", qop=\"auth-int,auth\"")
                    "realm=\"a, b\"" !in login || "qop=auth," !in "$login," -> MockResponse().setResponseCode(500)
                    path == "/one" -> MockResponse().setResponseCode(302).setHeader("Location", "http://other.example/two")
                    else -> MockResponse()
                }
            }
        }
        val client = client(custom(target.port, "HTTP", "müller", "secret", "DIGEST"))
        fun code(path: String) = client.newCall(Request.Builder().url("http://radio.example$path").build()).execute().use { it.code }
        assertEquals(200, code("/one"))
        val before = target.requestCount
        assertEquals(407, code("/never"))
        assertEquals(2, target.requestCount - before)
    }

    @Test
    fun `https server cannot ask for the proxy login`() = withTlsOrigin { origin, proxy, trust ->
        repeat(2) {
            origin.enqueue(MockResponse().setResponseCode(407).addHeader("Proxy-Authenticate", "Basic realm=\"p\""))
        }
        val route = custom(proxy.port, "HTTP", "st", "secret")
        assertEquals(407, trust(client(route)).fetch("https://cdn.example/live").first)
        repeat(origin.requestCount) { assertNull(origin.takeRequest().getHeader("Proxy-Authorization")) }
    }

    @Test
    fun `https stream still logs in to the proxy itself`() = withTlsOrigin(askForLogin = true) { origin, proxy, trust ->
        origin.enqueue(MockResponse().setBody("audio"))
        val route = custom(proxy.port, "HTTP", "st", "secret")
        assertEquals(200 to "audio", trust(client(route)).fetch("https://cdn.example/live"))
        assertEquals(listOf(okhttp3.Credentials.basic("st", "secret")), proxy.tunnelLogins)
        assertNull(origin.takeRequest().getHeader("Proxy-Authorization"))
    }

    @Test
    fun `blocked route has no client`() {
        assertThrows(IllegalStateException::class.java) {
            client(StreamRoute.Blocked(BlockReason.TOR_NOT_CONNECTED))
        }
        assertThrows(IOException::class.java) { StreamHttpClient.blocked().fetch(target.url("/").toString()) }
        assertEquals(0, target.requestCount)
    }

    @Test
    fun `direct client refuses hidden hosts, also after a redirect`() {
        target.enqueue(MockResponse().setResponseCode(302).addHeader("Location", "http://abc.onion/x"))
        val direct = client(StreamRoute.Direct)
        assertThrows(UnknownHostException::class.java) { direct.fetch(target.url("/").toString()) }
        assertEquals(1, target.requestCount)
        assertThrows(UnknownHostException::class.java) { direct.dns.lookup("X.I2P.") }
    }

    /** OkHttp gives the proxy of the phone every name, without looking it up. */
    @Test
    fun `direct client tells no hidden host to the proxy of the phone`() {
        val before = ProxySelector.getDefault()
        ProxySelector.setDefault(object : ProxySelector() {
            override fun select(uri: URI?) = listOf(target.toProxyAddress())
            override fun connectFailed(uri: URI?, address: SocketAddress?, failure: IOException?) = Unit
        })
        try {
            val direct = client(StreamRoute.Direct)
            target.enqueue(MockResponse().setBody("audio"))
            assertEquals("other names go there", 200 to "audio", direct.fetch("http://radio.example/x"))
            target.enqueue(MockResponse().setResponseCode(302).addHeader("Location", "https://abc.onion/x"))
            for (url in listOf("http://radio.example/moved", "http://abc.onion/x", "https://abc.i2p/x")) {
                assertThrows(url, UnknownHostException::class.java) { direct.fetch(url) }
            }
            assertEquals(2, target.requestCount)
        } finally {
            ProxySelector.setDefault(before)
        }
    }

    private fun threads() = Thread.getAllStackTraces().keys.map { it.name }

    private fun OkHttpClient.queue(url: String, onEnd: () -> Unit = {}) = newCall(Request.Builder().url(url).build()).also {
        it.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = onEnd()
            override fun onResponse(call: Call, response: Response) = response.close()
        })
    }

    /** Android writes the names of all threads into its report if the app hangs. */
    @Test
    fun `no thread is named after the server that it waits for`() {
        target.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val call = client(StreamRoute.Direct).queue("http://localhost:${target.port}/live")
        target.takeRequest()
        assertEquals(emptyList<String>(), threads().filter { "localhost" in it })
        call.cancel()
        val ended = CountDownLatch(1)
        var name = ""
        StreamHttpClient.blocked().queue("http://localhost/live") { name = Thread.currentThread().name; ended.countDown() }
        ended.await()
        assertFalse(name, "localhost" in name)
    }

    /** Then its name goes into the log. OkHttp has put the one from before back by then. */
    @Test
    fun `a crash does not name the server either`() {
        val before = Thread.getDefaultUncaughtExceptionHandler()
        val name = java.util.concurrent.LinkedBlockingQueue<String>()
        Thread.setDefaultUncaughtExceptionHandler { thread, _ -> name += thread.name }
        try {
            OkHttpClient.Builder().addInterceptor { throw IllegalStateException() }.build().queue("http://localhost/live")
            assertEquals("OkHttp Dispatcher", name.take())
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(before)
        }
    }

    @Test
    fun `an open connection has no name of the server if that must be hidden`() = withTlsOrigin { origin, proxy, trust ->
        try {
            for (hides in listOf(false, true)) {
                StreamHttpClient.hidesServers = { hides }
                origin.enqueue(MockResponse().setBody("audio"))
                val client = trust(client(custom(proxy.port, "HTTP")))
                assertEquals(200 to "audio", client.fetch("https://cdn.example/live"))
                assertEquals(!hides, threads().any { "cdn.example" in it })
                client.connectionPool.evictAll()
                val end = System.nanoTime() + 5_000_000_000
                while (threads().any { "cdn.example" in it } && System.nanoTime() < end) Thread.sleep(20)
            }
        } finally {
            StreamHttpClient.hidesServers = { false }
        }
    }

    private fun withTlsOrigin(
        askForLogin: Boolean = false,
        block: (MockWebServer, FakeHttpProxy, (OkHttpClient) -> OkHttpClient) -> Unit
    ) {
        val password = "testing".toCharArray()
        val store = KeyStore.getInstance("PKCS12")
        javaClass.getResourceAsStream("/cdn.example.p12").use { store.load(it, password) }
        val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, password) }
        val trusted = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(store) }
        val tls = SSLContext.getInstance("TLS").apply { init(keys.keyManagers, trusted.trustManagers, null) }
        val origin = MockWebServer().apply { useHttps(tls.socketFactory, false); start() }
        try {
            FakeHttpProxy(origin.port, askForLogin).use { proxy ->
                block(origin, proxy) {
                    it.newBuilder()
                        .sslSocketFactory(tls.socketFactory, trusted.trustManagers[0] as X509TrustManager).build()
                }
            }
        } finally {
            origin.shutdown()
        }
    }

    /** Tunnels CONNECT to [tlsPort], where the proxy cannot see the headers, and hands the rest to [target]. */
    private inner class FakeHttpProxy(private val tlsPort: Int, private val askForLogin: Boolean) : AutoCloseable {
        private val server = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        val port: Int get() = server.localPort
        val tunnelLogins = CopyOnWriteArrayList<String>()

        init {
            thread(isDaemon = true) {
                while (!server.isClosed) {
                    val client = try { server.accept() } catch (e: IOException) { break }
                    thread(isDaemon = true) { try { serve(client) } catch (e: IOException) { client.close() } }
                }
            }
        }

        private fun serve(client: Socket) {
            val input = client.getInputStream()
            fun head(): String {
                val text = StringBuilder()
                while (!text.endsWith("\r\n\r\n")) {
                    val c = input.read()
                    if (c < 0) throw IOException("closed")
                    text.append(c.toChar())
                }
                return text.toString()
            }
            var head = head()
            val tunnel = head.startsWith("CONNECT ")
            if (tunnel) {
                fun login() = Regex("(?i)proxy-authorization: (.*)\r").find(head)?.groupValues?.get(1)
                if (askForLogin && login() == null) {
                    client.getOutputStream().write(
                        ("HTTP/1.1 407 Login\r\nProxy-Authenticate: Basic realm=\"p\"\r\n" +
                            "Content-Length: 0\r\n\r\n").toByteArray()
                    )
                    head = head()
                }
                login()?.let { tunnelLogins += it }
                client.getOutputStream().write("HTTP/1.1 200 OK\r\n\r\n".toByteArray())
            }
            val upstream = Socket("127.0.0.1", if (tunnel) tlsPort else target.port)
            if (!tunnel) upstream.getOutputStream().write(head.toByteArray())
            thread(isDaemon = true) {
                try { upstream.getInputStream().copyTo(client.getOutputStream()) } catch (e: IOException) { }
            }
            input.copyTo(upstream.getOutputStream())
        }

        override fun close() = server.close()
    }

    /** Requires a login, records it and the requested host, and connects everything to [target]. */
    private inner class FakeSocks5 : AutoCloseable {
        private val server = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        val port: Int get() = server.localPort
        val logins = CopyOnWriteArrayList<String>()
        val hosts = CopyOnWriteArrayList<String>()

        init {
            thread(isDaemon = true) {
                while (!server.isClosed) {
                    val client = try { server.accept() } catch (e: IOException) { break }
                    thread(isDaemon = true) { try { serve(client) } catch (e: IOException) { client.close() } }
                }
            }
        }

        private fun serve(client: Socket) {
            val input = DataInputStream(client.getInputStream())
            val out = client.getOutputStream()
            fun text() = ByteArray(input.readUnsignedByte()).also { input.readFully(it) }.decodeToString()
            input.readByte(); text()                          // version, methods
            out.write(byteArrayOf(5, 2)); input.readByte()    // login required
            logins += "${text()}:${text()}"
            out.write(byteArrayOf(1, 0))
            ByteArray(3).also { input.readFully(it) }
            check(input.readUnsignedByte() == 3) { "expected a host name, not an address" }
            hosts += text()
            input.readUnsignedShort()
            out.write(byteArrayOf(5, 0, 0, 1, 0, 0, 0, 0, 0, 0))
            val upstream = Socket("127.0.0.1", target.port)
            thread(isDaemon = true) { try { upstream.getInputStream().copyTo(out) } catch (e: IOException) { } }
            input.copyTo(upstream.getOutputStream())
        }

        override fun close() = server.close()
    }
}
