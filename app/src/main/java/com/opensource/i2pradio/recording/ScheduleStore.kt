package com.opensource.i2pradio.recording

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import org.json.JSONArray

/**
 * The enabled schedules, for code that runs without the user: alarms, the start of the
 * phone and the recording service. They must never open the library, which may be
 * encrypted with a password only the user knows. This file is encrypted with a key of
 * this device instead.
 *
 * Written only by [ScheduleRepository]. Only a copy of what the library holds: a file that
 * is damaged, or whose key is gone, reads as empty and is made anew by the next write.
 * Slow at first use. Call it off the main thread.
 */
class ScheduleStore internal constructor(private val context: Context, private val file: String) {

    private var prefs: SharedPreferences? = null

    /** The schedules that can be read. Never throws. */
    @Synchronized
    fun all(): List<ScheduleSnapshot> {
        val entries = try {
            JSONArray(open().getString(SNAPSHOTS, null) ?: return emptyList())
        } catch (e: Exception) {
            // Kept as it is, because the key may only be out of reach for now.
            log("The schedules can't be read", e)
            return emptyList()
        }
        return (0 until entries.length()).mapNotNull { index ->
            try {
                ScheduleSnapshot.fromJson(entries.getString(index))
            } catch (e: Exception) {
                log("A schedule can't be read", e)
                null
            }
        }
    }

    fun get(scheduleId: Long): ScheduleSnapshot? = all().find { it.scheduleId == scheduleId }

    /**
     * Keep these and no others. Never throws.
     * @return false if they can't be saved. What is on the disk is then out of date or gone.
     */
    @Synchronized
    fun replaceAll(snapshots: List<ScheduleSnapshot>): Boolean {
        val entries = JSONArray(snapshots.map { it.toJson() }).toString()
        return try {
            write(entries)
        } catch (e: Exception) {
            log("The file can't be written and is made anew", e)
            try {
                prefs = null
                context.deleteSharedPreferences(file)
                write(entries)
            } catch (e: Exception) {
                log("The schedules can't be saved", e)
                false
            }
        }
    }

    // All in one entry. Listing or clearing entries decrypts each of them, and fails if one is damaged.
    private fun write(entries: String) = open().edit().putString(SNAPSHOTS, entries).commit()

    // Not the message, it can quote the content.
    private fun log(what: String, e: Exception) {
        android.util.Log.e("ScheduleStore", "$what: ${e.javaClass.simpleName}")
    }

    private fun open(): SharedPreferences = prefs ?: EncryptedSharedPreferences.create(
        context,
        file,
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    ).also { prefs = it }

    companion object {
        private const val FILE = "scheduled_recordings"
        private const val SNAPSHOTS = "snapshots"

        @Volatile
        private var instance: ScheduleStore? = null

        /** Only one, because two that create the file at the same time would each make a key for it. */
        fun get(context: Context): ScheduleStore = instance ?: synchronized(this) {
            instance ?: ScheduleStore(context.applicationContext, FILE).also { instance = it }
        }
    }
}
