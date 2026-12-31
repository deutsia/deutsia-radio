package com.opensource.i2pradio.recording

import android.content.Context
import android.content.SharedPreferences
import com.opensource.i2pradio.utils.OldSettings
import java.io.File
import java.util.UUID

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
    fun read(): String? = (prefs ?: open())?.also { prefs = it }?.getString(entry, null)

    /**
     * Whether [text] is what the file on the disk holds, as far as is known.
     * @throws Exception as [read]
     */
    @Synchronized
    fun holds(text: String): Boolean = !isBehind && read() == text

    /**
     * Never throws. A file that is damaged is made anew. While the key of the phone is out of reach, that is
     * one with a key of its own: a new shared key would shut the other files that need it, see [OldSettings].
     * @return false if it can't be saved. What is on the disk is then out of date or gone.
     */
    @Synchronized
    fun write(text: String): Boolean = try {
        put(text)
    } catch (e: Exception) {
        log("can't be written", e)
        try {
            if (ownFile() != null || !OldSettings.canReplace(context, file)) return makeOwn(text)
            log("is made anew", e)
            prefs = null
            context.deleteSharedPreferences(file)
            put(text)
        } catch (e: Exception) {
            log("can't be saved", e)
            false
        }
    }

    fun exists(): Boolean = OldSettings.exists(context, file) || ownFile() != null

    /** Also what is in memory. */
    @Synchronized
    fun delete() {
        sweep(context, file)
        if (!exists()) return
        prefs = null
        isBehind = false
        val own = ownFile()
        context.deleteSharedPreferences(file)
        if (own == null) return
        context.deleteSharedPreferences(own)
        settings.edit().remove("${file}_file").commit()
    }

    // All in one entry. Listing or clearing entries decrypts each of them, and fails if one is damaged.
    private fun put(text: String): Boolean {
        isBehind = true
        return (prefs ?: (open() ?: OldSettings.openOrCreate(context, file)).also { prefs = it }).edit().putString(entry, text).commit().also { isBehind = !it }
    }

    private val settings get() = context.getSharedPreferences("DeutsiaRadioPrefs", Context.MODE_PRIVATE)

    /** The file that counts instead of [file]. The name of its key is the same. */
    private fun ownFile(): String? = settings.getString("${file}_file", null)

    private fun open(): SharedPreferences? =
        ownFile().let { if (it == null) OldSettings.open(context, file) else OldSettings.open(context, it, it) }

    private fun makeOwn(text: String): Boolean = synchronized(making) {
        val before = ownFile()
        val own = "${file}_${UUID.randomUUID().toString().take(8)}"
        var isMade = false
        try {
            prefs = OldSettings.openOrCreate(context, own, own, others = emptyList())
            isMade = put(text) && settings.edit().putString("${file}_file", own).commit()
        } finally {
            if (!isMade) {
                prefs = null
                isBehind = true
                settings.edit().putString("${file}_file", before).commit()
                context.deleteSharedPreferences(own)
            }
        }
        // Nobody reads the old one again, and it would keep the others from being made anew.
        if (isMade) context.deleteSharedPreferences(before ?: file)
        isMade
    }

    // Not the message, it can quote the content.
    fun log(what: String, e: Exception) {
        android.util.Log.e("DeviceKeyFile", "$file $what: ${e.javaClass.simpleName}")
    }

    companion object {
        /** Held as long as a new file is there that the settings don't name yet. */
        private val making = Any()

        /** When the app starts. */
        fun sweepAll(context: Context) = OldSettings.FOR_STARTS.forEach { sweep(context, it) }

        /** If the app dies in [makeOwn], a file is left that nobody reads. The key of the phone would still open it. */
        internal fun sweep(context: Context, file: String): Unit = synchronized(making) {
            val own = context.getSharedPreferences("DeutsiaRadioPrefs", Context.MODE_PRIVATE).getString("${file}_file", null)
            val there = File(context.dataDir, "shared_prefs").list().orEmpty().map { it.substringBefore(".xml") }.toSet()
            val name = Regex("${file}_[0-9a-f]{8}")
            there.filter { it != own && name.matches(it) || it == file && own in there }.forEach(context::deleteSharedPreferences)
        }
    }
}
