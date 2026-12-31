package com.opensource.i2pradio.recording

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.opensource.i2pradio.alarm.AlarmStations
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.data.RadioStationPasswordHelper
import com.opensource.i2pradio.data.ScheduledRecording
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class ScheduleRepositoryTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var database: RadioDatabase
    private lateinit var store: ScheduleStore
    private lateinit var repository: ScheduleRepository
    private var stationId = 0L
    private var onStore = {}
    private var library = { database }
    private var isOpen = true
    private val markFile by lazy { File(context.cacheDir, "schedule_mark_test") }
    private lateinit var mark: ScheduleCopyMark

    private val station = RadioStation(
        name = "Kanal Ä", streamUrl = "http://radio.example/live", useProxy = true, proxyType = "CUSTOM",
        proxyHost = "proxy.example", proxyPort = 1080, customProxyProtocol = "SOCKS5", proxyUsername = "user",
        proxyAuthType = "DIGEST", codecHint = "AAC"
    )
    private val timing = ScheduleTiming(weekdays = 1, startMinute = 60, endMinute = 90, timeZone = "Europe/Berlin")

    @Before
    fun setUp() = runBlocking {
        context.deleteSharedPreferences(FILE)
        database = Room.inMemoryDatabaseBuilder(context, RadioDatabase::class.java).build()
        store = ScheduleStore(context, FILE)
        markFile.delete()
        mark = ScheduleCopyMark(markFile)
        repository = ScheduleRepository(context, { library() }, { onStore(); store }, { isOpen }, mark)
        stationId = database.radioDao()
            .insertStation(RadioStationPasswordHelper.withNewPassword(context, station, "geheim"))
    }

    @After
    fun tearDown() {
        database.close()
        context.deleteSharedPreferences(FILE)
        markFile.delete()
        ScheduleRepository.isStoreCurrent.value = true
    }

    private fun schedule() = ScheduledRecording(stationId = stationId, stationName = station.name, timing = timing)

    private suspend fun saved(schedule: ScheduledRecording): Long =
        repository.save(schedule).also { assertTrue(it.isSynced) }.id

    /** The file as it is on the disk, with encrypted names and values. */
    private val rawFile get() = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    private fun damage(select: (String) -> Boolean) {
        val keys = rawFile.all.keys.filter(select)
        assertTrue(keys.isNotEmpty())
        rawFile.edit().apply { keys.forEach { putString(it, "00ff00ff") } }.commit()
    }

    @Test
    fun anEnabledScheduleCanBeReadWithoutTheLibrary() = runBlocking {
        val id = saved(schedule())
        database.close()

        // As after a restart of the app
        val snapshot = ScheduleStore(context, FILE).get(id)!!
        assertEquals(timing, snapshot.timing)
        assertEquals("Kanal Ä", snapshot.stationName)
        val source = snapshot.toSource()
        assertEquals(stationId, source.stationId)
        assertEquals("AAC", source.codecHint)
        assertEquals(ProxyType.CUSTOM, source.station.type)
        assertEquals("geheim", source.station.proxy.password)
        assertEquals("SOCKS5", source.station.proxy.protocol)
    }

    @Test
    fun whatIsSavedJustBeforeTheLockIsSavedOnce() = runBlocking {
        val open = library
        var asked = 0
        // It is closed between the row and the copy
        library = { if (++asked > 1) throw IllegalStateException("Locked") else open() }
        val saved = repository.save(schedule())
        assertFalse(saved.isSynced)
        assertFalse(ScheduleRepository.isStoreCurrent.value)
        library = open
        assertEquals(listOf(saved.id), repository.observeAll().first().map { it.id })
        assertTrue(repository.sync())
        assertEquals(saved.id, store.all().single().scheduleId)
    }

    @Test
    fun theFileShowsNothing() = runBlocking {
        saved(schedule())
        val file = File(context.dataDir, "shared_prefs/$FILE.xml").readText()
        for (secret in listOf("geheim", "radio.example", "proxy.example", "Kanal", "snapshot")) {
            assertFalse(secret, file.contains(secret))
        }
    }

    @Test
    fun onlyEnabledSchedulesAreStored() = runBlocking {
        val first = saved(schedule())
        val second = saved(schedule())
        assertTrue(repository.setEnabled(first, false))
        assertEquals(listOf(second), store.all().map { it.scheduleId })
        assertTrue(repository.setEnabled(first, true))
        assertTrue(repository.delete(second))
        assertEquals(listOf(first), store.all().map { it.scheduleId })
        assertEquals(listOf(first), repository.observeAll().first().map { it.id })
    }

    @Test
    fun aChangedScheduleKeepsItsId() = runBlocking {
        val id = saved(schedule())
        val later = timing.copy(startMinute = 70)
        assertEquals(id, saved(schedule().copy(id = id, timing = later)))
        assertEquals(listOf(later), store.all().map { it.timing })
        assertEquals(later, repository.getById(id)!!.timing)
    }

    @Test
    fun syncFollowsTheStation() = runBlocking {
        val id = saved(schedule())
        val stored = database.radioDao().getStationById(stationId)!!
        database.radioDao().updateStation(stored.copy(proxyType = "TOR"))
        assertTrue(repository.sync())
        assertEquals(ProxyType.TOR, store.get(id)!!.station.type)

        database.radioDao().deleteStation(stored)
        repository.sync()
        assertNull(store.get(id))
        // The plan itself is kept, in case the station comes back.
        assertNotNull(repository.getById(id))
        database.radioDao().insertStation(stored)
        repository.sync()
        assertNotNull(store.get(id))
    }

    @Test
    fun anInvalidTimeIsRefused() = runBlocking {
        try {
            repository.save(schedule().copy(timing = timing.copy(endMinute = timing.startMinute)))
            fail("It should have been refused")
        } catch (expected: IllegalArgumentException) {
        }
        assertTrue(repository.observeAll().first().isEmpty())
    }

    @Test
    fun aDamagedEntryIsRepairedByTheNextChange() = runBlocking {
        val first = saved(schedule())
        damage { !it.startsWith(KEYSET) }
        // As after a restart of the app
        store = ScheduleStore(context, FILE)
        assertTrue(store.all().isEmpty())
        assertNull(store.get(first))

        val second = saved(schedule())
        assertEquals(setOf(first, second), store.all().map { it.scheduleId }.toSet())
        assertEquals(2, ScheduleStore(context, FILE).all().size)
    }

    @Test
    fun aStrangeEntryDoesNotStopTheRepair() = runBlocking {
        val id = saved(schedule())
        rawFile.edit().putString("not a key", "not a value").commit()
        store = ScheduleStore(context, FILE)
        assertNotNull(store.get(id))
        assertTrue(repository.delete(id))
        assertTrue(ScheduleStore(context, FILE).all().isEmpty())
    }

    @Test
    fun damagedKeysAreReplaced() = runBlocking {
        val id = saved(schedule())
        damage { it.startsWith(KEYSET) }
        store = ScheduleStore(context, FILE)
        assertTrue(store.all().isEmpty())
        assertTrue(repository.sync())
        assertEquals("geheim", ScheduleStore(context, FILE).get(id)!!.station.proxy.password)
    }

    @Test
    fun aStoreThatCannotBeWrittenIsReported() = runBlocking {
        val id = saved(schedule())
        var isBroken = true
        store = ScheduleStore(object : ContextWrapper(context) {
            override fun getApplicationContext() = this
            override fun getSharedPreferences(name: String, mode: Int) =
                if (isBroken) throw IllegalStateException("broken") else super.getSharedPreferences(name, mode)
        }, FILE)
        assertTrue(store.all().isEmpty())
        val second = repository.save(schedule())
        assertFalse(second.isSynced)
        assertNotNull(repository.getById(second.id))
        assertFalse(repository.setEnabled(second.id, false))
        assertFalse(repository.delete(id))
        assertNull(repository.getById(id))
        // Also for the next start of the app
        assertTrue(ScheduleCopyMark(markFile).isSet)

        isBroken = false
        assertTrue(repository.setEnabled(second.id, true))
        assertFalse(ScheduleCopyMark(markFile).isSet)
        assertEquals(listOf(second.id), store.all().map { it.scheduleId })
    }

    /** Neither the recordings nor the alarms may be held up by a problem of the other. */
    @Test
    fun aProblemWithOneKindOfCopyIsNoneForTheOther() = runBlocking {
        var isBroken = true
        val broken = object : ContextWrapper(context) {
            override fun getApplicationContext() = this
            override fun getSharedPreferences(name: String, mode: Int) =
                if (isBroken) throw IllegalStateException("broken") else super.getSharedPreferences(name, mode)
        }
        val alarmMarkFile = File(context.cacheDir, "alarm_mark_test").apply { delete() }
        val alarmMark = ScheduleCopyMark(alarmMarkFile)
        var ofAlarms = AlarmStations(broken, ALARM_FILE)
        repository = ScheduleRepository(
            context, { library() }, { onStore(); store }, { isOpen }, mark, AlarmCopies({ setOf(stationId) }, alarmMark) { ofAlarms }
        )
        try {
            saved(schedule())
            assertFalse("recordings go on", mark.isSet)
            assertTrue(ScheduleRepository.isStoreCurrent.value)
            assertTrue("alarms do not", alarmMark.isSet)
            assertFalse(repository.syncAlarms())

            ofAlarms = AlarmStations(context, ALARM_FILE)
            val good = store
            store = ScheduleStore(broken, FILE)
            assertFalse(repository.sync())
            assertTrue(mark.isSet)
            assertFalse("now it is the other way round", alarmMark.isSet)
            assertEquals(stationId, ofAlarms.all().single().id)

            store = good
            assertTrue(repository.sync() && repository.syncAlarms())
            assertFalse(mark.isSet || alarmMark.isSet)
        } finally {
            isBroken = false
            context.deleteSharedPreferences(ALARM_FILE)
            alarmMarkFile.delete()
        }
    }

    /** Files whose disk can be full. Then only the copy in memory changes, as in Android. */
    private class FakeDisk {
        val saved = mutableMapOf<String, Map<String, Any?>>()
        var isFull = false

        /** What a new process sees. */
        fun context(base: Context): Context {
            val open = mutableMapOf<String, SharedPreferences>()
            return object : ContextWrapper(base) {
                override fun getApplicationContext() = this
                override fun getSharedPreferences(name: String, mode: Int) = open.getOrPut(name) { Prefs(name) }
                override fun deleteSharedPreferences(name: String): Boolean {
                    open -= name
                    saved -= name
                    return true
                }
            }
        }

        private inner class Prefs(private val name: String) : SharedPreferences {
            private val memory = saved[name].orEmpty().toMutableMap()

            override fun getAll() = memory.toMap()
            override fun getString(key: String, default: String?) = memory[key] as String? ?: default
            override fun contains(key: String) = key in memory
            override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
                private val changes = mutableListOf<() -> Unit>()
                private fun add(change: () -> Unit) = apply { changes += change }
                override fun putString(key: String, value: String?) = add { memory[key] = value }
                override fun remove(key: String) = add { memory -= key }
                override fun clear() = add { memory.clear() }
                override fun commit(): Boolean {
                    changes.forEach { it() }
                    if (!isFull) saved[name] = memory.toMap()
                    return !isFull
                }
                override fun apply() { commit() }
                override fun putStringSet(key: String, values: Set<String>?) = throw UnsupportedOperationException()
                override fun putInt(key: String, value: Int) = throw UnsupportedOperationException()
                override fun putLong(key: String, value: Long) = throw UnsupportedOperationException()
                override fun putFloat(key: String, value: Float) = throw UnsupportedOperationException()
                override fun putBoolean(key: String, value: Boolean) = throw UnsupportedOperationException()
            }
            override fun getStringSet(key: String, default: Set<String>?) = throw UnsupportedOperationException()
            override fun getInt(key: String, default: Int) = throw UnsupportedOperationException()
            override fun getLong(key: String, default: Long) = throw UnsupportedOperationException()
            override fun getFloat(key: String, default: Float) = throw UnsupportedOperationException()
            override fun getBoolean(key: String, default: Boolean) = throw UnsupportedOperationException()
            override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) = Unit
            override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) = Unit
        }
    }

    /** Otherwise the old address and proxy come back with the next start of the app. */
    @Test
    fun aFailedWriteIsRepeatedAlthoughMemoryHasIt() = runBlocking {
        val disk = FakeDisk()
        store = ScheduleStore(disk.context(context), FILE)
        val id = saved(schedule())
        disk.isFull = true
        val stored = database.radioDao().getStationById(stationId)!!
        database.radioDao().updateStation(stored.copy(proxyType = "TOR"))
        assertFalse(repository.sync())
        assertEquals(ProxyType.TOR, store.get(id)!!.station.type)
        assertFalse(repository.sync())
        assertTrue(ScheduleCopyMark(markFile).isSet)
        assertEquals(ProxyType.CUSTOM, ScheduleStore(disk.context(context), FILE).get(id)!!.station.type)

        disk.isFull = false
        assertTrue(repository.sync())
        assertFalse(ScheduleCopyMark(markFile).isSet)
        assertEquals(ProxyType.TOR, ScheduleStore(disk.context(context), FILE).get(id)!!.station.type)
    }

    /** As when the app is left right after an edit: the library closes before the store is written. */
    @Test
    fun aChangeThatDidNotReachTheStoreIsMarked() = runBlocking {
        val id = saved(schedule())
        assertFalse(mark.isSet)
        isOpen = false
        assertFalse(repository.setEnabled(id, false))
        assertNotNull(store.get(id))
        assertTrue(ScheduleCopyMark(markFile).isSet)
        assertFalse(ScheduleRepository.isStoreCurrent.value)

        isOpen = true
        assertTrue(repository.sync())
        assertNull(store.get(id))
        assertFalse(mark.isSet)
    }

    /** Recordings go on while an encrypted library is locked, and so does a screen that still listens. */
    @Test
    fun theListForScreensOutlivesTheLibrary() = runBlocking {
        val id = saved(schedule())
        val items = Channel<List<ScheduleItem>>(Channel.UNLIMITED)
        val screen = launch(Dispatchers.Default) { repository.observeItems().collect { items.send(it) } }
        suspend fun next(isWanted: (ScheduleItem) -> Boolean) = withTimeout(10_000) {
            var item: ScheduleItem
            do item = items.receive().single() while (!isWanted(item))
            item
        }
        assertEquals("Kanal Ä", next { true }.stationName)

        database.close()
        isOpen = false
        library = { throw IllegalStateException("locked") }
        RecordingScheduler.update(context)
        ScheduleRepository.isStoreCurrent.value = false
        val item = next { it.notArmed == NotArmed.NOT_SAVED }
        assertEquals("Kanal Ä" to id, item.stationName to item.schedule.id)
        assertTrue(screen.isActive)
        screen.cancel()
        // One that begins to listen now has nothing to show
        assertTrue(withTimeout(10_000) { repository.observeItems().toList() }.isEmpty())
    }

    @Test
    fun aCancelledCallerDoesNotLeaveTheStoreBehind() = runBlocking {
        val id = saved(schedule())
        lateinit var job: Job
        onStore = { job.cancel() }
        val changes = listOf<suspend () -> Unit>(
            { repository.setEnabled(id, false) },
            { repository.setEnabled(id, true) },
            { repository.delete(id) },
            { repository.save(schedule()) }
        )
        for ((change, stored) in changes.zip(listOf(0, 1, 0, 1))) {
            job = launch(start = CoroutineStart.LAZY) { change() }
            job.join()
            assertTrue(job.isCancelled)
            assertEquals(stored, ScheduleStore(context, FILE).all().size)
        }
    }

    private companion object {
        const val KEYSET = "__androidx_security_crypto_"
        const val FILE = "scheduled_recordings_test"
        const val ALARM_FILE = "alarm_stations_test"
    }
}
