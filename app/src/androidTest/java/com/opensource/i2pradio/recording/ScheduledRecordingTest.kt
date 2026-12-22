package com.opensource.i2pradio.recording

import android.app.Notification
import android.app.NotificationManager
import android.content.ContentUris
import android.content.Context
import android.os.Build
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.data.RadioRepository
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.data.ScheduledRecording
import com.opensource.i2pradio.net.ForceFlags
import com.opensource.i2pradio.net.StreamRouteInputs
import com.opensource.i2pradio.ui.PreferencesHelper
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** The whole way, from the library to the file, with the real library, alarms and service. */
@RunWith(AndroidJUnit4::class)
class ScheduledRecordingTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val schedules by lazy { ScheduleRepository(context) }
    private val stations by lazy { RadioRepository(context) }
    private val store = ScheduleStore.get(context)
    private val name = "Schedule test ${System.nanoTime()}"
    private val connections = AtomicInteger()
    private val open = AtomicInteger()
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private var stationId = 0L
    private val notifications = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    @Before
    fun setUp() {
        // The settings and the library are those of the installed app
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
        assumeTrue(PreferencesHelper.getRecordingDirectoryUri(context) == null)
        assumeTrue(StreamRouteInputs.forceFlags(context) == ForceFlags())
        assumeTrue(!RadioDatabase.isLocked(context))
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = try { server.accept() } catch (e: Exception) { break }
                connections.incrementAndGet()
                open.incrementAndGet()
                thread(isDaemon = true) {
                    try {
                        socket.getOutputStream().run {
                            write("HTTP/1.1 200 OK\r\nContent-Type: audio/mpeg\r\n\r\n".toByteArray())
                            while (true) {
                                write(ByteArray(20_000))
                                flush()
                                Thread.sleep(50)
                            }
                        }
                    } catch (e: Exception) {
                        open.decrementAndGet()
                        socket.close()
                    }
                }
            }
        }
        stationId = runBlocking { stations.insertStation(station()) }
    }

    @After
    fun tearDown() {
        server.close()
        if (stationId == 0L) return
        runBlocking {
            schedules.observeAll().first().filter { it.stationName == name }.forEach { schedules.delete(it.id) }
            stations.deleteStationsByIds(listOf(stationId))
            waitFor { ScheduledRecordingService.running.value.isEmpty() }
        }
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val ids = context.contentResolver.query(
            collection, arrayOf(MediaStore.MediaColumns._ID), "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?",
            arrayOf(name.replace(' ', '_') + "%"), null
        )!!.use { generateSequence { if (it.moveToNext()) it.getLong(0) else null }.toList() }
        ids.forEach { context.contentResolver.delete(ContentUris.withAppendedId(collection, it), null, null) }
    }

    private fun station() = RadioStation(name = name, streamUrl = "http://127.0.0.1:${server.localPort}/live", codecHint = "MP3")

    /** One that runs once, from [from] to [to] minutes after now. */
    private fun schedule(from: Int, to: Int): ScheduledRecording {
        val minutes = System.currentTimeMillis() / 60_000
        fun minute(offset: Int) = Math.floorMod(minutes + offset, 1440L).toInt()
        return ScheduledRecording(
            stationId = stationId, stationName = name,
            timing = ScheduleTiming(0, Math.floorDiv(minutes + from, 1440L), minute(from), minute(to), "UTC")
        )
    }

    private fun waitFor(what: () -> Boolean) {
        val end = System.nanoTime() + 30_000_000_000
        while (!what()) {
            assertTrue("Waited too long", System.nanoTime() < end)
            Thread.sleep(50)
        }
    }

    private suspend fun item(id: Long, isWanted: (ScheduleItem) -> Boolean): ScheduleItem = withTimeout(30_000) {
        schedules.observeItems().first { items -> items.any { it.schedule.id == id && isWanted(it) } }.first { it.schedule.id == id }
    }

    /** Run it with "appops set <package> SCHEDULE_EXACT_ALARM deny" before, on Android 12 and later. */
    @Test
    fun withoutExactAlarmsItIsNotArmed() = runBlocking {
        assumeTrue(!ScheduleAccess.mayUseExactAlarms(context))
        val id = save(schedule(from = 60, to = 90))
        val item = item(id) { true }
        assertEquals(ScheduleState.NOT_ARMED, item.state)
        assertEquals(NotArmed.EXACT_ALARMS_DENIED, item.notArmed)
        assertTrue(ScheduleNeed.EXACT_ALARMS in ScheduleAccess.missing(context))
        val settings = ScheduleAccess.settings(context, ScheduleNeed.EXACT_ALARMS)
        assertNotNull(context.packageManager.resolveActivity(settings, 0))
    }

    private suspend fun save(schedule: ScheduledRecording): Long = schedules.save(schedule).also { assertTrue(it.isSynced) }.id

    @Test
    fun recordsAndTellsHowItWent() = runBlocking {
        val id = save(schedule(from = -1, to = 60))
        val running = item(id) { it.phase == RunPhase.RECORDING }
        assertEquals(ScheduleState.RECORDING, running.state)
        assertEquals(RunState.RUNNING, running.lastRun!!.state)

        val shown = notifications.activeNotifications.first { it.id == ScheduleNotifications.runningId(id) }.notification
        assertEquals(Notification.VISIBILITY_PRIVATE, shown.visibility)
        assertFalse(shown.publicVersion.extras.toString().contains(name))
        assertEquals(name, shown.extras.getString(Notification.EXTRA_TITLE))

        Thread.sleep(2000)
        ScheduledRecordingService.stop(context, id)
        val stopped = item(id) { it.state == ScheduleState.FINISHED }
        assertEquals(RunState.PARTLY, stopped.lastRun!!.state)
        assertEquals(RunReason.STOPPED, stopped.lastRun!!.reason)
        assertTrue(stopped.lastRun!!.files.single().startsWith("${RecordingStorage.MUSIC_FOLDER}/Schedule_test_"))
        assertEquals(1, connections.get())
        // It was stopped, so nothing may start it again in the same window
        RecordingScheduler.update(context)
        Thread.sleep(1000)
        assertTrue(ScheduledRecordingService.running.value.isEmpty())
        // What is on the disk says the same
        assertEquals(stopped.lastRun, ScheduleLog(context, "scheduled_recordings_log").all()[id]!!.run)
    }

    /** Nobody calls sync() here. */
    @Test
    fun theCopyFollowsTheStation() = runBlocking {
        val id = save(schedule(from = 60, to = 90))
        assertEquals(ScheduleState.ARMED, item(id) { true }.state)
        val stored = stations.getStationById(stationId)!!
        stations.updateStation(stored.copy(useProxy = true, proxyType = "TOR", name = "$name 2"))
        waitFor { store.get(id)?.station?.type == ProxyType.TOR }
        assertEquals("$name 2", item(id) { it.stationName == "$name 2" }.stationName)

        stations.deleteStation(stored)
        waitFor { store.get(id) == null }
        assertEquals(NotArmed.STATION_GONE, item(id) { it.state == ScheduleState.NOT_ARMED }.notArmed)
        // Undo brings back the same id
        stations.insertStation(stored)
        waitFor { store.get(id) != null }
        assertEquals(ProxyType.NONE, store.get(id)!!.station.type)
    }

    @Test
    fun aStationThatIsMovedToAProxyIsNotAskedDirectlyAnyMore() = runBlocking {
        val id = save(schedule(from = -1, to = 60))
        item(id) { it.phase == RunPhase.RECORDING }
        assertEquals(1, connections.get())
        // A proxy of its own, without an address: blocked
        stations.updateStation(stations.getStationById(stationId)!!.copy(useProxy = true, proxyType = "CUSTOM"))
        item(id) { it.phase == RunPhase.WAITING_FOR_ROUTE }
        Thread.sleep(6000)
        assertEquals(1, connections.get())
    }

    /** Also what is already connected. */
    @Test
    fun forceTorEndsADirectConnection() = runBlocking {
        val id = save(schedule(from = -1, to = 60))
        item(id) { it.phase == RunPhase.RECORDING }
        val integration = PreferencesHelper.isEmbeddedTorEnabled(context)
        try {
            PreferencesHelper.setEmbeddedTorEnabled(context, true)
            PreferencesHelper.setForceTorAll(context, true)
            RecordingScheduler.refresh(context)
            waitFor { open.get() == 0 }
            item(id) { it.phase == RunPhase.WAITING_FOR_ROUTE }
            Thread.sleep(6000)
            assertEquals(1, connections.get())
        } finally {
            PreferencesHelper.setForceTorAll(context, false)
            PreferencesHelper.setEmbeddedTorEnabled(context, integration)
        }
        RecordingScheduler.refresh(context)
        item(id) { it.phase == RunPhase.RECORDING }
        assertEquals(2, connections.get())
    }

    @Test
    fun aBlockedStationIsNeverContacted() = runBlocking {
        stations.updateStation(stations.getStationById(stationId)!!.copy(useProxy = true, proxyType = "CUSTOM"))
        val id = save(schedule(from = -1, to = 60))
        item(id) { it.phase == RunPhase.WAITING_FOR_ROUTE }
        Thread.sleep(6000)
        ScheduledRecordingService.stop(context, id)
        assertEquals(RunState.MISSED, item(id) { it.state == ScheduleState.FINISHED }.lastRun!!.state)
        assertEquals(0, connections.get())
    }

    @Test
    fun deletingEndsTheRecording() = runBlocking {
        val id = save(schedule(from = -1, to = 60))
        item(id) { it.phase == RunPhase.RECORDING }
        assertTrue(schedules.delete(id))
        waitFor { ScheduledRecordingService.running.value.isEmpty() }
        // Nothing is kept about a schedule that is gone
        waitFor { id !in ScheduleLog.get(context).all() }
    }

    /** One that is deleted by mistake, with its station, goes on after Undo. */
    @Test
    fun undoGoesOnWithTheRecording() = runBlocking {
        val id = save(schedule(from = -1, to = 60))
        item(id) { it.phase == RunPhase.RECORDING }
        val stored = stations.getStationById(stationId)!!
        stations.deleteStation(stored)
        item(id) { it.state == ScheduleState.NOT_ARMED && it.lastRun?.reason == RunReason.CHANGED }
        stations.insertStation(stored)
        assertNotNull(item(id) { it.phase == RunPhase.RECORDING })
        assertEquals(2, connections.get())
    }

    @Test
    fun twoSchedulesRunAtTheSameTime() = runBlocking {
        val first = save(schedule(from = -1, to = 60))
        val second = save(schedule(from = -1, to = 30))
        item(first) { it.phase == RunPhase.RECORDING }
        assertEquals(listOf(first), item(second) { it.phase == RunPhase.RECORDING }.overlaps)
        ScheduledRecordingService.stop(context, first)
        item(first) { it.state == ScheduleState.FINISHED }
        assertEquals(setOf(second), ScheduledRecordingService.running.value.keys)
        waitFor { notifications.activeNotifications.none { it.tag == null && it.id == ScheduleNotifications.runningId(first) } }
        assertNotNull(notifications.activeNotifications.find { it.id == ScheduleNotifications.runningId(second) })
    }
}
