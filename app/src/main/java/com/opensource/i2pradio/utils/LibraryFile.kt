package com.opensource.i2pradio.utils

import androidx.sqlite.db.SupportSQLiteDatabase
import java.io.File
import java.io.IOException

/** What the file of the library itself says about it. */
internal object LibraryFile {
    enum class Kind { MISSING, PLAIN, ENCRYPTED }

    private val PLAIN_HEADER = "SQLite format 3\u0000".toByteArray()

    /**
     * Everything that does not begin like a plain database counts as encrypted.
     * @throws IOException if it can't be read
     */
    fun kindOf(file: File): Kind {
        if (!file.exists() || file.length() == 0L) return Kind.MISSING
        val header = ByteArray(PLAIN_HEADER.size)
        var read = 0
        file.inputStream().use {
            while (read < header.size) {
                val count = it.read(header, read, header.size - read)
                if (count < 0) break
                read += count
            }
        }
        return if (read == header.size && header.contentEquals(PLAIN_HEADER)) Kind.PLAIN else Kind.ENCRYPTED
    }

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

    private fun names(db: SupportSQLiteDatabase, sql: String, column: String): Set<String> =
        db.query(sql).use { cursor ->
            val index = cursor.getColumnIndexOrThrow(column)
            buildSet { while (cursor.moveToNext()) add(cursor.getString(index)) }
        }
}
