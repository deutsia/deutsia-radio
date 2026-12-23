package com.opensource.i2pradio.utils

import android.database.sqlite.SQLiteException
import net.zetetic.database.DatabaseErrorHandler
import net.zetetic.database.sqlcipher.SQLiteDatabase
import java.io.File
import java.io.RandomAccessFile

/** Database files through SQLCipher. A key is always the 32 bytes themselves, so SQLCipher stretches nothing. */
internal object CipherFile {

    private val native by lazy { System.loadLibrary("sqlcipher") }

    /** Not before it is needed: a plain library does without it. */
    fun load() = native

    /** How SQLCipher wants a key that is not a password: x'...' as text, 67 bytes. */
    fun rawKey(key: ByteArray): ByteArray {
        require(key.size == 32) { "A key has 32 bytes" }
        val digits = "0123456789abcdef"
        val text = ByteArray(67)
        text[0] = 'x'.code.toByte()
        text[1] = '\''.code.toByte()
        key.forEachIndexed { i, byte ->
            text[2 + 2 * i] = digits[byte.toInt() shr 4 and 15].code.toByte()
            text[3 + 2 * i] = digits[byte.toInt() and 15].code.toByte()
        }
        text[66] = '\''.code.toByte()
        return text
    }

    fun isRawKey(key: ByteArray): Boolean = Regex("x'[0-9a-f]{64}'").matches(String(key, Charsets.ISO_8859_1))

    // The handler that comes with it is for other libraries. Here none is ever deleted.
    private val keep = DatabaseErrorHandler { _, _ -> android.util.Log.e("CipherFile", "SQLite reports a damaged library. It is kept.") }

    /** @param key null if the file is plain */
    private fun <T> open(file: File, key: ByteArray?, flags: Int, use: (SQLiteDatabase) -> T): T {
        load()
        val text = key?.let(::rawKey) ?: ByteArray(0)
        try {
            val db = SQLiteDatabase.openDatabase(file.path, text, null, flags, keep, null)
            return try { use(db) } finally { db.close() }
        } finally {
            text.fill(0)
        }
    }

    /**
     * Whether [key] is the one of [file]. Changes nothing, unless [mayRollBack].
     *
     * @param mayRollBack if the app was ended while it wrote, without a WAL, the file is only whole again after SQLite has
     *   put back what the journal holds. It does so before it looks at the key, and does not need it. A half copy would be empty after that.
     * @throws SQLiteException if something else is wrong
     */
    fun opens(file: File, key: ByteArray, mayRollBack: Boolean = false): Boolean = try {
        opens(file, key, SQLiteDatabase.OPEN_READONLY)
    } catch (e: SQLiteException) {
        if (!mayRollBack || !LibraryFile.hasRollbackJournal(file)) throw e
        opens(file, key, SQLiteDatabase.OPEN_READWRITE)
    }

    private fun opens(file: File, key: ByteArray, flags: Int): Boolean = try {
        open(file, key, flags) { db -> db.query("SELECT count(*) FROM sqlite_master").use { it.moveToFirst() } }
    } catch (e: SQLiteException) {
        // What SQLCipher says about a wrong key
        if (!e.message.orEmpty().contains("not a database")) throw e
        false
    }

    /**
     * Copy a library, and open and compare the copy. A null key stands for a plain file. Whatever fails, [from] is
     * as good as before, and [to] is worth nothing.
     */
    fun copy(from: File, fromKey: ByteArray?, to: File, toKey: ByteArray?) {
        check(from.exists()) { "There is no library" }
        // The flag is for the copy: SQLite makes an attached file only if it may make this one
        val (version, rows) = open(from, fromKey, SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY) { db ->
            LibraryFile.repairVersion(db)
            // In quotes: without them the 32 bytes would be a password, and stretched
            val key = toKey?.let { "\"x'${it.toHex()}'\"" } ?: "''"
            db.rawExecSQL("ATTACH DATABASE '${to.path}' AS converted KEY $key;")
            db.rawExecSQL("SELECT sqlcipher_export('converted');")
            // Not part of the export. Without it an update of the app finds no version to migrate from.
            db.rawExecSQL("PRAGMA converted.user_version = ${db.version};")
            db.rawExecSQL("DETACH DATABASE converted;")
            db.version to rowsOf(db)
        }
        // Closing it writes the journal back. If something else still has it open, more may come.
        check(!LibraryFile.hasOpenJournal(from)) { "The library is still in use" }
        open(to, toKey, SQLiteDatabase.OPEN_READWRITE) { db ->
            val result = db.query("PRAGMA quick_check(1)").use { it.moveToFirst(); it.getString(0) }
            check(result == "ok") { "The copy is damaged" }
            check(db.version == version) { "The copy has another version" }
            check(rowsOf(db) == rows) { "The copy is not complete" }
        }
        check(!LibraryFile.hasOpenJournal(to)) { "The copy is not written back" }
        LibraryFile.deleteJournals(to)
        RandomAccessFile(to, "rw").use { it.fd.sync() }
    }

    private fun rowsOf(db: SQLiteDatabase): Map<String, Long> {
        val tables = db.query("SELECT name FROM sqlite_master WHERE type = 'table'").use { cursor ->
            generateSequence { if (cursor.moveToNext()) cursor.getString(0) else null }.toList()
        }
        return tables.associateWith { table ->
            db.query("SELECT count(*) FROM \"$table\"").use { it.moveToFirst(); it.getLong(0) }
        }
    }
}
