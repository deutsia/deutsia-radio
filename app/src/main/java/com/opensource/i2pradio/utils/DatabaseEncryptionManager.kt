package com.opensource.i2pradio.utils

import android.content.Context
import android.content.SharedPreferences
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import com.opensource.i2pradio.data.DirectoryCache
import com.opensource.i2pradio.data.RadioDatabase
import net.zetetic.database.DatabaseErrorHandler
import net.zetetic.database.sqlcipher.SQLiteDatabase
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * Manager for optional database-level encryption using SQLCipher.
 *
 * Provides functionality to:
 * - Enable/disable database encryption with password-derived keys
 * - Derive encryption keys from user password using PBKDF2
 * - Migrate between encrypted and unencrypted databases
 * - Re-key database when password changes
 * - Use hardware-backed keystore for salt storage
 *
 * SECURITY MODEL:
 * - Database encryption key is derived from user's app password
 * - Salt is stored in EncryptedSharedPreferences (hardware-backed), see [OldSettings]
 * - Database can only be decrypted with correct password
 * - Password changes require database re-keying
 */
object DatabaseEncryptionManager {
    private const val KEY_DB_ENCRYPTION_ENABLED = "db_encryption_enabled"
    private const val KEY_DB_SALT = "db_salt"  // Changed from KEY_DB_PASSPHRASE

    // What becomes valid together with a finished, converted database file
    private const val KEY_PENDING = "pending_conversion"
    private const val KEY_PENDING_SALT = "pending_salt"  // None: the new file is not encrypted
    private const val KEY_PENDING_PASSWORD_HASH = "pending_password_hash"  // None: the password stays

    @Volatile
    private var sqlCipherInitialized = false

    @Volatile
    private var cachedPrefs: SharedPreferences? = null

    /**
     * Null if there are none, because the library was never encrypted. Opening them is slow, but only once.
     * @throws OldSettings.UnreadableException
     */
    private fun settings(context: Context): SharedPreferences? =
        cachedPrefs ?: OldSettings.open(context.applicationContext, OldSettings.DATABASE)?.also { cachedPrefs = it }

    private fun settingsToWrite(context: Context): SharedPreferences =
        cachedPrefs ?: OldSettings.openOrCreate(context.applicationContext, OldSettings.DATABASE).also { cachedPrefs = it }

    /** A damaged entry is as bad as a damaged file. */
    private fun <T> SharedPreferences.read(get: SharedPreferences.() -> T): T = try {
        get()
    } catch (e: RuntimeException) {
        throw OldSettings.UnreadableException("The settings of the encryption are damaged", e)
    }

    /** Whether the library is encrypted. If the settings can't be read, its file tells. */
    fun isDatabaseEncryptionEnabled(context: Context): Boolean = try {
        settings(context)?.read { getBoolean(KEY_DB_ENCRYPTION_ENABLED, false) } ?: false
    } catch (e: OldSettings.UnreadableException) {
        android.util.Log.e("DatabaseEncryption", "The settings of the encryption can't be read", e)
        try {
            LibraryFile.kindOf(context.getDatabasePath(RadioDatabase.NAME)) == LibraryFile.Kind.ENCRYPTED
        } catch (e: IOException) {
            true
        }
    }

    /**
     * Get the database passphrase by deriving it from user password
     * This method requires the user's password to decrypt the database
     *
     * @param password The user's app password
     * @return The derived passphrase as ByteArray, or null if encryption is not enabled
     * @throws OldSettings.UnreadableException also if the salt is missing. The file must not be opened
     *   without a key then.
     */
    fun getDatabasePassphrase(context: Context, password: String): ByteArray? {
        val settings = settings(context) ?: return null
        if (!settings.read { getBoolean(KEY_DB_ENCRYPTION_ENABLED, false) }) return null
        val saltHex = settings.read { getString(KEY_DB_SALT, null) }
            ?: throw OldSettings.UnreadableException("The library is encrypted, but its salt is missing")

        val salt = saltHex.hexToByteArray()

        // Derive encryption key from password + salt
        return PasswordHashUtil.deriveKey(password, salt)
    }

    /**
     * Initialize SQLCipher library
     * This is idempotent - safe to call multiple times, but only loads once
     */
    fun initializeSQLCipher(context: Context) {
        if (!sqlCipherInitialized) {
            synchronized(this) {
                if (!sqlCipherInitialized) {
                    System.loadLibrary("sqlcipher")
                    sqlCipherInitialized = true
                }
            }
        }
    }

    /**
     * Convert ByteArray to hex string
     */
    private fun ByteArray.toHexString(): String {
        return joinToString("") { "%02x".format(it) }
    }

    /**
     * Convert hex string to ByteArray
     */
    private fun String.hexToByteArray(): ByteArray {
        require(length % 2 == 0) { "Hex string must have even length" }

        return chunked(2)
            .map { it.toInt(16).toByte() }
            .toByteArray()
    }

