package com.opensource.i2pradio.recording

import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.net.BlockReason
import com.opensource.i2pradio.net.ForceFlags
import com.opensource.i2pradio.net.ProxySettings
import com.opensource.i2pradio.net.StationRoute
import com.opensource.i2pradio.net.StreamRoute
import com.opensource.i2pradio.net.StreamRouter
import com.opensource.i2pradio.net.TorSnapshot
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

class StreamRecorderTest {

    private val server = MockWebServer()
    private val store = MemoryStore()
    private var settings = RetrySettings(enabled = true, windowMillis = 5_000, intervalMillis = 20)

    @Before fun setUp() = server.start()
    @After fun tearDown() = server.shutdown()

    private class MemoryStore : RecordingStore {
        class Entry(val name: String, val data: ByteArrayOutputStream = ByteArrayOutputStream()) {
            @Volatile var state = "open"
            val text get() = data.toString("ISO-8859-1")
        }

        val files = CopyOnWriteArrayList<Entry>()
        @Volatile var failAfter = Int.MAX_VALUE

        override fun create(name: String, format: String, segmented: Boolean): RecordingFile {
            val entry = Entry("$name.$format").also { files += it }
            return object : RecordingFile {
                override val stream = object : OutputStream() {
                    override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
                    override fun write(b: ByteArray, off: Int, len: Int) {
                        if (entry.data.size() + len > failAfter) throw IOException("disk full")
                        entry.data.write(b, off, len)
                    }
                }
                override fun keep() = entry.name.also { entry.state = "kept" }
                override fun discard() { entry.state = "deleted" }
            }
        }

        fun kept() = files.filter { it.state == "kept" }.associate { it.name to it.text }
    }

    private fun source(
        path: String, type: ProxyType = ProxyType.NONE, kind: StreamKind? = StreamKind.PROGRESSIVE
    ) = RecordingSource(1, StationRoute(server.url(path).toString(), type, ProxySettings()), false, "", kind = kind)

    private fun recorder(
        session: RecordingSession,
        name: String = "rec",
        resolve: (RecordingSource) -> RecordingSource? = { error("nothing to resolve") },
        route: (RecordingSource) -> StreamRoute = { StreamRoute.Direct }
    ) = StreamRecorder(
        session, RecordingConnection(session, route), RecordingOutput(name, store),
        RecordingRetry({ settings }, { System.nanoTime() / 1_000_000 }, firstWaitMillis = 20), resolve
    )

    private fun record(source: RecordingSource) = recorder(RecordingSession(1, "S", source)).run()

    private fun audio(letter: Char, size: Int = 3000) = letter.toString().repeat(size)

    /** A complete file: its length is announced. */
    private fun file(body: String, type: String = "audio/mpeg") =
        MockResponse().setBody(body).setHeader("Content-Type", type)

    /** A live stream whose connection ends after [body]. */
    private fun live(body: String, type: String = "audio/mpeg") =
        file(body, type).removeHeader("Content-Length").setSocketPolicy(SocketPolicy.DISCONNECT_AT_END)

    /** A live stream that sends [body] and then nothing, but stays connected. */
    private fun openStream(body: String) = file(body).removeHeader("Content-Length")

    private fun waitUntil(what: String, condition: () -> Boolean) {
        val end = System.nanoTime() + 5_000_000_000
        while (!condition()) {
            if (System.nanoTime() > end) throw AssertionError("Timed out: $what")
            Thread.sleep(5)
        }
    }

    private fun size() = store.files.sumOf { it.data.size() }

    @Test
    fun `first attempt fails, then it records`() {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(file(audio('a')))
        val result = record(source("/a.mp3"))
        assertNull(result.error)
        assertEquals(mapOf("rec.mp3" to audio('a')), store.kept())
    }

    @Test
    fun `a station that never answers is reported and leaves no file`() {
        repeat(3) { server.enqueue(MockResponse().setResponseCode(404)) }
        val result = record(source("/a.mp3"))
        assertEquals(RecordingError(R.string.recording_error_generic, "HTTP 404"), result.error)
        assertEquals(3, server.requestCount)
        assertTrue(store.files.isEmpty())
    }

