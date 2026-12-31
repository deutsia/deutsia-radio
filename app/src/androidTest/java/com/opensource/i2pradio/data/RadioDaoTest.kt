package com.opensource.i2pradio.data

import android.database.sqlite.SQLiteException
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RadioDaoTest {

    private lateinit var database: RadioDatabase
    private lateinit var dao: RadioDao

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, RadioDatabase::class.java).build()
        dao = database.radioDao()
        runBlocking { dao.insertStations(stations("old", 3)) }
    }

    @After
    fun tearDown() = database.close()

    private fun stations(name: String, count: Int) =
        List(count) { RadioStation(name = "$name $it", streamUrl = "http://$name.example/$it") }

    private suspend fun names() = dao.getStationsByCustomOrderSync().map { it.name }

    private fun refuse(name: String) = database.openHelper.writableDatabase.execSQL(
        "CREATE TRIGGER refuse BEFORE INSERT ON radio_stations WHEN NEW.name = '$name' " +
            "BEGIN SELECT RAISE(ABORT, 'refused'); END"
    )

    @Test
    fun aFailingReplaceLeavesTheOldLibraryIntact() = runBlocking {
        val before = dao.getStationsByCustomOrderSync()
        refuse("new 7")
        try {
            dao.importStations(stations("new", 10), replaceExisting = true)
            fail("The import should have failed")
        } catch (expected: SQLiteException) {
        }
        assertEquals(before, dao.getStationsByCustomOrderSync())
    }

    @Test
    fun aCancelledReplaceLeavesOneOfTheTwoLibraries() = runBlocking {
        val old = names()
        val new = stations("new", 2000)
        val job = launch { dao.importStations(new, replaceExisting = true) }
        delay(30)
        job.cancelAndJoin()
        assertTrue(names().let { it == old || it == new.map { s -> s.name } })
    }

    @Test
    fun anEmptyListDoesNotReplaceTheLibrary() = runBlocking {
        try {
            dao.importStations(emptyList(), replaceExisting = true)
            fail("The import should have failed")
        } catch (expected: IllegalArgumentException) {
        }
        assertEquals(3, names().size)
    }

    @Test
    fun aReplaceKeepsOnlyTheFileInItsOrder() = runBlocking {
        val file = stations("new", 3).reversed()
        assertEquals(3, dao.importStations(file + file, replaceExisting = true))
        assertEquals(listOf("new 2", "new 1", "new 0"), names())
    }

    @Test
    fun aReplaceKeepsTheIdsOfKnownAddresses() = runBlocking {
        val before = dao.getAllStationsSync().associate { it.streamUrl to it.id }
        val known = stations("old", 1)
        dao.importStations(stations("new", 1) + known, replaceExisting = true)
        val after = dao.getAllStationsSync().associate { it.streamUrl to it.id }
        assertEquals(2, after.size)
        assertEquals(before.getValue(known.single().streamUrl), after[known.single().streamUrl])
        assertTrue(after.getValue(stations("new", 1).single().streamUrl) !in before.values)
    }

    @Test
    fun anImportAddsUnknownStationsAtTheEnd() = runBlocking {
        assertEquals(1, dao.importStations(stations("old", 3) + stations("new", 1), replaceExisting = false))
        assertEquals(listOf("old 0", "old 1", "old 2", "new 0"), names())
    }

    @Test
    fun aNewStationComesLastAfterReorderingAndDeleting() = runBlocking {
        val ids = dao.getStationsByCustomOrderSync().map { it.id }
        dao.setDisplayOrder(ids.reversed())
        dao.deleteStationById(ids[1])
        dao.insertStation(stations("new", 1).single())
        assertEquals(listOf("old 2", "old 0", "new 0"), names())
    }

    @Test
    fun aFailingReorderKeepsTheOldOrder() = runBlocking {
        val ids = dao.getStationsByCustomOrderSync().map { it.id }
        database.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER refuse BEFORE UPDATE ON radio_stations WHEN NEW.id = ${ids[0]} " +
                "BEGIN SELECT RAISE(ABORT, 'refused'); END"
        )
        try {
            dao.setDisplayOrder(ids.reversed())
            fail("The change should have failed")
        } catch (expected: SQLiteException) {
        }
        assertEquals(listOf("old 0", "old 1", "old 2"), names())
    }

    @Test
    fun aReplaceKeepsBothStationsOfOneAddressAndTheirIds() = runBlocking {
        val url = "http://twice.example/live"
        val direct = RadioStation(name = "X direct", streamUrl = url)
        val tor = RadioStation(name = "X over Tor", streamUrl = url, useProxy = true, proxyType = "TOR", proxyHost = "127.0.0.1", proxyPort = 9050)
        val named = direct.copy(name = "X again")
        val ids = listOf(direct, tor, named).associate { it.name to dao.insertStation(it) }
        for (file in listOf(listOf(direct, tor, named), listOf(named, tor, direct, tor), listOf(tor), listOf(direct.copy(name = "New name"), tor))) {
            dao.importStations(file, replaceExisting = true)
            val now = dao.getAllStationsSync().associate { it.name to it.id }
            assertEquals(file.map { it.name }.toSet(), now.keys)
            for ((name, id) in now) if (name in ids) assertEquals("$name of ${file.map { it.name }}", ids[name], id)
            assertTrue(now["New name"]?.let { it != ids["X over Tor"] } ?: true)
            // As it was, for the next one
            dao.deleteAllStations()
            for (station in listOf(direct, tor, named)) dao.insertRow(station.copy(id = ids.getValue(station.name)))
        }
    }
}
