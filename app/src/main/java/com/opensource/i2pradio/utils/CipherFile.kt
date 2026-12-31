package com.opensource.i2pradio.utils

import android.database.Cursor
import android.database.sqlite.SQLiteException
import net.zetetic.database.DatabaseErrorHandler
import net.zetetic.database.sqlcipher.SQLiteConnection
import net.zetetic.database.sqlcipher.SQLiteDatabase
import net.zetetic.database.sqlcipher.SQLiteDatabaseHook
import java.io.File
import java.io.RandomAccessFile

/** Database files through SQLCipher. A key is always the 32 bytes themselves, so SQLCipher stretches nothing. */
internal object CipherFile {

    private val native by lazy { System.loadLibrary("sqlcipher") }

    /** Not before it is needed: a plain library does without it. */
    fun load() = native

    /** Otherwise SQLCipher leaves what it has decrypted in the memory that it frees, also after the library was closed. */
    val WIPES_MEMORY = object : SQLiteDatabaseHook {
        override fun preKey(connection: SQLiteConnection) = connection.executeRaw("PRAGMA cipher_memory_security = ON", null, null)
        override fun postKey(connection: SQLiteConnection) = Unit
    }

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

    /** Not with a Regex: it leaves a copy in the memory of Android that nobody can wipe. */
    fun isRawKey(key: ByteArray): Boolean = key.size == 67 && key[0] == 'x'.code.toByte() && key[1] == '\''.code.toByte() && key[66] == key[1] &&
        (2..65).all { key[it].toInt().toChar() in "0123456789abcdef" }

    // The handler that comes with it is for other libraries. Here none is ever deleted.
    private val keep = DatabaseErrorHandler { _, _ -> android.util.Log.e("CipherFile", "SQLite reports a damaged library. It is kept.") }

    /** @param key null if the file is plain */
    private fun <T> open(file: File, key: ByteArray?, flags: Int, use: (SQLiteDatabase) -> T): T {
        load()
        val text = key?.let(::rawKey) ?: ByteArray(0)
        try {
            val db = SQLiteDatabase.openDatabase(file.path, text, null, flags, keep, WIPES_MEMORY)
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
     *
     * @param change what the copy should not have from [from], after it was compared
     */
    fun copy(from: File, fromKey: ByteArray?, to: File, toKey: ByteArray?, change: (SQLiteDatabase) -> Unit = {}) {
        check(from.exists()) { "There is no library" }
        // The flag is for the copy: SQLite makes an attached file only if it may make this one
        val (version, content) = open(from, fromKey, SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY) { db ->
            LibraryFile.repairVersion(db)
            // In quotes: without them the 32 bytes would be a password, and stretched
            val key = toKey?.let { "\"x'${it.toHex()}'\"" } ?: "''"
            db.rawExecSQL("ATTACH DATABASE '${to.path}' AS converted KEY $key;")
            db.rawExecSQL("SELECT sqlcipher_export('converted');")
            // Not part of the export. Without it an update of the app finds no version to migrate from.
            db.rawExecSQL("PRAGMA converted.user_version = ${db.version};")
            db.rawExecSQL("DETACH DATABASE converted;")
            db.version to contentOf(db)
        }
        // Closing it writes the journal back. If something else still has it open, more may come.
        check(!LibraryFile.hasOpenJournal(from)) { "The library is still in use" }
        open(to, toKey, SQLiteDatabase.OPEN_READWRITE) { db ->
            val result = db.query("PRAGMA quick_check(1)").use { it.moveToFirst(); it.getString(0) }
            check(result == "ok") { "The copy is damaged" }
            check(db.version == version) { "The copy has another version" }
            check(contentOf(db) == content) { "The copy is not complete" }
            change(db)
        }
        check(!LibraryFile.hasOpenJournal(to)) { "The copy is not written back" }
        LibraryFile.deleteJournals(to)
        RandomAccessFile(to, "rw").use { it.fd.sync() }
    }

    /** Hidden values of a plain library that nobody has open. */
    fun rowsOf(file: File, prefix: String): Map<String, String> = open(file, null, SQLiteDatabase.OPEN_READONLY) {
        if (LibraryFile.hasHidden(it)) LibraryRows.all(it, prefix) else emptyMap()
    }

    /** The number of rows of every table. Of what exists nowhere else, more: the settings themselves, and how large each part of a picture is. */
    private fun contentOf(db: SQLiteDatabase): Map<String, Any> {
        val tables = db.query("SELECT name FROM sqlite_master WHERE type = 'table'").use { all(it) { getString(0) } }
        val rows = tables.associateWith<String, Any> { table ->
            db.query("SELECT count(*) FROM \"$table\"").use { it.moveToFirst(); it.getLong(0) }
        }
        fun more(table: String, sql: String, row: Cursor.() -> Any) = if (table in tables) mapOf("$table: content" to db.query(sql).use { all(it, row) }) else emptyMap()
        return rows + more("hidden_values", "SELECT name, value FROM hidden_values ORDER BY name") { getString(0) to getString(1) } +
            more("pictures", "SELECT id, part, length(bytes) FROM pictures ORDER BY id, part") { Triple(getString(0), getInt(1), getLong(2)) }
    }

    private fun <T : Any> all(cursor: Cursor, row: Cursor.() -> T): List<T> = generateSequence { if (cursor.moveToNext()) cursor.row() else null }.toList()
}
