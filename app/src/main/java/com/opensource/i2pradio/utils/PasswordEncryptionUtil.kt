package com.opensource.i2pradio.utils

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import java.security.GeneralSecurityException
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Utility class for encrypting and decrypting passwords.
 * Uses Android Jetpack Security library with AES-256-GCM encryption.
 *
 * SECURITY FIXES APPLIED:
 * ✓ Fixed non-standard SecretKey implementation (use SecretKeySpec)
 * ✓ Fixed Base64 flags (NO_WRAP instead of DEFAULT)
 * ✓ Proper encryption detection with GCM verification
 * ✓ Safe migration logic with actual decryption test
 * ✓ Proper error handling with user notification
 * ✓ Memory wiping for sensitive data
 * ✓ AEAD with Additional Authenticated Data (AAD)
 * ✓ Specific exception handling
 *
 * This provides two encryption methods:
 * 1. EncryptedSharedPreferences for global settings
 * 2. Direct encryption/decryption for database fields
 */
object PasswordEncryptionUtil {
    private const val KEY_CUSTOM_PROXY_PASSWORD = "custom_proxy_password"

    // For database field encryption
    private const val KEY_OF_DATABASE = "db_encryption_key"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val KEY_SIZE = 256
    private const val GCM_IV_LENGTH = 12
    private const val GCM_TAG_LENGTH = 128

    // AAD context identifier (prevents ciphertext swapping)
    private const val AAD_CONTEXT = "deutsia-radio-password-v1"

    /**
     * Exception thrown when password decryption fails
     */
    class PasswordDecryptionException(message: String, cause: Throwable? = null) :
        Exception(message, cause)

    /** Encrypted with a key that is gone: see [replaceUnreadable], or only the library was restored. */
    internal class LostPasswordException(cause: Throwable) : OldSettings.UnreadableException("The key of this password is gone", cause)

    // The login of the proxy that is in use is in memory anyway, in its HTTP client.
    @Volatile private var customProxyPassword: String? = null

    private var cachedPrefs: SharedPreferences? = null

    private const val PREFERENCES = "DeutsiaRadioPrefs"
    /** The file that counts instead of [OldSettings.PROXY]. The name of its key is the same. */
    private const val KEY_OWN_FILE = "proxy_passwords_file"

    private fun preferences(context: Context) = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
    private fun ownFile(context: Context): String? = preferences(context).getString(KEY_OWN_FILE, null)

    private fun open(context: Context): SharedPreferences? =
        ownFile(context).let { if (it == null) OldSettings.open(context, OldSettings.PROXY) else OldSettings.open(context, it, it) }

    /**
     * A new file with a key of its own, which counts from now on. The one before stays on the disk as it is. So does the key
     * that it shares with other files.
     * @throws OldSettings.UnreadableException
     */
    private fun makeOwn(context: Context): SharedPreferences {
        val file = "${OldSettings.PROXY}_${java.util.UUID.randomUUID().toString().take(8)}"
        val made = OldSettings.openOrCreate(context, file, file, others = emptyList())
        if (!preferences(context).edit().putString(KEY_OWN_FILE, file).commit()) {
            preferences(context).edit().remove(KEY_OWN_FILE).commit()
            context.deleteSharedPreferences(file)
            throw OldSettings.UnreadableException("The name of $file can't be stored")
        }
        customProxyPassword = null
        cachedPrefs = made
        return made
    }

    enum class Look { READABLE, READABLE_AGAIN, UNREADABLE }

    /** Whether what is stored can be read. The Keystore gets some time. Not on the main thread. */
    fun lookAgain(context: Context): Look {
        if (isReadable(context)) return Look.READABLE
        for (pause in listOf(100L, 500L, 1500L)) {
            Thread.sleep(pause)
            if (isReadable(context)) return Look.READABLE_AGAIN
        }
        return Look.UNREADABLE
    }

    @Synchronized
    private fun isReadable(context: Context): Boolean = try {
        settings(context)?.read(KEY_OF_DATABASE)
        true
    } catch (e: OldSettings.UnreadableException) {
        false
    }

    /**
     * Only if the user wants it, or if their key is lost for sure: begin anew without the passwords that can't be read. They are not deleted.
     * @return whether new ones can be stored now
     */
    @Synchronized
    fun replaceUnreadable(context: Context): Boolean = isReadable(context) || try {
        makeOwn(context.applicationContext)
        true
    } catch (e: OldSettings.UnreadableException) {
        android.util.Log.e("PasswordEncryption", "The passwords can't be replaced: ${e.javaClass.simpleName}")
        false
    }

