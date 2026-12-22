package com.opensource.i2pradio.recording

import android.content.Context
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.data.RadioStationPasswordHelper
import com.opensource.i2pradio.data.ScheduledRecording
import com.opensource.i2pradio.utils.DatabaseEncryptionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The schedules in the library, for screens. Keeps the copies in [ScheduleStore] in
 * step with them. Needs an open library, see [RadioDatabase.isLocked].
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

    /**
     * Add a schedule, or change the one with the same id. Returns its id.
     * @throws IllegalArgumentException unless [ScheduleTiming.isValid]
     */
    suspend fun save(schedule: ScheduledRecording): Long {
        require(schedule.timing.isValid) { "Not a valid time" }
        val newId = dao.upsert(schedule)
        sync()
        return if (newId == -1L) schedule.id else newId
    }

    suspend fun setEnabled(id: Long, isEnabled: Boolean) {
        dao.setEnabled(id, isEnabled)
        sync()
    }

    suspend fun delete(id: Long) {
        dao.delete(id)
        sync()
    }

    /**
     * Copy the enabled schedules, with their stations as they are now, to the store.
     * Those whose station is gone are left out. Call it too when stations were edited,
     * deleted or imported, and after the library was opened.
     *
     * @return false if the store could not be written and may be out of date
     */
    suspend fun sync(): Boolean = withContext(Dispatchers.IO) {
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
         * Whether to tell the user, with R.string.schedule_encrypted_library_note, that a
         * scheduled station is also stored outside the library encrypted with their password.
         */
        fun needsEncryptionNote(context: Context): Boolean =
            DatabaseEncryptionManager.isDatabaseEncryptionEnabled(context)
    }
}