    @Test
    fun `mp3 goes on in the same file after a drop`() {
        server.enqueue(live(audio('a')))
        // Announced, but the connection breaks in the middle.
        server.enqueue(file(audio('b', 200_000)).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(file(audio('c')))
        val result = record(source("/live"))
        assertNull(result.error)
        val text = store.kept().getValue("rec.mp3")
        assertTrue(text.startsWith(audio('a') + "b") && text.endsWith("b" + audio('c')))
    }

    @Test
    fun `ogg goes on in a new file after a drop`() {
        server.enqueue(live(audio('a'), "application/ogg"))
        server.enqueue(file(audio('b'), "application/ogg"))
        val result = record(source("/live"))
        assertEquals(mapOf("rec.ogg" to audio('a'), "rec_part2.ogg" to audio('b')), store.kept())
        assertEquals(listOf("rec.ogg", "rec_part2.ogg"), result.files.map { it.path })
    }

    @Test
    fun `a changed codec gets a new file`() {
        server.enqueue(live(audio('a')))
        server.enqueue(file(audio('b'), "audio/aac"))
        record(source("/live"))
        assertEquals(mapOf("rec.mp3" to audio('a'), "rec_part2.aac" to audio('b')), store.kept())
    }

    @Test
    fun `a complete file is not fetched twice`() {
        for (response in listOf(file(audio('a')), live(audio('a')).setHeader("ETag", "\"1\""))) {
            server.enqueue(response)
            val before = server.requestCount
            val result = record(source("/song.mp3"))
            assertNull(result.error)
            assertEquals(1, server.requestCount - before)
        }
    }

    @Test
    fun `only the rest of a file is asked for after a drop`() {
        val whole = audio('a', 100_000) + audio('b', 100_000)
        server.enqueue(
            file(whole, "audio/mp4").setHeader("Accept-Ranges", "bytes")
                .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
        )
        server.dispatcher = object : Dispatcher() {
            private val first = server.dispatcher
            override fun dispatch(request: RecordedRequest): MockResponse {
                val range = request.getHeader("Range") ?: return first.dispatch(request)
                val rest = whole.substring(range.removePrefix("bytes=").removeSuffix("-").toInt())
                return file(rest, "audio/mp4").setResponseCode(206)
            }
        }
        assertNull(record(source("/song.m4a")).error)
        assertEquals(mapOf("rec.m4a" to whole), store.kept())
    }

    @Test
    fun `a web page after a drop does not end up in the recording`() {
        server.enqueue(live(audio('a')))
        server.enqueue(file("<html>" + audio('x'), "text/html"))
        server.enqueue(file(audio('b')))
        record(source("/live"))
        assertEquals(mapOf("rec.mp3" to audio('a') + audio('b')), store.kept())
    }

    @Test
    fun `gives up without auto-reconnect and keeps the file`() {
        settings = settings.copy(enabled = false)
        server.enqueue(live(audio('a')))
        val result = record(source("/live"))
        assertEquals(RecordingError(R.string.recording_error_connection_failed), result.error)
        assertEquals(1, server.requestCount)
        assertEquals(mapOf("rec.mp3" to audio('a')), store.kept())
    }

    @Test
    fun `a write error is final and keeps what was written`() {
        store.failAfter = 60_000
        server.enqueue(file(audio('a', 200_000)))
        val result = record(source("/song.mp3"))
        assertEquals(RecordingError(R.string.recording_error_io, "disk full"), result.error)
        assertEquals(1, server.requestCount)
        assertEquals("kept", store.files.single().state)
    }

    @Test
    fun `stop and start at once keeps both files`() {
        repeat(5) { server.enqueue(openStream(audio('a' + it))) }
        val threads = List(5) { i ->
            val session = RecordingSession(i.toLong(), "S", source("/live"))
            val worker = thread { recorder(session, "rec$i").run() }
            waitUntil("recording $i") { store.files.size == i + 1 && store.files[i].data.size() == 3000 }
            session.stop()
            worker
        }
        threads.forEach { it.join(5000) }
        assertEquals((0..4).associate { "rec$it.mp3" to audio('a' + it) }, store.kept())
    }

    @Test
    fun `stop interrupts the wait for the next attempt`() {
        settings = settings.copy(windowMillis = 600_000, intervalMillis = 600_000)
        server.enqueue(live(audio('a')))
        server.dispatcher = object : Dispatcher() {
            private val first = server.dispatcher
            override fun dispatch(request: RecordedRequest) =
                if (server.requestCount == 1) first.dispatch(request) else MockResponse().setResponseCode(503)
        }
        val session = RecordingSession(1, "S", source("/live"))
        var result: RecordingResult? = null
        val worker = thread { result = recorder(session).run() }
        waitUntil("some failures") { server.requestCount > 5 }
        session.stop()
        worker.join(1000)
        assertNull(result!!.error)
        assertEquals(1, result!!.files.size)
    }

    @Test
    fun `switches to the newest station and reads its playlist first`() {
        server.enqueue(openStream(audio('a')))
        server.enqueue(file(audio('b')))
        val session = RecordingSession(1, "S", source("/one"))
        val resolved = CopyOnWriteArrayList<String>()
        val worker = thread {
            recorder(session, resolve = { s -> resolved += s.url; s.copy(url = "${s.url}.mp3", kind = StreamKind.PROGRESSIVE) }).run()
        }
        waitUntil("first station") { size() == 3000 }
        session.switchTo(source("/two", kind = null))
        worker.join(5000)
        assertEquals(listOf(server.url("/two").toString()), resolved)
        server.takeRequest()
        assertEquals("/two.mp3", server.takeRequest().path)
        assertEquals(mapOf("rec.mp3" to audio('a') + audio('b')), store.kept())
    }

    // ---- Routes ----

    /** What the app asks for: the recorded station, live settings and nothing about playback. */
    private fun router(force: () -> ForceFlags, tor: () -> TorSnapshot): (RecordingSource) -> StreamRoute = {
        StreamRouter.decide(force(), tor(), true, it.station.type, it.station.proxy, it.url, null)
    }

    @Test
    fun `a tor recording waits without a request while tor is gone, and never connects directly`() {
        FakeSocks(server.port).use { socks ->
            settings = settings.copy(windowMillis = 60_000)
            server.enqueue(live(audio('a')))
            server.enqueue(file(audio('b')))
            var tor = TorSnapshot(true, "127.0.0.1", socks.port)
            val session = RecordingSession(1, "S", source("/live", ProxyType.TOR))
            val routes = CopyOnWriteArrayList<StreamRoute>()
            // A clearnet station is playing: its route would be Direct.
            val decide = router({ ForceFlags(torExceptI2P = true) }, { tor })
            var result: RecordingResult? = null
            val worker = thread {
                result = recorder(session, route = { s ->
                    decide(s).also {
                        routes += it
                        // Tor goes away as soon as the first connection stands.
                        if (it is StreamRoute.Proxied && socks.connections == 0) tor = tor.copy(connected = false)
                    }
                }).run()
            }
            waitUntil("several blocked attempts") {
                routes.count { it == StreamRoute.Blocked(BlockReason.TOR_NOT_CONNECTED) } > 5
            }
            assertEquals(1, server.requestCount)
            tor = tor.copy(connected = true)
            worker.join(5000)
            assertNull(result!!.error)
            assertEquals(2, socks.connections)
            assertTrue(routes.none { it is StreamRoute.Direct })
            assertEquals(mapOf("rec.mp3" to audio('a') + audio('b')), store.kept())
        }
    }

    @Test
    fun `turning on force tor stops the requests of a running hls recording`() {
        var force = ForceFlags()
        server.dispatcher = object : Dispatcher() {
            private var sequence = 0
            override fun dispatch(request: RecordedRequest) =
                if (request.path!!.endsWith(".m3u8")) playlist(sequence++, listOf("s$sequence.ts"), target = 0.1)
                else file(audio('a'))
        }
        settings = settings.copy(windowMillis = 300)
        val session = RecordingSession(1, "S", source("/live.m3u8", kind = StreamKind.HLS))
        var result: RecordingResult? = null
        val worker = thread {
            result = recorder(session, route = router({ force }, { TorSnapshot(false, "", -1) })).run()
        }
        waitUntil("two segments") { size() >= 6000 }
        force = ForceFlags(torAll = true)
        Thread.sleep(100)
        val requests = server.requestCount
        worker.join(5000)
        assertEquals(requests, server.requestCount)
        assertEquals(RecordingError(R.string.recording_error_proxy_blocked), result!!.error)
        assertEquals(1, result!!.files.size)
    }

    @Test
    fun `a silent stream is lost sooner on a direct connection`() {
        assertEquals(30, RecordingConnection.readTimeoutSeconds(StreamRoute.Direct))
        val proxied = StreamRouter.decide(
            ForceFlags(), TorSnapshot(true, "127.0.0.1", 9050), true, ProxyType.TOR, ProxySettings(), "http://a.example/", null
        )
        assertEquals(90, RecordingConnection.readTimeoutSeconds(proxied))
    }

    // ---- HLS and DASH ----

    private fun playlist(sequence: Int, segments: List<String>, end: Boolean = false, target: Double = 1.0, init: String? = null) =
        MockResponse().setBody(
            "#EXTM3U\n#EXT-X-TARGETDURATION:$target\n#EXT-X-MEDIA-SEQUENCE:$sequence\n" +
                (init?.let { "#EXT-X-MAP:URI=\"$it\"\n" } ?: "") +
                segments.joinToString("") { "#EXTINF:1,\n$it\n" } + if (end) "#EXT-X-ENDLIST\n" else ""
        )

    private fun serve(vararg answers: Pair<String, List<MockResponse>>) {
        val left = answers.associate { (path, list) -> path to list.toMutableList() }
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = synchronized(left) {
                val list = left[request.path] ?: return MockResponse().setResponseCode(404)
                if (list.size > 1) list.removeAt(0) else list[0]
            }
        }
    }

