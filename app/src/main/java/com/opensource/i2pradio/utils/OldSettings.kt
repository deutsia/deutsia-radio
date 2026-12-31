package com.opensource.i2pradio.utils

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import java.io.File
import java.security.KeyStore

/**
 * The only way to the settings files that are encrypted with a key of this phone. All of them
 * share one key of the Android Keystore, under one name.
 *
 * MasterKey.Builder makes a new key under that name when the Keystore says that there is none, and
 * Android says so also when it only has a problem for a moment. The new key replaces the old one,
 * and nobody can read the files again, among them the salt without which an encrypted library stays
 * shut. So nothing here makes a key while there is a file that needs the old one.
 */
internal object OldSettings {
    const val DATABASE = "db_encryption_prefs"
    const val PASSWORD = "encrypted_auth"
    const val PROXY = "encrypted_passwords"

    /** The name of the key, as MasterKey has it. */
    private const val ALIAS = "_androidx_security_master_key_"

    private const val KEYSET_OF_KEYS = "__androidx_security_crypto_encrypted_prefs_key_keyset__"
    private const val KEYSET_OF_VALUES = "__androidx_security_crypto_encrypted_prefs_value_keyset__"

    /** All files that need the key. The last four are those of the scheduled recordings and the alarms. */
    private val FILES = listOf(DATABASE, PASSWORD, PROXY, "scheduled_recordings", "scheduled_recordings_log", "alarm_stations", "settings_for_start")

    /** Those that something is started from while the library is locked. */
    val FOR_STARTS get() = FILES - DATABASE - PASSWORD - PROXY

    /** The file is damaged or its key can't be used, maybe only for now. */
    open class UnreadableException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

    /**
     * Null if there is no such file, or nothing was ever written to it. Never makes one, nor a key. Asks the Keystore, which is slow.
     * @throws UnreadableException
     */
    @Synchronized
    fun open(context: Context, file: String, alias: String = ALIAS): SharedPreferences? {
        val raw = context.getSharedPreferences(file, Context.MODE_PRIVATE)
        val entries = raw.all
        if (holdsNothing(context, file)) return null
        if (entries.isEmpty()) throw UnreadableException("$file is damaged")
        // Without its keysets it would get new ones, and with them maybe a new key.
        if (entries[KEYSET_OF_KEYS] !is String || entries[KEYSET_OF_VALUES] !is String) {
            throw UnreadableException("$file has no keysets")
        }
        return create(context, file, alias)
    }

    /** Whether there is anything in it. Does not ask the Keystore, and can be true for a damaged one. */
    fun exists(context: Context, file: String): Boolean = !holdsNothing(context, file)

    /**
     * Makes the file if there is none, but only if that can't replace the key of another one.
     * @throws UnreadableException
     */
    @Synchronized
    fun openOrCreate(context: Context, file: String, alias: String = ALIAS, others: List<String> = FILES - file): SharedPreferences {
        open(context, file, alias)?.let { return it }
        if (!isKeySafe(context, alias, others)) throw UnreadableException("$file can't be made: the key of the others is out of reach")
        // What is left of it if this was interrupted before
        context.deleteSharedPreferences(file)
        val prefs = try {
            create(context, file, alias)
        } catch (e: UnreadableException) {
            context.deleteSharedPreferences(file)
            throw e
        }
        // Without a working Keystore the library writes the keysets as plain text and says nothing.
        val raw = context.getSharedPreferences(file, Context.MODE_PRIVATE)
        if (listOf(KEYSET_OF_KEYS, KEYSET_OF_VALUES).any { raw.getString(it, null)?.startsWith(ENCRYPTED_KEYSET) != true }) {
            context.deleteSharedPreferences(file)
            throw UnreadableException("$file can't be made: the Keystore does not work")
        }
        return prefs
    }

    /** Whether a damaged file can be made anew without a new key for the others. */
    fun canReplace(context: Context, file: String): Boolean = isKeySafe(context, ALIAS, FILES - file)

    /** The key is there, or nothing needs it yet. */
    private fun isKeySafe(context: Context, alias: String, others: List<String>): Boolean {
        val isNeeded = others.any { !holdsNothing(context, it) }
        return !isNeeded || hasKey(alias) || others.any {
            try { open(context, it, alias) != null } catch (e: UnreadableException) { false }
        }
    }

    private fun hasKey(alias: String): Boolean = try {
        KeyStore.getInstance("AndroidKeyStore").run {
            load(null)
            containsAlias(alias)
        }
    } catch (e: Exception) {
        false
    }

    /**
     * This older way takes the name of the key. For a file with keysets it only looks the key up.
     * @throws UnreadableException
     */
    @Suppress("DEPRECATION")
    private fun create(context: Context, file: String, alias: String): SharedPreferences = try {
        EncryptedSharedPreferences.create(
            file,
            alias,
            context,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    } catch (e: Exception) {
        throw UnreadableException("$file can't be opened", e)
    }

    /**
     * There is no such file, it is empty, or the app ended while it was made: the keysets are written one
     * after the other, and before both are there nothing else is.
     */
    private fun holdsNothing(context: Context, file: String): Boolean {
        val entries = context.getSharedPreferences(file, Context.MODE_PRIVATE).all
        return entries.size == 1 && entries.keys.single().let { it == KEYSET_OF_KEYS || it == KEYSET_OF_VALUES } || isEmptyOnDisk(context, file)
    }

    /** Android shows a file that it can't parse as an empty one. */
    private fun isEmptyOnDisk(context: Context, file: String): Boolean {
        if (context.getSharedPreferences(file, Context.MODE_PRIVATE).all.isNotEmpty()) return false
        val onDisk = File(context.dataDir, "shared_prefs/$file.xml")
        return try {
            !onDisk.exists() || onDisk.readText().let { it.isBlank() || EMPTY.containsMatchIn(it) }
        } catch (e: Exception) {
            false
        }
    }

    private val EMPTY = Regex("<map\\s*(/>|>\\s*</map>)")

    /** How an encrypted keyset begins in hexadecimal: with its second field. A plain one begins with the first. */
    private const val ENCRYPTED_KEYSET = "12"
}
