package com.opensource.i2pradio.alarm

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.data.RadioRepository
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.net.ForceFlags
import com.opensource.i2pradio.net.StreamRouteInputs
import com.opensource.i2pradio.ui.LocalServer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Calendar
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/** The notification in the minutes before an alarm. None of these alarms gets to ring. */
class AlarmSoonTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val alarms = AlarmRepository(context)
    private val stations = RadioRepository(context)
    private val store = AlarmStore.get(context)
    private val notifications = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private var stationId = 0L

    @Before
    fun setUp() {
        assumeTrue(StreamRouteInputs.forceFlags(context) == ForceFlags())
        assumeTrue(!RadioDatabase.isLocked(context))
        assumeTrue(store.state.value.alarms.isEmpty())
        assumeTrue(!AlarmService.isRunning)
        // InviZible or another Tor on this device would change what is tested
        assumeTrue(try { java.net.Socket("127.0.0.1", 9050).close(); false } catch (e: java.io.IOException) { true })
    }

    @After
    fun tearDown() {
        runBlocking {
            store.state.value.alarms.forEach { alarms.delete(it.id) }
            if (stationId != 0L) stations.deleteStationsByIds(listOf(stationId))
        }
        val end = System.nanoTime() + 10_000_000_000
        while (AlarmService.isRunning && System.nanoTime() < end) Thread.sleep(50)
    }

    private fun prepare(station: RadioStation?) = runBlocking {
        if (station != null) stationId = stations.insertStation(station)
        val minute = (Calendar.getInstance().run { get(Calendar.HOUR_OF_DAY) * 60 + get(Calendar.MINUTE) } + 720) % 1440
        val saved = alarms.save(Alarm(minute = minute, weekdays = 0b1111111, stationId = stationId))
        val at = System.currentTimeMillis() + 50_000
        AlarmScheduler.change(context) { state, _, _ -> state.copy(alarms = state.alarms.map { if (it.id == saved.id) it.copy(snoozedUntil = at) else it }) }
    }

    private fun text() = notifications.activeNotifications.find { it.id == AlarmNotifications.SOON_ID }?.notification?.extras?.let { (it.getCharSequence(Notification.EXTRA_TEXT) ?: "").toString() }

    private fun awaitText(text: String) {
        val end = System.nanoTime() + 25_000_000_000
        while (text() != text) {
            assertTrue("${text()}, ${AlarmService.state.value}", System.nanoTime() < end)
            Thread.sleep(50)
        }
    }

    /** What only is silent does not count as a station that runs. */
    private fun tone() = LocalServer {
        val out = it.getOutputStream()
        out.write("HTTP/1.1 200 OK\r\nContent-Type: audio/wav\r\nConnection: close\r\n\r\n".toByteArray())
        out.write(
            ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).put("RIFF".toByteArray()).putInt(Int.MAX_VALUE).put("WAVEfmt ".toByteArray())
                .putInt(16).putShort(1).putShort(1).putInt(8000).putInt(16_000).putShort(2).putShort(16)
                .put("data".toByteArray()).putInt(Int.MAX_VALUE - 36).array()
        )
        val quarter = ByteBuffer.allocate(4000).order(ByteOrder.LITTLE_ENDIAN).apply { for (i in 0 until 2000) putShort((sin(2 * PI * 440 * i / 8000) * 8000).toInt().toShort()) }.array()
        // Not at once, so that the connecting can be seen
        Thread.sleep(3_000)
        repeat(8) { out.write(quarter) }
        while (true) {
            out.write(quarter)
            Thread.sleep(250)
        }
    }

    @Test
    fun itSaysThatTorIsNotRunning() {
        prepare(RadioStation(name = "Soon", streamUrl = "http://radio.invalid/live", proxyType = "TOR", useProxy = true))
        awaitText(context.getString(R.string.alarm_tor_missing))
    }

    @Test
    fun itDoesNotConnectAStationThatRunsAlready() = tone().use { server ->
        prepare(RadioStation(name = "Soon", streamUrl = "${server.url}/live.wav"))
        awaitText(context.getString(R.string.alarm_connecting))
        awaitText("")
    }

    @Test
    fun withoutAStationItConnectsNothing() {
        prepare(null)
        awaitText("")
    }
}