    @Test
    fun `hls goes on in order after an outage`() {
        serve(
            "/live.m3u8" to listOf(
                playlist(0, listOf("a.ts", "b.ts")), MockResponse().setResponseCode(503),
                file("<html>login</html>", "text/html"), playlist(0, listOf("a.ts", "b.ts", "c.ts", "gone.ts", "d.ts"), end = true)
            ),
            "/a.ts" to listOf(file(audio('a'))),
            "/b.ts" to listOf(MockResponse().setResponseCode(500), file(audio('b'))),
            "/c.ts" to listOf(file(audio('c'))),
            "/d.ts" to listOf(file(audio('d')))
        )
        assertNull(record(source("/live.m3u8", kind = StreamKind.HLS)).error)
        assertEquals(mapOf("rec.ts" to audio('a') + audio('b') + audio('c') + audio('d')), store.kept())
    }

    @Test
    fun `hls with an init segment is an m4a, and a new init segment starts a new file`() {
        serve(
            "/live.m3u8" to listOf(
                playlist(0, listOf("a.m4s"), init = "init.mp4?t=1", target = 0.1),
                playlist(0, listOf("a.m4s", "b.m4s"), init = "init.mp4?t=2", target = 0.1),
                playlist(2, listOf("c.m4s"), init = "init2.mp4", end = true)
            ),
            "/init.mp4?t=1" to listOf(file("INIT")), "/init2.mp4" to listOf(file("INIT2")),
            "/a.m4s" to listOf(file(audio('a'))), "/b.m4s" to listOf(file(audio('b'))), "/c.m4s" to listOf(file(audio('c')))
        )
        assertNull(record(source("/live.m3u8", kind = StreamKind.HLS)).error)
        assertEquals(
            mapOf("rec.m4a" to "INIT" + audio('a') + audio('b'), "rec_part2.m4a" to "INIT2" + audio('c')), store.kept()
        )
    }

