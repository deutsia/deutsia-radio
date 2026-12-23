package com.opensource.i2pradio.data

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import com.opensource.i2pradio.utils.CipherFile
import com.opensource.i2pradio.utils.LibraryFile
import net.zetetic.database.DatabaseErrorHandler
import net.zetetic.database.sqlcipher.SQLiteDatabase
import net.zetetic.database.sqlcipher.SQLiteOpenHelper

/**
 * Opens the library without ever deleting it. Android, Room and SQLCipher all delete a file that
 * SQLite calls damaged, and a wrong key looks like damage too.
 *
 * @param onDamage told when SQLite reports damage. What was asked for still fails.
 */
internal class GuardedOpenHelperFactory(
    private val factory: SupportSQLiteOpenHelper.Factory,
    private val onDamage: () -> Unit = {}
) : SupportSQLiteOpenHelper.Factory {

    override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper = OnceOpen(factory.create(
        SupportSQLiteOpenHelper.Configuration.builder(configuration.context)
            .name(configuration.name)
            .callback(Guard(configuration.callback, onDamage))
            .noBackupDirectory(configuration.useNoBackupDirectory)
            .allowDataLossOnRecovery(false)
            .build()
    ))

    /**
     * What was closed stays closed. Room may still ask for it when a late query comes, and SQLite would then make an
     * empty library if the file was moved, or open it with the key of before.
     */
    private class OnceOpen(private val helper: SupportSQLiteOpenHelper) : SupportSQLiteOpenHelper by helper {
        @Volatile
        private var isClosed = false

        override val writableDatabase: SupportSQLiteDatabase
            get() = if (isClosed) throw LibraryLockedException() else helper.writableDatabase
        override val readableDatabase: SupportSQLiteDatabase
            get() = if (isClosed) throw LibraryLockedException() else helper.readableDatabase

        override fun close() {
            isClosed = true
            helper.close()
        }
    }

    private class Guard(
        private val callback: SupportSQLiteOpenHelper.Callback,
        private val onDamage: () -> Unit
    ) : SupportSQLiteOpenHelper.Callback(callback.version) {

        // Runs before the version is read
        override fun onConfigure(db: SupportSQLiteDatabase) {
            LibraryFile.repairVersion(db)
            callback.onConfigure(db)
        }

        override fun onCreate(db: SupportSQLiteDatabase) = callback.onCreate(db)

        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) =
            callback.onUpgrade(db, oldVersion, newVersion)

        override fun onDowngrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = try {
            callback.onDowngrade(db, oldVersion, newVersion)
        } catch (e: IllegalStateException) {
            throw LibraryException(LibraryTrouble.TOO_NEW, e)
        }

        override fun onOpen(db: SupportSQLiteDatabase) = callback.onOpen(db)

        // Without the call to super, which would delete the file
        override fun onCorruption(db: SupportSQLiteDatabase) {
            android.util.Log.e("GuardedOpenHelper", "SQLite reports a damaged library. It is kept.")
            onDamage()
        }
    }
}

/**
 * As SupportOpenHelperFactory of SQLCipher, but damage is reported, and the key is wiped when the library is closed.
 * @param rawKey see [CipherFile.rawKey]. A password would be stretched for every connection. Every library gets a copy.
 */
internal class CipherOpenHelperFactory(private val rawKey: ByteArray) : SupportSQLiteOpenHelper.Factory {
    init {
        require(CipherFile.isRawKey(rawKey)) { "Not a raw key" }
    }

    override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper =
        CipherOpenHelper(configuration.context, configuration.name, configuration.callback, rawKey.copyOf())
}

private class CipherOpenHelper(
    context: Context,
    override val databaseName: String?,
    callback: SupportSQLiteOpenHelper.Callback,
    private val key: ByteArray
) : SupportSQLiteOpenHelper {

    private val helper = object : SQLiteOpenHelper(
        context, databaseName, key, null, callback.version, 0, DatabaseErrorHandler { db, _ -> callback.onCorruption(db) }, null, false
    ) {
        override fun onConfigure(db: SQLiteDatabase) = callback.onConfigure(db)
        override fun onCreate(db: SQLiteDatabase) = callback.onCreate(db)
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = callback.onUpgrade(db, oldVersion, newVersion)
        override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = callback.onDowngrade(db, oldVersion, newVersion)
        override fun onOpen(db: SQLiteDatabase) = callback.onOpen(db)
    }

    override val writableDatabase: SupportSQLiteDatabase get() = helper.writableDatabase
    override val readableDatabase: SupportSQLiteDatabase get() = writableDatabase
    override fun setWriteAheadLoggingEnabled(enabled: Boolean) = helper.setWriteAheadLoggingEnabled(enabled)

    override fun close() {
        helper.close()
        key.fill(0)
    }
}
