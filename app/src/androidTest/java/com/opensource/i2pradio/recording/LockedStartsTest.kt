package com.opensource.i2pradio.recording

import android.provider.MediaStore
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.opensource.i2pradio.alarm.Alarm
import com.opensource.i2pradio.alarm.AlarmRepository
import com.opensource.i2pradio.alarm.AlarmService
import com.opensource.i2pradio.alarm.AlarmStations
import com.opensource.i2pradio.alarm.AlarmStore
import com.opensource.i2pradio.alarm.AlarmTags
import com.opensource.i2pradio.alarm.Sound
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.data.ScheduledRecording
import com.opensource.i2pradio.net.ForceFlags
import com.opensource.i2pradio.net.ProxySettings
import com.opensource.i2pradio.ui.FakeSocks
import com.opensource.i2pradio.ui.LocalServer
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.state.AppRule
import com.opensource.i2pradio.utils.HiddenSettings
import com.opensource.i2pradio.utils.LibraryLock
import com.opensource.i2pradio.utils.LibraryRows
import com.opensource.i2pradio.utils.OwnLibrary
import com.opensource.i2pradio.utils.withoutRoomForSettings
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

/** Recordings and alarms begin without the password. What lies beside an encrypted library for that is only what they need. */
@SdkSuppress(minSdkVersion = 29)
class LockedStartsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val own = OwnLibrary(context)
    private val rule = PreferencesHelper.getForceFlags(context)
    private val schedules = ScheduleRepository(context)
    private val alarms = AlarmRepository(context)
    private val store get() = AlarmStore.get(context).state.value
    private val log = ScheduleLog.get(context)
    private val servers = mutableListOf<AutoCloseable>()

    @Before
    fun setUp() {
        assertTrue("Something is left of another run", store.alarms.isEmpty())
        own.begin()
        own.restart()
        own.add(*NAMES)
        own.setPassword(PASSWORD)
    }

    @After
    fun tearDown() {
        LibraryLock.afterStep = {}
        PreferencesHelper.setForceFlags(context, ForceFlags())
        if (LibraryLock.isEncrypted(context) && RadioDatabase.isLocked(context)) own.logIn(PASSWORD)
        runBlocking {
            store.alarms.forEach { alarms.delete(it.id) }
            schedules.observeAll().first().forEach { assertTrue(schedules.delete(it.id)) }
        }
        waitFor("the end") { ScheduledRecordingService.running.value.isEmpty() && AlarmService.state.value == null }
        servers.forEach { it.close() }
        own.end()
        PreferencesHelper.setForceFlags(context, rule)
    }

    private fun waitFor(what: String, millis: Long = 45_000, isThere: () -> Boolean) {
        val end = System.nanoTime() + millis * 1_000_000
        while (!isThere()) {
            assertTrue("Waited too long for $what", System.nanoTime() < end)
            Thread.sleep(50)
        }
    }

    private fun idOf(name: String) = runBlocking { RadioDatabase.getDatabase(context).radioDao().getAllStationsSync().first { it.name == name }.id }

    private val minutes = System.currentTimeMillis() / 60_000

    /** One that runs once, from [from] to [to] minutes after now. */
    private fun schedule(from: Int, to: Int, name: String = NAMES[0]): Long = runBlocking {
        fun minute(offset: Int) = Math.floorMod(minutes + offset, 1440L).toInt()
        val timing = ScheduleTiming(0, Math.floorDiv(minutes + from, 1440L), minute(from), minute(to), "UTC")
        schedules.save(ScheduledRecording(stationId = idOf(name), stationName = name, timing = timing)).also { assertTrue(it.isSynced) }.id
    }

    private fun alarm(name: String, isEnabled: Boolean = true, inMinutes: Int = 300, isOnce: Boolean = false): Long = runBlocking {
        val at = java.util.Calendar.getInstance().apply { timeInMillis = System.currentTimeMillis() + inMinutes * 60_000L }
        alarms.save(Alarm(minute = at.get(java.util.Calendar.HOUR_OF_DAY) * 60 + at.get(java.util.Calendar.MINUTE), weekdays = if (isOnce) 0 else 127, stationId = idOf(name), isEnabled = isEnabled)).id
    }

    private fun encrypted() {
        own.setEncrypted(PASSWORD, true)
        own.restart()
        own.logIn(PASSWORD)
        sync()
    }

    private fun sync() = assertTrue(runBlocking { schedules.sync() })
    private fun copies() = ScheduleStore.get(context).all()
    private fun stations() = AlarmStations.get(context).all()

    @Test
    fun nothingBesideTheLibraryNamesAStation() {
        val proxy = ProxySettings("proxy.example", 1080, "SOCKS5", "user", "pass", "NONE", 20)
        assertTrue(PreferencesHelper.setCustomProxy(context, proxy))
        PreferencesHelper.setForceFlags(context, AppRule.PROXY.flags)
        schedule(60, 90)
        val on = alarm(NAMES[1])
        val off = alarm(NAMES[2], isEnabled = false)
        assertEquals("as before without encryption", NAMES[0], copies().single().stationName)
        assertEquals(idOf(NAMES[1]), stations().single().id)
        assertFalse(LentSettings.exists(context))
        val ids = NAMES.associateWith { idOf(it) }

        encrypted()
        copies().single().let {
            assertEquals("", it.stationName)
            assertEquals(0L, it.stationId)
            assertEquals(OwnLibrary.urlOf(NAMES[0]), it.station.url)
        }
        val station = stations().single()
        assertEquals("", station.name + station.plateId)
        assertEquals(OwnLibrary.urlOf(NAMES[1]), station.station.url)
        assertEquals("the alarm finds its station", station.id, store.alarms.single { it.id == on }.stationId)
        assertTrue("${store.alarms}", store.alarms.all { AlarmTags.isTag(it.stationId) })
        assertEquals("one that is off says nothing of the past", listOf(null, null, null), store.alarms.single { it.id == off }.run { listOf(doneDay, doneAt, skippedDay) })
        assertTrue(LentSettings.exists(context))
        val seen = runBlocking { alarms.observe().first() }
        assertEquals(mapOf(on to NAMES[1], off to NAMES[2]), seen.associate { it.alarm.id to it.station!!.name })
        assertEquals("screens have the real number", ids[NAMES[1]], seen.single { it.alarm.id == on }.alarm.stationId)

        val more = alarm(NAMES[0])
        assertTrue("never the number of the library", AlarmTags.isTag(store.alarms.single { it.id == more }.stationId))
        assertEquals(2, stations().size)

        own.setEncrypted(PASSWORD, false)
        own.restart()
        own.names()
        sync()
        assertEquals(setOf(ids[NAMES[1]], ids[NAMES[0]]), stations().map { it.id }.toSet())
        assertEquals(ids[NAMES[2]], store.alarms.single { it.id == off }.stationId)
        assertEquals(NAMES[0], copies().single().stationName)
        assertFalse(LentSettings.exists(context))
        assertEquals(emptyMap<Long, Long>(), AlarmTags.all(RadioDatabase.getDatabase(context)))
    }

    /** An alarm can ring at any moment, and has to find its station then. */
    @Test
    fun theNumbersOfTheAlarmsChangeWithoutAGap() {
        alarm(NAMES[0])
        alarm(NAMES[1])
        fun findsAll(step: String) = assertTrue(step, store.alarms.all { alarm -> stations().any { it.id == alarm.stationId } })
        for (encrypt in listOf(true, false)) {
            for (step in listOf("alarms copied twice", "alarms renumbered")) {
                // In the state from before the change, with the library already changed
                LibraryLock.afterStep = { if (it == "alarms copied twice" || it == step) throw IllegalStateException("The app has ended") }
                if (step == "alarms copied twice") {
                    own.setEncrypted(PASSWORD, encrypt)
                    own.restart()
                    if (encrypt) own.logIn(PASSWORD) else own.names()
                }
                LibraryLock.afterStep = { if (it == step) throw IllegalStateException("The app has ended") }
                runCatching { runBlocking { schedules.sync() } }
                findsAll("$step, $encrypt")
            }
            LibraryLock.afterStep = {}
            sync()
            findsAll("in the end, $encrypt")
            assertEquals("$encrypt", encrypt, store.alarms.all { AlarmTags.isTag(it.stationId) })
            assertEquals("nothing is there twice", 2, stations().size)
        }
    }

    /** What a new process finds. Settings can also change in memory only. Not in the middle of a write. */
    private fun numbersOnTheDisk() = synchronized(AlarmStore.get(context)) { alarmFile.readText() }.let { Regex("""stationId(?:&quot;|"):(\d+)""").findAll(it).map { number -> number.groupValues[1].toLong() }.toSet() }.also { assertFalse(it.isEmpty()) }
    private val alarmFile = java.io.File(context.createDeviceProtectedStorageContext().dataDir, "shared_prefs/alarms.xml")

    /** Then the old numbers are still in the file, and have to lead to the stations after the next start. */
    @Test
    fun alarmsThatCouldNotBeSavedStillFindTheirStations() {
        alarm(NAMES[0])
        alarm(NAMES[1])
        for (encrypt in listOf(true, false)) {
            synchronized(AlarmStore.get(context)) { assertTrue(alarmFile.parentFile!!.setWritable(false)) }
            try {
                own.setEncrypted(PASSWORD, encrypt)
                own.restart()
                if (encrypt) own.logIn(PASSWORD) else own.names()
                repeat(2) { runCatching { runBlocking { schedules.sync() } } }
                assertEquals("$encrypt: not saved", !encrypt, numbersOnTheDisk().all(AlarmTags::isTag))
                assertTrue("$encrypt", stations().map { it.id }.containsAll(numbersOnTheDisk()))
                if (!encrypt) assertEquals("what a tag means", numbersOnTheDisk(), AlarmTags.all(RadioDatabase.getDatabase(context)).values.toSet())
            } finally {
                assertTrue(alarmFile.parentFile!!.setWritable(true))
            }
            sync()
            assertEquals("$encrypt", encrypt, numbersOnTheDisk().all(AlarmTags::isTag))
            assertEquals("nothing is there twice", numbersOnTheDisk(), stations().map { it.id }.toSet())
        }
        assertEquals(emptyMap<Long, Long>(), AlarmTags.all(RadioDatabase.getDatabase(context)))
    }

    /** The file system notes a change of these files, and that must not be the time at which a station was edited. */
    @Test
    fun theMarksOnlyTellWhenTheAppWasLeft() {
        schedule(60, 90)
        alarm(NAMES[1])
        encrypted()
        val marks = listOf("scheduled_recordings_current", "alarm_stations_current").map { java.io.File(context.noBackupFilesDir, it) }
        fun numbers() = marks.map { android.system.Os.stat(it.path).st_ino }
        val before = numbers()
        station(NAMES[0], "http://edited.example/live")
        sync()
        assertEquals("made anew", before, numbers())
        Thread.sleep(2_100)
        val left = System.currentTimeMillis() / 1000
        LibraryLock.lock(context)
        for (mark in marks) {
            assertTrue(mark.name, android.system.Os.stat(mark.path).st_ctime >= left)
            assertEquals(mark.name, 1_577_836_800_000L, mark.lastModified())
        }
    }

    private fun shownRun(id: Long) = runBlocking { schedules.observeItems().first() }.single { it.schedule.id == id }.lastRun
    private fun rows() = LibraryRows.all(RadioDatabase.getDatabase(context).openHelper.writableDatabase, "schedule_run/")

    @Test
    fun resultsMoveInAndOutAndNoneIsLost() {
        val id = schedule(-60, -30)
        val window = copies().single().timing.nextWindow(0)!!
        val run = ScheduleRun(window, RunState.PARTLY, RunReason.BLOCKED, 900, listOf("Music/Eins_1.mp3"))
        log.update { mapOf(id to ScheduleHistory(null, 0, run)) }
        assertEquals("without encryption the file is named", run, shownRun(id))
        val hidden = run.copy(files = emptyList())
        LibraryLock.afterStep = { if (it == "results in the library") throw IllegalStateException("The app has ended") }
        encryptedWithoutSync()
        runCatching { runBlocking { schedules.sync() } }
        assertEquals(1, rows().size)
        assertEquals("not gone before it is in the library", hidden, log.all()[id]?.run)
        assertEquals(hidden, shownRun(id))
        LibraryLock.afterStep = {}
        sync()
        assertNull(log.all()[id])
        assertEquals("a one-time recording that is over leaves nothing", emptyList<Any>(), copies())
        assertEquals(hidden, shownRun(id))
        own.changePassword(PASSWORD, PASSWORD)
        own.restart()
        own.logIn(PASSWORD)
        assertEquals(hidden, shownRun(id))

        own.setEncrypted(PASSWORD, false)
        own.restart()
        own.names()
        sync()
        assertEquals(0, rows().size)
        assertEquals(hidden, shownRun(id))
    }

    /** Until it is in the file, the row in the library is the only one. */
    @Test
    fun aResultThatCouldNotBeSavedStaysInTheLibrary() {
        val id = schedule(-60, -30)
        val run = ScheduleRun(copies().single().timing.nextWindow(0)!!, RunState.PARTLY, RunReason.BLOCKED, 900)
        log.update { mapOf(id to ScheduleHistory(null, 0, run)) }
        encrypted()
        assertEquals(1, rows().size)
        own.setEncrypted(PASSWORD, false)
        own.restart()
        own.names()
        withoutRoomForSettings(context) { runCatching { runBlocking { schedules.sync() } } }
        assertEquals(1, rows().size)
        sync()
        assertEquals(0, rows().size)
        assertEquals(run, shownRun(id))
    }

    private fun encryptedWithoutSync() {
        own.setEncrypted(PASSWORD, true)
        own.restart()
        own.logIn(PASSWORD)
    }

    /** The first start after the update, before anybody has logged in. */
    @Test
    fun whatAnOldVersionHasWrittenLosesItsNamesWithoutALogin() {
        val id = schedule(60, 90)
        alarm(NAMES[1])
        val old = copies()
        val oldStations = stations()
        val oldAlarms = store
        encrypted()
        LibraryLock.lock(context)
        own.restart()
        assertTrue(ScheduleStore.get(context).replaceAll(old))
        AlarmStore.get(context).update { oldAlarms }
        assertTrue(AlarmStations.get(context).replaceAll(oldStations))
        ScheduleLog(context, "scheduled_recordings_log") { true }.update { mapOf(id to ScheduleHistory(null, 0, ScheduleRun(RecordingWindow(0, 1), RunState.SAVED, files = listOf("Eins.mp3")))) }
        ScheduleLog::class.java.getDeclaredField("known").apply { isAccessible = true }.set(log, null)
        val file = ScheduleLog::class.java.getDeclaredField("file").apply { isAccessible = true }.get(log)
        DeviceKeyFile::class.java.getDeclaredField("prefs").apply { isAccessible = true }.set(file, null)
        runBlocking { ScheduleRepository.quietDown(context) }
        assertEquals(old.map { it.nameless() }, copies())
        assertEquals(oldStations.map { it.nameless() }, stations())
        assertEquals(emptyList<String>(), ScheduleLog(context, "scheduled_recordings_log") { true }.all()[id]!!.run!!.files)
        assertTrue(RadioDatabase.isLocked(context))
    }

    @Test
    fun theProxyOfTheAppIsLentOnlyWhileSomethingNeedsIt() {
        fun use(proxy: ProxySettings) = assertTrue(PreferencesHelper.setCustomProxy(context, proxy))
        use(PROXY)
        val id = schedule(60, 90)
        encrypted()
        sync()
        fun lent(): String {
            LibraryLock.lock(context)
            own.restart()
            assertEquals("", PreferencesHelper.getCustomProxyHost(context))
            HiddenSettings.hold(this)
            LentSettings.lend(context)
            return PreferencesHelper.getCustomProxyHost(context).also {
                HiddenSettings.release(this)
                assertEquals("", PreferencesHelper.getCustomProxyHost(context))
                own.logIn(PASSWORD)
            }
        }
        assertEquals("no rule needs the proxy", "", lent())
        PreferencesHelper.setForceFlags(context, AppRule.PROXY.flags)
        sync()
        assertEquals(PROXY.host, lent())
        LibraryLock.lock(context)
        HiddenSettings.hold(this)
        own.restart()
        HiddenSettings.hold(this)
        LentSettings.lend(context)
        assertEquals("with its login", PROXY, PreferencesHelper.getCustomProxy(context))
        HiddenSettings.release(this)
        own.logIn(PASSWORD)

        use(PROXY.copy(host = "new.example"))
        assertEquals("new.example", lent())
        assertTrue(runBlocking { schedules.setEnabled(id, false) })
        assertFalse(LentSettings.exists(context))
        assertTrue(runBlocking { schedules.setEnabled(id, true) })
        assertTrue(LentSettings.exists(context))
        assertTrue(runBlocking { schedules.delete(id) })
        assertFalse(LentSettings.exists(context))
    }

    /** Silence counts as a station that is not heard. */
    private fun tone() = LocalServer {
        val out = it.getOutputStream()
        out.write("HTTP/1.1 200 OK\r\nContent-Type: audio/wav\r\nConnection: close\r\n\r\n".toByteArray())
        out.write(
            ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).put("RIFF".toByteArray()).putInt(Int.MAX_VALUE).put("WAVEfmt ".toByteArray())
                .putInt(16).putShort(1).putShort(1).putInt(8000).putInt(16_000).putShort(2).putShort(16)
                .put("data".toByteArray()).putInt(Int.MAX_VALUE - 36).array()
        )
        val quarter = ByteBuffer.allocate(4000).order(ByteOrder.LITTLE_ENDIAN).apply { for (i in 0 until 2000) putShort((sin(2 * PI * 440 * i / 8000) * 8000).toInt().toShort()) }.array()
        repeat(8) { _ -> out.write(quarter) }
        while (true) {
            out.write(quarter)
            Thread.sleep(250)
        }
    }.also { servers += it }

    private fun station(name: String, url: String) = runBlocking {
        RadioDatabase.getDatabase(context).radioDao().run { updateStation(getAllStationsSync().first { it.name == name }.copy(streamUrl = url)) }
    }

    private fun recordings() = context.contentResolver.query(
        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME), null, null, null
    )!!.use { cursor -> buildMap { while (cursor.moveToNext()) put(cursor.getLong(0), cursor.getString(1)) } }

    @Test
    fun aRecordingBeginsWhileItIsLockedThroughTheProxyOfTheApp() {
        val server = LocalServer.radio().also { servers += it }
        val socks = FakeSocks(0, server.url.substringAfterLast(':').toInt()).also { servers += it }
        station(NAMES[0], "http://radio.example/live")
        assertTrue(PreferencesHelper.setCustomProxy(context, ProxySettings("127.0.0.1", socks.port, "SOCKS5", "", "", "NONE", 20)))
        PreferencesHelper.setForceFlags(context, AppRule.PROXY.flags)
        own.setEncrypted(PASSWORD, true)
        own.restart()
        own.logIn(PASSWORD)
        val before = recordings()
        // Is due from the beginning of this minute, but nothing may start it before it is locked
        val id = schedule(1, 4)
        sync()
        LibraryLock.lock(context)
        own.restart()
        HiddenSettings.forget()
        waitFor("the recording", 90_000) { ScheduledRecordingService.running.value[id]?.phase == RunPhase.RECORDING }
        assertTrue(RadioDatabase.isLocked(context))
        assertEquals(setOf("radio.example"), socks.asked.toSet())
        assertEquals("Nothing came past the proxy", socks.asked.size, server.visits.get())
        val manager = context.getSystemService(android.app.NotificationManager::class.java)
        assertFalse(manager.activeNotifications.any { NAMES[0] in it.notification.extras.toString() })
        ScheduledRecordingService.stop(context, id)
        waitFor("its end") { ScheduledRecordingService.running.value.isEmpty() && !ScheduleStore.get(context).all().any { it.scheduleId == id } }
        assertEquals("Nothing outside of the app", before, recordings())
        assertEquals(emptyList<String>(), log.all()[id]!!.run!!.files)
        waitFor("the proxy to be forgotten") { PreferencesHelper.getCustomProxyHost(context) == "" }
        own.logIn(PASSWORD)
        assertNotNull(shownRun(id))
        val sealed = SealedRecordings.list(context).recordings.single()
        assertEquals("the library knows its name", NAMES[0], sealed.title)
        assertTrue("${sealed.bytes}", sealed.bytes > 1_000)
    }

    @Test
    fun anAlarmRingsWithItsStationWhileItIsLocked() {
        val server = tone()
        station(NAMES[1], "${server.url}/live")
        encrypted()
        alarm(NAMES[1], inMinutes = 1)
        LibraryLock.lock(context)
        own.restart()
        HiddenSettings.forget()
        waitFor("the station", 90_000) { AlarmService.state.value?.run { isRinging && sound == Sound.STATION } == true }
        assertTrue(RadioDatabase.isLocked(context))
        assertNull(AlarmService.state.value!!.stationName)
        assertNull(AlarmService.state.value!!.plateId)
        runBlocking { alarms.stop() }
        waitFor("the silence") { AlarmService.state.value == null }
        Thread.sleep(2_000)
        assertNull("not twice", AlarmService.state.value)
    }

    private fun lockAway() {
        LibraryLock.lock(context)
        own.restart()
        HiddenSettings.forget()
    }

    /** Nobody may have to log in before it is gone. */
    @Test
    fun anAlarmThatHasRungOnceLeavesNoStation() {
        val server = tone()
        val socks = FakeSocks(0, server.url.substringAfterLast(':').toInt()).also { servers += it }
        station(NAMES[1], "http://radio.example/live")
        assertTrue(PreferencesHelper.setCustomProxy(context, ProxySettings("127.0.0.1", socks.port, "SOCKS5", "", "", "NONE", 20)))
        PreferencesHelper.setForceFlags(context, AppRule.PROXY.flags)
        encrypted()
        alarm(NAMES[1], inMinutes = 1, isOnce = true)
        assertTrue(LentSettings.exists(context))
        lockAway()
        waitFor("the station", 90_000) { AlarmService.state.value?.run { isRinging && sound == Sound.STATION } == true }
        assertEquals("not while it rings", 1, stations().size)
        runBlocking { alarms.snooze(30) }
        waitFor("the silence") { AlarmService.state.value == null }
        assertEquals("it rings again", 1, stations().size)
        assertTrue(LentSettings.exists(context))
        com.opensource.i2pradio.alarm.AlarmScheduler.change(context) { state, _, _ -> state.copy(alarms = state.alarms.map { it.copy(snoozedUntil = System.currentTimeMillis() + 1_000) }) }
        waitFor("the station again", 90_000) { AlarmService.state.value?.run { isRinging && sound == Sound.STATION } == true }
        runBlocking { alarms.stop() }
        waitFor("the silence") { AlarmService.state.value == null }
        assertTrue(RadioDatabase.isLocked(context))
        assertEquals(emptyList<Any>(), stations())
        assertFalse(context.getSharedPreferences("alarm_stations", 0).all.isNotEmpty())
        assertFalse(LentSettings.exists(context))
    }

    @Test
    fun anAlarmThatWasMissedLeavesNoStation() {
        encrypted()
        alarm(NAMES[0])
        val id = alarm(NAMES[1], isOnce = true)
        lockAway()
        assertEquals(2, stations().size)
        // As if the phone had been off for two days
        AlarmStore.get(context).update { state -> state.copy(alarms = state.alarms.map { if (it.id == id) it.copy(epochDay = it.epochDay - 2) else it }) }
        com.opensource.i2pradio.alarm.AlarmScheduler.update(context)
        assertFalse(store.alarms.single { it.id == id }.isEnabled)
        assertEquals("the other one stays", store.alarms.filter { it.isEnabled }.map { it.stationId }, stations().map { it.id })
    }

    @Test
    fun theProxyIsLentOnlyToStationsThatUseIt() {
        assertTrue(PreferencesHelper.setCustomProxy(context, PROXY))
        PreferencesHelper.setForceFlags(context, ForceFlags(customProxyExceptTorI2P = true))
        station(NAMES[0], "http://abcdefghijklmnopqrstuvwxyz234567abcdefghijklmnopqrstuvwx.onion/live")
        station(NAMES[1], "http://radio.example/live")
        runBlocking {
            RadioDatabase.getDatabase(context).radioDao().run { updateStation(getAllStationsSync().first { it.name == NAMES[0] }.copy(useProxy = true, proxyType = "TOR", proxyHost = "127.0.0.1", proxyPort = 9050)) }
        }
        schedule(60, 90)
        alarm(NAMES[0])
        encrypted()
        assertEquals(1 to 1, copies().size to stations().size)
        assertFalse("they go through Tor", LentSettings.exists(context))
        val other = schedule(120, 150, NAMES[1])
        assertTrue(LentSettings.exists(context))
        assertTrue(runBlocking { schedules.delete(other) })
        assertFalse(LentSettings.exists(context))
    }

    /** Without a login after it, as when the app dies at once. */
    @Test
    fun theEncryptionItselfTakesNamesAndNumbersAway() {
        schedule(60, 90)
        val on = alarm(NAMES[1])
        alarm(NAMES[2], isEnabled = false)
        own.setEncrypted(PASSWORD, true)
        own.restart()
        assertTrue(RadioDatabase.isLocked(context))
        assertTrue("${store.alarms}", store.alarms.all { AlarmTags.isTag(it.stationId) })
        assertEquals("the alarm finds its station", store.alarms.single { it.id == on }.stationId, stations().single().id)
        assertEquals("", stations().single().run { name + plateId })
        assertEquals("" to 0L, copies().single().run { stationName to stationId })
        own.logIn(PASSWORD)
        sync()
        assertEquals(NAMES[1], runBlocking { alarms.observe().first() }.single { it.alarm.id == on }.station!!.name)
    }

    /** Without a login after it: somebody plans the night, turns the encryption on and puts the phone away. */
    @Test
    fun whatIsPlannedHasItsProxyAsSoonAsTheLibraryIsEncrypted() {
        assertTrue(PreferencesHelper.setCustomProxy(context, PROXY))
        PreferencesHelper.setForceFlags(context, AppRule.PROXY.flags)
        schedule(60, 90)
        for (moment in own.moments { own.setEncrypted(PASSWORD, true) }.dropWhile { it.name != "settled" }) {
            moment.comeBack()
            HiddenSettings.hold(this)
            LentSettings.lend(context)
            assertEquals(moment.name, PROXY, PreferencesHelper.getCustomProxy(context))
            HiddenSettings.release(this)
        }
        assertEquals("", PreferencesHelper.getCustomProxyHost(context))
    }

    /** The app was just left when the alarm was saved. */
    @Test
    fun anAlarmNeverHasTheNumberOfItsStation() {
        val first = alarm(NAMES[0])
        encrypted()
        val ids = NAMES.associateWith { idOf(it) }
        val tag = store.alarms.single().stationId
        LibraryLock.lock(context)
        val new = runBlocking { alarms.save(Alarm(minute = 5, weekdays = 127, stationId = ids.getValue(NAMES[1]))) }
        val same = runBlocking { alarms.save(Alarm(id = first, minute = 6, weekdays = 127, stationId = ids.getValue(NAMES[0]))) }
        assertFalse(new.hasStation)
        assertFalse(same.hasStation)
        assertTrue("${store.alarms}", store.alarms.all { AlarmTags.isTag(it.stationId) })
        assertEquals("it has one already", tag, store.alarms.single { it.id == first }.stationId)
        own.logIn(PASSWORD)
        sync()
        assertTrue(store.alarms.all { AlarmTags.isTag(it.stationId) })
        assertEquals(mapOf(first to NAMES[0], new.id to NAMES[1]), runBlocking { alarms.observe().first() }.associate { it.alarm.id to it.station!!.name })
        assertEquals(store.alarms.map { it.stationId }.toSet(), stations().map { it.id }.toSet())
        assertEquals(store.alarms.map { it.stationId }.toSet(), AlarmTags.all(RadioDatabase.getDatabase(context)).values.toSet())
    }

    /** The journal of the library could not be written back in time. */
    @Test
    fun tagsStayIfNewOnesAreNotSure() {
        val first = alarm(NAMES[0])
        encrypted()
        val tag = store.alarms.single().stationId
        val library = RadioDatabase.getDatabase(context)
        // One that an earlier version has left
        AlarmStore.get(context).update { it.copy(alarms = it.alarms + Alarm(id = 9, minute = 5, weekdays = 127, stationId = idOf(NAMES[1]))) }
        var asked = 0
        val state = { AlarmStore.get(context).state.value.alarms.map { it.stationId }.toSet() }
        val copies = AlarmCopies(state, ScheduleCopyMark.ofAlarms(context), state, { change ->
            AlarmStore.get(context).run { update { all -> all.copy(alarms = all.alarms.map { it.copy(stationId = change(it.stationId)) }) }; isSaved }
        }, { true }, { AlarmStations.get(context) })
        val unsure = ScheduleRepository(context, { library }, { ScheduleStore.get(context) }, { asked++ > 0 }, alarms = copies, isEncrypted = { true })
        runBlocking { unsure.syncAlarms() }
        assertEquals("not back to its number", tag, store.alarms.single { it.id == first }.stationId)
        assertEquals("every alarm still finds its station", state(), stations().map { it.id }.toSet())
        sync()
        assertTrue(store.alarms.all { AlarmTags.isTag(it.stationId) })
        assertEquals(state(), stations().map { it.id }.toSet())
    }

    @Test
    fun aResultIsNoLongerShownWhenItIsInTheLibrary() {
        fun shown() = context.getSystemService(android.app.NotificationManager::class.java).activeNotifications.count { it.tag == "scheduled_recording_result" }
        val id = schedule(-60, -30)
        val run = ScheduleRun(copies().single().timing.nextWindow(0)!!, RunState.PARTLY, RunReason.BLOCKED, 900)
        ScheduleNotifications.showResult(context, id, NAMES[0], run, hidesName = true)
        waitFor("the result") { shown() == 1 }
        sync()
        Thread.sleep(500)
        assertEquals("nothing changes without encryption", 1, shown())
        log.update { mapOf(id to ScheduleHistory(null, 0, run)) }
        LibraryLock.afterStep = { if (it == "results in the library") throw IllegalStateException("The app has ended") }
        encryptedWithoutSync()
        runCatching { runBlocking { schedules.sync() } }
        LibraryLock.afterStep = {}
        assertEquals("not yet", 1, shown())
        sync()
        waitFor("it to go") { shown() == 0 }
        assertEquals(run, shownRun(id))
    }

    private companion object {
        const val PASSWORD = "nur ein Test"
        val NAMES = arrayOf("Eins", "Zwei", "Drei")
        val PROXY = ProxySettings("proxy.example", 1080, "SOCKS5", "user", "pass", "NONE", 20)
    }
}
