package com.opensource.i2pradio.utils

import androidx.sqlite.db.SupportSQLiteDatabase
import java.io.File
import java.io.IOException

/** What the file of the library itself says about it. */
internal object LibraryFile {
    enum class Kind { MISSING, PLAIN, ENCRYPTED }

    private val PLAIN_HEADER = "SQLite format 3\u0000".toByteArray()

    /** So many bytes tell one library from another: the plain header, or the salt of SQLCipher. */
    const val HEAD = 16

    /**
     * Everything that does not begin like a plain database counts as encrypted.
     * @throws IOException if it can't be read
     */
    fun kindOf(file: File): Kind = kindOf(headOf(file))

    fun kindOf(head: ByteArray?): Kind = when {
        head == null -> Kind.MISSING
        head.contentEquals(PLAIN_HEADER) -> Kind.PLAIN
        else -> Kind.ENCRYPTED
    }

    /**
     * How the file begins. A shorter one is filled up so that it does not look like a plain library. Null if there is none, or an empty one.
     * @throws IOException if it can't be read
     */
    fun headOf(file: File): ByteArray? {
        if (!file.exists() || file.length() == 0L) return null
        val head = ByteArray(HEAD) { -1 }
        file.inputStream().use {
            var read = 0
            while (read < head.size) {
                val count = it.read(head, read, head.size - read)
                if (count < 0) break
                read += count
            }
        }
        return head
    }

    /** The journals of a database. What is in the first one is not in the file yet. */
    private val JOURNALS = listOf("-wal", "-shm", "-journal")

    fun hasOpenJournal(file: File) = File("${file.path}-wal").length() > 0

    /** Where Android does without the first one, on phones with little memory. It holds what the file was before a change. */
    fun hasRollbackJournal(file: File) = File("${file.path}-journal").length() > 0

    /** They must not be applied to another file under the same name. */
    fun deleteJournals(file: File) = JOURNALS.forEach { File(file.path + it).delete() }

    fun deleteWithJournals(file: File) {
        file.delete()
        deleteJournals(file)
    }

    /** The converted copy while it is written. Under this name it is never valid. */
    fun unfinished(library: File) = File("${library.path}.converting")

    /** The complete copy, until it replaces the library. */
    fun converted(library: File) = File("${library.path}.converted")

    /**
     * Up to 1.8.1 the version was lost when a library was encrypted or decrypted. Room takes such a
     * library for a new one, and can't open it if tables or columns are missing. The columns tell
     * which version it is.
     */
    fun repairVersion(db: SupportSQLiteDatabase) {
        if (db.version != 0) return
        val tables = names(db, "SELECT name FROM sqlite_master WHERE type = 'table'", "name")
        if ("radio_stations" !in tables) return
        val version = versionOf(tables, names(db, "PRAGMA table_info(radio_stations)", "name"))
        android.util.Log.w("LibraryFile", "The library had lost its version, it is $version")
        db.version = version
    }

    internal fun versionOf(tables: Set<String>, columns: Set<String>): Int = when {
        "hidden_values" in tables -> 12
        "scheduled_recordings" in tables -> 11
        "displayOrder" in columns -> 10
        "hlsHint" in columns -> 9
        // 7 only added an index, which is made if it is missing, and 8 changed nothing
        "customProxyProtocol" in columns -> 6
        "browse_history" in tables -> 5
        "source" in columns -> 4
        "isLiked" in columns -> 3
        "proxyType" in columns -> 2
        else -> 1
    }

    /** One of an old version has no table for hidden values. */
    fun hasHidden(db: SupportSQLiteDatabase): Boolean = "hidden_values" in names(db, "SELECT name FROM sqlite_master WHERE type = 'table'", "name")

    private fun names(db: SupportSQLiteDatabase, sql: String, column: String): Set<String> =
        db.query(sql).use { cursor ->
            val index = cursor.getColumnIndexOrThrow(column)
            buildSet { while (cursor.moveToNext()) add(cursor.getString(index)) }
        }
}
