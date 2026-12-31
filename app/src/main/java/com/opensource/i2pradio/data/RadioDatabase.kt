package com.opensource.i2pradio.data

import android.content.Context
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.StructStat
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteException
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import com.opensource.i2pradio.recording.ScheduleRepository
import com.opensource.i2pradio.util.appScope
import com.opensource.i2pradio.utils.CipherFile
import com.opensource.i2pradio.utils.LibraryFile
import com.opensource.i2pradio.utils.LibraryLock
import com.opensource.i2pradio.utils.LibraryMove
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

@Database(
    entities = [RadioStation::class, BrowseHistory::class, ScheduledRecording::class, HiddenValue::class, PicturePart::class], version = 12, exportSchema = true
)
abstract class RadioDatabase : RoomDatabase() {
    abstract fun radioDao(): RadioDao
    abstract fun scheduledRecordingDao(): ScheduledRecordingDao

    companion object {
        const val NAME = "radio_database"
        private const val RELEASE_TIME = 10_000L

        @Volatile
        private var INSTANCE: RadioDatabase? = null

        private var scheduleSync: Job? = null

        private val _changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

        /** After every change of a station, whoever makes it, also when the library was closed and opened anew. */
        internal val changes: SharedFlow<Unit> = _changes

        // Held while the database file is replaced. Not the monitor of this object, which
        // closeDatabase() needs on the main thread. Always take this one first.
        private val fileLock = ReentrantLock()

        // Migration from version 1 to 2: Add proxyType column
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(database: SupportSQLiteDatabase) {
                // Add proxyType column with default value "NONE"
                // For existing stations with useProxy=true, set proxyType to "I2P"
                database.execSQL(
                    "ALTER TABLE radio_stations ADD COLUMN proxyType TEXT NOT NULL DEFAULT 'NONE'"
                )
                // Update existing proxy stations to use I2P type
                database.execSQL(
                    "UPDATE radio_stations SET proxyType = 'I2P' WHERE useProxy = 1"
                )
            }
        }

