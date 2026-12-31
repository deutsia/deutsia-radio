package com.opensource.i2pradio.recording

import android.content.ContentUris
import android.os.Build
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.net.ForceFlags
import com.opensource.i2pradio.net.ProxySettings
import com.opensource.i2pradio.net.StationRoute
import com.opensource.i2pradio.net.StreamRouteInputs
import com.opensource.i2pradio.ui.PreferencesHelper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** Records without the radio service. */
@RunWith(AndroidJUnit4::class)
class RecordingEngineTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val engine = RecordingEngine(context)
    private val connections = AtomicInteger()
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val name = "Engine test ${System.nanoTime()}"

    @Before
    fun setUp() {
        // The settings are those of the installed app
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
        assumeTrue(PreferencesHelper.getRecordingDirectoryUri(context) == null)
        assumeTrue(StreamRouteInputs.forceFlags(context) == ForceFlags())
        // An endless stream
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = try { server.accept() } catch (e: Exception) { break }
                connections.incrementAndGet()
                thread(isDaemon = true) {
                    try {
                        socket.getOutputStream().run {
                            write("HTTP/1.1 200 OK\r\nContent-Type: audio/mpeg\r\n\r\n".toByteArray())
                            while (true) {
                                write(ByteArray(4000))
                                flush()
                                Thread.sleep(50)
                            }
                        }
                    } catch (e: Exception) {
                        socket.close()
                    }
                }
            }
        }
    }

    @After
    fun tearDown() {
        server.close()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val ids = context.contentResolver.query(
            collection, arrayOf(MediaStore.MediaColumns._ID), "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?",
            arrayOf(name.replace(' ', '_') + "%"), null
        )!!.use { generateSequence { if (it.moveToNext()) it.getLong(0) else null }.toList() }
        ids.forEach { context.contentResolver.delete(ContentUris.withAppendedId(collection, it), null, null) }
    }

    private fun source(type: ProxyType) = RecordingSource(
        stationId = 1,
        station = StationRoute("http://127.0.0.1:${server.localPort}/live", type, ProxySettings()),
        hlsHint = false,
        codecHint = "MP3"
    )

    /** @param stopAfterMillis how long to record after the first byte, null to let it end by itself */
    private fun record(type: ProxyType, stopAfterMillis: Long?): RecordingResult {
        val session = RecordingSession(RecordingSession.newId(), name, source(type))
        val hasStarted = CountDownLatch(1)
        val hasEnded = CountDownLatch(1)
        lateinit var result: RecordingResult
        engine.start(session, onFirstByte = hasStarted::countDown) {
            result = it
            hasEnded.countDown()
        }
        if (stopAfterMillis != null) {
            assertTrue(hasStarted.await(20, TimeUnit.SECONDS))
            Thread.sleep(stopAfterMillis)
            session.stop()
        }
        assertTrue(hasEnded.await(30, TimeUnit.SECONDS))
        return result
    }

    @Test
    fun recordsUntilItIsStopped() {
        val result = record(ProxyType.NONE, stopAfterMillis = 1000)
        assertEquals(null, result.error)
        val file = result.files.single()
        assertTrue(file.path, file.path.startsWith("${RecordingStorage.MUSIC_FOLDER}/Engine_test_"))
        assertTrue("${file.bytes} bytes", file.bytes > 20_000)
        assertEquals(1, connections.get())
    }

    /** Two schedules for the same time, while the library is locked: both have no name of a station. */
    @Test
    fun twoAtTheSameTimeHaveAFileEach() {
        val results = java.util.concurrent.ConcurrentHashMap<Int, RecordingResult>()
        val threads = List(3) { number -> thread { results[number] = record(ProxyType.NONE, stopAfterMillis = 1000) } }
        threads.forEach { it.join() }
        val files = results.values.map { it.files.single() }
        assertEquals("$files", 3, files.map { it.path }.toSet().size)
        assertTrue("$files", files.all { it.bytes > 20_000 })
        val sizes = context.contentResolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.MediaColumns.SIZE), "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?",
            arrayOf(name.replace(' ', '_') + "%"), null
        )!!.use { generateSequence { if (it.moveToNext()) it.getLong(0) else null }.toList() }
        assertEquals(files.map { it.bytes }.sorted(), sizes.sorted())
    }

    /** A station with its own proxy, but no address for it. */
    @Test
    fun aBlockedStationIsNeverContacted() {
        val result = record(ProxyType.CUSTOM, stopAfterMillis = null)
        assertEquals(R.string.recording_error_proxy_blocked, result.error!!.messageId)
        assertTrue(result.files.isEmpty())
        assertEquals(0, connections.get())
    }
}