    /**
     * Encrypt the database, decrypt it, or change its key.
     *
     * The file, its salt and the app password must always fit together, or nobody can open the
     * library again. So the converted copy is written next to the original first. One write to the
     * preferences then makes it valid, and [finishConversion] completes the change, at the next
     * start of the app if this process dies. Until that write nothing has changed.
     *
     * Slow. Call it off the main thread.
     *
     * @param oldPassword the password of the database, null if it is not encrypted
     * @param newPassword the password to encrypt it with, null to decrypt it
     * @param newPasswordHash the app password to store with it, null to keep the current one
     * @param onConverted runs before anything can open the database again. Should end the process,
     *   because screens still hold the old database.
     */
    fun convertDatabase(
        context: Context,
        dbName: String,
        oldPassword: String?,
        newPassword: String?,
        newPasswordHash: String? = null,
        onConverted: () -> Unit
    ) {
        // Derive the keys first: this takes seconds on old phones
        val oldKey = oldPassword?.let {
            getDatabasePassphrase(context, it) ?: throw IllegalStateException("No encryption salt found")
        }
        val newSalt = newPassword?.let { PasswordHashUtil.generateSalt() }
        val newKey = newSalt?.let { PasswordHashUtil.deriveKey(newPassword, it) }
        try {
            RadioDatabase.whileClosed {
                prepareConversion(context, dbName, oldKey, newKey, newSalt, newPasswordHash)
                check(finishConversion(context, dbName)) { "Failed to replace the database file" }
                onConverted()
            }
        } finally {
            oldKey?.fill(0)
            newKey?.fill(0)
        }
    }

    /**
     * Write the converted copy and make it valid. If this fails, nothing has changed.
     * @throws OldSettings.UnreadableException before anything is written: without its salt a copy is worth nothing
     */
    internal fun prepareConversion(
        context: Context,
        dbName: String,
        oldKey: ByteArray?,
        newKey: ByteArray?,
        newSalt: ByteArray?,
        newPasswordHash: String?
    ) {
        val settings = settingsToWrite(context)
        settleConversion(context, dbName, settings)
        val unfinished = unfinishedFile(context, dbName)
        val converted = convertedFile(context, dbName)
        var canBeValid = false
        try {
            initializeSQLCipher(context)
            deleteWithJournals(unfinished)
            deleteWithJournals(converted)
            exportDatabase(context.getDatabasePath(dbName), oldKey, unfinished, newKey)
            RandomAccessFile(unfinished, "rw").use { it.fd.sync() }
            check(unfinished.renameTo(converted)) { "Failed to name the converted database" }
            syncDirectory(converted.parentFile!!)
            canBeValid = true
            val isStored = settings
                .edit()
                .putBoolean(KEY_PENDING, true)
                .putString(KEY_PENDING_SALT, newSalt?.toHexString())
                .putString(KEY_PENDING_PASSWORD_HASH, newPasswordHash)
                .commit()
            check(isStored) { "Failed to store the new encryption settings" }
        } catch (e: Exception) {
            android.util.Log.e("DatabaseEncryption", "Failed to convert database", e)
            deleteWithJournals(unfinished)
            if (canBeValid) abandonConversion(context, converted) else deleteWithJournals(converted)
            throw e
        }
    }

    /**
     * Before another copy gets the name that a pending conversion relies on, none may be pending on the disk.
     * After a write that failed the one in memory says nothing about that, so this always writes, and the
     * whole file is written at once.
     */
    private fun settleConversion(context: Context, dbName: String, settings: SharedPreferences) {
        fun isPending() = settings.read { getBoolean(KEY_PENDING, false) }
        if (isPending()) finishConversion(context, dbName)
        check(!isPending()) { "The last conversion can't be completed" }
        val isStored = settings.edit()
            // Encrypted anew each time, so for Android it is a change
            .putBoolean(KEY_DB_ENCRYPTION_ENABLED, settings.read { getBoolean(KEY_DB_ENCRYPTION_ENABLED, false) })
            .removePending()
            .commit()
        check(isStored) { "Failed to store the encryption settings" }
        // A check in between must not take the new copy for a leftover
        isConversionChecked = true
    }

    @Volatile
    private var isConversionChecked = false

    /**
     * [finishConversion], if it was not possible at the start of the app. Before that nobody knows
     * which file and which password are valid.
     * @throws OldSettings.UnreadableException if it still can't tell, and it matters. A plain library
     *   without a copy beside it is the valid one, whatever the settings say.
     */
    fun checkConversion(context: Context, dbName: String) {
        if (isConversionChecked) return
        try {
            finishConversion(context, dbName)
        } catch (e: OldSettings.UnreadableException) {
            val isPlain = LibraryFile.kindOf(context.getDatabasePath(dbName)) == LibraryFile.Kind.PLAIN
            if (!isPlain || convertedFile(context, dbName).exists()) throw e
        }
    }

