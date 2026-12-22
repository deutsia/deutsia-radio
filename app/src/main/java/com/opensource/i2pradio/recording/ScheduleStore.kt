package com.opensource.i2pradio.recording

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/**
 * The enabled schedules, for code that runs without the user: alarms, the start of the
 * phone and the recording service. They must never open the library, which may be
 * encrypted with a password only the user knows. This file is encrypted with a key of
 * this device instead.
 *
 * Written only by [ScheduleRepository]. Slow at first use. Call it off the main thread.
 */
class ScheduleStore internal constructor(private val prefs: SharedPreferences) {

    /** The schedules that can be read. */
    fun all(): List<ScheduleSnapshot> = snapshotKeys().mapNotNull(::read)

    fun get(scheduleId: Long): ScheduleSnapshot? = read(SNAPSHOT + scheduleId)

    /** Keep these and no others. False if it can't be saved. */
    fun replaceAll(snapshots: List<ScheduleSnapshot>): Boolean {
        val editor = prefs.edit()
        val kept = snapshots.associateBy { SNAPSHOT + it.scheduleId }
        (snapshotKeys() - kept.keys).forEach { editor.remove(it) }
        kept.forEach { (key, snapshot) -> editor.putString(key, snapshot.toJson()) }
        return editor.commit()
    }

    private fun snapshotKeys() = prefs.all.keys.filter { it.startsWith(SNAPSHOT) }

    private fun read(key: String): ScheduleSnapshot? {
        val json = prefs.getString(key, null) ?: return null
        return try {
            ScheduleSnapshot.fromJson(json)
        } catch (e: Exception) {
            // Not the message, it can quote the content.
            android.util.Log.e("ScheduleStore", "$key can't be read: ${e.javaClass.simpleName}")
            null
        }
    }

    companion object {
        internal const val FILE = "scheduled_recordings"
        private const val SNAPSHOT = "snapshot_"

        @Volatile
        private var instance: ScheduleStore? = null

        /** Only one, because two that create the file at the same time would each make a key for it. */
        fun get(context: Context): ScheduleStore = instance ?: synchronized(this) {
            instance ?: ScheduleStore(open(context.applicationContext, FILE)).also { instance = it }
        }

        internal fun open(context: Context, file: String): SharedPreferences = EncryptedSharedPreferences.create(
            context,
            file,
            MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }
}
