package com.opensource.i2pradio.recording

import android.content.Context
import androidx.annotation.CheckResult
import com.opensource.i2pradio.alarm.AlarmScheduler
import com.opensource.i2pradio.alarm.AlarmStation
import com.opensource.i2pradio.alarm.AlarmStations
import com.opensource.i2pradio.alarm.AlarmStore
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.data.RadioStationPasswordHelper
import com.opensource.i2pradio.data.ScheduledRecording
import com.opensource.i2pradio.data.StationName
import com.opensource.i2pradio.util.appScope
import com.opensource.i2pradio.utils.LibraryLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Which stations the alarms need, and where the copies go. */
internal class AlarmCopies(val stationIds: () -> Set<Long>, val mark: ScheduleCopyMark, val store: () -> AlarmStations)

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
    private val mark: ScheduleCopyMark = ScheduleCopyMark.get(context),
    /** Null for a library without alarms. */
    private val alarms: AlarmCopies? = null,
    /** The store is written. Gets the ids of all schedules, also those that are switched off. */
    private val onSynced: (Set<Long>) -> Unit = {}
) {
    constructor(context: Context) : this(context, { RadioDatabase.getDatabase(context.applicationContext) })

    private constructor(context: Context, library: () -> RadioDatabase) : this(
        context.applicationContext,
        library,
        { ScheduleStore.get(context.applicationContext) },
        RadioDatabase::isOpen,
        ScheduleCopyMark.get(context),
        AlarmCopies(
            { AlarmStore.get(context).state.value.alarms.filter { it.isEnabled }.map { it.stationId }.toSet() },
            ScheduleCopyMark.ofAlarms(context),
            { AlarmStations.get(context) }
        ),
        {
            RecordingScheduler.schedulesChanged(context.applicationContext, it)
            AlarmScheduler.refresh(context)
        }
    )

    private val dao get() = library().scheduledRecordingDao()

    fun observeAll(): Flow<List<ScheduledRecording>> = dao.observeAll()

    /**
     * The list for a screen, with next run, last result and what is in the way. Emits again
     * after every change. Android doesn't tell when a permission was changed in its settings,
     * so call [RecordingScheduler.refresh] when the screen resumes.
     *
     * It belongs to the library that is open when it is collected. When that is closed, the
     * plans and names stay as they were and only the recordings go on changing, or it ends.
     * If the library is locked, it ends at once. So collect it again after the login. It never
     * throws because of a library that is locked or closed.
     */
    fun observeItems(): Flow<List<ScheduleItem>> = flow {
        val library = try {
            library()
        } catch (e: IllegalStateException) {
            return@flow
        }
        val dao = library.scheduledRecordingDao()
        emitAll(
            combine(
                dao.observeAll(), dao.observeStationNames(), RecordingScheduler.changes, ScheduledRecordingService.running, isStoreCurrent
            ) { schedules, names, _, running, isStoreCurrent ->
                itemsOf(schedules, names, running, isStoreCurrent)
            }.catch { if (isOpen(library)) throw it }
        )
    }.flowOn(Dispatchers.IO).distinctUntilChanged()

    private fun itemsOf(
        schedules: List<ScheduledRecording>, names: List<StationName>, running: Map<Long, RunStatus>, isStoreCurrent: Boolean
    ) = ScheduleOverview.of(
        schedules, names.associate { it.id to it.name },
        ScheduleConditions(
            System.currentTimeMillis(), ScheduleAccess.missing(context), isStoreCurrent, running, ScheduleLog.get(context).all()
        )
    )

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
            val newId = mark.during { dao.upsert(schedule) }
            Saved(if (newId == -1L) schedule.id else newId, sync())
        }
    }

    /** @return false if the store could not be written */
    @CheckResult
    suspend fun setEnabled(id: Long, isEnabled: Boolean): Boolean = withContext(NonCancellable) {
        mark.during { dao.setEnabled(id, isEnabled) }
        sync()
    }

    /** @return false if the store could not be written */
    @CheckResult
    suspend fun delete(id: Long): Boolean = withContext(NonCancellable) {
        mark.during { dao.delete(id) }
        sync()
    }

    /**
     * Copy the enabled schedules, with their stations as they are now, to the store, and the
     * stations of the enabled alarms to theirs. Those whose station is gone are left out. Happens by itself when the library was
     * opened, and after each change of a station, see [follow]. Call it to try again.
     *
     * @return false if the store of the schedules could not be written
     */
    suspend fun sync(): Boolean = syncBoth().areSchedulesSaved

    /** The same, but the answer is about the stations of the alarms. */
    internal suspend fun syncAlarms(): Boolean = syncBoth().areAlarmsSaved

    private class Synced(val areSchedulesSaved: Boolean, val areAlarmsSaved: Boolean)

    private suspend fun syncBoth(): Synced = withContext(NonCancellable + Dispatchers.IO) {
        // One at a time, or an older state could be written last.
        lock.withLock {
            val library = library()
            val stations = library.radioDao()
            val step = mark.beforeReading()
            val alarmStep = alarms?.mark?.beforeReading()
            val schedules = library.scheduledRecordingDao().getAll()
            val planned = schedules.filter { it.isEnabled }
                .mapNotNull { schedule -> stations.getStationById(schedule.stationId)?.let { schedule to it } }
            val ofAlarms = alarms?.stationIds?.invoke().orEmpty().mapNotNull { stations.getStationById(it) }
            // One that is being closed may answer that it is empty. What follows doesn't need it any more.
            if (!isOpen(library)) {
                isStoreCurrent.value = false
                return@withLock Synced(areSchedulesSaved = false, areAlarmsSaved = false)
            }
            val snapshots = planned.map { (schedule, station) ->
                passwordOf(station)?.let { ScheduleSnapshot.of(schedule, station, it) }
            }
            val alarmStations = ofAlarms.map { station ->
                passwordOf(station)?.let { AlarmStation(station.id, station.name, storedRouteOf(station, it), station.hlsHint, station.codecHint) }
            }
            // Without the login of its proxy a station could not be recorded. The next change tries again.
            // Each store gets what it can: a problem with one is none for the other.
            val areSchedulesSaved = null !in snapshots && store().replaceAll(snapshots.filterNotNull())
            val areAlarmsSaved = null !in alarmStations && alarms?.store?.invoke()?.replaceAll(alarmStations.filterNotNull()) != false
            if (areSchedulesSaved) mark.clear(step) else mark.set()
            if (areAlarmsSaved) alarms?.mark?.clear(alarmStep) else alarms?.mark?.set()
            isStoreCurrent.value = areSchedulesSaved
            onSynced(schedules.map { it.id }.toSet())
            Synced(areSchedulesSaved, areAlarmsSaved)
        }
    }

    private fun passwordOf(station: RadioStation): String? = RadioStationPasswordHelper.getPasswordOrNull(context, station)
        // The proxy refuses it then, as when it is played. The others must not wait for that for ever.
        ?: "".takeIf { RadioStationPasswordHelper.isPasswordLost(context, station) }

    companion object {
        private val lock = Mutex()

        /** False if schedules go on with an old state, because the last [sync] failed. */
        internal val isStoreCurrent = MutableStateFlow(true)

        /** [library] was opened, or something in it has changed. Never throws. */
        internal suspend fun follow(context: Context, library: RadioDatabase) {
            try {
                ScheduleRepository(context, { library }).sync()
            } catch (e: Exception) {
                isStoreCurrent.value = false
                // If it was closed meanwhile, it is done when the library is opened again.
                if (RadioDatabase.isOpen(library)) {
                    ScheduleCopyMark.get(context).set()
                    ScheduleCopyMark.ofAlarms(context).set()
                }
                android.util.Log.w("ScheduleRepository", "Could not follow the library: ${e.javaClass.simpleName}")
            }
        }

        /**
         * Wrap each change of the library that can move, add or remove a station with a schedule or an alarm.
         * Until the store has it, neither connects as the store says, unless that is through
         * Tor or I2P. This also holds if the app ends or the library is closed right after [write].
         */
        suspend fun <T> changingStations(context: Context, write: suspend () -> T): T = try {
            ScheduleCopyMark.get(context).during { ScheduleCopyMark.ofAlarms(context).during(write) }
        } finally {
            val app = context.applicationContext
            RadioDatabase.openOrNull()?.let { appScope.launch(Dispatchers.IO) { follow(app, it) } }
        }

        /**
         * Whether to tell the user, with R.string.schedule_encrypted_library_note, that the
         * name, address, proxy and login of scheduled stations and the recording times are
         * also stored outside the library that is encrypted with their password.
         */
        fun needsEncryptionNote(context: Context): Boolean =
            LibraryLock.isEncrypted(context)

        /** Whether [needsEncryptionNote] will matter once the library, which is open now, is encrypted. */
        suspend fun hasSchedules(context: Context): Boolean =
            RadioDatabase.getDatabase(context).scheduledRecordingDao().getAll().isNotEmpty()
    }
}