    /**
     * Null if nothing was ever stored. Opened only once: that asks the Android Keystore, which is slow.
     * @throws OldSettings.UnreadableException
     */
    @Synchronized
    private fun settings(context: Context): SharedPreferences? =
        cachedPrefs ?: open(context.applicationContext)?.also { cachedPrefs = it }

    @Synchronized
    private fun settingsToWrite(context: Context): SharedPreferences = settings(context) ?: context.applicationContext.let { app ->
        val own = ownFile(app)
        when {
            own != null -> OldSettings.openOrCreate(app, own, own, others = emptyList())
            OldSettings.canReplace(app, OldSettings.PROXY) -> OldSettings.openOrCreate(app, OldSettings.PROXY)
            // Other files need the shared key, and it is out of reach
            else -> makeOwn(app)
        }.also { cachedPrefs = it }
    }

    private fun SharedPreferences.read(entry: String): String? = try {
        getString(entry, null)
    } catch (e: SecurityException) {
        throw OldSettings.UnreadableException("$entry is damaged", e)
    }

    // ===== Global Proxy Password (EncryptedSharedPreferences) =====

    /**
     * Save the global custom proxy password securely
     * @return whether it is on the disk. It can't be stored if the Keystore does not answer or the storage is full.
     */
    @Synchronized
    fun saveCustomProxyPassword(context: Context, password: String): Boolean {
        customProxyPassword = null
        return try {
            // Nothing to forget if there is no file
            val settings = if (password.isEmpty()) settings(context) else settingsToWrite(context)
            settings?.edit()?.putString(KEY_CUSTOM_PROXY_PASSWORD, password)?.commit() ?: true
        } catch (e: OldSettings.UnreadableException) {
            android.util.Log.e("PasswordEncryption", "The proxy password can't be stored: ${e.javaClass.simpleName}")
            false
        }
    }

    /**
     * Retrieve the global custom proxy password. Decrypted only once, because the route of
     * every logo behind that proxy asks for it while a list scrolls.
     *
     * Empty if it can't be read. The proxy then refuses the login, and nothing goes around it.
     */
    fun getCustomProxyPassword(context: Context): String = getCustomProxyPasswordOrNull(context) ?: ""

    /** As [getCustomProxyPassword], but null if it can't be read, for whoever would store the result. */
    fun getCustomProxyPasswordOrNull(context: Context): String? = customProxyPassword ?: synchronized(this) {
        customProxyPassword ?: try {
            (settings(context)?.read(KEY_CUSTOM_PROXY_PASSWORD) ?: "").also { customProxyPassword = it }
        } catch (e: OldSettings.UnreadableException) {
            android.util.Log.e("PasswordEncryption", "The proxy password can't be read: ${e.javaClass.simpleName}")
            null
        }
    }

    /** Whether [forgetCustomProxyPassword] may have something to do. */
    @Synchronized
    fun mayHaveCustomProxyPassword(context: Context): Boolean = try {
        settings(context)?.contains(KEY_CUSTOM_PROXY_PASSWORD) == true
    } catch (e: Exception) {
        true
    }

    /** An encrypted library has it now. The file stays, because the key for the logins of the stations is in it too. @return whether it is gone */
    @Synchronized
    fun forgetCustomProxyPassword(context: Context): Boolean {
        customProxyPassword = null
        return try {
            settings(context)?.edit()?.remove(KEY_CUSTOM_PROXY_PASSWORD)?.commit() ?: true
        } catch (e: Exception) {
            android.util.Log.w("PasswordEncryption", "The proxy password stays for now: ${e.javaClass.simpleName}")
            false
        }
    }

    /**
     * What was there before [makeOwn] may be readable again, and nobody looks at it any more. Only the password of the proxy goes: the
     * other key may be the only one for old logins of stations. If a file can't be read now, the next login tries again.
     */
    @Synchronized
    fun forgetReplaced(context: Context) {
        val own = ownFile(context) ?: return
        val name = Regex("${OldSettings.PROXY}(_[0-9a-f]{8})?")
        val replaced = java.io.File(context.dataDir, "shared_prefs").list().orEmpty().map { it.substringBefore(".xml") }.filter { it != own && name.matches(it) }
        for (file in replaced.distinct()) try {
            val settings = if (file == OldSettings.PROXY) OldSettings.open(context, file) else OldSettings.open(context, file, file)
            if (settings?.contains(KEY_CUSTOM_PROXY_PASSWORD) == true) settings.edit().remove(KEY_CUSTOM_PROXY_PASSWORD).commit()
        } catch (e: Exception) {
            android.util.Log.w("PasswordEncryption", "An old proxy password stays for now: ${e.javaClass.simpleName}")
        }
    }

