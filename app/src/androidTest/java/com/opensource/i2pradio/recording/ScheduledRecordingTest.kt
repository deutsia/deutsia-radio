package com.opensource.i2pradio.recording

import com.opensource.i2pradio.ui.state.AppRule
import com.opensource.i2pradio.ui.connection.Connections
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.ContentUris
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelFileDescriptor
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
import org.junit.Assert.assertNull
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
    /** Android drops updates that come too fast. */
    @Test
    fun anUpdateThatAndroidDropsComesAgain() = runBlocking {
        val id = save(schedule(from = -2, to = 60))
        waitFor { ScheduledRecordingService.running.value[id]?.phase == RunPhase.RECORDING }
        val number = ScheduleNotifications.runningId(id)
        notifications.notify(number, ScheduleNotifications.running(context, id, "Old", RunPhase.CONNECTING, 0))
        fun title() = notifications.activeNotifications.first { it.tag == null && it.id == number }.notification.extras.getString(Notification.EXTRA_TITLE)
        waitFor { title() == "Old" }
        waitFor { title() == name }
    }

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
            // As in the settings, which also has to tell the recordings.
            InstrumentationRegistry.getInstrumentation().runOnMainSync { Connections.choose(context, AppRule.TOR) }
            waitFor { open.get() == 0 }
            item(id) { it.phase == RunPhase.WAITING_FOR_ROUTE }
            Thread.sleep(6000)
            assertEquals(1, connections.get())
        } finally {
            PreferencesHelper.setForceFlags(context, ForceFlags())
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

    /** The app ended, or an encrypted library was closed, before an edit reached the alarms. */
    @Test
    fun aCopyThatMayBeOldIsNotUsedForADirectConnection() = runBlocking {
        val mark = ScheduleCopyMark.get(context)
        val id = save(schedule(from = -1, to = 60))
        item(id) { it.phase == RunPhase.RECORDING }
        assertEquals(1, connections.get())
        mark.set()
        waitFor { open.get() == 0 }
        item(id) { it.phase == RunPhase.WAITING_FOR_ROUTE }
        Thread.sleep(6000)
        assertEquals(1, connections.get())
        assertTrue(schedules.sync())
        item(id) { it.phase == RunPhase.RECORDING }
        assertEquals(2, connections.get())
    }

    /** Otherwise each played station would cut the recordings. */
    @Test
    fun otherChangesOfTheLibraryDoNotDisturb() = runBlocking {
        val id = save(schedule(from = -1, to = 60))
        item(id) { it.phase == RunPhase.RECORDING }
        val other = stations.insertStation(station().copy(streamUrl = "http://127.0.0.1:1/"))
        repeat(40) {
            stations.updateStation(stations.getStationById(other)!!.copy(genre = "$it"))
            stations.updateLastPlayedAt(stationId)
            Thread.sleep(200)
        }
        stations.deleteStationsByIds(listOf(other))
        assertEquals(RunPhase.RECORDING, item(id) { true }.phase)
        assertEquals(1, connections.get())
        waitFor { !ScheduleCopyMark.get(context).isSet }
    }

    private fun isReceiverOn(): Boolean =
        context.packageManager.getComponentEnabledSetting(ComponentName(context, ScheduleReceiver::class.java)) ==
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED

    /** The start of the phone must not start the app, and Tor with it, for nothing. */
    @Test
    fun onlyAPlanListensForTheStartOfThePhone() = runBlocking {
        assumeTrue(schedules.observeAll().first().none { it.isEnabled })
        RecordingScheduler.update(context)
        assertFalse(isReceiverOn())
        val id = save(schedule(from = 60, to = 90))
        waitFor { isReceiverOn() }
        assertTrue(schedules.setEnabled(id, false))
        waitFor { !isReceiverOn() }
    }

    private fun alarmFor(action: String): PendingIntent? = PendingIntent.getBroadcast(
        context, 0, Intent(context, ScheduleReceiver::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE
    )

    /** What the system has about the alarms with [action] that are set. */
    private fun alarms(action: String): String = InstrumentationRegistry.getInstrumentation().uiAutomation
        .executeShellCommand("dumpsys alarm").let { ParcelFileDescriptor.AutoCloseInputStream(it) }
        .bufferedReader().readText().lines()
        .filter { it.trim().startsWith("tag=") && it.trim().endsWith(action) }.joinToString("\n")

    @Test
    fun aStoreThatCannotBeReadKeepsTheAlarm() = runBlocking {
        save(schedule(from = 60, to = 90))
        waitFor { alarms(ScheduleReceiver.ACTION_ALARM).contains("*walarm*") }
        val broken = ScheduleStore(object : ContextWrapper(context) {
            override fun getApplicationContext() = this
            override fun getSharedPreferences(name: String, mode: Int) = throw IllegalStateException("broken")
        }, "scheduled_recordings_broken")
        try {
            RecordingScheduler.update(context, store = broken)
            assertTrue(alarms(ScheduleReceiver.ACTION_ALARM).contains("*walarm*"))
            assertTrue(alarms(ScheduleReceiver.ACTION_RETRY).contains("*alarm*"))
            assertNull(alarmFor(ScheduleReceiver.ACTION_QUICK_RETRY))
            // When it rings the phone is woken again soon, but not for ever
            RecordingScheduler.update(context, isAlarm = true, retries = 5, store = broken)
            assertNull(alarmFor(ScheduleReceiver.ACTION_QUICK_RETRY))
            RecordingScheduler.update(context, isAlarm = true, store = broken)
            assertTrue(alarms(ScheduleReceiver.ACTION_QUICK_RETRY).contains("*walarm*"))
        } finally {
            val alarms = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            listOf(ScheduleReceiver.ACTION_RETRY, ScheduleReceiver.ACTION_QUICK_RETRY).mapNotNull(::alarmFor).forEach {
                alarms.cancel(it)
                it.cancel()
            }
        }
    }

    /** They stay visible while the library is locked. */
    @Test
    fun aNameFromAnEncryptedLibraryIsNotShown() {
        val running = ScheduleNotifications.running(context, 7, name, RunPhase.RECORDING, 0, hidesName = true)
        assertFalse(running.extras.toString().contains(name))
        val run = ScheduleRun(RecordingWindow(0, 1), RunState.PARTLY, RunReason.BLOCKED, 5)
        ScheduleNotifications.showResult(context, 7, name, run, hidesName = true)
        fun result() = notifications.activeNotifications.find { it.tag != null && it.id == ScheduleNotifications.runningId(7) }
        waitFor { result() != null }
        assertFalse(result()!!.notification.extras.toString().contains(name))
        notifications.cancel(result()!!.tag, result()!!.id)
    }

    /** Those that were posted before stay on the lock screen until somebody swipes them away. */
    @Test
    fun hidingNamesTakesAwayResultsThatHaveOne() {
        val before = PreferencesHelper.hidesNamesOnLockScreen(context)
        fun result(id: Long) = notifications.activeNotifications.find { it.tag != null && it.id == ScheduleNotifications.runningId(id) }
        try {
            PreferencesHelper.setHidesNamesOnLockScreen(context, false)
            RecordingScheduler.refresh(context)
            Thread.sleep(500)
            val run = ScheduleRun(RecordingWindow(0, 1), RunState.PARTLY, RunReason.BLOCKED, 5)
            ScheduleNotifications.showResult(context, 7, name, run, hidesName = false)
            ScheduleNotifications.showResult(context, 8, name, run, hidesName = true)
            waitFor { result(7) != null && result(8) != null }
            PreferencesHelper.setHidesNamesOnLockScreen(context, true)
            waitFor { result(7) == null }
            assertNotNull(result(8))
        } finally {
            PreferencesHelper.setHidesNamesOnLockScreen(context, before)
            listOf(7L, 8L).mapNotNull(::result).forEach { notifications.cancel(it.tag, it.id) }
        }
    }

    /** As after a kill, when nothing records any more. */
    @Test
    fun stopTakesAwayALeftoverNotification() {
        val id = 999_999L
        ScheduleNotifications.createChannels(context)
        notifications.notify(ScheduleNotifications.runningId(id), ScheduleNotifications.running(context, id, name, RunPhase.RECORDING, 0))
        fun isShown() = notifications.activeNotifications.any { it.tag == null && it.id == ScheduleNotifications.runningId(id) }
        waitFor { isShown() }
        // What the button does. The service then has 5 seconds to come to the foreground.
        context.startForegroundService(ScheduledRecordingService.stopIntent(context, id))
        waitFor { !isShown() }
    }

    /** The service is new then, and what it was recording is due again. */
    @Test
    fun stopAfterTheAppWasKilledDoesNotBeginAgain() = runBlocking {
        val id = save(schedule(from = -1, to = 60))
        item(id) { it.phase == RunPhase.RECORDING }
        context.stopService(Intent(context, ScheduledRecordingService::class.java))
        waitFor { ScheduledRecordingService.running.value.isEmpty() }
        assertEquals(RunState.RUNNING, ScheduleLog.get(context).all()[id]!!.run!!.state)
        context.startForegroundService(ScheduledRecordingService.stopIntent(context, id))
        assertEquals(RunReason.STOPPED, item(id) { it.state == ScheduleState.FINISHED }.lastRun!!.reason)
        Thread.sleep(2000)
        assertTrue(ScheduledRecordingService.running.value.isEmpty())
        assertEquals(1, connections.get())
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
