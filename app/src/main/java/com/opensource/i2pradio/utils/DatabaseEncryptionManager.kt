package com.opensource.i2pradio.utils

import android.content.Context
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.opensource.i2pradio.data.DirectoryCache
import com.opensource.i2pradio.data.RadioDatabase
import net.sqlcipher.database.SQLiteDatabase
import net.sqlcipher.database.SupportFactory
import java.io.File
import java.security.GeneralSecurityException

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
 * - Salt is stored in EncryptedSharedPreferences (hardware-backed)
 * - Database can only be decrypted with correct password
 * - Password changes require database re-keying
 */
object DatabaseEncryptionManager {
    private const val ENCRYPTED_PREFS_NAME = "db_encryption_prefs"
    private const val KEY_DB_ENCRYPTION_ENABLED = "db_encryption_enabled"
    private const val KEY_DB_SALT = "db_salt"  // Changed from KEY_DB_PASSPHRASE

    // What becomes valid together with a finished, converted database file
    private const val KEY_PENDING = "pending_conversion"
    private const val KEY_PENDING_SALT = "pending_salt"  // None: the new file is not encrypted
    private const val KEY_PENDING_PASSWORD_HASH = "pending_password_hash"  // None: the password stays

    @Volatile
    private var sqlCipherInitialized = false

    // Cache EncryptedSharedPreferences to avoid repeated slow initialization
    // MasterKey creation and EncryptedSharedPreferences.create() are expensive operations
    @Volatile
    private var cachedPrefs: android.content.SharedPreferences? = null
    private val prefsLock = Any()

    /**
     * Get or create the master key for encryption
     */
    private fun getMasterKey(context: Context): MasterKey {
        return MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
    }

    /**
     * Get EncryptedSharedPreferences for storing database encryption settings
     * Cached to avoid repeated slow initialization (MasterKey + crypto setup)
     */
    private fun getEncryptedPreferences(context: Context): android.content.SharedPreferences {
        // Fast path - return cached instance
        cachedPrefs?.let { return it }

        // Slow path - create and cache
        synchronized(prefsLock) {
            // Double-check after acquiring lock
            cachedPrefs?.let { return it }

            return try {
                EncryptedSharedPreferences.create(
                    context.applicationContext,  // Use app context to avoid leaks
                    ENCRYPTED_PREFS_NAME,
                    getMasterKey(context.applicationContext),
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
                ).also { cachedPrefs = it }
            } catch (e: GeneralSecurityException) {
                throw RuntimeException("Failed to create EncryptedSharedPreferences", e)
            }
        }
    }

    /**
     * Check if database encryption is enabled
     */
    fun isDatabaseEncryptionEnabled(context: Context): Boolean {
        return getEncryptedPreferences(context)
            .getBoolean(KEY_DB_ENCRYPTION_ENABLED, false)
    }

    /**
     * Get the database passphrase by deriving it from user password
     * This method requires the user's password to decrypt the database
     *
     * @param password The user's app password
     * @return The derived passphrase as ByteArray, or null if encryption is not enabled
     */
    fun getDatabasePassphrase(context: Context, password: String): ByteArray? {
        if (!isDatabaseEncryptionEnabled(context)) {
            return null
        }

        val saltHex = getEncryptedPreferences(context)
            .getString(KEY_DB_SALT, null) ?: return null

        val salt = saltHex.hexToByteArray()

        // Derive encryption key from password + salt
        return PasswordHashUtil.deriveKey(password, salt)
    }

    /**
     * Get SupportFactory for Room database with password-derived encryption
     * Requires user password to derive the encryption key
     *
     * @param password The user's app password
     * @return SupportFactory for encrypted database, or null for unencrypted
     */
    fun getSupportFactory(context: Context, password: String): SupportFactory? {
        val passphrase = getDatabasePassphrase(context, password) ?: return null

        // Use clearPassphrase = false to prevent SupportFactory from automatically
        // clearing the passphrase after first use. This is required for Room which
        // may close and reopen the database multiple times (e.g., for LiveData queries).
        //
        // IMPORTANT: We do NOT clear the passphrase here because SupportFactory holds
        // a reference to the ByteArray. Clearing it would zero out the passphrase that
        // SupportFactory is using, causing "file is not a database" errors when Room
        // reopens the database. The passphrase will remain in memory as long as the
        // SupportFactory instance exists, which is necessary for Room's operation.
        return SupportFactory(passphrase, null, false)
    }

    /**
     * Initialize SQLCipher library
     * This is idempotent - safe to call multiple times, but only loads once
     */
    fun initializeSQLCipher(context: Context) {
        if (!sqlCipherInitialized) {
            synchronized(this) {
                if (!sqlCipherInitialized) {
                    SQLiteDatabase.loadLibs(context)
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

    /** Write the converted copy and make it valid. If this fails, nothing has changed. */
    internal fun prepareConversion(
        context: Context,
        dbName: String,
        oldKey: ByteArray?,
        newKey: ByteArray?,
        newSalt: ByteArray?,
        newPasswordHash: String?
    ) {
        val converted = convertedFile(context, dbName)
        try {
            deleteWithJournals(converted)
            exportDatabase(context.getDatabasePath(dbName), oldKey, converted, newKey)
            val isStored = getEncryptedPreferences(context)
                .edit()
                .putBoolean(KEY_PENDING, true)
                .putString(KEY_PENDING_SALT, newSalt?.toHexString())
                .putString(KEY_PENDING_PASSWORD_HASH, newPasswordHash)
                .commit()
            check(isStored) { "Failed to store the new encryption settings" }
        } catch (e: Exception) {
            android.util.Log.e("DatabaseEncryption", "Failed to convert database", e)
            abandonConversion(context, converted)
            throw e
        }
    }

    /**
     * Complete a conversion that [prepareConversion] has made valid, and remove what is left of one
     * that never got that far. Call it at the start of the app, before anything opens the database.
     *
     * @return false if the file could not be replaced. The old file, key and password stay valid.
     */
    fun finishConversion(context: Context, dbName: String): Boolean {
        val prefs = getEncryptedPreferences(context)
        val dbFile = context.getDatabasePath(dbName)
        val converted = convertedFile(context, dbName)
        if (!prefs.getBoolean(KEY_PENDING, false)) {
            deleteWithJournals(converted)
            forgetLists(context)
            return true
        }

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

        val salt = prefs.getString(KEY_PENDING_SALT, null)
        val passwordHash = prefs.getString(KEY_PENDING_PASSWORD_HASH, null)
        val isPasswordStored = passwordHash == null || BiometricAuthManager.storePasswordHash(context, passwordHash)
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

    private fun android.content.SharedPreferences.Editor.removePending() =
        remove(KEY_PENDING).remove(KEY_PENDING_SALT).remove(KEY_PENDING_PASSWORD_HASH)

    private fun abandonConversion(context: Context, converted: File) {
        // If this cannot be written the copy may still be valid, so the next start decides
        if (getEncryptedPreferences(context).edit().removePending().commit()) deleteWithJournals(converted)
    }

    private fun convertedFile(context: Context, dbName: String) = File("${context.getDatabasePath(dbName)}.converted")

    /** A null key stands for a file that is not encrypted. */
    private fun exportDatabase(from: File, fromKey: ByteArray?, to: File, toKey: ByteArray?) {
        val db = if (fromKey == null) {
            SQLiteDatabase.openOrCreateDatabase(from.path, "", null, null)
        } else {
            // Raw bytes, as SupportFactory does it for Room
            SQLiteDatabase.openOrCreateDatabase(from.path, fromKey, null, null)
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