    /**
     * Complete a conversion that [prepareConversion] has made valid, and remove what is left of one
     * that never got that far. Call it at the start of the app, before anything opens the database.
     *
     * @return false if the file could not be replaced. The old file, key and password stay valid.
     * @throws OldSettings.UnreadableException if it can't tell which file is valid. Nothing has changed.
     */
    fun finishConversion(context: Context, dbName: String): Boolean {
        deleteWithJournals(unfinishedFile(context, dbName))
        val prefs = settings(context)
        val dbFile = context.getDatabasePath(dbName)
        val converted = convertedFile(context, dbName)
        if (prefs == null || !prefs.read { getBoolean(KEY_PENDING, false) }) {
            // Without the library it can be all there is
            if (dbFile.exists()) deleteWithJournals(converted)
            isConversionChecked = true
            forgetLists(context)
            return true
        }

        val salt = prefs.read { getString(KEY_PENDING_SALT, null) }
        val passwordHash = prefs.read { getString(KEY_PENDING_PASSWORD_HASH, null) }
        isConversionChecked = true

        // If the copy is gone, it has replaced the original already
        if (converted.exists()) {
            // Must not be applied to the new file
            deleteWalFiles(dbFile.path)
            if (!converted.renameTo(dbFile)) {
                android.util.Log.e("DatabaseEncryption", "Failed to replace the database file")
                abandonConversion(context, converted)
                return false
            }
            syncDirectory(dbFile.parentFile!!)
        }

        val isPasswordStored = passwordHash == null || try {
            BiometricAuthManager.storePasswordHash(context, passwordHash)
        } catch (e: OldSettings.UnreadableException) {
            false
        }
        val editor = prefs.edit().putBoolean(KEY_DB_ENCRYPTION_ENABLED, salt != null)
        if (salt != null) editor.putString(KEY_DB_SALT, salt) else editor.remove(KEY_DB_SALT)
        // Otherwise the next start tries again. For now the values in memory are right.
        if (isPasswordStored) editor.removePending()
        editor.commit()
        forgetLists(context)
        android.util.Log.i("DatabaseEncryption", "Database converted, encrypted: ${salt != null}")
        return true
    }

    /** The lists of the directories lie beside the library as plain text. They tell what was looked at. */
    private fun forgetLists(context: Context) {
        if (isDatabaseEncryptionEnabled(context)) DirectoryCache.of(context).clear()
    }

    private fun SharedPreferences.Editor.removePending() =
        remove(KEY_PENDING).remove(KEY_PENDING_SALT).remove(KEY_PENDING_PASSWORD_HASH)

    private fun abandonConversion(context: Context, converted: File) {
        // If this cannot be written the copy may still be valid, so the next start decides
        val isAbandoned = try {
            settings(context)?.edit()?.removePending()?.commit() ?: true
        } catch (e: OldSettings.UnreadableException) {
            false
        }
        if (isAbandoned) deleteWithJournals(converted)
    }

    /** While it is written. Under this name it is never valid. */
    private fun unfinishedFile(context: Context, dbName: String) = File("${context.getDatabasePath(dbName)}.converting")

    private fun convertedFile(context: Context, dbName: String) = File("${context.getDatabasePath(dbName)}.converted")

    /** A null key stands for a file that is not encrypted. */
    private fun exportDatabase(from: File, fromKey: ByteArray?, to: File, toKey: ByteArray?) {
        // The handler of SQLCipher would delete the library
        val keep = DatabaseErrorHandler { _, _ -> android.util.Log.e("DatabaseEncryption", "SQLite reports a damaged library. It is kept.") }
        val db = if (fromKey == null) {
            SQLiteDatabase.openOrCreateDatabase(from.path, "", null, keep)
        } else {
            // Raw bytes, as for Room
            SQLiteDatabase.openOrCreateDatabase(from.path, fromKey, null, keep)
        }
        try {
            // Verify we can read the database
            db.rawExecSQL("SELECT count(*) FROM sqlite_master;")
            // The blob literal must not be put in quotes
            val key = if (toKey == null) "''" else "x'${toKey.toHexString()}'"
            db.rawExecSQL("ATTACH DATABASE '${to.path}' AS converted KEY $key;")
            db.rawExecSQL("SELECT sqlcipher_export('converted');")
            // Not part of the export. Without it an update of the app finds no version to migrate from.
            db.rawExecSQL("PRAGMA converted.user_version = ${db.version};")
            db.rawExecSQL("DETACH DATABASE converted;")
        } finally {
            db.close()
        }
        check(to.exists()) { "Converted database file was not created" }
    }

    /** The new file must be on disk under its name before the preferences rely on it. */
    private fun syncDirectory(directory: File) {
        try {
            val fd = Os.open(directory.path, OsConstants.O_RDONLY, 0)
            try {
                Os.fsync(fd)
            } finally {
                Os.close(fd)
            }
        } catch (e: ErrnoException) {
            android.util.Log.w("DatabaseEncryption", "Failed to sync the database folder", e)
        }
    }

    private fun deleteWithJournals(file: File) {
        file.delete()
        deleteWalFiles(file.path)
    }

    /**
     * Delete WAL and SHM files associated with a database
     * Room uses WAL mode by default, which creates these files
     */
    private fun deleteWalFiles(dbPath: String) {
        try {
            File("$dbPath-wal").delete()
            File("$dbPath-shm").delete()
            File("$dbPath-journal").delete()
        } catch (e: Exception) {
            android.util.Log.w("DatabaseEncryption", "Failed to delete WAL files", e)
        }
    }
}