        // Migration from version 2 to 3: Add isLiked and lastPlayedAt columns
        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "ALTER TABLE radio_stations ADD COLUMN isLiked INTEGER NOT NULL DEFAULT 0"
                )
                database.execSQL(
                    "ALTER TABLE radio_stations ADD COLUMN lastPlayedAt INTEGER NOT NULL DEFAULT 0"
                )
            }
        }

        // Migration from version 3 to 4: Add RadioBrowser integration fields
        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(database: SupportSQLiteDatabase) {
                // Add source column - default to USER for existing stations
                database.execSQL(
                    "ALTER TABLE radio_stations ADD COLUMN source TEXT NOT NULL DEFAULT 'USER'"
                )
                // Add RadioBrowser UUID for deduplication
                database.execSQL(
                    "ALTER TABLE radio_stations ADD COLUMN radioBrowserUuid TEXT DEFAULT NULL"
                )
                // Add lastVerified timestamp
                database.execSQL(
                    "ALTER TABLE radio_stations ADD COLUMN lastVerified INTEGER NOT NULL DEFAULT 0"
                )
                // Add cachedAt timestamp
                database.execSQL(
                    "ALTER TABLE radio_stations ADD COLUMN cachedAt INTEGER NOT NULL DEFAULT 0"
                )
                // Add bitrate
                database.execSQL(
                    "ALTER TABLE radio_stations ADD COLUMN bitrate INTEGER NOT NULL DEFAULT 0"
                )
                // Add codec
                database.execSQL(
                    "ALTER TABLE radio_stations ADD COLUMN codec TEXT NOT NULL DEFAULT ''"
                )
                // Add country
                database.execSQL(
                    "ALTER TABLE radio_stations ADD COLUMN country TEXT NOT NULL DEFAULT ''"
                )
                // Add countryCode
                database.execSQL(
                    "ALTER TABLE radio_stations ADD COLUMN countryCode TEXT NOT NULL DEFAULT ''"
                )
                // Add homepage
                database.execSQL(
                    "ALTER TABLE radio_stations ADD COLUMN homepage TEXT NOT NULL DEFAULT ''"
                )
            }
        }

        // Migration from version 4 to 5: Add browse_history table
        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(database: SupportSQLiteDatabase) {
                // Create browse_history table
                database.execSQL("""
                    CREATE TABLE IF NOT EXISTS browse_history (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        radioBrowserUuid TEXT NOT NULL,
                        visitedAt INTEGER NOT NULL,
                        stationName TEXT NOT NULL,
                        streamUrl TEXT NOT NULL,
                        coverArtUri TEXT,
                        country TEXT NOT NULL DEFAULT '',
                        genre TEXT NOT NULL DEFAULT ''
                    )
                """)
                // Create index on radioBrowserUuid for faster lookups
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_browse_history_uuid ON browse_history(radioBrowserUuid)"
                )
                // Create index on visitedAt for faster ordering
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_browse_history_visitedAt ON browse_history(visitedAt DESC)"
                )
            }
        }

        // Migration from version 5 to 6: Add custom proxy configuration fields
        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(database: SupportSQLiteDatabase) {
                // Add customProxyProtocol column (HTTP, HTTPS, SOCKS4, SOCKS5)
                database.execSQL(
                    "ALTER TABLE radio_stations ADD COLUMN customProxyProtocol TEXT NOT NULL DEFAULT 'HTTP'"
                )
                // Add proxyUsername for optional authentication
                database.execSQL(
                    "ALTER TABLE radio_stations ADD COLUMN proxyUsername TEXT NOT NULL DEFAULT ''"
                )
                // Add proxyPassword for optional authentication
                database.execSQL(
                    "ALTER TABLE radio_stations ADD COLUMN proxyPassword TEXT NOT NULL DEFAULT ''"
                )
                // Add proxyAuthType (NONE, BASIC, DIGEST)
                database.execSQL(
                    "ALTER TABLE radio_stations ADD COLUMN proxyAuthType TEXT NOT NULL DEFAULT 'NONE'"
                )
                // Add proxyDnsResolution flag
                database.execSQL(
                    "ALTER TABLE radio_stations ADD COLUMN proxyDnsResolution INTEGER NOT NULL DEFAULT 1"
                )
                // Add proxyConnectionTimeout in seconds
                database.execSQL(
                    "ALTER TABLE radio_stations ADD COLUMN proxyConnectionTimeout INTEGER NOT NULL DEFAULT 30"
                )
                // Add proxyBypassLocalAddresses flag
                database.execSQL(
                    "ALTER TABLE radio_stations ADD COLUMN proxyBypassLocalAddresses INTEGER NOT NULL DEFAULT 0"
                )
            }
        }

        // Migration from version 6 to 7: Add index on radioBrowserUuid for faster batch lookups
        private val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(database: SupportSQLiteDatabase) {
                // Create index on radioBrowserUuid for faster queries when checking if stations are saved
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_radio_stations_radioBrowserUuid ON radio_stations(radioBrowserUuid)"
                )
            }
        }

        // Migration from version 7 to 8: Encrypt all proxy passwords
        // Note: Actual encryption happens lazily when passwords are accessed
        // This migration just marks the schema change for password encryption
        private val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(database: SupportSQLiteDatabase) {
                // No schema changes needed - passwords will be encrypted transparently
                // when accessed through helper methods. Existing plain-text passwords
                // will be automatically migrated to encrypted format on first access.
            }
        }

        // Migration from version 8 to 9: Add hlsHint and codecHint columns
        // These record authoritative signals from Radio Browser (hls flag and
        // codec name) so we can pick the right media source and recording
        // extension without relying on URL extensions alone.
        private val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "ALTER TABLE radio_stations ADD COLUMN hlsHint INTEGER NOT NULL DEFAULT 0"
                )
                database.execSQL(
                    "ALTER TABLE radio_stations ADD COLUMN codecHint TEXT NOT NULL DEFAULT ''"
                )
            }
        }

        // Migration from version 9 to 10: Add displayOrder column for the
        // user-defined "Custom order" sort. Seed it from the existing row id so
        // the initial custom order is stable (matches insertion order).
        private val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "ALTER TABLE radio_stations ADD COLUMN displayOrder INTEGER NOT NULL DEFAULT 0"
                )
                database.execSQL("UPDATE radio_stations SET displayOrder = id")
            }
        }

        // Migration from version 10 to 11: Add the scheduled recordings
        private val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("""
                    CREATE TABLE IF NOT EXISTS scheduled_recordings (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        stationId INTEGER NOT NULL,
                        stationName TEXT NOT NULL,
                        isEnabled INTEGER NOT NULL,
                        weekdays INTEGER NOT NULL,
                        epochDay INTEGER NOT NULL,
                        startMinute INTEGER NOT NULL,
                        endMinute INTEGER NOT NULL,
                        timeZone TEXT NOT NULL
                    )
                """)
            }
        }

        // Migration from version 11 to 12: Add what an encrypted library keeps for the app
        private val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("CREATE TABLE IF NOT EXISTS hidden_values (name TEXT NOT NULL, value TEXT NOT NULL, PRIMARY KEY(name))")
                database.execSQL("CREATE TABLE IF NOT EXISTS pictures (id TEXT NOT NULL, part INTEGER NOT NULL, bytes BLOB NOT NULL, PRIMARY KEY(id, part))")
            }
        }

        /** All of them. A library whose version has none can't be opened. */
        internal val MIGRATIONS = arrayOf(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12)

        /**
         * The library, opened if it is not. Never deletes or replaces one that can't be opened.
         * @throws LibraryLockedException if the user has to log in first
         * @throws LibraryException if it can't be opened. Then it counts as locked.
         */
        fun getDatabase(context: Context): RadioDatabase {
            // First check without synchronization for performance
            INSTANCE?.let { return it }

            // Double-checked locking pattern to prevent race conditions
            return fileLock.withLock { openDatabase(context) }
        }

        private fun openDatabase(context: Context): RadioDatabase =
            synchronized(this) {
                // Check again inside synchronized block - another thread might have initialized it
                INSTANCE ?: tryToOpen {
                    val key = LibraryLock.keyFor(context)
                    try { open(context.applicationContext, key, mayMake = key == null) } finally { key?.fill(0) }
                }.also {
                    use(context, it)
                    if (!LibraryLock.isEncrypted(context)) appScope.launch(Dispatchers.IO) { finishTurningOff(context.applicationContext, it) }
                }
            }

        /** The app ended after the encryption was turned off, and before the library had given back everything. */
        private fun finishTurningOff(context: Context, database: RadioDatabase) = try {
            LibraryMove.finishOut(context, database)
            LibraryMove.sweepFiles(context, database)
        } catch (e: Exception) {
            // The next start tries again
            android.util.Log.w("RadioDatabase", "The library still has hidden rows: ${e.javaClass.simpleName}")
        }

        private fun use(context: Context, database: RadioDatabase) {
            INSTANCE = database
            openings++
            scheduleSync = keepSchedulesInStep(context.applicationContext, database)
        }

        /** Remembers why it failed, see [trouble]. */
        private fun tryToOpen(open: () -> RadioDatabase): RadioDatabase = try {
            open().also { openingTrouble = null }
        } catch (e: LibraryLockedException) {
            throw e
        } catch (e: Exception) {
            val reason = troubleOf(e)
            android.util.Log.e("RadioDatabase", "The library can't be opened: $reason: ${e.javaClass.simpleName}")
            openingTrouble = reason
            throw LibraryException(reason, e)
        }

        /**
         * Open the encrypted library during a login. Nobody else gets it before [publish].
         * @param mayMake there is none, and an empty one is made
         * @throws LibraryException
         */
        internal fun openWith(context: Context, key: ByteArray, mayMake: Boolean): RadioDatabase =
            fileLock.withLock { tryToOpen { open(context.applicationContext, key, mayMake) } }

        /** Everybody gets [database] now. */
        internal fun publish(context: Context, database: RadioDatabase) = synchronized(this) {
            if (INSTANCE == null) use(context, database) else database.close()
        }

        private fun open(context: Context, key: ByteArray?, mayMake: Boolean): RadioDatabase {
            val file = context.getDatabasePath(NAME)
            val expected = if (key != null) LibraryFile.Kind.ENCRYPTED else LibraryFile.Kind.PLAIN
            val kind = LibraryFile.kindOf(file)
            // Never a new one in the place of one that should be there
            if (kind != expected && !(kind == LibraryFile.Kind.MISSING && mayMake)) throw LibraryException(LibraryTrouble.MISMATCH)
            if (kind == LibraryFile.Kind.MISSING) LibraryFile.deleteJournals(file)

            val damaged = damageMark(context)
            val database = build(context, NAME, key) { mark(damaged) }
            try {
                // Now, because later nobody is there to catch it
                val library = database.openHelper.writableDatabase
                // SQLite had reported damage. Whether there is any, or the key was wrong, is only known now.
                if (damaged.exists()) {
                    if (!isIntact(library)) throw LibraryException(LibraryTrouble.DAMAGED)
                    damaged.delete()
                }
                try {
                    StationTexts.cutRows(library)
                } catch (e: SQLiteException) {
                    android.util.Log.w("RadioDatabase", "Long texts can't be cut: ${e.javaClass.simpleName}")
                }
            } catch (e: Throwable) {
                database.close()
                throw e
            }
            return database
        }

        private fun build(context: Context, name: String, key: ByteArray?, onDamage: () -> Unit): RadioDatabase {
            val text = key?.let(CipherFile::rawKey)
            val factory = if (text == null) FrameworkSQLiteOpenHelperFactory() else {
                CipherFile.load()
                CipherOpenHelperFactory(text)
            }
            return try {
                Room.databaseBuilder(context, RadioDatabase::class.java, name)
                    .addMigrations(*MIGRATIONS)
                    .openHelperFactory(GuardedOpenHelperFactory(factory, onDamage))
                    .build()
            } finally {
                text?.fill(0)
            }
        }

        /** Another file of the same kind, whichever version it has. Whoever asks for it closes it. */
        internal fun openOther(context: Context, name: String, key: ByteArray?): RadioDatabase =
            build(context.applicationContext, name, key) {}

        /** Exists after SQLite has reported damage, until the library turned out to be intact. */
        internal fun damageMark(context: Context) = File(context.noBackupFilesDir, "$NAME.damaged")

        private fun mark(file: File) {
            try {
                file.createNewFile()
            } catch (e: IOException) {
                android.util.Log.w("RadioDatabase", "The damage can't be noted: ${e.javaClass.simpleName}")
            }
        }

        private fun isIntact(library: SupportSQLiteDatabase): Boolean =
            library.query("PRAGMA quick_check(1)").use { it.moveToFirst() && it.getString(0) == "ok" }

        private fun troubleOf(e: Exception): LibraryTrouble = generateSequence<Throwable>(e) { it.cause }.firstNotNullOfOrNull {
            when (it) {
                is LibraryException -> it.trouble
                // Also what SQLCipher says about a wrong key
                is SQLiteException -> when {
                    it.message.orEmpty().contains("not a database") -> LibraryTrouble.MISMATCH
                    it is SQLiteDatabaseCorruptException -> LibraryTrouble.DAMAGED
                    else -> null
                }
                else -> null
            }
        } ?: LibraryTrouble.OTHER

        @Volatile
        private var openingTrouble: LibraryTrouble? = null

        /** Why the library can't be opened, null if it can or nobody has tried. */
        val trouble: LibraryTrouble? get() = LibraryLock.trouble ?: openingTrouble

        /** Open the library unless it is open. @return false if it is locked or can't be opened, see [trouble] */
        fun opens(context: Context): Boolean = try {
            getDatabase(context)
            true
        } catch (e: IllegalStateException) {
            false
        }

        /** The user wants to try again, maybe with the password. */
        fun forgetTrouble() {
            openingTrouble = null
        }

        /**
         * Alarms can't open the library, so they have a copy of what they need. It follows
         * every change of a station, whoever makes it: a station that was moved to Tor must
         * not be recorded directly later.
         */
        private fun keepSchedulesInStep(context: Context, database: RadioDatabase): Job =
            appScope.launch(Dispatchers.IO) {
                database.invalidationTracker.createFlow("radio_stations", "scheduled_recordings").conflate().collect {
                    _changes.tryEmit(Unit)
                    ScheduleRepository.follow(context, database)
                }
            }

        internal fun isOpen(database: RadioDatabase): Boolean = synchronized(this) { INSTANCE === database }

        /** Goes up whenever the library was opened anew. What was read before does not follow it any more. */
        @Volatile
        internal var openings = 0
            private set

        /** The library if it is open. Doesn't open it. */
        internal fun openOrNull(): RadioDatabase? = INSTANCE

        /** Whether the user has to do something before the library can be opened: log in, or solve [trouble]. */
        fun isLocked(context: Context): Boolean =
            INSTANCE == null && (LibraryLock.isLocked(context) || trouble != null)

        /** Run [block] while nothing can open the library or replace its file. */
        internal fun <T> withFile(block: () -> T): T = fileLock.withLock(block)

        /**
         * A query that still runs keeps its connection when the library is closed. When that ends at last, SQLite deletes the
         * journal by its name, and it must not be the one of another library then.
         * @return whether nothing of this process has [library] open any more
         */
        internal fun awaitRelease(library: File): Boolean {
            val end = SystemClock.elapsedRealtime() + RELEASE_TIME
            while (isInUse(library)) {
                if (SystemClock.elapsedRealtime() > end) return false
                Thread.sleep(20)
            }
            return true
        }

        /** Whether this process has [library] open. Journals alone don't tell: a process that was killed leaves them too. */
        private fun isInUse(library: File): Boolean {
            val file = statOf(library.path) ?: return false
            return File("/proc/self/fd").list().orEmpty().any { open ->
                statOf("/proc/self/fd/$open")?.let { it.st_ino == file.st_ino && it.st_dev == file.st_dev } == true
            }
        }

        private fun statOf(path: String): StructStat? = try { Os.stat(path) } catch (e: ErrnoException) { null }

        /** Close the database and run [block]. Until it ends, [getDatabase] waits. */
        fun <T> whileClosed(block: () -> T): T = fileLock.withLock {
            closeDatabase()
            // Give database time to fully close and release file handles
            Thread.sleep(500)
            block()
        }

        /** Close and clear the database instance */
        fun closeDatabase() {
            synchronized(this) {
                scheduleSync?.cancel()
                scheduleSync = null
                try {
                    // Checkpoint WAL to ensure all data is written to main database file
                    INSTANCE?.takeIf { it.isOpen }?.openHelper?.writableDatabase?.let { db ->
                        db.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
                    }
                } catch (e: Exception) {
                    android.util.Log.w("RadioDatabase", "Failed to checkpoint WAL: ${e.javaClass.simpleName}")
                }

                INSTANCE?.close()
                INSTANCE = null
            }
        }
    }
}
