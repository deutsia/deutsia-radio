package com.opensource.i2pradio.utils

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.ui.PreferencesHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import net.zetetic.database.sqlcipher.SQLiteDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import java.io.File
import java.security.KeyStore

/**
 * The library and the lock of the installed app, for a test alone. Between [begin] and [end] the real ones are kept aside.
 * It can also be made as versions up to 1.8.1 have left it, and be put back to an earlier moment as if the app had died then.
 */
internal class OwnLibrary(val context: Context) {
    val file: File = context.getDatabasePath(RadioDatabase.NAME)
    val lock = File(context.noBackupFilesDir, "lock")
    val keyFile = File(lock, "keys.json")
    val converted = LibraryFile.converted(file)
    private val aside = File(context.noBackupFilesDir, "library_aside")
    private val lockAside = File(context.noBackupFilesDir, "lock_aside")

    /** Whether the real library already got its first stations. The app does that once, and not for a library of a test. */
    private var hadFirstStations = false

    fun files() = file.parentFile!!.listFiles().orEmpty().filter { it.name.startsWith(RadioDatabase.NAME) }

    /** What an encrypted library takes in: settings, the password of the proxy and pictures. As it is now. */
    inner class Beside {
        private val settings = raw(MARKS).all.filterKeys { it in HIDDEN }
        private val passwords = raw(OldSettings.PROXY).all
        private val files = (FOLDERS.flatMap { File(context.filesDir, it).listFiles().orEmpty().toList() } + movingOut).filter { it.isFile }.associateWith { it.readBytes() }

        fun comeBack() {
            clearBeside()
            raw(MARKS).edit().apply {
                for ((key, value) in settings) when (value) {
                    is String -> putString(key, value)
                    is Boolean -> putBoolean(key, value)
                    is Int -> putInt(key, value)
                    is Long -> putLong(key, value)
                    is Set<*> -> putStringSet(key, value.map { it as String }.toSet())
                }
            }.commit()
            write(OldSettings.PROXY, passwords)
            files.forEach { (file, bytes) -> file.apply { parentFile!!.mkdirs() }.writeBytes(bytes) }
        }
    }

    private var beside: Beside? = null
    private val movingOut = File(context.noBackupFilesDir, "moving_out")

    fun clearBeside() {
        raw(MARKS).edit().apply { HIDDEN.forEach { remove(it) } }.commit()
        forget(PasswordEncryptionUtil, "cachedPrefs" to null, "customProxyPassword" to null)
        write(OldSettings.PROXY, emptyMap<String, Any>())
        FOLDERS.forEach { File(context.filesDir, it).deleteRecursively() }
        movingOut.delete()
    }

    fun begin() {
        // Not a skip: a run that was cut off can have left them. Clear the test app then.
        assertFalse("Something is left of another run", LibraryLock.hasPassword(context) || LibraryLock.isEncrypted(context) || aside.exists())
        LibraryLock.forgetEverything()
        aside.mkdirs()
        files().forEach { assertTrue(it.renameTo(File(aside, it.name))) }
        if (lock.exists()) assertTrue(lock.renameTo(lockAside))
        SETTINGS.forEach { write(it, emptyMap<String, Any>()) }
        setMarks(emptyMap<String, Any>())
        beside = Beside()
        clearBeside()
        hadFirstStations = PreferencesHelper.arePresetsInitialized(context)
        PreferencesHelper.setPresetsInitialized(context, true)
        raw(MARKS).edit().remove("open_copies_kept").commit()
    }

    fun end() {
        LibraryLock.afterStep = {}
        forget(LibraryLock, "cachedSlots" to null)
        LibraryLock.fingers = PhoneFingers
        LibraryLock.forgetEverything()
        clear()
        lock.deleteRecursively()
        aside.listFiles().orEmpty().forEach { it.renameTo(File(file.parentFile, it.name)) }
        aside.delete()
        if (lockAside.exists()) lockAside.renameTo(lock)
        SETTINGS.forEach { write(it, emptyMap<String, Any>()) }
        beside?.comeBack()
        setMarks(if (lock.exists()) mapOf("lock_file_made" to true) else emptyMap<String, Any>())
        PreferencesHelper.setPresetsInitialized(context, hadFirstStations)
        LibraryLock.start(context)
    }