    @Test
    fun `hls write error is final`() {
        store.failAfter = 4000
        serve(
            "/live.m3u8" to listOf(playlist(0, listOf("a.ts", "b.ts"))),
            "/a.ts" to listOf(file(audio('a'))), "/b.ts" to listOf(file(audio('b')))
        )
        val result = record(source("/live.m3u8", kind = StreamKind.HLS))
        assertEquals(RecordingError(R.string.recording_error_io, "disk full"), result.error)
        assertEquals(mapOf("rec.ts" to audio('a')), store.kept())
    }

    @Test
    fun `a switch from mp3 to hls starts a new file`() {
        serve(
            "/one" to listOf(openStream(audio('a'))),
            "/two.m3u8" to listOf(playlist(0, listOf("b.ts"), end = true)), "/b.ts" to listOf(file(audio('b')))
        )
        val session = RecordingSession(1, "S", source("/one"))
        val worker = thread { recorder(session).run() }
        waitUntil("first station") { size() == 3000 }
        session.switchTo(source("/two.m3u8", kind = StreamKind.HLS))
        worker.join(5000)
        assertEquals(mapOf("rec.mp3" to audio('a'), "rec_part2.ts" to audio('b')), store.kept())
    }

    private fun mpd(type: String, template: String) = MockResponse().setBody(
        """<MPD type="$type" minimumUpdatePeriod="PT0.5S"><AdaptationSet mimeType="audio/mp4">$template
           <Representation id="r" bandwidth="1"/></AdaptationSet></MPD>"""
    )