    // ===== Database Field Encryption (for per-station passwords) =====

    /**
     * Get the encryption key for database fields
     * This is stored in EncryptedSharedPreferences for security
     *
     * FIXED: Now uses SecretKeySpec instead of anonymous SecretKey object
     *
     * @return null if there is none and [create] is false
     * @throws OldSettings.UnreadableException also if a new one can't be stored
     */
    @Synchronized
    private fun getDatabaseEncryptionKey(context: Context, create: Boolean): SecretKey? {
        val prefs = (if (create) settingsToWrite(context) else settings(context)) ?: return null
        val keyString = prefs.read(KEY_OF_DATABASE)

        return if (keyString != null) {
            // Decode existing key
            val keyBytes = Base64.decode(keyString, Base64.NO_WRAP)
            try {
                // Use standard SecretKeySpec instead of anonymous object
                SecretKeySpec(keyBytes, "AES")
            } finally {
                // Wipe sensitive data from memory
                keyBytes.fill(0)
            }
        } else if (!create) {
            null
        } else {
            // Generate new key
            val keyGenerator = KeyGenerator.getInstance("AES")
            keyGenerator.init(KEY_SIZE)
            val key = keyGenerator.generateKey()

            // Save key for future use
            val keyBytes = key.encoded
            val keyString = Base64.encodeToString(keyBytes, Base64.NO_WRAP) // FIXED: NO_WRAP
            val isStored = prefs.edit().putString(KEY_OF_DATABASE, keyString).commit()

            // Wipe sensitive data
            keyBytes.fill(0)

            if (!isStored) {
                // It is in memory all the same, and must not be used from there
                prefs.edit().remove(KEY_OF_DATABASE).commit()
                throw OldSettings.UnreadableException("The key of the passwords can't be stored")
            }

            key
        }
    }

    /**
     * Encrypt a password for storage in the database
     * Returns Base64-encoded encrypted data with IV prepended
     * Format: [IV(12 bytes)][Encrypted Data][Auth Tag(16 bytes)]
     *
     * FIXED: Uses NO_WRAP for Base64, adds AAD for context binding
     * @throws OldSettings.UnreadableException if there is no key that can be read again later
     */
    fun encryptPassword(context: Context, plaintext: String): String {
        if (plaintext.isEmpty()) return ""

        val plaintextBytes = plaintext.toByteArray(Charsets.UTF_8)

        return try {
            val key = getDatabaseEncryptionKey(context, create = true)
            val cipher = Cipher.getInstance(TRANSFORMATION)

            // Generate random IV
            val iv = ByteArray(GCM_IV_LENGTH)
            java.security.SecureRandom().nextBytes(iv)

            val gcmSpec = GCMParameterSpec(GCM_TAG_LENGTH, iv)
            cipher.init(Cipher.ENCRYPT_MODE, key, gcmSpec)

            // Add Additional Authenticated Data to bind ciphertext to context
            cipher.updateAAD(AAD_CONTEXT.toByteArray(Charsets.UTF_8))

            val encryptedBytes = cipher.doFinal(plaintextBytes)

            // Combine IV + encrypted data
            val combined = iv + encryptedBytes

            // FIXED: Use NO_WRAP instead of DEFAULT
            val result = Base64.encodeToString(combined, Base64.NO_WRAP)

            // Wipe sensitive data
            encryptedBytes.fill(0)
            combined.fill(0)

            result
        } catch (e: GeneralSecurityException) {
            throw RuntimeException("Failed to encrypt password", e)
        } finally {
            // Wipe plaintext from memory
            plaintextBytes.fill(0)
        }
    }