    /** SQLite may delete its own journals meanwhile. */
    fun clear() = files().forEach { if (it.isDirectory) it.deleteRecursively() else it.delete() }

    // ===== Raw settings =====

    private fun raw(name: String) = context.getSharedPreferences(name, Context.MODE_PRIVATE)

    private fun write(name: String, entries: Map<String, *>) {
        raw(name).edit().clear().apply { entries.forEach { (key, value) -> putString(key, value as String) } }.commit()
    }

    /** Every key that a lock of this app has on the phone is gone, as a phone can lose them. Those of the old settings stay. */
    fun loseKeys() = KeyStore.getInstance("AndroidKeyStore").run {
        load(null)
        val lost = aliases().toList().filter { it.startsWith("deutsia_lock_") }
        assertTrue(lost.isNotEmpty())
        lost.forEach(::deleteEntry)
    }

    /** The old settings can't be read during [work]. */
    fun withoutOldSettings(work: () -> Unit) {
        val whole = SETTINGS.associateWith { raw(it).all }
        SETTINGS.forEach { write(it, mapOf("a damaged file" to "has no keysets")) }
        try { work() } finally { whole.forEach { (name, entries) -> write(name, entries) } }
    }

    /**
     * A new process finds settings of an old version that can't be read, and no lock. The last screen of the test before can stop
     * late, and the app looks at the lock then. If that is between two libraries, it makes a lock.
     */
    fun startWithUnreadableSettings() {
        write(OldSettings.DATABASE, mapOf("a damaged file" to "has no keysets"))
        LibraryLock.forgetEverything()
        lock.deleteRecursively()
        raw(MARKS).edit().remove("lock_file_made").commit()
        restart()
    }

    private fun marks() = raw(MARKS).all.filterKeys { it in MARK_NAMES }

    private fun setMarks(marks: Map<String, *>) {
        raw(MARKS).edit().apply { MARK_NAMES.forEach { if (it in marks) putBoolean(it, marks[it] as Boolean) else remove(it) } }.commit()
    }

    /** Everything on the disk that belongs to the library, as it is now. */
    inner class Moment(val name: String) {
        private val files = files().associate { it.name to it.readBytes() }
        private val keys = lock.walk().filter { it.isFile }.associate { it.relativeTo(lock).path to it.readBytes() }
        private val settings = SETTINGS.associateWith { raw(it).all }
        private val marks = marks()
        private val beside = Beside()
        private val fingers = (LibraryLock.fingers as? FakeFingers)?.keys?.toMap()

        /** As if the app had died then and was started again. */
        fun comeBack(before: () -> Unit = {}) {
            LibraryLock.afterStep = {}
            LibraryLock.forgetEverything()
            clear()
            files.forEach { (name, bytes) -> File(file.parentFile, name).writeBytes(bytes) }
            lock.deleteRecursively()
            lock.mkdirs()
            keys.forEach { (name, bytes) -> File(lock, name).apply { parentFile!!.mkdirs() }.writeBytes(bytes) }
            settings.forEach { (name, entries) -> write(name, entries) }
            beside.comeBack()
            setMarks(marks)
            fingers?.let { (LibraryLock.fingers as FakeFingers).keys.run { clear(); putAll(it) } }
            before()
            restart()
        }
    }

    /** What is on the disk after every step of [work]. */
    fun moments(work: () -> Unit): List<Moment> {
        close()
        val moments = mutableListOf(Moment("before"))
        LibraryLock.afterStep = { moments += Moment(it) }
        try {
            work()
        } finally {
            LibraryLock.afterStep = {}
        }
        return moments + Moment("after")
    }

    /** A new process, as far as the lock is concerned. */
    fun restart() {
        LibraryLock.forgetEverything()
        LibraryLock.start(context)
    }

    /** What a new process no longer knows of the station that played last. */
    fun forgetStation() {
        val field = PreferencesHelper::class.java.getDeclaredField("hiddenStation").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST") (field.get(null) as MutableStateFlow<RadioStation?>).value = null
    }

