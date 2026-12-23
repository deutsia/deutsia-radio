package com.opensource.i2pradio.utils

import android.content.Context
import android.util.Base64
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * The lock of the versions up to 1.8.1: a hash of the password, and a salt that makes the password the key of the
 * library. Both lie in [OldSettings]. This only reads them, and in the end makes them useless.
 */
internal object LegacyLock {
    private const val KEY_ENCRYPTED = "db_encryption_enabled"
    private const val KEY_SALT = "db_salt"
    private const val KEY_PASSWORD_HASH = "password_hash"

    // Only builds between 1.8.1 and the key file know these
    private const val KEY_PENDING = "pending_conversion"
    private const val KEY_PENDING_SALT = "pending_salt"  // None: the new file is not encrypted
    private const val KEY_PENDING_PASSWORD_HASH = "pending_password_hash"  // None: the password stays

    /** How often SQLCipher 4 stretches what the app gives it. */
    private const val CIPHER_ROUNDS = 256_000

    fun exists(context: Context): Boolean =
        OldSettings.exists(context, OldSettings.DATABASE) || OldSettings.exists(context, OldSettings.PASSWORD)

    /** @throws OldSettings.UnreadableException */
    fun read(context: Context): OldValues = damagedIsUnreadable {
        val database = OldSettings.open(context, OldSettings.DATABASE)
        val salt = database?.getString(KEY_SALT, null)
        val hash = OldSettings.open(context, OldSettings.PASSWORD)?.getString(KEY_PASSWORD_HASH, null)
        OldValues(database?.getBoolean(KEY_ENCRYPTED, false) ?: false, salt?.hexToBytes(), hash, markOf(salt, hash))
    }

    /** As [read], but the Keystore gets some time. Not on the main thread. */
    fun readPatiently(context: Context): OldValues {
        for (pause in listOf(100L, 500L, 1500L)) {
            try {
                return read(context)
            } catch (e: OldSettings.UnreadableException) {
                Thread.sleep(pause)
            }
        }
        return read(context)
    }

    /** A damaged entry is as bad as a damaged file. */
    private fun <T> damagedIsUnreadable(read: () -> T): T = try {
        read()
    } catch (e: OldSettings.UnreadableException) {
        throw e
    } catch (e: RuntimeException) {
        throw OldSettings.UnreadableException("The old settings are damaged", e)
    }

    private fun markOf(salt: String?, hash: String?): ByteArray =
        MessageDigest.getInstance("SHA-256").digest("${salt.orEmpty()}|${hash.orEmpty()}".toByteArray())

    /** Slow: what the app itself did with the password. */
    fun stretch(password: CharArray, salt: ByteArray): ByteArray = PasswordHashUtil.deriveKey(password, salt)

    /** Slow: what SQLCipher then made of that for the file that begins with [head]. With the result it has nothing left to do. */
    fun fileKey(stretched: ByteArray, head: ByteArray): ByteArray {
        StretchCount.cipher.incrementAndGet()
        return PasswordHashUtil.pbkdf2HmacSha512(stretched, head, CIPHER_ROUNDS)
    }

    /**
     * An old version must not open the library any more. It would take an encrypted one for damaged and delete it. With
     * these settings it refuses every password.
     *
     * @param encrypted the library is encrypted from now on
     * @return the new [OldValues.mark], null if they can't be written
     */
    fun fence(context: Context, encrypted: Boolean): ByteArray? = try {
        damagedIsUnreadable {
            val database = OldSettings.open(context, OldSettings.DATABASE)
            val password = OldSettings.open(context, OldSettings.PASSWORD)
            var salt = database?.getString(KEY_SALT, null)
            var hash = password?.getString(KEY_PASSWORD_HASH, null)
            if (salt != null || database != null && encrypted) salt = random().toHex()
            if (hash != null) hash = listOf(random(), random()).joinToString("$") { Base64.encodeToString(it, Base64.NO_WRAP) }
            val isStored = (database == null || database.edit().run {
                if (encrypted) putBoolean(KEY_ENCRYPTED, true)
                if (salt != null) putString(KEY_SALT, salt)
                commit()
            }) && (hash == null || password!!.edit().putString(KEY_PASSWORD_HASH, hash).commit())
            markOf(salt, hash).takeIf { isStored }
        }
    } catch (e: OldSettings.UnreadableException) {
        // Then an old version can't read them either
        android.util.Log.w("LegacyLock", "The old settings stay as they are", e)
        null
    }

    private fun random() = ByteArray(32).also(SecureRandom()::nextBytes)

    /**
     * Complete a change that a build between 1.8.1 and the key file has begun, and remove what is left of one that
     * never got that far.
     * @throws OldSettings.UnreadableException if it can't tell which file is valid. Nothing has changed then.
     */
    @Throws(IOException::class)
    fun finishConversion(context: Context, library: File) = damagedIsUnreadable {
        val converted = LibraryFile.converted(library)
        val settings = OldSettings.open(context, OldSettings.DATABASE)
        if (settings == null || !settings.getBoolean(KEY_PENDING, false)) {
            // Without the library it can be all there is
            if (library.exists()) LibraryFile.deleteWithJournals(converted)
            return@damagedIsUnreadable
        }
        val salt = settings.getString(KEY_PENDING_SALT, null)
        val passwordHash = settings.getString(KEY_PENDING_PASSWORD_HASH, null)
        // Before the file is replaced: if it can't be read, nothing may change
        val password = passwordHash?.let { OldSettings.openOrCreate(context, OldSettings.PASSWORD) }

        // If the copy is gone, it has replaced the original already
        if (converted.exists()) {
            LibraryFile.deleteJournals(library)
            if (!converted.renameTo(library)) throw IOException("The converted library can't be put in its place")
            syncFolder(library.parentFile!!)
        }
        val isPasswordStored = password?.edit()?.putString(KEY_PASSWORD_HASH, passwordHash)?.commit() ?: true
        settings.edit().run {
            putBoolean(KEY_ENCRYPTED, salt != null)
            if (salt != null) putString(KEY_SALT, salt) else remove(KEY_SALT)
            // Otherwise the next start tries again. For now the values in memory are right.
            if (isPasswordStored) remove(KEY_PENDING).remove(KEY_PENDING_SALT).remove(KEY_PENDING_PASSWORD_HASH)
            commit()
        }
        android.util.Log.i("LegacyLock", "An interrupted change was completed, encrypted: ${salt != null}")
    }
}
