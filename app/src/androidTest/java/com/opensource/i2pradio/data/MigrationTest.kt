package com.opensource.i2pradio.data

import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteException
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.platform.app.InstrumentationRegistry
import com.opensource.i2pradio.recording.ScheduleTiming
import com.opensource.i2pradio.utils.CipherFile
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** The library can't be opened if a migration is missing or wrong, and must never be deleted. */
@RunWith(Parameterized::class)
class MigrationTest(private val isEncrypted: Boolean) {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private val factory: SupportSQLiteOpenHelper.Factory =
        if (isEncrypted) {
            CipherFile.load()
            CipherOpenHelperFactory(CipherFile.rawKey(ByteArray(32) { it.toByte() }))
        } else {
            FrameworkSQLiteOpenHelperFactory()
        }

    @get:Rule
    val helper = MigrationTestHelper(instrumentation, RadioDatabase::class.java, emptyList(), factory)

    @Before
    @After
    fun deleteDatabase() {
        context.deleteDatabase(DB)
    }

    @Test
    fun nothingIsLostFrom10To11() {
        val before = helper.createDatabase(DB, 10).use(::fill)
        assertEquals(51, before.size)

        val after = helper.runMigrationsAndValidate(DB, 11, true, *RadioDatabase.MIGRATIONS)
        assertEquals(before, content(after))
        after.close()
        assertOpensWith(stations = 50)
    }

    @Test
    fun nothingIsLostFrom11To12() {
        val before = helper.createDatabase(DB, 11).use(::fill)
        val after = helper.runMigrationsAndValidate(DB, 12, true, *RadioDatabase.MIGRATIONS)
        assertEquals(before, content(after))
        assertEquals(0, after.query("SELECT * FROM hidden_values").use { it.count } + after.query("SELECT * FROM pictures").use { it.count })
        after.close()
        assertOpensWith(stations = 50)
    }

    /** Up to 1.8.1 the version was lost when a library was encrypted, until it was opened again. */
    @Test
    fun aLibraryWithoutItsVersionIsKept() {
        helper.createDatabase(DB, 10).use { db ->
            fill(db)
            db.version = 0
        }
        assertOpensWith(stations = 50)
    }

    private fun fill(db: SupportSQLiteDatabase): List<List<String?>> {
        repeat(50) { id ->
            db.execSQL(
                "INSERT INTO radio_stations VALUES (?, ?, ?, 'proxy.example', 9050, 1, 'TOR', 'Jazz', ?, 1, 7, 1, 8, ?, " +
                    "'USER', ?, 9, 10, 128, 'MP3', 1, 'AAC', 'Germany', 'DE', 'http://home.example', 'SOCKS5', " +
                    "'user', 'secret', 'DIGEST', 0, 77, 1)",
                arrayOf<Any?>(id + 1, "Station's ü $id", "http://$id.example", if (id == 0) null else "http://logo", 50 - id, "uuid $id")
            )
        }
        db.execSQL("INSERT INTO browse_history VALUES (1, 'uuid', 5, 'Visited', 'http://v.example', NULL, 'Italy', 'Pop')")
        return content(db)
    }

    /** The first public version. Those between 5 and 10 are passed on the way. */
    @Test
    fun theLibraryOfTheFirstReleaseIsKept() {
        createFirstRelease()
        assertOpensWith(stations = 3)
    }

    /** Every version that was ever encrypted or decrypted by a release that loses it. */
    @Test
    fun anOlderLibraryWithoutItsVersionIsKept() {
        for (version in 5..12) {
            context.deleteDatabase(DB)
            createFirstRelease()
            change { db ->
                RadioDatabase.MIGRATIONS.filter { it.startVersion >= 5 && it.endVersion <= version }.forEach { it.migrate(db) }
                db.version = 0
            }
            assertOpensWith(stations = 3)
        }
    }

    /** Room would delete all tables if it was told to go on without a migration. */
    @Test
    fun aLibraryOfANewerAppIsNotTouched() {
        createFirstRelease()
        var before = emptyList<List<String?>>()
        change {
            it.version = 99
            before = content(it)
        }
        val error = runCatching { assertOpensWith(stations = 3) }.exceptionOrNull()
        assertTrue("$error", generateSequence(error) { it.cause }.any { it is LibraryException && it.trouble == LibraryTrouble.TOO_NEW })
        change {
            assertEquals(99, versionBefore)
            assertEquals(before, content(it))
        }
    }

    /** What the framework, Room and SQLCipher do by themselves is to delete the file. */
    @Test
    fun aDamagedLibraryIsNotDeleted() {
        createFirstRelease()
        val file = context.getDatabasePath(DB)
        val whole = file.readBytes()
        // All but the first page
        val damaged = whole.copyOf().also { for (i in 4096 until it.size) it[i] = (it[i].toInt() xor 0x5a).toByte() }
        file.writeBytes(damaged)
        val error = runCatching { assertOpensWith(stations = 3) }.exceptionOrNull()
        assertTrue("$error", generateSequence(error) { it.cause }.any { it is SQLiteException })
        assertTrue("It was deleted or made anew", file.length() >= damaged.size)
        // Android 7 finds it before the helper can report it
        val isReported = wasDamageReported || generateSequence(error) { it.cause }.any { it is SQLiteDatabaseCorruptException }
        assertTrue("SQLite did not report the damage: $error", isReported)

        file.parentFile!!.listFiles()!!.filter { it.name.startsWith(DB) }.forEach { it.delete() }
        file.writeBytes(whole)
        assertOpensWith(stations = 3)
    }

