package com.opensource.i2pradio.recording

import android.content.Context
import androidx.annotation.CheckResult
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.data.RadioStationPasswordHelper
import com.opensource.i2pradio.data.ScheduledRecording
import com.opensource.i2pradio.utils.DatabaseEncryptionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The schedules in the library, for screens. Keeps the copies in [ScheduleStore] in
 * step with them. Needs an open library, see [RadioDatabase.isLocked].
 *
 * A change that was started is finished in both, also if the caller is cancelled. If
 * only the store fails, the library keeps the change and the result says so. Alarms may
 * then still see the old state, so tell the user and offer to try [sync] again.
 */
class ScheduleRepository internal constructor(
    private val context: Context,
    /** Asked each time: an encrypted library is closed and opened again. */
    private val library: () -> RadioDatabase,
    private val store: () -> ScheduleStore
) {
    constructor(context: Context) : this(
        context.applicationContext,
        { RadioDatabase.getDatabase(context.applicationContext) },
        { ScheduleStore.get(context.applicationContext) }
    )

    private val dao get() = library().scheduledRecordingDao()

    fun observeAll(): Flow<List<ScheduledRecording>> = dao.observeAll()

    suspend fun getById(id: Long): ScheduledRecording? = dao.getById(id)

    /** @property isSynced false if the schedule is in the library, but the store could not be written */
    data class Saved(val id: Long, val isSynced: Boolean)

    /**
     * Add a schedule, or change the one with the same id.
     * @throws IllegalArgumentException unless [ScheduleTiming.isValid]
     */
    @CheckResult
    suspend fun save(schedule: ScheduledRecording): Saved {
        require(schedule.timing.isValid) { "Not a valid time" }
        return withContext(NonCancellable) {
            val newId = dao.upsert(schedule)
            Saved(if (newId == -1L) schedule.id else newId, sync())
        }
    }

    /** @return false if the store could not be written */
    @CheckResult
    suspend fun setEnabled(id: Long, isEnabled: Boolean): Boolean = withContext(NonCancellable) {
        dao.setEnabled(id, isEnabled)
        sync()
    }

    /** @return false if the store could not be written */
    @CheckResult
    suspend fun delete(id: Long): Boolean = withContext(NonCancellable) {
        dao.delete(id)
        sync()
    }

    /**
     * Copy the enabled schedules, with their stations as they are now, to the store.
     * Those whose station is gone are left out. Call it too when stations were edited,
     * deleted or imported, and each time the library was
     * opened, which also makes up for a write that failed before.
     *
     * @return false if the store could not be written
     */
    suspend fun sync(): Boolean = withContext(NonCancellable + Dispatchers.IO) {
        // One at a time, or an older state could be written last.
        lock.withLock {
            val stations = library().radioDao()
            store().replaceAll(dao.getEnabled().mapNotNull { schedule ->
                stations.getStationById(schedule.stationId)?.let {
                    ScheduleSnapshot.of(schedule, it, RadioStationPasswordHelper.getDecryptedPassword(context, it))
                }
            })
        }
    }

    companion object {
        private val lock = Mutex()

        /**
         * Whether to tell the user, with R.string.schedule_encrypted_library_note, that the
         * name, address, proxy and login of scheduled stations and the recording times are
         * also stored outside the library that is encrypted with their password.
         */
        fun needsEncryptionNote(context: Context): Boolean =
            DatabaseEncryptionManager.isDatabaseEncryptionEnabled(context)
    }
}
