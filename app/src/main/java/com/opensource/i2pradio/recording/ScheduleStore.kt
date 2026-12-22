package com.opensource.i2pradio.recording

import android.content.Context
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
class ScheduleStore internal constructor(context: Context, file: String) {

    private val file = DeviceKeyFile(context, file, SNAPSHOTS)

    /** The schedules that can be read. Never throws. */
    fun all(): List<ScheduleSnapshot> = allOrNull().orEmpty()

    /** Null if the file can't be read, maybe only for now. */
    internal fun allOrNull(): List<ScheduleSnapshot>? {
        val entries = try {
            JSONArray(file.read() ?: return emptyList())
        } catch (e: Exception) {
            // Kept as it is, because the key may only be out of reach for now.
            file.log("can't be read", e)
            return null
        }
        return (0 until entries.length()).mapNotNull { index ->
            try {
                ScheduleSnapshot.fromJson(entries.getString(index))
            } catch (e: Exception) {
                file.log("has a schedule that can't be read", e)
                null
            }
        }
    }

    fun get(scheduleId: Long): ScheduleSnapshot? = all().find { it.scheduleId == scheduleId }

    /**
     * Keep these and no others. Never throws.
     * @return false if they can't be saved. What is on the disk is then out of date or gone.
     */
    fun replaceAll(snapshots: List<ScheduleSnapshot>): Boolean {
        val entries = JSONArray(snapshots.map { it.toJson() }).toString()
        // Most changes of the library, like a played station, are none for the schedules.
        val isKnown = try { file.read() == entries } catch (e: Exception) { false }
        return isKnown || file.write(entries)
    }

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
