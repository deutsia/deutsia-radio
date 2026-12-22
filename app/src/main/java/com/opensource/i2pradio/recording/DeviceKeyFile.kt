package com.opensource.i2pradio.recording

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/**
 * One text in a file that is encrypted with a key of this device, so that code which runs
 * without the user can read it. Slow at first use. Call it off the main thread.
 *
 * There must be only one for each file, because two that create the file at the same time
 * would each make a key for it.
 */
internal class DeviceKeyFile(private val context: Context, private val file: String, private val entry: String) {

    private var prefs: SharedPreferences? = null
    /** Android changes its copy in memory first, and keeps that also if the file can't be written. */
    private var isBehind = false

    /**
     * Null if nothing was ever written.
     * @throws Exception if the file is damaged or its key can't be used, maybe only for now
     */
    @Synchronized
    fun read(): String? = open().getString(entry, null)

    /**
     * Whether [text] is what the file on the disk holds, as far as is known.
     * @throws Exception as [read]
     */
    @Synchronized
    fun holds(text: String): Boolean = !isBehind && read() == text

    /**
     * Never throws. A file that is damaged, or whose key is gone, is made anew.
     * @return false if it can't be saved. What is on the disk is then out of date or gone.
     */
    @Synchronized
    fun write(text: String): Boolean = try {
        put(text)
    } catch (e: Exception) {
        log("can't be written and is made anew", e)
        try {
            prefs = null
            context.deleteSharedPreferences(file)
            put(text)
        } catch (e: Exception) {
            log("can't be saved", e)
            false
        }
    }

    // All in one entry. Listing or clearing entries decrypts each of them, and fails if one is damaged.
    private fun put(text: String): Boolean {
        isBehind = true
        return open().edit().putString(entry, text).commit().also { isBehind = !it }
    }

    // Not the message, it can quote the content.
    fun log(what: String, e: Exception) {
        android.util.Log.e("DeviceKeyFile", "$file $what: ${e.javaClass.simpleName}")
    }

    private fun open(): SharedPreferences = prefs ?: synchronized(keyLock) {
        EncryptedSharedPreferences.create(
            context,
            file,
            MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }.also { prefs = it }

    private companion object {
        /** All files share the key of the device, which the first one creates. */
        val keyLock = Any()
    }
}
