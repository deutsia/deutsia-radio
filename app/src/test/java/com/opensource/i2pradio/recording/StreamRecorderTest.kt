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
import com.opensource.i2pradio.playback.NoThirdPartyApps
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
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
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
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
        route: (RecordingSource) -> StreamRoute = { StreamRoute.Direct },
        // Practically none, so that the tests see each byte at once.
        bufferBytes: Int = 1
    ) = StreamRecorder(
        session, RecordingConnection(session, route), RecordingOutput(name, store, bufferBytes),
        RecordingRetry({ settings }, { System.nanoTime() / 1_000_000 }, firstWaitMillis = 20), resolve
    )

    private fun record(source: RecordingSource) = recorder(RecordingSession(1, "S", source)).run()

    @Test
    fun `a station that wants no apps is asked once`() {
        val hosts = NoThirdPartyApps.hosts
        NoThirdPartyApps.hosts = setOf(server.hostName)
        try {
            repeat(5) { server.enqueue(MockResponse().setResponseCode(403)) }
            assertEquals(RecordingError(R.string.error_station_no_apps), record(source("/x")).error)
            assertEquals(1, server.requestCount)
        } finally {
            NoThirdPartyApps.hosts = hosts
        }
    }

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
    fun `a web page instead of the stream is reported in the user's language`() {
        settings = settings.copy(windowMillis = 100)
        server.enqueue(live(audio('a')))
        server.dispatcher = object : Dispatcher() {
            private val first = server.dispatcher
            override fun dispatch(request: RecordedRequest) =
                if (server.requestCount == 1) first.dispatch(request) else file("<html>", "text/html")
        }
        assertEquals(RecordingError(R.string.recording_error_connection_failed), record(source("/live")).error)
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

    /** Of a slow stream the buffer is not even full after a minute. */
    @Test
    fun `audio is noticed when it arrives and not when it is written`() {
        var heard = 0
        val output = RecordingOutput("rec", store, onData = { heard++ })
        output.begin("mp3")
        repeat(3) { output.write(ByteArray(100)) }
        assertEquals(3, heard)
        assertEquals(0, size())
    }

    @Test
    fun `an error while the buffer is written at the end is reported`() {
        fun recordBuffered() = recorder(RecordingSession(1, "S", source("/song.mp3")), bufferBytes = 64 * 1024).run()
        store.failAfter = 0
        server.enqueue(file(audio('a', 48_000)))
        val short = recordBuffered()
        assertEquals(RecordingError(R.string.recording_error_io, "disk full"), short.error)
        assertTrue(short.files.isEmpty())
        assertEquals("deleted", store.files.single().state)

        store.failAfter = 70_000
        server.enqueue(file(audio('a', 100_000)))
        val long = recordBuffered()
        assertEquals(RecordingError(R.string.recording_error_io, "disk full"), long.error)
        assertEquals("only what is really in the file", store.files[1].data.size().toLong(), long.files.single().bytes)
        assertTrue(long.files.single().bytes > 0)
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

    /** A resolver that reads the "playlist" of the test server, as the app does. */
    private fun readList(source: RecordingSource): RecordingSource? = okhttp3.OkHttpClient().newCall(okhttp3.Request.Builder().url(source.station.url).build()).execute().use {
        if (it.isSuccessful) source.copy(url = it.body!!.string(), kind = StreamKind.PROGRESSIVE) else null
    }

    @Test
    fun `a playlist that names another server by now is read again`() {
        fun list(path: String) = file(server.url(path).toString(), "text/plain")
        // Recorded by hand the address is known already, and by a schedule it is not
        for (known in listOf(true, false)) {
            store.files.clear()
            serve(
                "/s.pls" to (if (known) emptyList() else listOf(list("/a"))) + listOf(MockResponse().setResponseCode(503), list("/b")),
                "/a" to listOf(live(audio('a')), MockResponse().setResponseCode(404)),
                "/b" to listOf(file(audio('b')))
            )
            val first = source("/s.pls", kind = null)
            val session = RecordingSession(1, "S", if (known) first.copy(url = server.url("/a").toString(), kind = StreamKind.PROGRESSIVE) else first)
            assertNull(recorder(session, resolve = ::readList).run().error)
            assertEquals(mapOf("rec.mp3" to audio('a') + audio('b')), store.kept())
        }
    }

    /** Records what a playlist led to at first, and leads to [list] whenever it is read again. */
    private fun recordMoving(kind: StreamKind, first: String, list: String): Map<String, String> {
        store.files.clear()
        val station = source("/s.pls", kind = null)
        val start = station.copy(url = server.url(first).toString(), kind = kind)
        assertNull(recorder(RecordingSession(1, "S", start), resolve = { it.copy(url = server.url(list).toString(), kind = kind) }).run().error)
        return store.kept()
    }

    @Test
    fun `a new token in the playlist does not end what the reader knows`() {
        val away = List(2) { MockResponse().setResponseCode(503) }
        val more = playlist(0, names('a'..'h'), end = true)
        val whole = ('a'..'h').joinToString("") { audio(it) }
        // Another address with the same segments goes on too, one with others does not
        for (next in listOf("/live.m3u8?t=2", "/2/live.m3u8")) {
            serve(
                "/live.m3u8?t=1" to listOf(playlist(0, names('a'..'b'), target = 0.1)) + away, next to listOf(more),
                *segments('a'..'h'), *('a'..'h').map { "/2/$it.ts" to listOf(file(audio(it))) }.toTypedArray()
            )
            assertEquals(next, mapOf("rec.ts" to whole), recordMoving(StreamKind.HLS, "/live.m3u8?t=1", next))
        }
        serve(
            "/live.m3u8?t=1" to listOf(playlist(0, names('a'..'b'), target = 0.1)) + away,
            "/other.m3u8" to listOf(playlist(900, names('c'..'h'), target = 0.1), playlist(900, names('c'..'h'), end = true)), *segments('a'..'h')
        )
        assertEquals(mapOf("rec.ts" to audio('a') + audio('b'), "rec_part2.ts" to "fgh".map { audio(it) }.joinToString("")), recordMoving(StreamKind.HLS, "/live.m3u8?t=1", "/other.m3u8"))
    }

    @Test
    fun `a file on demand goes on after a new token in the playlist`() {
        val whole = audio('a', 100_000) + audio('b', 100_000)
        fun stored() = file(whole).setHeader("ETag", "1")
        serve(
            "/song.mp3?t=1" to listOf(stored().setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY), MockResponse().setResponseCode(503)),
            "/song.mp3?t=2" to listOf(stored())
        )
        assertEquals(mapOf("rec.mp3" to whole), recordMoving(StreamKind.PROGRESSIVE, "/song.mp3?t=1", "/song.mp3?t=2"))
    }

    @Test
    fun `a blocked route does not read the playlist again`() {
        settings = settings.copy(windowMillis = 300)
        server.enqueue(live(audio('a')))
        val start = source("/s.pls").copy(url = server.url("/a").toString())
        var isFirst = true
        val result = recorder(RecordingSession(1, "S", start), resolve = { error("asked") }, route = {
            if (isFirst) StreamRoute.Direct.also { isFirst = false } else StreamRoute.Blocked(BlockReason.TOR_NOT_CONNECTED)
        }).run()
        assertEquals(RecordingError(R.string.recording_error_proxy_blocked), result.error)
        assertEquals(1, server.requestCount)
    }

    // ---- What the screens are told ----

    /** A session that notes each phase it goes through. */
    private fun watched(source: RecordingSource, seen: MutableList<RecordingProgress>): RecordingSession {
        lateinit var session: RecordingSession
        session = RecordingSession(1, "S", source) { seen += session.progress }
        return session
    }

    private fun List<RecordingProgress>.phases() = map { it.phase }.filterIndexed { i, phase -> i == 0 || this[i - 1].phase != phase }

    @Test
    fun `a lost stream waits and says whether the file goes on`() {
        for ((type, sameFile) in listOf("audio/mpeg" to true, "application/ogg" to false)) {
            server.enqueue(live(audio('a'), type))
            server.enqueue(MockResponse().setResponseCode(503))
            server.enqueue(file(audio('b'), type))
            val seen = CopyOnWriteArrayList<RecordingProgress>()
            recorder(watched(source("/live"), seen)).run()
            assertEquals(
                listOf(RecordingPhase.STARTING, RecordingPhase.RECORDING, RecordingPhase.WAITING, RecordingPhase.RECORDING), seen.phases()
            )
            val waiting = seen.filter { it.phase == RecordingPhase.WAITING }
            assertEquals(setOf(sameFile), waiting.map { it.goesOnInSameFile }.toSet())
            assertEquals(StreamRoute.Direct, seen.first().route)
            assertNull(seen.last { it.phase == RecordingPhase.RECORDING }.goesOnInSameFile)
        }
    }

    @Test
    fun `before the first audio nothing waits`() {
        repeat(3) { server.enqueue(MockResponse().setResponseCode(404)) }
        val seen = CopyOnWriteArrayList<RecordingProgress>()
        recorder(watched(source("/live"), seen)).run()
        assertEquals(listOf(RecordingPhase.STARTING), seen.phases())
    }

    @Test
    fun `one failed segment is not a gap`() {
        serve(
            "/live.m3u8" to listOf(playlist(0, listOf("a.ts", "b.ts"), end = true)),
            "/a.ts" to listOf(file(audio('a'))),
            "/b.ts" to listOf(MockResponse().setResponseCode(500), file(audio('b')))
        )
        val seen = CopyOnWriteArrayList<RecordingProgress>()
        recorder(watched(source("/live.m3u8", kind = StreamKind.HLS), seen)).run()
        assertEquals(listOf(RecordingPhase.STARTING, RecordingPhase.RECORDING), seen.phases())
    }

    @Test
    fun `a missing route is named and nothing is connected`() {
        server.enqueue(live(audio('a')))
        var force = ForceFlags()
        settings = settings.copy(windowMillis = 200)
        val seen = CopyOnWriteArrayList<RecordingProgress>()
        lateinit var session: RecordingSession
        session = RecordingSession(1, "S", source("/live")) {
            seen += session.progress
            // Chosen while it records: the old connection stays, and the screens must know.
            if (session.progress.phase == RecordingPhase.RECORDING) force = ForceFlags(torAll = true)
        }
        recorder(session, route = router({ force }, { TorSnapshot(false, "", -1) })).run()
        assertEquals(StreamRoute.Direct, seen.last { it.phase == RecordingPhase.RECORDING }.route)
        val waiting = seen.last { it.phase == RecordingPhase.WAITING }
        assertEquals(BlockReason.TOR_NOT_CONNECTED, waiting.waitsFor)
        assertNull(waiting.route)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `the length leaves out the gaps and the silence before a loss`() {
        var now = 1_000L
        val session = RecordingSession(1, "S", source("/one"), clock = { now })
        session.takeSource()
        session.lost(null, null)
        assertEquals(RecordingPhase.STARTING, session.progress.phase)
        now = 5_000; session.received()
        now = 8_000; session.received()
        now = 38_000; session.lost(null, true)
        assertEquals(3_000, session.progress.lengthMillis)
        now = 50_000; session.received()
        assertEquals(RecordingProgress(RecordingPhase.RECORDING, 3_000, 50_000), session.progress)
        now = 52_000; session.received()
        assertEquals(5_000, session.recordedMillis())

        session.switchTo(source("/two"))
        assertEquals(RecordingProgress(RecordingPhase.STARTING, 5_000, 50_000), session.progress)
        // The rest of the first station, on a thread that has not noticed yet.
        now = 53_000; session.received()
        assertEquals(RecordingPhase.STARTING, session.progress.phase)
        session.takeSource()
        session.lost(BlockReason.TOR_NOT_CONNECTED, null)
        assertEquals(RecordingPhase.WAITING, session.progress.phase)
        assertEquals(5_000, session.recordedMillis())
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

    private fun hls(vararg answers: Pair<String, List<MockResponse>>): RecordingResult {
        serve(*answers)
        return record(source("/live.m3u8", kind = StreamKind.HLS))
    }

    private fun segments(letters: CharRange) =
        letters.map { "/$it.ts" to listOf(file(audio(it))) }.toTypedArray()

    private fun names(letters: CharRange) = letters.map { "$it.ts" }

    @Test
    fun `an older copy of the hls playlist adds nothing twice`() {
        hls(
            "/live.m3u8" to listOf(
                playlist(1, names('b'..'d'), target = 0.1), playlist(0, names('a'..'c'), target = 0.1),
                playlist(0, names('a'..'c'), target = 0.1), playlist(2, names('c'..'e'), end = true)
            ), *segments('a'..'e')
        )
        assertEquals(mapOf("rec.ts" to ('b'..'e').joinToString("") { audio(it) }), store.kept())
    }

    @Test
    fun `an hls station that starts again is recorded from its new beginning`() {
        // The same name and number as before, but other audio.
        hls(
            "/live.m3u8" to listOf(
                playlist(0, names('a'..'b'), target = 0.1), playlist(5, names('c'..'d'), target = 0.1),
                playlist(0, names('a'..'a'), target = 0.1), playlist(0, names('a'..'b'), end = true)
            ),
            "/a.ts" to listOf(file(audio('a')), file(audio('x'))), "/b.ts" to listOf(file(audio('b')), file(audio('y'))),
            *segments('c'..'d')
        )
        assertEquals(mapOf("rec.ts" to "abcdxy".map { audio(it) }.joinToString("")), store.kept())
    }

    @Test
    fun `without auto-reconnect hls still gets over single failures`() {
        settings = settings.copy(enabled = false)
        val result = hls(
            "/live.m3u8" to listOf(
                playlist(0, names('a'..'a'), target = 0.1), MockResponse().setResponseCode(503),
                playlist(0, listOf("a.ts", "gone.ts"), target = 0.1), playlist(0, listOf("a.ts", "gone.ts", "b.ts"), end = true)
            ),
            "/a.ts" to listOf(file(audio('a'))),
            "/b.ts" to listOf(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST), file(audio('b')))
        )
        assertNull(result.error)
        assertEquals(mapOf("rec.ts" to audio('a') + audio('b')), store.kept())
    }

    @Test
    fun `without auto-reconnect an hls outage ends the recording`() {
        settings = settings.copy(enabled = false)
        val result = hls(
            "/live.m3u8" to listOf(playlist(0, names('a'..'a'), target = 0.1), MockResponse().setResponseCode(503)),
            *segments('a'..'a')
        )
        assertEquals(RecordingError(R.string.recording_error_generic, "HTTP 503"), result.error)
        assertEquals(1 + 1 + 5, server.requestCount)
        assertEquals(mapOf("rec.ts" to audio('a')), store.kept())
    }

    @Test
    fun `hls that refuses every segment is not recorded for ever`() {
        settings = settings.copy(enabled = false)
        var sequence = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = when {
                request.path!!.endsWith(".m3u8") -> playlist(sequence, listOf("s${sequence++}.ts"), target = 0.1)
                request.path == "/s0.ts" -> file(audio('a'))
                else -> MockResponse().setResponseCode(403)
            }
        }
        val result = record(source("/live.m3u8", kind = StreamKind.HLS))
        assertEquals(RecordingError(R.string.recording_error_generic, "HTTP 403"), result.error)
        assertEquals(mapOf("rec.ts" to audio('a')), store.kept())
    }

    /** Sends for as long as somebody listens. */
    private fun endless(type: String, start: String = "") = MockResponse().setHeader("Content-Type", type)
        .setBody(Buffer().writeUtf8(start).write(ByteArray(RecordingConnection.MAX_PLAYLIST_BYTES.toInt() * 3)))
        .removeHeader("Content-Length")

    @Test
    fun `an endless answer is not read as a playlist`() {
        // The first one would take most of an hour, so it has to be recognised by its start.
        for (answer in listOf(endless("audio/mpeg").throttleBody(1000, 1, TimeUnit.SECONDS), endless("x/y", "#EXTM3U\n"))) {
            val result = hls("/live.m3u8" to listOf(answer))
            assertEquals(RecordingError(R.string.recording_error_hls_playlist), result.error)
        }
        assertTrue(store.files.isEmpty())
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

    /**
     * A live station with one-second segments, by number. [newest] tells which it has
     * [seconds] after the start, and [available] which of them can be fetched. The
     * answer for [slow] only comes once the station has that segment.
     */
    private fun liveDash(
        millis: Long, newest: (seconds: Long) -> Long, available: (number: Long, seconds: Long) -> Boolean,
        slow: Long = -1
    ): List<Long> {
        // From the start of a second, or the first request may already be in the next one.
        Thread.sleep(1000 - System.currentTimeMillis() % 1000)
        val start = System.currentTimeMillis() / 1000 * 1000 - 100_000
        val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }.format(start)
        val fetched = CopyOnWriteArrayList<Long>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                fun seconds() = (System.currentTimeMillis() - start) / 1000 - 100
                val number = request.path!!.removePrefix("/s").toLongOrNull()
                    ?: return MockResponse().setBody(
                        """<MPD type="dynamic" availabilityStartTime="$iso" minimumUpdatePeriod="PT0.5S"><AdaptationSet mimeType="audio/mp4">
                           <SegmentTemplate media="s${'$'}Number${'$'}" startNumber="0" duration="1"/><Representation id="r" bandwidth="1"/></AdaptationSet></MPD>"""
                    )
                while (number == slow && number > newest(seconds()) && seconds() < 5) Thread.sleep(5)
                val seconds = seconds()
                if (number > newest(seconds) || !available(number, seconds)) return MockResponse().setResponseCode(404)
                fetched += number
                return file(audio('a'))
            }
        }
        val session = RecordingSession(1, "S", source("/a.mpd", kind = StreamKind.DASH))
        val worker = thread { recorder(session).run() }
        Thread.sleep(millis)
        session.stop()
        worker.join(5000)
        return fetched
    }

    @Test
    fun `dash waits for a station that is behind the clock`() {
        val fetched = liveDash(6000, { 100 + it - 5 }, { _, _ -> true })
        assertTrue("$fetched", fetched.size >= 3)
        assertEquals("none left out", List(fetched.size) { fetched[0] + it }, fetched)
    }

    @Test
    fun `dash goes on with what is there when segments are gone`() {
        // Also with a station that is behind the clock, where the clock's number is never there.
        val fetched = liveDash(9000, { 100 + it - 5 }, { number, _ -> number !in 98..99 })
        assertTrue("$fetched", fetched.first() <= 97 && fetched.last() >= 101)
        assertEquals("nothing twice, in order", fetched.distinct().sorted(), fetched)
        assertTrue("$fetched", 100L in fetched)
    }

    @Test
    fun `dash is not ahead of the station after a slow answer`() {
        // 97 is asked for when the clock says 97, and answered when the clock says 99.
        val fetched = liveDash(9000, { 100 + it - 5 }, { number, _ -> number !in 98..99 }, slow = 97)
        assertTrue("$fetched", fetched.first() == 97L && fetched.last() >= 101)
        assertEquals("none left out", List(fetched.size - 1) { 100L + it }, fetched.drop(1))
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

    /** New names with each look at the master playlist, as Wowza does it. */
    @Test
    fun `hls with a new session for each master playlist is recorded once`() {
        val looks = AtomicInteger()
        server.dispatcher = object : Dispatcher() {
            private var polls = 0
            override fun dispatch(request: RecordedRequest): MockResponse = synchronized(this) {
                val path = request.path!!
                when {
                    path == "/live.m3u8" ->
                        MockResponse().setBody("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\nlist_w${looks.incrementAndGet()}.m3u8\n")
                    path.startsWith("/list_w") -> {
                        val session = path.substringAfter("_").substringBefore(".")
                        when (polls++) {
                            0 -> playlist(7, listOf("${session}_7.ts", "${session}_8.ts"), target = 0.1)
                            // The session has ended, and the next one has other names for the same.
                            1 -> MockResponse().setResponseCode(404)
                            else -> playlist(7, listOf("${session}_7.ts", "${session}_8.ts", "${session}_9.ts"), end = polls > 4, target = 0.1)
                        }
                    }
                    else -> file(audio(path[path.length - 4]))
                }
            }
        }
        assertNull(record(source("/live.m3u8", kind = StreamKind.HLS)).error)
        assertEquals(mapOf("rec.ts" to "789".map { audio(it) }.joinToString("")), store.kept())
        // The third is after the end, which could be that of the session only.
        assertEquals(3, looks.get())
    }

    @Test
    fun `hls that can be rewound begins with what is new`() {
        hls(
            "/live.m3u8" to listOf(playlist(0, names('a'..'h'), target = 0.1), playlist(1, names('b'..'i'), end = true)),
            *segments('a'..'i')
        )
        assertEquals(mapOf("rec.ts" to ('f'..'i').joinToString("") { audio(it) }), store.kept())
    }

    private fun master(variant: String) = MockResponse().setBody("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\n$variant\n")

    @Test
    fun `hls follows the master playlist when the old list stands still or has ended`() {
        for (hasEnded in listOf(false, true)) {
            val old = names('a'..'e').map { "/one/$it" }
            hls(
                "/live.m3u8" to listOf(master("one.m3u8"), master("two.m3u8")),
                "/one.m3u8" to listOf(playlist(50, old), playlist(50, old, end = hasEnded)),
                "/two.m3u8" to listOf(playlist(0, names('x'..'y')), playlist(0, names('x'..'z'), end = true)),
                *('a'..'e').map { "/one/$it.ts" to listOf(file(audio(it))) }.toTypedArray(), *segments('x'..'z')
            )
            assertEquals("cdexyz".map { audio(it) }.joinToString(""), store.kept()["rec.ts"])
            store.files.clear()
        }
    }

    @Test
    fun `an hls programme that ends is complete, also if its address goes with it`() {
        val result = hls(
            "/live.m3u8" to listOf(master("list.m3u8"), MockResponse().setResponseCode(404)),
            "/list.m3u8" to listOf(playlist(0, names('a'..'a')), playlist(0, names('a'..'b'), end = true)), *segments('a'..'b')
        )
        assertNull(result.error)
        assertEquals(mapOf("rec.ts" to audio('a') + audio('b')), store.kept())
    }

    @Test
    fun `an hls programme that ends is complete, also if the server is shut down with it`() {
        for (answer in listOf(MockResponse().setResponseCode(503), MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST), file("<html>", "text/html"))) {
            val result = hls(
                "/live.m3u8" to listOf(master("list.m3u8"), answer),
                "/list.m3u8" to listOf(playlist(0, names('a'..'a')), playlist(0, names('a'..'b'), end = true)), *segments('a'..'b')
            )
            assertNull(result.error)
            assertEquals(audio('a') + audio('b'), store.kept()["rec.ts"])
            store.files.clear()
        }
    }

    @Test
    fun `an hls station that is away for a moment after its end is followed`() {
        hls(
            "/live.m3u8" to listOf(master("one.m3u8"), MockResponse().setResponseCode(503), master("two.m3u8")),
            "/one.m3u8" to listOf(playlist(50, names('a'..'b')), playlist(50, names('a'..'b'), end = true)),
            "/two.m3u8" to listOf(playlist(0, names('x'..'y')), playlist(0, names('x'..'z'), end = true)),
            *segments('a'..'b'), *segments('x'..'z')
        )
        assertEquals(mapOf("rec.ts" to "abxyz".map { audio(it) }.joinToString("")), store.kept())
    }

    @Test
    fun `the archive of an hls programme that has ended is not recorded too`() {
        // Numbered from 0, or so that it seems to go on.
        for (sequence in listOf(0, 48)) {
            val result = hls(
                "/live.m3u8" to listOf(master("one.m3u8"), master("archive.m3u8")),
                "/one.m3u8" to listOf(playlist(50, names('a'..'b')), playlist(50, names('a'..'c'), end = true)),
                "/archive.m3u8" to listOf(playlist(sequence, names('p'..'w'), end = true)), *segments('a'..'c'), *segments('p'..'w')
            )
            assertNull(result.error)
            assertEquals("abc".map { audio(it) }.joinToString(""), store.kept()["rec.ts"])
            store.files.clear()
        }
    }

    @Test
    fun `hls gets a refused last segment from a new session that has ended too`() {
        hls(
            "/live.m3u8" to listOf(master("one.m3u8"), master("two.m3u8")),
            "/one.m3u8" to listOf(playlist(7, listOf("a.ts?t=1")), playlist(7, listOf("a.ts?t=1", "b.ts?t=1"), end = true)),
            "/two.m3u8" to listOf(playlist(7, listOf("a.ts?t=2", "b.ts?t=2"), end = true)),
            "/a.ts?t=1" to listOf(file(audio('a'))), "/b.ts?t=2" to listOf(file(audio('b')))
        )
        assertEquals(mapOf("rec.ts" to audio('a') + audio('b')), store.kept())
    }

    @Test
    fun `hls gets a segment under its new name when the session has ended`() {
        // The list of the old session still answers, only its segments do not.
        hls(
            "/live.m3u8" to listOf(master("one.m3u8"), master("two.m3u8")),
            "/one.m3u8" to listOf(playlist(7, listOf("a.ts?t=1")), playlist(7, listOf("a.ts?t=1", "b.ts?t=1"))),
            "/two.m3u8" to listOf(playlist(7, listOf("a.ts?t=2", "b.ts?t=2", "c.ts?t=2"), end = true)),
            "/a.ts?t=1" to listOf(file(audio('a'))), "/b.ts?t=1" to listOf(MockResponse().setResponseCode(403)),
            "/b.ts?t=2" to listOf(file(audio('b'))), "/c.ts?t=2" to listOf(file(audio('c')))
        )
        assertEquals(mapOf("rec.ts" to "abc".map { audio(it) }.joinToString("")), store.kept())
    }

    @Test
    fun `a new hls session that is one step behind repeats nothing`() {
        fun list(session: Int, letters: CharRange) = letters.map { "$session/$it.ts" }
        val audio = (1..2).flatMap { session -> ('a'..'k').map { "/$session/$it.ts" to listOf(file(audio(it))) } }
        hls(
            "/live.m3u8" to listOf(master("one.m3u8"), master("two.m3u8")),
            "/one.m3u8" to listOf(playlist(5000, list(1, 'b'..'i')), MockResponse().setResponseCode(403)),
            "/two.m3u8" to listOf(playlist(4999, list(2, 'a'..'h')), playlist(5001, list(2, 'c'..'j')), playlist(5002, list(2, 'd'..'k'), end = true)),
            *audio.toTypedArray()
        )
        assertEquals(mapOf("rec.ts" to ('g'..'k').joinToString("") { audio(it) }), store.kept())
    }

    @Test
    fun `an hls station that starts again with an old list is recorded from its last segments`() {
        hls(
            "/live.m3u8" to listOf(playlist(500, names('a'..'b'), target = 0.1), playlist(0, names('p'..'w'), target = 0.1), playlist(1, names('q'..'x'), end = true)),
            *segments('a'..'b'), *segments('p'..'x')
        )
        assertEquals(mapOf("rec.ts" to "abuvwx".map { audio(it) }.joinToString("")), store.kept())
    }

    @Test
    fun `hls whose sequence number never changes is recorded once and goes on`() {
        for (sequence in 0..1) {
            hls(
                "/live.m3u8" to listOf(
                    playlist(sequence, names('a'..'f'), target = 0.1), playlist(sequence, names('b'..'g'), target = 0.1),
                    // An older copy
                    playlist(sequence, names('a'..'f'), target = 0.1), playlist(sequence, names('d'..'i'), target = 0.1),
                    // Nothing in common after an outage
                    playlist(sequence, names('k'..'p'), end = true)
                ), *segments('a'..'p')
            )
            assertEquals((('d'..'i') + ('k'..'p')).joinToString("") { audio(it) }, store.kept()["rec.ts"])
            store.files.clear()
        }
    }

    @Test
    fun `encrypted hls is reported and leaves no file`() {
        val locked = playlist(0, names('a'..'a'))
        locked.setBody(locked.getBody()!!.readUtf8().replace("#EXTINF", "#EXT-X-KEY:METHOD=AES-128,URI=\"k\"\n#EXTINF"))
        val result = hls("/live.m3u8" to listOf(locked), *segments('a'..'a'))
        assertEquals(RecordingError(R.string.recording_error_generic, "Encrypted stream (AES-128)"), result.error)
        assertEquals(1, server.requestCount)
        assertTrue(store.files.isEmpty())
    }

    @Test
    fun `names in a playlist belong to where a redirect led`() {
        fun moved(to: String) = MockResponse().setResponseCode(302).setHeader("Location", to)
        val master = MockResponse().setBody("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\nlist.m3u8\n")
        hls(
            "/live.m3u8" to listOf(moved("/one/master.m3u8")), "/one/master.m3u8" to listOf(master),
            "/one/list.m3u8" to listOf(moved("/two/list.m3u8")), "/two/list.m3u8" to listOf(playlist(0, names('a'..'a'), end = true)),
            "/two/a.ts" to listOf(file(audio('a')))
        )
        assertEquals(mapOf("rec.ts" to audio('a')), store.kept())
        serve(
            "/a.mpd" to listOf(moved("/cdn/a.mpd")),
            "/cdn/a.mpd" to listOf(mpd("static", """<SegmentTemplate initialization="i" media="s${'$'}Number%03d${'$'}" startNumber="7"><SegmentTimeline><S t="0" d="10"/></SegmentTimeline></SegmentTemplate>""")),
            "/cdn/i" to listOf(file("INIT")), "/cdn/s007" to listOf(file(audio('b')))
        )
        assertNull(record(source("/a.mpd", kind = StreamKind.DASH)).error)
        assertEquals("INIT" + audio('b'), store.kept()["rec.m4a"])
    }

    @Test
    fun `a huge width in a dash manifest does not use up the memory`() {
        serve(
            "/a.mpd" to listOf(mpd("static", """<SegmentTemplate initialization="i" media="s${'$'}Number%0999999999d${'$'}" startNumber="7"><SegmentTimeline><S t="0" d="10"/></SegmentTimeline></SegmentTemplate>""")),
            "/i" to listOf(file("INIT")), "/s" + "7".padStart(20, '0') to listOf(file(audio('a')))
        )
        assertNull(record(source("/a.mpd", kind = StreamKind.DASH)).error)
        assertEquals("INIT" + audio('a'), store.kept()["rec.m4a"])
    }

    @Test
    fun `dash that can be rewound begins with what is new`() {
        fun timeline(type: String) = mpd(type, """<SegmentTemplate initialization="i" media="s${'$'}Time${'$'}"><SegmentTimeline><S t="0" d="10" r="6"/></SegmentTimeline></SegmentTemplate>""")
        serve("/a.mpd" to listOf(timeline("dynamic"), timeline("static")), "/i" to listOf(file("INIT")),
            *(0..6).map { "/s${it * 10}" to listOf(file(audio('0' + it))) }.toTypedArray())
        assertNull(record(source("/a.mpd", kind = StreamKind.DASH)).error)
        assertEquals(mapOf("rec.m4a" to "INIT" + ('4'..'6').joinToString("") { audio(it) }), store.kept())
    }

    private fun timeline(type: String, entries: String, attributes: String = "", head: String = "") = MockResponse().setBody(
        """<MPD type="$type" minimumUpdatePeriod="PT0.5S" $head><Period start="PT0S"><AdaptationSet mimeType="audio/mp4">
           <SegmentTemplate initialization="i" media="s%sTime%s" $attributes><SegmentTimeline>$entries</SegmentTimeline></SegmentTemplate>
           <Representation id="r" bandwidth="1"/></AdaptationSet></Period></MPD>""".replace("%s", "$")
    )

    private fun iso(millis: Long) = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        .apply { timeZone = TimeZone.getTimeZone("UTC") }.format(millis)

    @Test
    fun `a dash station that starts again goes on in a new file`() {
        serve(
            "/a.mpd" to listOf(
                timeline("dynamic", """<S t="500" d="10" r="1"/>"""),
                // An older copy is no new start.
                timeline("dynamic", """<S t="490" d="10" r="1"/>"""),
                timeline("dynamic", """<S t="0" d="10"/>"""), timeline("static", """<S t="0" d="10" r="1"/>""")
            ),
            "/i" to listOf(file("INIT")), "/s490" to listOf(file(audio('x'))), "/s500" to listOf(file(audio('a'))), "/s510" to listOf(file(audio('b'))),
            "/s0" to listOf(file(audio('c'))), "/s10" to listOf(file(audio('d')))
        )
        assertNull(record(source("/a.mpd", kind = StreamKind.DASH)).error)
        assertEquals(mapOf("rec.m4a" to "INIT" + audio('a') + audio('b'), "rec_part2.m4a" to "INIT" + audio('c') + audio('d')), store.kept())
    }

    @Test
    fun `a dash station whose numbers start again goes on`() {
        val now = System.currentTimeMillis()
        val looks = AtomicInteger()
        val fetched = CopyOnWriteArrayList<Long>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val hasRestarted = looks.get() > 1
                val start = if (hasRestarted) now - 20_000 else now - 1000_000
                val number = request.path!!.removePrefix("/s").toLongOrNull() ?: return MockResponse().setBody(
                    """<MPD type="dynamic" availabilityStartTime="${iso(if (looks.getAndIncrement() > 0) now - 20_000 else now - 1000_000)}" minimumUpdatePeriod="PT0.5S">
                       <AdaptationSet mimeType="audio/mp4"><SegmentTemplate media="s%sNumber%s" startNumber="0" duration="1"/><Representation id="r" bandwidth="1"/>
                       </AdaptationSet></MPD>""".replace("%s", "$")
                )
                if (number > (System.currentTimeMillis() - start) / 1000) return MockResponse().setResponseCode(404)
                fetched += number
                return file(audio('a'))
            }
        }
        val session = RecordingSession(1, "S", source("/a.mpd", kind = StreamKind.DASH))
        val worker = thread { recorder(session).run() }
        waitUntil("the new start") { fetched.any { it < 100 } }
        session.stop()
        worker.join(5000)
        assertTrue("$fetched", fetched.first() > 900 && fetched.first { it < 100 } >= 15)
    }

    @Test
    fun `dash with an open repeat count is recorded until the next entry and the end`() {
        serve(
            "/a.mpd" to listOf(
                timeline("static", """<S t="100" d="10" r="-1"/><S t="125" d="10" r="-1"/>""", """timescale="10" presentationTimeOffset="100"""", """mediaPresentationDuration="PT4S"""")
            ),
            "/i" to listOf(file("INIT")), "/s100" to listOf(file(audio('a'))), "/s110" to listOf(file(audio('b'))), "/s120" to listOf(file(audio('c'))),
            "/s125" to listOf(file(audio('d'))), "/s135" to listOf(file(audio('e')))
        )
        assertNull(record(source("/a.mpd", kind = StreamKind.DASH)).error)
        assertEquals(mapOf("rec.m4a" to "INIT" + "abcde".map { audio(it) }.joinToString("")), store.kept())
    }

    @Test
    fun `live dash with an open repeat count is recorded until now`() {
        // Years after the start, and two seconds behind the clock.
        val start = System.currentTimeMillis() / 1000 * 1000 - 100_000_000_000
        recordOpenDash(start, iso(start))
        recordOpenDash(start, iso(start + 3600_000).replace("Z", ".000000+01:00"))
        // Many stations count from 1970.
        recordOpenDash(0, iso(0))
    }

    private fun recordOpenDash(start: Long, written: String) {
        val began = System.currentTimeMillis()
        val fetched = CopyOnWriteArrayList<Long>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path == "/i") return file("INIT")
                val time = request.path!!.removePrefix("/s").toLongOrNull()
                    ?: return timeline("dynamic", """<S t="0" d="1" r="-1"/>""", head = """availabilityStartTime="$written"""")
                if (time > (System.currentTimeMillis() - start) / 1000 - 3) return MockResponse().setResponseCode(404)
                fetched += time
                return file(audio('a'))
            }
        }
        val session = RecordingSession(1, "S", source("/a.mpd", kind = StreamKind.DASH))
        val worker = thread { recorder(session).run() }
        waitUntil("four segments") { fetched.size >= 4 }
        session.stop()
        worker.join(5000)
        assertTrue("$fetched", fetched.first() >= (began - start) / 1000 - 4)
        assertEquals("none left out", List(fetched.size) { fetched[0] + it }, fetched)
    }

    @Test
    fun `a missing dash segment before the next entry does not stop the recording`() {
        serve(
            "/a.mpd" to listOf(
                timeline("dynamic", """<S t="0" d="10" r="2"/>"""), timeline("dynamic", """<S t="0" d="10" r="-1"/><S t="50" d="10" r="1"/>"""),
                timeline("static", """<S t="50" d="10" r="1"/>""")
            ),
            "/i" to listOf(file("INIT")), *listOf(0, 10, 20, 40, 50, 60).map { "/s$it" to listOf(file(audio('0' + it / 10))) }.toTypedArray()
        )
        assertNull(record(source("/a.mpd", kind = StreamKind.DASH)).error)
        assertEquals(mapOf("rec.m4a" to "INIT" + "012456".map { audio(it) }.joinToString("")), store.kept())
    }

    @Test
    fun `after an outage dash does not ask for all that is long gone`() {
        for (depth in listOf("timeShiftBufferDepth=\"PT20S\"", "")) {
            val fetched = CopyOnWriteArrayList<Long>()
            val refused = CopyOnWriteArrayList<Long>()
            val began = System.currentTimeMillis() / 1000
            val looks = AtomicInteger()
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    if (request.path == "/i") return file("INIT")
                    val time = request.path!!.removePrefix("/s").toLongOrNull() ?: return timeline(
                        "dynamic", if (looks.getAndIncrement() == 0) """<S t="${began - 900}" d="1"/>""" else """<S t="0" d="1" r="-1"/>""",
                        head = """availabilityStartTime="${iso(0)}" $depth"""
                    )
                    val behind = System.currentTimeMillis() / 1000 - time
                    if (behind !in 1..20 && time != began - 900) return MockResponse().setResponseCode(404).also { refused += time }
                    fetched += time
                    return file(audio('a'))
                }
            }
            val session = RecordingSession(1, "S", source("/a.mpd", kind = StreamKind.DASH))
            val worker = thread { recorder(session).run() }
            waitUntil("the newest") { fetched.any { it >= began - 1 } }
            session.stop()
            worker.join(5000)
            assertTrue("$refused", refused.toSet().size <= 13)
            assertTrue("$fetched", fetched[1] <= began - if (depth.isEmpty()) 8 else 17)
            assertEquals("none left out", List(fetched.size - 1) { fetched[1] + it }, fetched.drop(1))
        }
    }

    @Test
    fun `audio that is sent as a web page is recorded`() {
        for (start in listOf("ID3\u0003", "\u00FF\u00FB")) {
            server.enqueue(MockResponse().setHeader("Content-Type", "text/html; charset=UTF-8").setBody(Buffer().writeString(start + audio('a'), Charsets.ISO_8859_1)))
            assertNull(record(source("/stream.php")).error)
            assertEquals(start + audio('a'), store.kept()["rec.mp3"])
            store.files.clear()
        }
        repeat(3) { server.enqueue(file("\uFEFF\r\n  <!DOCTYPE html>" + audio('x'), "text/html")) }
        assertEquals(RecordingError(R.string.recording_error_connection_failed), record(source("/stream.php")).error)
        assertTrue(store.files.isEmpty())
    }

    @Test
    fun `a message that is sent as a web page is not recorded`() {
        for (message in listOf("Stream offline", "\u00DCberlastet, " + audio('x'))) for (answer in listOf(file(message, "text/html"), live(message, "text/html"))) {
            repeat(3) { server.enqueue(answer) }
            assertEquals(RecordingError(R.string.recording_error_connection_failed), record(source("/stream.php")).error)
            assertTrue(store.files.isEmpty())
        }
    }

    @Test
    fun `a message that is sent as text is not recorded, but audio is`() {
        for (type in listOf("text/plain", "application/json")) {
            repeat(3) { server.enqueue(file("Stream offline", type)) }
            assertEquals(type, RecordingError(R.string.recording_error_connection_failed), record(source("/stream.php")).error)
            assertTrue(type, store.files.isEmpty())
        }
        val sound = "\u00FF\u00FB" + audio('a')
        server.enqueue(MockResponse().setHeader("Content-Type", "text/plain").setBody(Buffer().writeString(sound, Charsets.ISO_8859_1)))
        assertNull(record(source("/stream.php")).error)
        assertEquals(sound, store.kept()["rec.mp3"])
    }

    @Test
    fun `a web page as the first answer is not recorded`() {
        server.enqueue(file("<html>login</html>", "text/html; charset=utf-8"))
        server.enqueue(file(audio('a')))
        assertNull(record(source("/a.mp3")).error)
        assertEquals(mapOf("rec.mp3" to audio('a')), store.kept())
    }

    @Test
    fun `addresses with a space or a bar are recorded as they are played`() {
        serve(
            "/live.m3u8?t=a|b" to listOf(playlist(0, listOf("Radio X 1.ts", "2.ts?n=c|d"), end = true)),
            "/Radio%20X%201.ts" to listOf(file(audio('a'))), "/2.ts?n=c|d" to listOf(file(audio('b')))
        )
        val address = StationRoute("http://${server.hostName}:${server.port}/live.m3u8?t=a|b", ProxyType.NONE, ProxySettings())
        assertNull(record(RecordingSource(1, address, false, "", kind = StreamKind.HLS)).error)
        assertEquals(mapOf("rec.ts" to audio('a') + audio('b')), store.kept())
        serve(
            "/a.mpd" to listOf(mpd("static", """<SegmentTemplate initialization="the start" media="s ${'$'}Number${'$'}" startNumber="1" duration="1"/>""")),
            "/the%20start" to listOf(file("INIT")), "/s%201" to listOf(file(audio('c')))
        )
        assertNull(record(source("/a.mpd", kind = StreamKind.DASH)).error)
        assertEquals("INIT" + audio('c'), store.kept()["rec.m4a"])
    }

    @Test
    fun `hls sound with a playlist of its own is recorded`() {
        fun master(vararg sounds: String) = MockResponse().setBody(
            "#EXTM3U\n" + sounds.joinToString("") { "#EXT-X-MEDIA:TYPE=AUDIO,$it\n" } +
                "#EXT-X-STREAM-INF:BANDWIDTH=1,AUDIO=\"low\"\nsmall.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=2,CODECS=\"avc1,mp4a\",AUDIO=\"high\"\nbig.m3u8\n"
        )
        val rest = arrayOf(
            "/big.m3u8" to listOf(playlist(0, names('v'..'v'), end = true)), "/en.m3u8" to listOf(playlist(0, names('a'..'b'), end = true)), *segments('a'..'v')
        )
        val own = master("""GROUP-ID="low",NAME="x",URI="low.m3u8"""", """GROUP-ID="high",NAME="de",URI="de.m3u8"""", """GROUP-ID="high",NAME="en",DEFAULT=YES,URI="en.m3u8"""")
        assertNull(hls("/live.m3u8" to listOf(own), *rest).error)
        assertEquals(mapOf("rec.ts" to audio('a') + audio('b')), store.kept())
        // Without an address the sound is in the variant
        val inside = master("""GROUP-ID="high",NAME="en",DEFAULT=YES""", """GROUP-ID="high",NAME="de",URI="de.m3u8"""")
        assertNull(hls("/live.m3u8" to listOf(inside), *rest).error)
        assertEquals(audio('v'), store.kept()["rec.ts"])
    }

    @Test
    fun `hls segments that are parts of one file are recorded once`() {
        val whole = "INIT" + audio('a') + audio('b') + audio('c')
        for (knowsRanges in listOf(true, false)) {
            val asked = CopyOnWriteArrayList<String>()
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    if (request.path == "/live.m3u8") return MockResponse().setBody(
                        "#EXTM3U\n#EXT-X-TARGETDURATION:1\n#EXT-X-MAP:URI=\"all.mp4\",BYTERANGE=\"4@0\"\n#EXTINF:1,\n#EXT-X-BYTERANGE:3000@4\nall.mp4\n" +
                            "#EXTINF:1,\n#EXT-X-BYTERANGE:3000\nall.mp4\n#EXT-X-BYTERANGE:3000@6004\n#EXTINF:1,\nall.mp4\n#EXT-X-ENDLIST\n"
                    )
                    val (from, to) = request.getHeader("Range")!!.also { asked += it }.removePrefix("bytes=").split("-").map { it.toInt() }
                    return if (knowsRanges) file(whole.substring(from, to + 1), "video/mp4").setResponseCode(206) else file(whole, "video/mp4")
                }
            }
            assertNull(record(source("/live.m3u8", kind = StreamKind.HLS)).error)
            assertEquals(whole, store.kept()["rec.m4a"])
            assertEquals(listOf("bytes=0-3", "bytes=4-3003", "bytes=3004-6003", "bytes=6004-9003"), asked)
            store.files.clear()
        }
    }

    @Test
    fun `dash addresses are read as xml`() {
        val manifest = mpd("static", """<SegmentTemplate initialization="i?a=1&amp;b=&#50;" media="s${'$'}Number${'$'}?a=1&amp;b=2" startNumber="1" duration="1"/>""")
        manifest.setBody(manifest.getBody()!!.readUtf8().replace("<AdaptationSet", "<BaseURL serviceLocation=\"cdn1\"> ${server.url("/cdn/")} </BaseURL><AdaptationSet"))
        serve("/a.mpd" to listOf(manifest), "/cdn/i?a=1&b=2" to listOf(file("INIT")), "/cdn/s1?a=1&b=2" to listOf(file(audio('a'))))
        assertNull(record(source("/a.mpd", kind = StreamKind.DASH)).error)
        assertEquals(mapOf("rec.m4a" to "INIT" + audio('a')), store.kept())
    }

    /** A live station with one-second segments by number, whose period began 50 seconds after the station. */
    private fun periodDash(isThere: (Long) -> Boolean) = object : Dispatcher() {
        val start = System.currentTimeMillis() / 1000 * 1000 - 100_000
        override fun dispatch(request: RecordedRequest): MockResponse {
            val number = request.path!!.removePrefix("/s").toLongOrNull() ?: return if (request.path == "/i") file(audio('i')) else MockResponse().setBody(
                """<MPD type="dynamic" availabilityStartTime="${iso(start)}" minimumUpdatePeriod="PT0.5S"><Period start="PT50S"><AdaptationSet mimeType="audio/mp4">
                   <SegmentTemplate initialization="i" media="s%sNumber%s" startNumber="0" duration="1"/><Representation id="r" bandwidth="1"/></AdaptationSet></Period></MPD>""".replace("%s", "$")
            )
            val newest = (System.currentTimeMillis() - start) / 1000 - 50
            return if (number in newest - 20..newest && isThere(number)) file(audio('a')) else MockResponse().setResponseCode(404)
        }
    }

    @Test
    fun `dash by number counts from the start of the period`() {
        server.dispatcher = periodDash { true }
        val session = RecordingSession(1, "S", source("/a.mpd", kind = StreamKind.DASH))
        val worker = thread { recorder(session).run() }
        try {
            waitUntil("two segments") { size() >= 9000 }
        } finally {
            session.stop()
            worker.join(5000)
        }
    }

    @Test
    fun `dash without a single segment is not shown as recording and ends with an error`() {
        val patience = com.opensource.i2pradio.DashRecorder.minPatienceSeconds
        try {
            com.opensource.i2pradio.DashRecorder.minPatienceSeconds = 0.0
            server.dispatcher = periodDash { false }
            val seen = CopyOnWriteArrayList<RecordingProgress>()
            val session = watched(source("/a.mpd", kind = StreamKind.DASH), seen)
            var result: RecordingResult? = null
            val worker = thread { result = recorder(session).run() }
            worker.join(15_000)
            session.stop()
            worker.join(5000)
            assertEquals(RecordingError(R.string.recording_error_generic, "HTTP 404"), result!!.error)
            assertEquals(listOf(RecordingPhase.STARTING), seen.phases())
        } finally {
            com.opensource.i2pradio.DashRecorder.minPatienceSeconds = patience
        }
    }

    @Test
    fun `a file from a server without ranges is in the recording once after a drop`() {
        for (type in listOf("audio/mpeg" to "mp3", "audio/mp4" to "m4a")) {
            val whole = audio('a', 100_000) + audio('b', 100_000)
            fun stored() = file(whole, type.first).setHeader("Last-Modified", "Mon, 28 Dec 2026 07:00:00 GMT")
            server.enqueue(stored().setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
            server.enqueue(file("<html>", "text/html"))
            server.enqueue(stored())
            assertNull(record(source("/song")).error)
            assertEquals(mapOf("rec.${type.second}" to whole), store.kept())
            store.files.clear()
        }
        // A live stream that names a length, of which nothing may be left out
        server.enqueue(file(audio('a', 200_000)).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
        server.enqueue(file(audio('b', 200_000)))
        assertNull(record(source("/live")).error)
        assertTrue(store.kept().getValue("rec.mp3").endsWith("a" + audio('b', 200_000)))
        store.files.clear()
        // Also if it always begins with the same words
        val words = audio('w', 5_000)
        server.enqueue(file(words + audio('a', 200_000)).setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
        server.enqueue(file(words + audio('b', 200_000)))
        assertNull(record(source("/live")).error)
        assertTrue(store.kept().getValue("rec.mp3").endsWith("a" + words + audio('b', 200_000)))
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
