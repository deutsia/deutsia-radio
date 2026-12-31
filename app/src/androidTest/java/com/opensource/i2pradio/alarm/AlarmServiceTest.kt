package com.opensource.i2pradio.alarm

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import androidx.media.AudioFocusRequestCompat
import androidx.media.AudioManagerCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.opensource.i2pradio.MainActivity
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.data.RadioRepository
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.net.ForceFlags
import com.opensource.i2pradio.net.StreamRouteInputs
import com.opensource.i2pradio.recording.ScheduleCopyMark
import com.opensource.i2pradio.recording.ScheduleRepository
import com.opensource.i2pradio.ui.FakeSocks
import com.opensource.i2pradio.ui.LocalServer
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.connection.Connections
import com.opensource.i2pradio.ui.state.AppRule
import com.opensource.i2pradio.ui.state.Phase
import com.opensource.i2pradio.ui.state.RadioStates
import com.opensource.i2pradio.utils.LibraryLock
import com.opensource.i2pradio.utils.OwnLibrary
import java.io.OutputStream
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The whole way, from the library to the sound, with the real alarms, service and player. A snooze can be a few seconds
 * long, but Android lets no alarm ring sooner than five seconds after it was set.
 */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 26)
class AlarmServiceTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val alarms = AlarmRepository(context)
    private val stations = RadioRepository(context)
    private val store = AlarmStore.get(context)
    private val audio = context.getSystemService(AudioManager::class.java)
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val name = "Alarm test ${System.nanoTime()}"
    private val servers = mutableListOf<AutoCloseable>()
    private val stationIds = mutableListOf<Long>()
    private var ringAt = 0L

    @Before
    fun setUp() {
        // The settings and the library are those of the installed app
        assumeTrue(StreamRouteInputs.forceFlags(context) == ForceFlags())
        assumeTrue(!RadioDatabase.isLocked(context))
        assumeTrue(store.state.value.alarms.isEmpty())
        assertTrue("Something still rings", AlarmService.state.value == null && !sounds())
        // InviZible or another Tor on this device would change what is tested
        assumeTrue(!isOpen(9050))
    }

    @After
    fun tearDown() {
        runBlocking { store.state.value.alarms.forEach { alarms.delete(it.id) } }
        waitFor("the end", 10_000) { !AlarmService.isRunning && !sounds() }
        servers.forEach { it.close() }
        runBlocking { if (stationIds.isNotEmpty()) stations.deleteStationsByIds(stationIds) }
        notifications.cancelAll()
    }

    private fun isOpen(port: Int) = try { java.net.Socket("127.0.0.1", port).close(); true } catch (e: java.io.IOException) { false }

    private fun waitFor(what: String, millis: Long = 40_000, isThere: () -> Boolean) {
        val end = System.nanoTime() + millis * 1_000_000
        while (!isThere()) {
            assertTrue("Waited too long for $what: ${AlarmService.state.value}", System.nanoTime() < end)
            Thread.sleep(20)
        }
    }

    /** Whether Android plays anything as an alarm. */
    private fun sounds() = audio.activePlaybackConfigurations.any { it.audioAttributes.usage == AudioAttributes.USAGE_ALARM }

    /** @param song the title that the station sends with its sound, if any */
    private fun tone(port: Int = 0, song: (() -> String)? = null, isOn: () -> Boolean = { true }) = LocalServer(port = port) {
        val icy = if (song != null) "icy-genre: Tones\r\nicy-metaint: $ICY_EVERY\r\n" else ""
        it.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Type: audio/wav\r\n${icy}Connection: close\r\n\r\n".toByteArray())
        val out = if (song != null) WithTitles(it.getOutputStream(), song) else it.getOutputStream()
        out.write(WAV_HEAD)
        // A little ahead of the time, so that the player has something to begin with
        repeat(8) { _ -> out.write(QUARTER) }
        while (isOn()) {
            out.write(QUARTER)
            Thread.sleep(250)
        }
    }.also { servers += it }

    /** Puts the title between the sound as Icecast does it, and an empty one when it is the same as before. */
    private class WithTitles(private val out: OutputStream, private val song: () -> String) : OutputStream() {
        private var left = ICY_EVERY
        private var said: String? = null

        override fun write(byte: Int) {
            out.write(byte)
            if (--left > 0) return
            left = ICY_EVERY
            val now = song()
            val words = if (now == said) ByteArray(0) else "StreamTitle='$now';".toByteArray()
            said = now
            val blocks = (words.size + 15) / 16
            out.write(byteArrayOf(blocks.toByte()) + words.copyOf(blocks * 16))
        }

        override fun write(bytes: ByteArray, from: Int, count: Int) = super.write(bytes, from, count)
    }

    private fun station(url: String, change: (RadioStation) -> RadioStation = { it }): Long =
        runBlocking { stations.insertStation(change(RadioStation(name = name, streamUrl = "$url/live", codecHint = "MP3"))) }.also { stationIds += it }

    /** An alarm for a time of day that is far away, but snoozed for some seconds. */
    private fun ringIn(millis: Long, stationId: Long): Long = runBlocking {
        val minute = (java.util.Calendar.getInstance().run { get(java.util.Calendar.HOUR_OF_DAY) * 60 + get(java.util.Calendar.MINUTE) } + 720) % 1440
        val saved = alarms.save(Alarm(minute = minute, weekdays = 0b1111111, stationId = stationId))
        assertTrue(saved.hasStation)
        ringAt = System.currentTimeMillis() + millis
        AlarmScheduler.change(context) { state, _, _ ->
            state.copy(alarms = state.alarms.map { if (it.id == saved.id) it.copy(snoozedUntil = ringAt) else it })
        }
        saved.id
    }

    private fun awaitSound(sound: Sound, millis: Long = 40_000): AlarmRing {
        waitFor("$sound", millis) { AlarmService.state.value?.let { it.isRinging && it.sound == sound } == true }
        return AlarmService.state.value!!
    }

    private fun late() = System.currentTimeMillis() - ringAt

    private fun shown(id: Int): Notification? = notifications.activeNotifications.find { it.id == id }?.notification

    @Test
    fun theStationRingsOnTime() {
        val server = tone()
        val id = ringIn(20_000, station(server.url))
        waitFor("the preparation") { AlarmService.state.value != null }
        waitFor("the station to connect", 10_000) { server.visits.get() == 1 }
        Thread.sleep(5_000)
        // Before Android 13 a player counts as active also when it is turned down
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // It learns a moment after the start that the player is turned down
            val end = System.nanoTime() + 2_000_000_000
            while (sounds() && System.nanoTime() < end) Thread.sleep(20)
            assertFalse("nothing is heard yet: ${audio.activePlaybackConfigurations}", sounds())
        }
        assertFalse(AlarmService.state.value!!.isRinging)
        assertEquals(Sound.NOTHING, AlarmService.state.value!!.sound)
        assertTrue(shown(AlarmNotifications.SOON_ID) != null)
        val ring = awaitSound(Sound.STATION)
        assertTrue("${late()} ms late", late() in 0..1_500)
        assertEquals(AlarmRing(setOf(id), true, ring.at, Sound.STATION, name, ProxyType.NONE, null, stationIds.single().toString()), ring)
        Thread.sleep(20_000)
        assertEquals("goes on", Sound.STATION, AlarmService.state.value!!.sound)
        assertTrue(sounds())
        assertEquals(1, server.visits.get())

        runBlocking { alarms.stop() }
        waitFor("silence", 3_000) { !sounds() && AlarmService.state.value == null }
        waitFor("no notification", 3_000) { shown(AlarmNotifications.RINGING_ID) == null }
        // Nothing starts it again
        AlarmScheduler.update(context)
        Thread.sleep(3_000)
        assertNull(AlarmService.state.value)
        assertTrue("still set for its next day", store.state.value.alarms.single().isEnabled)
    }

    @Test
    fun theSongArrivesAndIsNotANewNotification() {
        var song = "  Sella Marin - Warm Concrete "
        val server = tone(song = { song })
        ringIn(5_000, station(server.url))
        awaitSound(Sound.STATION)
        waitFor("the song", 10_000) { AlarmService.state.value!!.song == "Warm Concrete" }
        assertEquals("Sella Marin", AlarmService.state.value!!.artist)
        assertEquals("Tones", AlarmService.state.value!!.genre)
        assertFalse(AlarmService.state.value.toString().contains("Warm"))
        waitFor("the notification", 5_000) { shown(AlarmNotifications.RINGING_ID) != null }
        Thread.sleep(1_000)
        fun posted() = notifications.activeNotifications.single { it.id == AlarmNotifications.RINGING_ID }.postTime
        val before = posted()
        song = "Only a title"
        waitFor("the next song", 20_000) { AlarmService.state.value!!.song == "Only a title" }
        assertNull(AlarmService.state.value!!.artist)
        Thread.sleep(1_000)
        assertEquals("not posted anew", before, posted())
        assertFalse(shown(AlarmNotifications.RINGING_ID)!!.extras.toString().contains("Only a title"))
        assertEquals("the same connection", 1, server.visits.get())
    }

    @Test
    fun aStationThatRefusesIsReplacedOnTime() {
        val port = ServerSocket(0).use { it.localPort }
        ringIn(8_000, station("http://127.0.0.1:$port"))
        val ring = awaitSound(Sound.PHONE)
        assertTrue("${late()} ms late", late() in 0..1_500)
        assertEquals(AlarmTrouble.NOT_ANSWERING, ring.trouble)
        waitFor("a sound", 5_000) { sounds() }
        // It comes back, and takes over
        tone(port)
        awaitSound(Sound.STATION)
    }

    /** It accepts the connection and says nothing. */
    @Test
    fun aStationThatHangsIsReplacedWithinTwentySeconds() {
        val server = LocalServer { Thread.sleep(120_000) }.also { servers += it }
        ringIn(1_000, station(server.url))
        awaitSound(Sound.PHONE)
        assertTrue("${late()} ms late", late() in 15_000..21_500)
        waitFor("a sound", 4_000) { sounds() }
    }

    /** It plays, but there is nothing to hear. */
    @Test
    fun aSilentStationIsReplaced() {
        val server = LocalServer.radio().also { servers += it }
        ringIn(1_000, station(server.url))
        awaitSound(Sound.PHONE)
        assertTrue("${late()} ms late", late() <= 21_500)
        assertEquals(1, server.visits.get())
    }

    @Test
    fun aStationThatBreaksOffIsReplaced() {
        val isOn = AtomicBoolean(true)
        val server = tone { isOn.get() }
        ringIn(5_000, station(server.url))
        awaitSound(Sound.STATION)
        isOn.set(false)
        server.close()
        awaitSound(Sound.PHONE, 15_000)
    }

    /** The address could be reached without Tor. That must never be tried. */
    @Test
    fun aTorStationIsNeverReachedAnotherWay() {
        val server = tone()
        ringIn(15_000, station(server.url) { it.copy(useProxy = true, proxyType = "TOR") })
        val ring = awaitSound(Sound.PHONE)
        assertTrue("${late()} ms late", late() in 0..1_500)
        assertEquals(ProxyType.TOR, ring.network)
        waitFor("the reason") { AlarmService.state.value!!.trouble == AlarmTrouble.TOR_MISSING }
        Thread.sleep(20_000)
        assertEquals(Sound.PHONE, AlarmService.state.value!!.sound)
        assertEquals("it was asked directly", 0, server.visits.get())

        // Tor comes, and only through it the station does, too.
        val port = server.url.substringAfterLast(':').toInt()
        val tor = FakeSocks(9050, port).also { servers += it }
        awaitSound(Sound.STATION, 60_000)
        assertEquals(tor.asked.size, server.visits.get())
        tor.close()
        awaitSound(Sound.PHONE)
        val visits = server.visits.get()
        Thread.sleep(12_000)
        assertEquals(visits, server.visits.get())
    }

    @Test
    fun anI2pStationIsNeverReachedAnotherWay() {
        val server = tone()
        ringIn(5_000, station(server.url) { it.copy(useProxy = true, proxyType = "I2P") })
        assertEquals(ProxyType.I2P, awaitSound(Sound.PHONE).network)
        waitFor("the reason") { AlarmService.state.value!!.trouble == AlarmTrouble.I2P_MISSING }
        Thread.sleep(12_000)
        assertEquals(0, server.visits.get())
    }

    @Test
    fun aStationWithoutItsProxyIsNeverReachedAnotherWay() {
        val server = tone()
        ringIn(5_000, station(server.url) { it.copy(useProxy = true, proxyType = "CUSTOM") })
        assertEquals(AlarmTrouble.PROXY_MISSING, awaitSound(Sound.PHONE).trouble)
        Thread.sleep(12_000)
        assertEquals(0, server.visits.get())
    }

    /** The app ended, or an encrypted library was closed, before an edit reached the copy. */
    @Test
    fun aCopyThatMayBeOldIsNotUsedForADirectConnection() {
        val server = tone()
        ringIn(9_000, station(server.url))
        // What still follows the new station would take the mark back
        assertTrue(runBlocking { ScheduleRepository(context).syncAlarms() })
        Thread.sleep(2_000)
        ScheduleCopyMark.ofAlarms(context).set()
        // The first look can come before the mark. It is cut then.
        assertEquals(AlarmTrouble.STATION_UNKNOWN, awaitSound(Sound.PHONE).trouble)
        val visits = server.visits.get()
        Thread.sleep(6_000)
        assertEquals(visits, server.visits.get())
        assertTrue(runBlocking { ScheduleRepository(context).syncAlarms() })
        awaitSound(Sound.STATION)
    }

    @Test
    fun aRuleThatIsSwitchedOnCutsTheStation() {
        val server = tone()
        ringIn(6_000, station(server.url))
        awaitSound(Sound.STATION)
        val integration = PreferencesHelper.isEmbeddedTorEnabled(context)
        try {
            instrumentation.runOnMainSync { Connections.choose(context, AppRule.TOR) }
            val ring = awaitSound(Sound.PHONE, 6_000)
            assertEquals(ProxyType.TOR, ring.network)
            val visits = server.visits.get()
            Thread.sleep(8_000)
            assertEquals(visits, server.visits.get())
        } finally {
            PreferencesHelper.setForceFlags(context, ForceFlags())
            PreferencesHelper.setEmbeddedTorEnabled(context, integration)
        }
        AlarmScheduler.refresh(context)
        awaitSound(Sound.STATION)
    }

    @Test
    fun aStationThatIsEditedOrDeletedWhileItRings() = runBlocking {
        val server = tone()
        val stationId = station(server.url)
        ringIn(5_000, stationId)
        awaitSound(Sound.STATION)
        val stored = stations.getStationById(stationId)!!
        stations.updateStation(stored.copy(name = "$name 2"))
        waitFor("the new name", 5_000) { AlarmService.state.value!!.stationName == "$name 2" }
        assertEquals("the same connection", 1, server.visits.get())
        stations.updateStation(stored.copy(useProxy = true, proxyType = "TOR"))
        awaitSound(Sound.PHONE, 6_000)
        assertEquals(1, server.visits.get())
        stations.deleteStation(stored)
        waitFor("the reason", 10_000) { AlarmService.state.value!!.trouble == AlarmTrouble.STATION_GONE }
        val item = alarms.observe().first { items -> items.single().isStationGone }.single()
        assertTrue(item.next!! > System.currentTimeMillis())
        assertTrue("nothing of it is kept", AlarmStations.get(context).all().isEmpty())
        // Undo
        stations.insertStation(stored)
        awaitSound(Sound.STATION)
        Unit
    }

    private fun press(notification: Notification, index: Int) = notification.actions[index].actionIntent.send()

    @Test
    fun theNotificationHasAllThatIsNeeded() {
        ringIn(3_000, station(tone().url))
        awaitSound(Sound.STATION)
        waitFor("the way", 5_000) { shown(AlarmNotifications.RINGING_ID)?.extras?.getString(Notification.EXTRA_TEXT) == "$name · Normal" }
        val shown = shown(AlarmNotifications.RINGING_ID)!!
        assertEquals(2, shown.actions.size)
        assertEquals(Notification.CATEGORY_ALARM, shown.category)
        assertEquals("on a locked phone, too", 2, shown.publicVersion.actions.size)
        assertFalse(shown.publicVersion.extras.toString().contains(name))
        assertEquals(NotificationManager.IMPORTANCE_HIGH, notifications.getNotificationChannel(shown.channelId).importance)

        press(shown, 1)
        waitFor("silence", 4_000) { !sounds() && AlarmService.state.value == null }
        val until = store.state.value.alarms.single().snoozedUntil!!
        assertTrue(until - System.currentTimeMillis() in 580_000..600_000)
        // What the phone shows as its next alarm
        assertEquals(until, context.getSystemService(AlarmManager::class.java).nextAlarmClock.triggerTime)
        waitFor("the snooze", 3_000) { notifications.activeNotifications.size == 1 }
        press(notifications.activeNotifications.single().notification, 0)
        waitFor("its end", 4_000) { store.state.value.alarms.single().snoozedUntil == null && notifications.activeNotifications.isEmpty() }

        ringIn(1_000, 0)
        val ring = awaitSound(Sound.PHONE)
        assertEquals(AlarmTrouble.NO_STATION, ring.trouble)
        press(shown(AlarmNotifications.RINGING_ID)!!, 0)
        waitFor("silence", 4_000) { !sounds() && AlarmService.state.value == null }
    }

    /**
     * As on a phone that lets the alarm come late, and not start the service. This phone would let it, so nothing else may
     * look at the alarms meanwhile: the app does after its start and after each change of the library.
     */
    private fun withoutTheService(state: AlarmState, what: () -> Unit) = synchronized(AlarmScheduler) {
        store.update { state }
        AlarmScheduler.update(context, isAlarm = true, isStarted = false)
        what()
        assertFalse(AlarmService.isRunning)
    }

    private fun title(notification: Notification) = notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString()
    private fun alarmAt(at: Long) = context.getString(R.string.alarm_at, android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(at)))

    @Test
    fun ifTheServiceMayNotStartAndroidPlaysTheSound() {
        val alarm = Alarm(1, 0, 0, 1, doneDay = 1, snoozedUntil = System.currentTimeMillis() - 1_000)
        lateinit var shown: Notification
        withoutTheService(AlarmState(listOf(alarm))) {
            waitFor("the notification", 5_000) { shown(AlarmNotifications.PLAIN_ID) != null }
            shown = shown(AlarmNotifications.PLAIN_ID)!!
            assertTrue(shown.flags and Notification.FLAG_INSISTENT != 0)
            val channel = notifications.getNotificationChannel(shown.channelId)
            assertEquals(android.provider.Settings.System.DEFAULT_ALARM_ALERT_URI, channel.sound)
            assertEquals(AudioAttributes.USAGE_ALARM, channel.audioAttributes.usage)
            waitFor("the sound of Android", 5_000) { sounds() }
        }
        press(shown, 0)
        waitFor("silence", 5_000) { !sounds() && notifications.activeNotifications.isEmpty() }
        assertNull(store.state.value.ringing)
        assertFalse(store.state.value.alarms.single().isEnabled)
    }

    /** Where background use is restricted the service posts it itself, so Android does not take it away with the app. */
    @Test
    fun theNotificationOfAServiceThatDiedDoesNotStay() {
        val now = System.currentTimeMillis()
        val state = AlarmState(listOf(Alarm(1, 0, 0, 1, doneDay = 1)), Ringing(setOf(1), now, now))
        fun post() {
            AlarmNotifications.createChannels(context)
            notifications.notify(AlarmNotifications.RINGING_ID, AlarmNotifications.ringing(context, AlarmRing(setOf(1), true, now)))
            waitFor("the old one", 5_000) { shown(AlarmNotifications.RINGING_ID) != null }
        }
        lateinit var old: Notification
        synchronized(AlarmScheduler) {
            post()
            withoutTheService(state) {
                waitFor("only one", 5_000) { notifications.activeNotifications.map { it.id } == listOf(AlarmNotifications.PLAIN_ID) }
                post()
                old = shown(AlarmNotifications.RINGING_ID)!!
            }
        }
        press(old, 0)
        waitFor("its end", 5_000) { notifications.activeNotifications.isEmpty() }
        assertNull(store.state.value.ringing)
    }

    @Test
    fun withoutTheServiceItEndsAfterHalfAnHourToo() {
        val began = System.currentTimeMillis() - 10 * 60_000
        val alarm = Alarm(1, 0, 0, 1, doneDay = 1, snoozedUntil = began)
        fun posted() = notifications.activeNotifications.find { it.id == AlarmNotifications.PLAIN_ID }?.postTime
        withoutTheService(AlarmState(listOf(alarm))) {
            waitFor("the notification", 5_000) { posted() != null }
            assertEquals("the time it was set to", alarmAt(began), title(shown(AlarmNotifications.PLAIN_ID)!!))
            val first = posted()
            // The guard alarm
            AlarmScheduler.update(context, isAlarm = true, isStarted = false)
            Thread.sleep(1_000)
            assertEquals("not posted anew", first, posted())

            // It is gone, as after a restart of the phone. It comes back for the rest of the time.
            notifications.cancel(AlarmNotifications.PLAIN_ID)
            waitFor("it to go", 5_000) { posted() == null }
            val joinedAt = System.currentTimeMillis() - 20 * 60_000
            store.update { it.copy(ringing = it.ringing!!.copy(joinedAt = joinedAt)) }
            AlarmScheduler.update(context, isAlarm = true, isStarted = false)
            waitFor("it to come back", 5_000) { posted() != null }
            val rest = shown(AlarmNotifications.PLAIN_ID)!!
            assertEquals(alarmAt(began), title(rest))
            assertTrue("${rest.timeoutAfter}", rest.timeoutAfter in 9 * 60_000L..10 * 60_000L)

            store.update { it.copy(ringing = it.ringing!!.copy(joinedAt = joinedAt - 10 * 60_000)) }
            AlarmScheduler.update(context, isAlarm = true, isStarted = false)
            waitFor("the end", 5_000) { posted() == null && !sounds() }
            assertNull(store.state.value.ringing)
            val texts = notifications.activeNotifications.map { title(it.notification) }
            assertEquals(listOf(context.getString(R.string.alarm_unheard)), texts)
        }
    }

    private fun nodes(): List<AccessibilityNodeInfo> {
        fun all(node: AccessibilityNodeInfo): List<AccessibilityNodeInfo> = listOf(node) + (0 until node.childCount).mapNotNull(node::getChild).flatMap(::all)
        return instrumentation.uiAutomation.rootInActiveWindow?.let(::all).orEmpty()
    }

    private fun button(id: Int) = nodes().find { it.isClickable && it.text?.toString().equals(context.getString(id), ignoreCase = true) }

    /** With notifications switched off there is no other way to stop it. */
    @Test
    fun theAppItselfCanStopIt() {
        shell("pm grant ${context.packageName} android.permission.POST_NOTIFICATIONS")
        PreferencesHelper.toldWhatMoved(context)
        // It opens over everything else.
        PreferencesHelper.setShowsIntro(context, true)
        ActivityScenario.launch(MainActivity::class.java).use {
            Thread.sleep(2_000)
            assertNull(button(R.string.alarm_snooze))
            ringIn(1_000, 0)
            waitFor("the question") { button(R.string.alarm_snooze) != null }
            button(R.string.alarm_snooze)!!.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            waitFor("silence", 5_000) { !sounds() && AlarmService.state.value == null }
            assertTrue(store.state.value.alarms.single().snoozedUntil != null)
            waitFor("the question to go", 5_000) { button(R.string.alarm_snooze) == null }
        }
        ringIn(1_000, 0)
        awaitSound(Sound.PHONE)
        // It rings already when the app is opened
        ActivityScenario.launch(MainActivity::class.java).use {
            waitFor("the question") { button(R.string.notification_action_stop) != null }
            button(R.string.notification_action_stop)!!.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            waitFor("silence", 5_000) { !sounds() && AlarmService.state.value == null }
        }
        PreferencesHelper.setShowsIntro(context, false)
    }

    @Test
    fun itCanBeStoppedBeforeTheLogin() {
        shell("pm grant ${context.packageName} android.permission.POST_NOTIFICATIONS")
        val own = OwnLibrary(context)
        own.begin()
        try {
            own.restart()
            own.add("Another")
            own.setPassword("correct horse")
            own.setEncrypted("correct horse", true)
            own.logIn("correct horse")
            ringIn(3_000, 0)
            LibraryLock.lock(context)
            own.close()
            awaitSound(Sound.PHONE)
            ActivityScenario.launch(MainActivity::class.java).use {
                waitFor("the question") { button(R.string.notification_action_stop) != null }
                assertTrue(RadioDatabase.isLocked(context))
                button(R.string.notification_action_stop)!!.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                waitFor("silence", 5_000) { !sounds() && AlarmService.state.value == null }
                assertTrue("still locked", RadioDatabase.isLocked(context))
            }
        } finally {
            AlarmStore.get(context).update { AlarmState() }
            own.end()
        }
    }

    @Test
    fun aSecondAlarmJoinsAndTheStationGoesOn() {
        val server = tone()
        val first = ringIn(4_000, station(server.url))
        val other = tone()
        val second = ringIn(9_000, station(other.url))
        awaitSound(Sound.STATION)
        waitFor("both") { AlarmService.state.value!!.ids == setOf(first, second) }
        Thread.sleep(2_000)
        assertEquals(1, server.visits.get())
        assertEquals("the other one is not needed", 0, other.visits.get())
        runBlocking { alarms.stop() }
        waitFor("silence", 4_000) { !sounds() && AlarmService.state.value == null }
    }

    /** Android 9 to 11 say no in this way if the user has restricted the app in the background. */
    @Test
    fun aRefusalWithoutAWordIsNotTakenForAStart() {
        val refuses = object : android.content.ContextWrapper(context) {
            override fun startForegroundService(service: android.content.Intent?): ComponentName? = null
        }
        assertFalse(AlarmService.start(refuses))
    }

    /** It answers, sends sound for a while and then nothing more. */
    @Test
    fun aStationThatGoesSilentIsHungUpOn() {
        val sends = AtomicBoolean(true)
        val open = java.util.concurrent.atomic.AtomicInteger()
        val server = LocalServer {
            open.incrementAndGet()
            try {
                val out = it.getOutputStream()
                out.write("HTTP/1.1 200 OK\r\nContent-Type: audio/wav\r\nConnection: close\r\n\r\n".toByteArray())
                out.write(WAV_HEAD)
                while (sends.get()) {
                    out.write(QUARTER)
                    Thread.sleep(240)
                }
                // Until the app hangs up
                it.getInputStream().read()
            } finally {
                open.decrementAndGet()
            }
        }.also { servers += it }
        ringIn(5_000, station(server.url))
        awaitSound(Sound.STATION)
        sends.set(false)
        waitFor("the next attempt", 90_000) { server.visits.get() == 2 }
        waitFor("the end of the first", 3_000) { open.get() == 1 }
        runBlocking { alarms.stop() }
        waitFor("the end of the other", 5_000) { open.get() == 0 }
    }

    /** Its server is gone, and the playlist names another one since. */
    @Test
    fun aPlaylistIsReadAgainWhenItsStationDoesNotAnswer() {
        val isOn = AtomicBoolean(true)
        val first = tone { isOn.get() }
        val list = java.util.concurrent.atomic.AtomicReference("${first.url}/live")
        val playlist = LocalServer({ "#EXTM3U\n#EXTINF:-1,Radio\n${list.get()}\n".toByteArray() }) { }.also { servers += it }
        val id = runBlocking { stations.insertStation(RadioStation(name = name, streamUrl = "${playlist.url}/radio.m3u")) }.also { stationIds += it }
        ringIn(5_000, id)
        awaitSound(Sound.STATION)
        list.set("${tone().url}/live")
        isOn.set(false)
        first.close()
        awaitSound(Sound.PHONE)
        awaitSound(Sound.STATION, 60_000)
    }

    /** Do Not Disturb can keep alarms silent. The volume is then 0 for the app, but not for the user. */
    @Test
    fun theVolumeOfTheUserStaysAfterDoNotDisturb() {
        shell("cmd notification allow_dnd ${context.packageName}")
        waitFor("the access", 5_000) { notifications.isNotificationPolicyAccessGranted }
        val volume = audio.getStreamVolume(AudioManager.STREAM_ALARM)
        val policy = notifications.notificationPolicy
        try {
            audio.setStreamVolume(AudioManager.STREAM_ALARM, 6, 0)
            notifications.notificationPolicy = NotificationManager.Policy(NotificationManager.Policy.PRIORITY_CATEGORY_CALLS, 0, 0)
            notifications.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
            waitFor("no alarms", 5_000) { audio.getStreamVolume(AudioManager.STREAM_ALARM) == 0 }
            ringIn(3_000, 0)
            awaitSound(Sound.PHONE)
            Thread.sleep(1_000)
            notifications.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
            waitFor("the alarms", 5_000) { audio.getStreamVolume(AudioManager.STREAM_ALARM) == 6 }
            runBlocking { alarms.stop() }
            waitFor("silence", 5_000) { !AlarmService.isRunning && !sounds() }
            Thread.sleep(1_000)
            assertEquals(6, audio.getStreamVolume(AudioManager.STREAM_ALARM))
        } finally {
            notifications.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
            notifications.notificationPolicy = policy
            audio.setStreamVolume(AudioManager.STREAM_ALARM, volume, 0)
        }
    }

    /** The app has died while it rang. */
    @Test
    fun aRaisedVolumeIsPutBackWhenNothingRings() {
        val volume = audio.getStreamVolume(AudioManager.STREAM_ALARM)
        try {
            audio.setStreamVolume(AudioManager.STREAM_ALARM, 3, 0)
            store.raisedVolume = 3
            AlarmScheduler.update(context)
            // This phone has no 0 for alarms.
            assertEquals(audio.getStreamMinVolume(AudioManager.STREAM_ALARM), audio.getStreamVolume(AudioManager.STREAM_ALARM))
            // The user has chosen another one meanwhile.
            audio.setStreamVolume(AudioManager.STREAM_ALARM, 5, 0)
            store.raisedVolume = 3
            AlarmScheduler.update(context)
            assertEquals(5, audio.getStreamVolume(AudioManager.STREAM_ALARM))
            assertEquals(0, store.raisedVolume)
        } finally {
            audio.setStreamVolume(AudioManager.STREAM_ALARM, volume, 0)
        }
    }

    /** Android gives the sound to nobody during a call, and back to the radio after it. */
    @Test
    fun theRadioDoesNotStartOverAnAlarmWhenACallEnds() {
        assumeTrue(context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY))
        val radio = LocalServer.radio().also { servers += it }
        val station = RadioStation(id = 4711, name = "Radio", streamUrl = "${radio.url}/live.wav")
        val before = PreferencesHelper.getCurrentStation(context)
        val playback = RadioStates.get(context).playback
        fun plays() = playback.value.phase.active
        // It only follows the radio while somebody looks.
        val looks = CoroutineScope(Dispatchers.Main).launch { playback.collect { } }
        PreferencesHelper.saveCurrentStation(context, station)
        try {
            instrumentation.runOnMainSync {
                androidx.core.content.ContextCompat.startForegroundService(context, com.opensource.i2pradio.PlayIntentFactory.play(context, station))
            }
            waitFor("the radio") { playback.value.phase == Phase.PLAYING }
            shell("am start -a android.intent.action.CALL -d tel:5551234")
            waitFor("the call", 15_000) { audio.mode == AudioManager.MODE_IN_CALL && !plays() }
            ringIn(5_000, 0)
            awaitSound(Sound.PHONE_QUIET)
            Thread.sleep(2_000)
            shell("input keyevent KEYCODE_ENDCALL")
            waitFor("the end of the call", 15_000) { audio.mode == AudioManager.MODE_NORMAL }
            awaitSound(Sound.PHONE)
            repeat(50) {
                assertFalse("the radio plays over the alarm", plays())
                Thread.sleep(100)
            }
            // Others have to stop for it now, and it does not go on after the alarm.
            runBlocking { alarms.stop() }
            Thread.sleep(3_000)
            assertFalse(plays())
        } finally {
            looks.cancel()
            // Without a call this key locks the phone.
            if (audio.mode == AudioManager.MODE_IN_CALL) shell("input keyevent KEYCODE_ENDCALL")
            instrumentation.runOnMainSync {
                context.startService(android.content.Intent(context, com.opensource.i2pradio.RadioService::class.java).setAction(com.opensource.i2pradio.RadioService.ACTION_STOP))
            }
            PreferencesHelper.saveCurrentStation(context, before)
        }
    }

    /** Or its buttons could only be reached by opening a group. */
    @Test
    fun itsNotificationIsNotPutTogetherWithOthers() {
        AlarmNotifications.showMissed(context, System.currentTimeMillis() - 3_600_000)
        AlarmNotifications.showSnoozed(context, System.currentTimeMillis() + 3_600_000)
        ringIn(3_000, 0)
        awaitSound(Sound.PHONE)
        AlarmNotifications.showSnoozed(context, System.currentTimeMillis() + 3_600_000)
        Thread.sleep(4_000)
        val shown = notifications.activeNotifications.single { it.id == AlarmNotifications.RINGING_ID }
        assertTrue(shown.groupKey, shown.groupKey.endsWith("ring") && notifications.activeNotifications.none { it.id != shown.id && it.groupKey == shown.groupKey })
    }

    @Test
    fun othersStopAndItDoesNotStopForThem() {
        ringIn(4_000, station(tone().url))
        val lost = AtomicBoolean()
        val music = AudioFocusRequestCompat.Builder(AudioManagerCompat.AUDIOFOCUS_GAIN)
            .setOnAudioFocusChangeListener({ if (it == AudioManager.AUDIOFOCUS_LOSS) lost.set(true) }, android.os.Handler(android.os.Looper.getMainLooper())).build()
        AudioManagerCompat.requestAudioFocus(audio, music)
        awaitSound(Sound.STATION)
        waitFor("the music to stop", 3_000) { lost.get() }
        AudioManagerCompat.requestAudioFocus(audio, music)
        Thread.sleep(3_000)
        assertEquals(Sound.STATION, AlarmService.state.value!!.sound)
        assertTrue(sounds())
        AudioManagerCompat.abandonAudioFocusRequest(audio, music)
    }

    /** The phone must not start the app for nothing. */
    @Test
    fun onlyAnAlarmListensForTheStartOfThePhone() = runBlocking {
        fun isOn() = context.packageManager.getComponentEnabledSetting(ComponentName(context, AlarmReceiver::class.java)) ==
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        AlarmScheduler.update(context)
        assertFalse(isOn())
        val saved = alarms.save(Alarm(minute = 5))
        assertTrue(isOn())
        alarms.setEnabled(saved.id, false)
        assertFalse(isOn())
    }

    /** It rang because the clock was ahead. Its station is not among the copies any more, and has to come back too. */
    @Test
    fun anOnlyRingComesBackWithItsStationWhenTheClockIsSetBack() {
        val id = station(tone().url)
        val at = System.currentTimeMillis() + 5 * 3_600_000
        val time = java.util.Calendar.getInstance().apply { timeInMillis = at; set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0) }
        val day = AlarmTiming.today(at, java.util.TimeZone.getDefault())
        val minute = time.get(java.util.Calendar.HOUR_OF_DAY) * 60 + time.get(java.util.Calendar.MINUTE)
        store.update { AlarmState(listOf(Alarm(1, minute, 0, day, id, isEnabled = false, doneDay = day, doneAt = time.timeInMillis)), lookedAt = at) }
        runBlocking { ScheduleRepository(context).sync() }
        waitFor("the look", 5_000) { store.state.value.alarms.single().isEnabled }
        waitFor("the station", 10_000) { AlarmStations.get(context).all().map { it.id } == listOf(id) && !ScheduleCopyMark.ofAlarms(context).isSet }
        assertEquals(time.timeInMillis, context.getSystemService(AlarmManager::class.java).nextAlarmClock.triggerTime)
    }

    /** The notification history would keep a name, also if the phone is locked later. */
    @Test
    fun ringsWithALockedLibraryAndNamesNothing() {
        val own = OwnLibrary(context)
        own.begin()
        val server = tone(song = { "Sella Marin - Warm Concrete" })
        try {
            own.restart()
            own.add("Another")
            own.setPassword("correct horse")
            own.setEncrypted("correct horse", true)
            own.logIn("correct horse")
            ringIn(15_000, station(server.url))
            assertTrue(alarms.needsLibraryNote())
            LibraryLock.lock(context)
            own.close()
            assertTrue(RadioDatabase.isLocked(context))
            awaitSound(Sound.STATION)
            assertEquals(1, server.visits.get())
            assertTrue("it was not opened", RadioDatabase.isLocked(context))
            repeat(10) {
                Thread.sleep(300)
                AlarmService.state.value!!.run { assertEquals(listOf(null, null, null, null, null, null), listOf(stationName, song, artist, genre, plateId, network)) }
                assertNull(shown(AlarmNotifications.RINGING_ID)?.extras?.getString(Notification.EXTRA_TEXT))
            }
            runBlocking { alarms.stop() }
            waitFor("silence", 4_000) { !AlarmService.isRunning && !sounds() }
        } finally {
            AlarmStore.get(context).update { AlarmState() }
            stationIds.clear()
            own.end()
        }
    }

    @Test
    fun hidesTheNameWhileThePhoneIsLocked() {
        val hides = PreferencesHelper.hidesNamesOnLockScreen(context)
        PreferencesHelper.setHidesNamesOnLockScreen(context, true)
        try {
            ringIn(15_000, station(tone(song = { "Sella Marin - Warm Concrete" }).url))
            awaitSound(Sound.STATION)
            waitFor("the song", 10_000) { AlarmService.state.value!!.song == "Warm Concrete" }
            // This one has no lock, but its screen can be off.
            shell("input keyevent KEYCODE_SLEEP")
            waitFor("the name to go", 5_000) { AlarmService.state.value!!.stationName == null }
            AlarmService.state.value!!.run { assertEquals(listOf(null, null, null, null, null), listOf(song, artist, genre, plateId, network)) }
            waitFor("the notification to follow", 3_000) { shown(AlarmNotifications.RINGING_ID)?.extras?.getString(Notification.EXTRA_TEXT) == null }
            shell("input keyevent KEYCODE_WAKEUP")
            shell("wm dismiss-keyguard")
            waitFor("the name to come back", 5_000) { AlarmService.state.value!!.stationName == name }
            assertEquals("Warm Concrete", AlarmService.state.value!!.song)
        } finally {
            shell("input keyevent KEYCODE_WAKEUP")
            shell("wm dismiss-keyguard")
            PreferencesHelper.setHidesNamesOnLockScreen(context, hides)
        }
    }

    private fun shell(command: String) = instrumentation.uiAutomation.executeShellCommand(command).let { android.os.ParcelFileDescriptor.AutoCloseInputStream(it) }.readBytes()

    @Test
    fun aPhoneWithoutAnAlarmSoundBeeps() {
        lateinit var sound: PhoneSound
        instrumentation.runOnMainSync { sound = PhoneSound(context, android.net.Uri.parse("content://nowhere/sound")).apply { volume = 0.1f } }
        try {
            waitFor("the beep", 5_000) { sounds() }
            instrumentation.runOnMainSync { assertTrue(sound.beeps && sound.isPlaying) }
        } finally {
            instrumentation.runOnMainSync { sound.stop() }
        }
        waitFor("silence", 3_000) { !sounds() }
    }

    private companion object {
        /** Bytes of sound between two titles: half a second */
        const val ICY_EVERY = 8000

        val WAV_HEAD: ByteArray = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).put("RIFF".toByteArray()).putInt(Int.MAX_VALUE).put("WAVEfmt ".toByteArray())
            .putInt(16).putShort(1).putShort(1).putInt(8000).putInt(16_000).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(Int.MAX_VALUE - 36).array()
        /** A quarter of a second of a tone */
        val QUARTER: ByteArray = ByteBuffer.allocate(4000).order(ByteOrder.LITTLE_ENDIAN)
            .apply { for (i in 0 until 2000) putShort((sin(2 * PI * 440 * i / 8000) * 8000).toInt().toShort()) }.array()
    }
}
