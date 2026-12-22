package com.opensource.i2pradio.recording

import android.content.Context
import android.content.ContextWrapper
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.data.RadioStationPasswordHelper
import com.opensource.i2pradio.data.ScheduledRecording
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
        repository = ScheduleRepository(context, { database }, { onStore(); store })
        stationId = database.radioDao()
            .insertStation(RadioStationPasswordHelper.withNewPassword(context, station, "geheim"))
    }

    @After
    fun tearDown() {
        database.close()
        context.deleteSharedPreferences(FILE)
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

        isBroken = false
        assertTrue(repository.setEnabled(second.id, true))
        assertEquals(listOf(second.id), store.all().map { it.scheduleId })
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
    }
}