    // ===== What fails =====

    private val phone = PasswordSlots::class.java.getDeclaredField("phone").apply { isAccessible = true }.get(PasswordSlots.of(context)) as PhoneKeys

    /** Until [realSlots]. Neither says what it asks for. */
    fun slots(isLowRam: Boolean = false, beforeKeystore: () -> Unit = {}, beforeArgon2: () -> Unit = {}) {
        val keys = object : PhoneKeys {
            override fun make(alias: String) { beforeKeystore(); phone.make(alias) }
            override fun hmac(alias: String, data: ByteArray): ByteArray { beforeKeystore(); return phone.hmac(alias, data) }
        }
        val stretcher = object : Stretcher {
            override fun stretch(password: ByteArray, salt: ByteArray, cost: Cost): ByteArray { beforeArgon2(); return Argon2.stretch(password, salt, cost) }
        }
        forget(LibraryLock, "cachedSlots" to PasswordSlots(stretcher, keys, isLowRam) {})
    }

    fun realSlots() = forget(LibraryLock, "cachedSlots" to null)

    // ===== The library through the app =====

    fun add(vararg names: String) = runBlocking {
        val dao = RadioDatabase.getDatabase(context).radioDao()
        names.forEach { dao.insertStation(station(it)) }
    }

    fun names(): List<String> = runBlocking { RadioDatabase.getDatabase(context).radioDao().getAllStationsSync().map { it.name }.sorted() }

    /** Nothing waits for the work after the login, which must not run into the next step of a test. */
    fun logIn(password: String): LibraryLock.Unlocked {
        val unlocked = LibraryLock.unlock(context, password.toCharArray())
        assertTrue(LibraryLock.publish(context, unlocked))
        runBlocking { LibraryLock.tidying?.join() }
        return unlocked
    }

    fun refusal(password: String): Refusal? = try {
        LibraryLock.unlock(context, password.toCharArray())
        LibraryLock.discard()
        null
    } catch (e: RefusedException) {
        e.why
    }

    fun setPassword(password: String) = LibraryLock.setPassword(context, password.toCharArray())

    fun setEncrypted(password: String, encrypt: Boolean) {
        var isDone = false
        LibraryLock.setEncrypted(context, password.toCharArray(), encrypt) { isDone = true }
        assertTrue(isDone)
    }

    fun changePassword(from: String, to: String) =
        LibraryLock.changePassword(context, from.toCharArray(), to.toCharArray()) {}

    /** A login after a new start, with everything that was in the library. */
    fun opensWith(password: String, isEncrypted: Boolean, names: List<String>) {
        restart()
        assertNull(LibraryLock.trouble)
        assertEquals(isEncrypted, LibraryLock.isEncrypted(context))
        assertEquals(isEncrypted, RadioDatabase.isLocked(context))
        logIn(password)
        assertEquals(names, names())
        assertEquals(isEncrypted, LibraryFile.kindOf(file) == LibraryFile.Kind.ENCRYPTED)
        assertFalse(converted.exists())
        assertFalse(LibraryFile.unfinished(file).exists())
        LibraryLock.lock(context)
        close()
    }

    /** Also a query of the rest of the app has ended then. */
    fun close() {
        RadioDatabase.closeDatabase()
        assertTrue(RadioDatabase.awaitRelease(file))
    }

    // ===== As versions up to 1.8.1 leave it =====

    val salt = ByteArray(32) { (it * 5 + 3).toByte() }

    fun oldSettings(isEncrypted: Boolean?, password: String?, salt: ByteArray? = this.salt) {
        if (isEncrypted != null) OldSettings.openOrCreate(context, OldSettings.DATABASE).edit().run {
            putBoolean("db_encryption_enabled", isEncrypted)
            if (salt != null) putString("db_salt", salt.toHex()) else remove("db_salt")
            commit()
        }
        if (password != null) OldSettings.openOrCreate(context, OldSettings.PASSWORD).edit()
            .putString("password_hash", PasswordHashUtil.hashPassword(password)).commit()
    }