    private var wasDamageReported = false

    /** In [change] the helper sets a version of its own. */
    private var versionBefore: Int? = null

    /** Opened as it is, without Room. */
    private fun change(block: (SupportSQLiteDatabase) -> Unit) {
        val callback = object : SupportSQLiteOpenHelper.Callback(5) {
            override fun onCreate(db: SupportSQLiteDatabase) = Unit
            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            override fun onDowngrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            // Android opens it once more after a change of the version
            override fun onConfigure(db: SupportSQLiteDatabase) {
                if (versionBefore == null) versionBefore = db.version
            }
        }
        versionBefore = null
        val configuration = SupportSQLiteOpenHelper.Configuration.builder(context).name(DB).callback(callback).build()
        factory.create(configuration).run {
            block(writableDatabase)
            close()
        }
    }

    private fun createFirstRelease() {
        create(version = 5) { db ->
            db.execSQL(
                "CREATE TABLE radio_stations (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, name TEXT NOT NULL, " +
                    "streamUrl TEXT NOT NULL, proxyHost TEXT NOT NULL, proxyPort INTEGER NOT NULL, useProxy INTEGER NOT NULL, " +
                    "proxyType TEXT NOT NULL, genre TEXT NOT NULL, coverArtUri TEXT, isPreset INTEGER NOT NULL, " +
                    "addedTimestamp INTEGER NOT NULL, isLiked INTEGER NOT NULL, lastPlayedAt INTEGER NOT NULL, " +
                    "source TEXT NOT NULL, radioBrowserUuid TEXT, lastVerified INTEGER NOT NULL, cachedAt INTEGER NOT NULL, " +
                    "bitrate INTEGER NOT NULL, codec TEXT NOT NULL, country TEXT NOT NULL, countryCode TEXT NOT NULL, " +
                    "homepage TEXT NOT NULL)"
            )
            db.execSQL(
                "CREATE TABLE browse_history (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, radioBrowserUuid TEXT NOT NULL, " +
                    "visitedAt INTEGER NOT NULL, stationName TEXT NOT NULL, streamUrl TEXT NOT NULL, coverArtUri TEXT, " +
                    "country TEXT NOT NULL, genre TEXT NOT NULL)"
            )
            repeat(3) {
                db.execSQL(
                    "INSERT INTO radio_stations VALUES (NULL, 'Old $it', 'http://$it.example', '127.0.0.1', 9050, 1, 'TOR', " +
                        "'Jazz', NULL, 0, 1, 1, 2, 'USER', NULL, 0, 0, 0, '', '', '', '')"
                )
            }
        }
    }

    private fun create(version: Int, block: (SupportSQLiteDatabase) -> Unit) {
        val callback = object : SupportSQLiteOpenHelper.Callback(version) {
            override fun onCreate(db: SupportSQLiteDatabase) = block(db)
            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        val configuration = SupportSQLiteOpenHelper.Configuration.builder(context).name(DB).callback(callback).build()
        factory.create(configuration).run {
            writableDatabase
            close()
        }
    }

    /** Every value of both tables. */
    private fun content(db: SupportSQLiteDatabase): List<List<String?>> =
        listOf("radio_stations", "browse_history").flatMap { table ->
            db.query("SELECT * FROM $table ORDER BY id").use { cursor ->
                generateSequence { if (cursor.moveToNext()) cursor else null }
                    .map { row -> List(row.columnCount) { "${row.getColumnName(it)}=${row.getString(it)}" } }
                    .toList()
            }
        }

    /** As the app opens it. */
    private fun assertOpensWith(stations: Int) = runBlocking {
        val database = Room.databaseBuilder(context, RadioDatabase::class.java, DB)
            .addMigrations(*RadioDatabase.MIGRATIONS)
            .openHelperFactory(GuardedOpenHelperFactory(factory) { wasDamageReported = true })
            .build()
        try {
            val library = database.radioDao().getAllStationsSync()
            assertEquals(stations, library.size)
            assertEquals(setOf(ProxyType.TOR), library.map { it.getProxyTypeEnum() }.toSet())

            val schedules = database.scheduledRecordingDao()
            val schedule = ScheduledRecording(
                stationId = library[0].id, stationName = library[0].name,
                timing = ScheduleTiming(weekdays = 0b1000001, startMinute = 1200, endMinute = 1260, timeZone = "Europe/Berlin")
            )
            val id = schedules.upsert(schedule)
            assertEquals(listOf(schedule.copy(id = id)), schedules.observeAll().first())
        } finally {
            database.close()
        }
    }

    companion object {
        private const val DB = "migration_test"

        @JvmStatic
        @Parameterized.Parameters(name = "encrypted={0}")
        fun parameters() = listOf(false, true)
    }
}
