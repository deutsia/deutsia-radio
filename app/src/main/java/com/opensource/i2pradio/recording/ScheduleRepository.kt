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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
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
    private val store: () -> ScheduleStore,
    /** Whether what was just read came from a library that was open all the time. */
    private val isOpen: (RadioDatabase) -> Boolean = { true },
    /** The store is written. Gets the ids of all schedules, also those that are switched off. */
    private val onSynced: (Set<Long>) -> Unit = {}
) {
    constructor(context: Context) : this(context, { RadioDatabase.getDatabase(context.applicationContext) })

    private constructor(context: Context, library: () -> RadioDatabase) : this(
        context.applicationContext,
        library,
        { ScheduleStore.get(context.applicationContext) },
        RadioDatabase::isOpen,
        { RecordingScheduler.schedulesChanged(context.applicationContext, it) }
    )

    private val dao get() = library().scheduledRecordingDao()

    fun observeAll(): Flow<List<ScheduledRecording>> = dao.observeAll()

    /**
     * The list for a screen, with next run, last result and what is in the way. Emits again
     * after every change. Android doesn't tell when a permission was changed in its settings,
     * so call [RecordingScheduler.refresh] when the screen resumes.
     */
    fun observeItems(): Flow<List<ScheduleItem>> = combine(
        observeAll(), RecordingScheduler.changes, ScheduledRecordingService.running, isStoreCurrent
    ) { schedules, _, running, isStoreCurrent ->
        val stations = library().radioDao()
        val names = schedules.map { it.stationId }.distinct()
            .mapNotNull { id -> stations.getStationById(id)?.let { id to it.name } }.toMap()
        ScheduleOverview.of(
            schedules, names,
            ScheduleConditions(
                System.currentTimeMillis(), ScheduleAccess.missing(context), isStoreCurrent, running, ScheduleLog.get(context).all()
            )
        )
    }.flowOn(Dispatchers.IO).distinctUntilChanged()

    /** The schedules that would record at the same time as [draft], which need not be saved yet. */
    suspend fun overlaps(draft: ScheduledRecording): List<ScheduledRecording> =
        ScheduleOverview.overlaps(draft, dao.getAll(), System.currentTimeMillis())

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
     * Those whose station is gone are left out. Happens by itself when the library was
     * opened, and after each change of a station, see [follow]. Call it to try again.
     *
     * @return false if the store could not be written
     */
    suspend fun sync(): Boolean = withContext(NonCancellable + Dispatchers.IO) {
        // One at a time, or an older state could be written last.
        lock.withLock {
            val library = library()
            val stations = library.radioDao()
            val schedules = library.scheduledRecordingDao().getAll()
            val snapshots = schedules.filter { it.isEnabled }.mapNotNull { schedule ->
                stations.getStationById(schedule.stationId)?.let {
                    ScheduleSnapshot.of(schedule, it, RadioStationPasswordHelper.getDecryptedPassword(context, it))
                }
            }
            // One that is being closed may answer that it is empty.
            if (!isOpen(library)) return@withLock false
            store().replaceAll(snapshots).also { isStoreCurrent.value = it }.also { onSynced(schedules.map { it.id }.toSet()) }
        }
    }

    companion object {
        private val lock = Mutex()

        /** False if alarms go on with an old state, because the last [sync] failed. */
        internal val isStoreCurrent = MutableStateFlow(true)

        /** [library] was opened, or something in it has changed. Never throws. */
        internal suspend fun follow(context: Context, library: RadioDatabase) {
            try {
                ScheduleRepository(context, { library }).sync()
            } catch (e: Exception) {
                // Closed meanwhile. It is done when the library is opened again.
                android.util.Log.w("ScheduleRepository", "Could not follow the library: ${e.javaClass.simpleName}")
            }
        }

        /**
         * Whether to tell the user, with R.string.schedule_encrypted_library_note, that the
         * name, address, proxy and login of scheduled stations and the recording times are
         * also stored outside the library that is encrypted with their password.
         */
        fun needsEncryptionNote(context: Context): Boolean =
            DatabaseEncryptionManager.isDatabaseEncryptionEnabled(context)
    }
}
