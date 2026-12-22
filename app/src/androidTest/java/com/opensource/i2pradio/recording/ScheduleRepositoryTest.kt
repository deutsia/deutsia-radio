package com.opensource.i2pradio.recording

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.data.RadioStationPasswordHelper
import com.opensource.i2pradio.data.ScheduledRecording
import kotlinx.coroutines.flow.first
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
        store = ScheduleStore(ScheduleStore.open(context, FILE))
        repository = ScheduleRepository(context, { database }, { store })
        stationId = database.radioDao()
            .insertStation(RadioStationPasswordHelper.withNewPassword(context, station, "geheim"))
    }

    @After
    fun tearDown() {
        database.close()
        context.deleteSharedPreferences(FILE)
    }

    private fun schedule() = ScheduledRecording(stationId = stationId, stationName = station.name, timing = timing)

    @Test
    fun anEnabledScheduleCanBeReadWithoutTheLibrary() = runBlocking {
        val id = repository.save(schedule())
        database.close()

        // As after a restart of the app
        val snapshot = ScheduleStore(ScheduleStore.open(context, FILE)).get(id)!!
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
        repository.save(schedule())
        val file = File(context.dataDir, "shared_prefs/$FILE.xml").readText()
        for (secret in listOf("geheim", "radio.example", "proxy.example", "Kanal", "snapshot")) {
            assertFalse(secret, file.contains(secret))
        }
    }

    @Test
    fun onlyEnabledSchedulesAreStored() = runBlocking {
        val first = repository.save(schedule())
        val second = repository.save(schedule())
        repository.setEnabled(first, false)
        assertEquals(listOf(second), store.all().map { it.scheduleId })
        repository.setEnabled(first, true)
        repository.delete(second)
        assertEquals(listOf(first), store.all().map { it.scheduleId })
        assertEquals(listOf(first), repository.observeAll().first().map { it.id })
    }

    @Test
    fun aChangedScheduleKeepsItsId() = runBlocking {
        val id = repository.save(schedule())
        val later = timing.copy(startMinute = 70)
        assertEquals(id, repository.save(schedule().copy(id = id, timing = later)))
        assertEquals(listOf(later), store.all().map { it.timing })
        assertEquals(later, repository.getById(id)!!.timing)
    }

    @Test
    fun syncFollowsTheStation() = runBlocking {
        val id = repository.save(schedule())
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

    private companion object {
        const val FILE = "scheduled_recordings_test"
    }
}
