package com.opensource.i2pradio.recording

import android.content.Context
import android.content.SharedPreferences
import com.opensource.i2pradio.utils.OldSettings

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
    fun read(): String? = (prefs ?: OldSettings.open(context, file))?.also { prefs = it }?.getString(entry, null)

    /**
     * Whether [text] is what the file on the disk holds, as far as is known.
     * @throws Exception as [read]
     */
    @Synchronized
    fun holds(text: String): Boolean = !isBehind && read() == text

    /**
     * Never throws. A file that is damaged is made anew, but not while the key of the phone is out of
     * reach: a new key would shut the other files that need it, see [OldSettings].
     * @return false if it can't be saved. What is on the disk is then out of date or gone.
     */
    @Synchronized
    fun write(text: String): Boolean = try {
        put(text)
    } catch (e: Exception) {
        log("can't be written", e)
        try {
            if (!OldSettings.canReplace(context, file)) return false
            log("is made anew", e)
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
        return (prefs ?: OldSettings.openOrCreate(context, file).also { prefs = it }).edit().putString(entry, text).commit().also { isBehind = !it }
    }

    // Not the message, it can quote the content.
    fun log(what: String, e: Exception) {
        android.util.Log.e("DeviceKeyFile", "$file $what: ${e.javaClass.simpleName}")
    }
}