    /** A plain library of version 8, 9 or 10 with [names], or of 0: 10 without its number. */
    fun makeOld(version: Int, names: List<String>, to: File = file) {
        CipherFile.load()
        to.parentFile!!.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(to.path, "", null, null).let { db ->
            oldTables(db, if (version == 0) 10 else version)
            names.forEachIndexed { i, name ->
                db.execSQL("INSERT INTO radio_stations (name, streamUrl, proxyHost, proxyUsername, genre, isLiked) VALUES (?, ?, 'proxy.example', 'user', 'Jazz', ?)",
                    arrayOf<Any>(name, urlOf(name), i % 2))
            }
            db.execSQL("INSERT INTO browse_history (radioBrowserUuid, visitedAt, stationName, streamUrl, country, genre) VALUES ('uuid', 5, 'Visited', 'http://v.example', 'Italy', 'Pop')")
            db.version = version
            db.close()
        }
    }

    private fun oldTables(db: SupportSQLiteDatabase, version: Int) {
        db.execSQL("CREATE TABLE radio_stations (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, name TEXT NOT NULL, streamUrl TEXT NOT NULL, " +
            "proxyHost TEXT NOT NULL DEFAULT '', proxyPort INTEGER NOT NULL DEFAULT 0, useProxy INTEGER NOT NULL DEFAULT 0, proxyType TEXT NOT NULL DEFAULT 'NONE', " +
            "genre TEXT NOT NULL DEFAULT '', coverArtUri TEXT, isPreset INTEGER NOT NULL DEFAULT 0, addedTimestamp INTEGER NOT NULL DEFAULT 0, " +
            "isLiked INTEGER NOT NULL DEFAULT 0, lastPlayedAt INTEGER NOT NULL DEFAULT 0, source TEXT NOT NULL DEFAULT 'USER', radioBrowserUuid TEXT, " +
            "lastVerified INTEGER NOT NULL DEFAULT 0, cachedAt INTEGER NOT NULL DEFAULT 0, bitrate INTEGER NOT NULL DEFAULT 0, codec TEXT NOT NULL DEFAULT '', " +
            "country TEXT NOT NULL DEFAULT '', countryCode TEXT NOT NULL DEFAULT '', homepage TEXT NOT NULL DEFAULT '')")
        db.execSQL("CREATE TABLE browse_history (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, radioBrowserUuid TEXT NOT NULL, visitedAt INTEGER NOT NULL, " +
            "stationName TEXT NOT NULL, streamUrl TEXT NOT NULL, coverArtUri TEXT, country TEXT NOT NULL, genre TEXT NOT NULL)")
        RadioDatabase.MIGRATIONS.filter { it.startVersion >= 5 && it.endVersion <= version }.forEach { it.migrate(db) }
    }

    /** As 1.8.1 did it: the key it made of the password is a password for SQLCipher. */
    fun encryptOld(password: String, from: File = file, to: File = file, version: Int? = null, salt: ByteArray = this.salt) {
        CipherFile.load()
        val made = File(file.parentFile, "${file.name}.made")
        SQLiteDatabase.openOrCreateDatabase(made.path, PasswordHashUtil.deriveKey(password, salt), null, null).run {
            rawExecSQL("ATTACH DATABASE '${from.path}' AS plain KEY '';")
            rawExecSQL("SELECT sqlcipher_export('main', 'plain');")
            rawExecSQL("PRAGMA main.user_version = ${version ?: 10};")
            rawExecSQL("DETACH DATABASE plain;")
            close()
        }
        LibraryFile.deleteWithJournals(from)
        assertTrue(made.renameTo(to))
    }

    companion object {
        private val SETTINGS = listOf(OldSettings.DATABASE, OldSettings.PASSWORD)
        private val HIDDEN = HiddenGroup.entries.flatMap { it.keys.toList() }
        private val FOLDERS = listOf("imported_covers", "sealed")
        private const val MARKS = "DeutsiaRadioPrefs"
        private val MARK_NAMES = listOf("lock_file_made", "old_lock_counts", "app_lock_enabled")

        fun urlOf(name: String) = "http://127.0.0.1:9/${name.hashCode()}"
        fun station(name: String) = RadioStation(name = name, streamUrl = urlOf(name))
    }
}