    /**
     * Decrypt a password from the database
     * Expects Base64-encoded data with IV prepended
     *
     * FIXED: Uses NO_WRAP for Base64, specific exception handling, AAD verification
     * @throws PasswordDecryptionException if decryption fails
     * @throws OldSettings.UnreadableException if the key can't be read, maybe only for now
     */
    fun decryptPassword(context: Context, encrypted: String): String {
        if (encrypted.isEmpty()) return ""

        return try {
            val combined = Base64.decode(encrypted, Base64.NO_WRAP) // FIXED: NO_WRAP

            // Validate minimum length
            if (combined.size < GCM_IV_LENGTH + 16) { // IV + at least auth tag
                throw PasswordDecryptionException("Encrypted data too short")
            }

            // Extract IV and encrypted data
            val iv = combined.copyOfRange(0, GCM_IV_LENGTH)
            val encryptedBytes = combined.copyOfRange(GCM_IV_LENGTH, combined.size)

            val key = getDatabaseEncryptionKey(context, create = false)
                ?: throw PasswordDecryptionException("There is no key")
            val cipher = Cipher.getInstance(TRANSFORMATION)

            val gcmSpec = GCMParameterSpec(GCM_TAG_LENGTH, iv)
            cipher.init(Cipher.DECRYPT_MODE, key, gcmSpec)

            // Verify Additional Authenticated Data
            cipher.updateAAD(AAD_CONTEXT.toByteArray(Charsets.UTF_8))

            val decryptedBytes = try {
                cipher.doFinal(encryptedBytes)
            } catch (e: AEADBadTagException) {
                // GCM auth tag verification failed - data corrupted or tampered
                throw PasswordDecryptionException("Password data corrupted or tampered", e)
            }

            val result = String(decryptedBytes, Charsets.UTF_8)

            // Wipe sensitive data
            decryptedBytes.fill(0)
            combined.fill(0)
            encryptedBytes.fill(0)

            result
        } catch (e: PasswordDecryptionException) {
            // Re-throw our custom exception
            throw e
        } catch (e: IllegalArgumentException) {
            // Base64 decode failed
            throw PasswordDecryptionException("Invalid encrypted password format", e)
        } catch (e: GeneralSecurityException) {
            // Other crypto errors
            throw PasswordDecryptionException("Failed to decrypt password", e)
        }
    }

    /**
     * Safely decrypt a password, returning empty string on failure
     * Use this when you want to handle decryption failures gracefully
     * For critical operations, use decryptPassword() which throws exceptions
     */
    fun decryptPasswordSafe(context: Context, encrypted: String): String {
        return try {
            decryptPassword(context, encrypted)
        } catch (e: PasswordDecryptionException) {
            android.util.Log.e("PasswordEncryption", "Failed to decrypt password: ${e.javaClass.simpleName}")
            ""
        } catch (e: OldSettings.UnreadableException) {
            android.util.Log.e("PasswordEncryption", "The key can't be read: ${e.javaClass.simpleName}")
            ""
        }
    }

    /**
     * Check if a password string is encrypted by attempting decryption
     *
     * FIXED: Actually verifies GCM decryption instead of just checking length
     *
     * @throws OldSettings.UnreadableException if nobody can tell. An encrypted password must not be
     *   encrypted again, or be sent to a proxy, because of that.
     */
    fun isEncrypted(context: Context, password: String): Boolean {
        if (password.isEmpty()) return false

        return try {
            // Attempt to decrypt - if successful, it's encrypted
            decryptPassword(context, password)
            true
        } catch (e: PasswordDecryptionException) {
            // Its key was left behind, or the library was restored without the settings. It would be sent to the proxy as if somebody had typed it.
            if (looksEncrypted(password)) throw LostPasswordException(e)
            // Decryption failed - not encrypted or corrupted
            false
        } catch (e: OldSettings.UnreadableException) {
            throw e
        } catch (e: Exception) {
            // Any other error - treat as not encrypted
            false
        }
    }

    private fun looksEncrypted(password: String): Boolean = try {
        Base64.decode(password, Base64.NO_WRAP).size > GCM_IV_LENGTH + GCM_TAG_LENGTH / 8
    } catch (e: IllegalArgumentException) {
        false
    }

    /**
     * Migrate a plain-text password to encrypted format
     * This is used during database migration
     *
     * FIXED: Actually tests decryption instead of just checking length
     */
    fun migratePasswordToEncrypted(context: Context, plainPassword: String?): String {
        if (plainPassword.isNullOrEmpty()) return ""

        // Test if already encrypted by attempting decryption
        if (isEncrypted(context, plainPassword)) {
            // Already encrypted, return as-is
            return plainPassword
        }

        // Not encrypted, encrypt it
        return encryptPassword(context, plainPassword)
    }
}