    @Test
    fun `dash by number retries a failed segment and ends when there are no more`() {
        serve(
            "/a.mpd" to listOf(mpd("static", """<SegmentTemplate initialization="i" media="s${'$'}Number${'$'}" startNumber="1" duration="1"/>""")),
            "/i" to listOf(file("INIT")), "/s1" to listOf(file(audio('a'))),
            "/s2" to listOf(MockResponse().setResponseCode(500), file(audio('b')))
        )
        assertNull(record(source("/a.mpd", kind = StreamKind.DASH)).error)
        assertEquals(mapOf("rec.m4a" to "INIT" + audio('a') + audio('b')), store.kept())
    }

    @Test
    fun `dash by timeline keeps segments and numbers in step after an outage`() {
        fun timeline(start: Int, entries: String) = mpd(
            if (start < 9) "dynamic" else "static",
            """<SegmentTemplate initialization="i" media="s${'$'}Number${'$'}" startNumber="$start"><SegmentTimeline>$entries</SegmentTimeline></SegmentTemplate>"""
        )
        serve(
            "/a.mpd" to listOf(
                timeline(7, """<S t="0" d="10" r="1"/>"""), MockResponse().setResponseCode(503),
                timeline(9, """<S t="20" d="10"/>""")
            ),
            "/i" to listOf(file("INIT")), "/s7" to listOf(file(audio('a'))),
            "/s8" to listOf(MockResponse().setResponseCode(500), file(audio('b'))),
            "/s9" to listOf(file(audio('c')))
        )
        assertNull(record(source("/a.mpd", kind = StreamKind.DASH)).error)
        // s8 was lost with the outage: the manifest had moved on by then.
        assertEquals(mapOf("rec.m4a" to "INIT" + audio('a') + audio('c')), store.kept())
    }

    /** SOCKS5 without a login. Connects to the mock server, whatever name is asked for. */
    private class FakeSocks(private val target: Int) : AutoCloseable {
        private val listener = ServerSocket(0)
        val port get() = listener.localPort
        @Volatile var connections = 0

        init {
            thread(isDaemon = true) {
                try {
                    while (true) serve(listener.accept())
                } catch (_: IOException) {
                }
            }
        }

        private fun serve(client: java.net.Socket) = thread(isDaemon = true) {
            try {
                val input = java.io.DataInputStream(client.getInputStream())
                input.readByte()
                input.readFully(ByteArray(input.readUnsignedByte()))
                client.getOutputStream().write(byteArrayOf(5, 0))
                input.readFully(ByteArray(3))
                val length = if (input.readByte().toInt() == 3) input.readUnsignedByte() else 4
                input.readFully(ByteArray(length + 2))
                client.getOutputStream().write(byteArrayOf(5, 0, 0, 1, 0, 0, 0, 0, 0, 0))
                connections++
                val upstream = java.net.Socket("127.0.0.1", target)
                thread(isDaemon = true) { pump(client, upstream) }
                pump(upstream, client)
            } catch (_: IOException) {
            }
        }

        private fun pump(from: java.net.Socket, to: java.net.Socket) = try {
            from.getInputStream().copyTo(to.getOutputStream())
            to.shutdownOutput()
        } catch (_: IOException) {
        }

        override fun close() = listener.close()
    }
}
