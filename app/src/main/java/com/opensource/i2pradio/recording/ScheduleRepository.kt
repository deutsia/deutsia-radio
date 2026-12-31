package com.opensource.i2pradio.recording

import android.content.Context
import androidx.annotation.CheckResult
import com.opensource.i2pradio.alarm.AlarmScheduler
import com.opensource.i2pradio.alarm.AlarmStation
import com.opensource.i2pradio.alarm.AlarmStations
import com.opensource.i2pradio.alarm.AlarmStore
import com.opensource.i2pradio.alarm.AlarmTags
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.data.RadioStationPasswordHelper
import com.opensource.i2pradio.data.ScheduledRecording
import com.opensource.i2pradio.data.StationName
import com.opensource.i2pradio.ui.parts.plateId
import com.opensource.i2pradio.util.appScope
import com.opensource.i2pradio.utils.HiddenSettings
import com.opensource.i2pradio.utils.LibraryLock
import com.opensource.i2pradio.utils.LibraryRows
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
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** Which stations the alarms need, and where the copies go. */
internal class AlarmCopies(
    val stationIds: () -> Set<Long>, val mark: ScheduleCopyMark,
    /** Also of those that are switched off. */
    val allIds: () -> Set<Long> = stationIds,
    /** Give every alarm the new number of its station. False if that is not on the disk. */
    val renumber: ((Long) -> Long) -> Boolean = { true },
    /** Whether the disk has the numbers of [allIds]. */
    val areSaved: () -> Boolean = { true },
    val store: () -> AlarmStations
)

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
    /** Whether the copies must not say more than a start needs. */
    private val isEncrypted: () -> Boolean = { false },
    private val log: () -> ScheduleLog = { ScheduleLog.get(context) },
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
        alarmsOf(context),
        { LibraryLock.isEncrypted(context) },
        { ScheduleLog.get(context.applicationContext) },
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
                itemsOf(schedules, names, running, isStoreCurrent, library)
            }.catch { if (isOpen(library)) throw it }
        )
    }.flowOn(Dispatchers.IO).distinctUntilChanged()

    private fun itemsOf(
        schedules: List<ScheduledRecording>, names: List<StationName>, running: Map<Long, RunStatus>, isStoreCurrent: Boolean, library: RadioDatabase
    ) = ScheduleOverview.of(
        schedules, names.associate { it.id to it.name },
        ScheduleConditions(System.currentTimeMillis(), ScheduleAccess.missing(context), isStoreCurrent, running, historiesOf(library))
    )

    /** The log first: a result is in the library before it leaves that. */
    private fun historiesOf(library: RadioDatabase): Map<Long, ScheduleHistory> {
        val outside = log().all()
        val inside = resultsIn(library)
        return (outside.keys + inside.keys).associateWith { id ->
            val history = outside[id] ?: ScheduleHistory()
            if (history.run == null) history.copy(run = inside[id]) else history
        }
    }

    /** The schedules that would record at the same time as [draft], which need not be saved yet. */
    suspend fun overlaps(draft: ScheduledRecording): List<ScheduledRecording> =
        ScheduleOverview.overlaps(draft, dao.getAll(), System.currentTimeMillis())

    suspend fun hasStation(id: Long): Boolean = library().radioDao().getStationById(id) != null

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
            // It is in the library now, also if that is closed before the rest is done. The next login does it then.
            val isSynced = try {
                sync()
            } catch (e: Exception) {
                isStoreCurrent.value = false
                android.util.Log.w("ScheduleRepository", "Saved, but not in the store yet: ${e.javaClass.simpleName}")
                false
            }
            Saved(if (newId == -1L) schedule.id else newId, isSynced)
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
            val isEncrypted = isEncrypted()
            val running = ScheduledRecordingService.running.value.keys
            val histories = if (isEncrypted) log().all() else emptyMap()
            val now = System.currentTimeMillis()
            val planned = schedules.filter { it.isEnabled && !(isEncrypted && isOver(it.timing, histories[it.id], it.id in running, now)) }
                .mapNotNull { schedule -> stations.getStationById(schedule.stationId)?.let { schedule to it } }
            // In this order, so that each of these has its number
            val needed = alarms?.stationIds?.invoke().orEmpty()
            val numbers = alarms?.let { Numbers.of(library, it.allIds(), isEncrypted, isOpen) }
            val ofAlarms = needed.map { numbers?.stationOf(it) ?: it }.distinct().mapNotNull { stations.getStationById(it) }
            // One that is being closed may answer that it is empty. What follows doesn't need it any more.
            if (!isOpen(library)) {
                isStoreCurrent.value = false
                return@withLock Synced(areSchedulesSaved = false, areAlarmsSaved = false)
            }
            val snapshots = planned.map { (schedule, station) ->
                passwordOf(station)?.let { ScheduleSnapshot.of(schedule, station, it) }?.let { if (isEncrypted) it.nameless() else it }
            }
            val alarmStations = ofAlarms.map { station ->
                passwordOf(station)?.let { AlarmStation(station.id, station.name, storedRouteOf(station, it), station.hlsHint, station.codecHint, station.plateId) }
                    ?.let { if (isEncrypted) it.nameless() else it }
            }
            // Without the login of its proxy a station could not be recorded. The next change tries again.
            // Each store gets what it can: a problem with one is none for the other.
            val areSchedulesSaved = null !in snapshots && store().replaceAll(snapshots.filterNotNull())
            val areAlarmsSaved = null !in alarmStations && (alarms == null || saveAlarms(alarms, numbers!!, alarmStations.filterNotNull()))
            if (areSchedulesSaved) mark.clear(step) else mark.set()
            if (areAlarmsSaved) alarms?.mark?.clear(alarmStep) else alarms?.mark?.set()
            isStoreCurrent.value = areSchedulesSaved
            if (!isEncrypted && areAlarmsSaved && numbers?.isEmpty == false && isOpen(library)) AlarmTags.forget(library)
            moveResults(library, schedules.map { it.id }.toSet(), isEncrypted, running, now)
            if (isEncrypted) ScheduleNotifications.removeResults(context, except = log().all().filter { (id, history) -> history.run != null && schedules.any { it.id == id } }.keys)
            LentSettings.update(context)
            onSynced(schedules.map { it.id }.toSet())
            Synced(areSchedulesSaved, areAlarmsSaved)
        }
    }

    /** The numbers that alarms have for stations: ids, or the tags of an encrypted library. After a change that was cut off maybe both. */
    private class Numbers(
        private val tags: Map<Long, Long>, private val isEncrypted: Boolean,
        /** The new ones are not on the disk for sure. Then every alarm keeps what it has for now: an id would be worse than a tag. */
        val isUnsure: Boolean
    ) {
        private val ids = AlarmTags.stations(tags)
        val isEmpty get() = tags.isEmpty()

        /** A tag of another library is that of a station that is gone. */
        fun stationOf(number: Long): Long = ids[number] ?: number
        fun newOf(number: Long): Long = when {
            isUnsure -> number
            // One that was saved just now is not among them yet, and stays as it is
            isEncrypted -> tags[stationOf(number)] ?: number
            else -> stationOf(number)
        }
        fun allOf(station: Long): Set<Long> = ids.filterValues { it == station }.keys + station

        companion object {
            fun of(library: RadioDatabase, numbers: Set<Long>, isEncrypted: Boolean, isOpen: (RadioDatabase) -> Boolean): Numbers {
                val made = if (isEncrypted) AlarmTags.make(library, numbers, isOpen) else null
                return Numbers(made ?: AlarmTags.all(library), isEncrypted, isUnsure = isEncrypted && made == null)
            }
        }
    }

    private fun resultsIn(library: RadioDatabase): Map<Long, ScheduleRun> =
        LibraryRows.all(library.openHelper.writableDatabase, RESULT).entries.mapNotNull { (name, text) ->
            try {
                name.removePrefix(RESULT).toLong() to ScheduleLog.runOf(JSONObject(text))
            } catch (e: Exception) {
                null
            }
        }.toMap()

    /** What is over says when something was recorded. So it goes into an encrypted library, and out again before that is a plain one. */
    private fun moveResults(library: RadioDatabase, ids: Set<Long>, isEncrypted: Boolean, running: Set<Long>, now: Long) {
        val db = library.openHelper.writableDatabase
        val inside = resultsIn(library)
        if (isEncrypted) {
            // What was there before the encryption names files
            log().update { it }
            (inside.keys - ids).forEach { LibraryRows.remove(db, RESULT + it) }
            val over = log().all().filter { (id, history) -> id in ids && id !in running && history.isOver(now) }.mapValues { it.value.run!! }
            if (over.isEmpty()) return
            LibraryRows.put(db, over.entries.associate { RESULT + it.key to ScheduleLog.textOf(it.value) })
            if (!HiddenSettings.isWrittenBack(library) || !isOpen(library)) return
            LibraryLock.afterStep("results in the library")
            log().update { all ->
                all.mapValues { (id, history) -> if (history.run != null && over[id] == history.run) history.copy(run = null) else history }.filterValues { it != ScheduleHistory() }
            }
        } else if (inside.isNotEmpty()) {
            val isSaved = log().update { all ->
                all + inside.filter { (id, _) -> id in ids && all[id]?.run == null }.mapValues { (id, run) -> (all[id] ?: ScheduleHistory()).copy(run = run) }
            }
            if (!isSaved) return
            LibraryLock.afterStep("results out")
            LibraryRows.delete(db, RESULT)
        }
    }

    private fun passwordOf(station: RadioStation): String? = RadioStationPasswordHelper.getPasswordOrNull(context, station)
        // The proxy refuses it then, as when it is played. The others must not wait for that for ever.
        ?: "".takeIf { RadioStationPasswordHelper.isPasswordLost(context, station) }

    companion object {
        private val lock = Mutex()
        private const val RESULT = "schedule_run/"
        private const val LOCK_TIME = 2_000L

        private fun alarmsOf(context: Context) = AlarmCopies(
            { AlarmStore.get(context).state.value.alarms.filter { it.isEnabled }.map { it.stationId }.toSet() },
            ScheduleCopyMark.ofAlarms(context),
            { AlarmStore.get(context).state.value.alarms.map { it.stationId }.toSet() },
            { change -> AlarmStore.get(context).run { update { state -> state.copy(alarms = state.alarms.map { it.copy(stationId = change(it.stationId)) }) }; isSaved } },
            { AlarmStore.get(context).isSaved },
            { AlarmStations.get(context) }
        )

        /**
         * An alarm can ring at any moment, and compares the number in one file with that in the other. So the stations have both
         * numbers until the alarms have the new ones.
         */
        private fun saveAlarms(alarms: AlarmCopies, numbers: Numbers, stations: List<AlarmStation>): Boolean {
            if (numbers.isUnsure) {
                val all = alarms.allIds()
                val areSaved = alarms.areSaved()
                val copies = stations.flatMap { station ->
                    val id = numbers.stationOf(station.id)
                    (if (areSaved) all.filter { numbers.stationOf(it) == id } else numbers.allOf(id)).map { station.copy(id = it) }
                }
                // The next login tries again. Until then only the app knows what the waiting ones mean.
                return alarms.store().replaceAll(copies.distinctBy { it.id }) && all.none(AlarmTags::isWaiting)
            }
            val new = stations.map { it.copy(id = numbers.newOf(it.id)) }
            if (alarms.areSaved() && alarms.allIds().all { numbers.newOf(it) == it }) return alarms.store().replaceAll(new)
            if (!alarms.store().replaceAll((new + stations.flatMap { station -> numbers.allOf(station.id).map { station.copy(id = it) } }).distinctBy { it.id })) return false
            LibraryLock.afterStep("alarms copied twice")
            val old = alarms.allIds().filter { numbers.newOf(it) != it }
            if (!alarms.renumber(numbers::newOf)) return false
            AlarmTags.arrived(old)
            LibraryLock.afterStep("alarms renumbered")
            return alarms.store().replaceAll(new)
        }

        /** A sync may wait for the library while that is closed, and nobody may wait for it then. It does the same later. */
        private suspend fun soon(work: suspend () -> Unit) {
            var isMine = false
            withTimeoutOrNull(LOCK_TIME) {
                lock.lock()
                // The time can also be over between this and the end of the block
                isMine = true
            }
            if (!isMine) return
            try { work() } finally { lock.unlock() }
        }

        /** [library] was encrypted just now, and nobody else can open it. The next sync does the same, but only after a login. */
        internal suspend fun hideStations(context: Context, library: RadioDatabase) = soon {
            val store = ScheduleStore.get(context)
            store.allOrNull()?.takeIf { it.isNotEmpty() }?.let { all -> store.replaceAll(all.map { it.nameless() }) }
            val alarms = alarmsOf(context)
            val ids = alarms.allIds() - 0L
            if (ids.isNotEmpty()) saveAlarms(alarms, Numbers.of(library, ids, isEncrypted = true) { true }, alarms.store().all().map { it.nameless() })
        }

        /** A schedule that runs once and has nothing left to do or to tell. Without its copy a run that was missed is not noticed. */
        internal fun isOver(timing: ScheduleTiming, history: ScheduleHistory?, isRunning: Boolean, now: Long): Boolean {
            val run = history?.run
            if (timing.isWeekly || isRunning || run?.state == RunState.RUNNING || history?.planned != null && history.planned != run?.window) return false
            val next = timing.nextWindow(now)
            // As in SchedulePlan: the user may have stopped it before its end
            return next == null || run?.window == next && run.reason != RunReason.CHANGED
        }

        /**
         * Without the library, which is locked: take out of the copies what a start does not need. An older version has written
         * more, and a schedule that runs once may be over. [RecordingScheduler.update] has to have seen that first.
         */
        internal suspend fun quietDown(context: Context) = lock.withLock {
            if (!LibraryLock.isEncrypted(context)) return@withLock
            val log = ScheduleLog.get(context)
            log.update { it }
            val now = System.currentTimeMillis()
            val running = ScheduledRecordingService.running.value.keys
            val store = ScheduleStore.get(context)
            val before = store.allOrNull()
            val after = before?.filterNot { isOver(it.timing, log.all()[it.scheduleId], it.scheduleId in running, now) }?.map { it.nameless() }
            if (after != null && after != before) store.replaceAll(after)
            quietAlarms(context)
        }

        /** The same for the alarms alone. One that rings once is over when it has. The library may be open. */
        internal suspend fun quietDownAlarms(context: Context) = soon { if (LibraryLock.isEncrypted(context)) quietAlarms(context) }

        private fun quietAlarms(context: Context) {
            val alarms = AlarmStore.get(context)
            // Whether the file has these numbers. If not, the next start finds those from before in it.
            val areSaved = alarms.isSaved
            val state = alarms.state.value
            val needed = state.alarms.filter { it.isEnabled || it.id in state.ringing?.ids.orEmpty() }.mapTo(HashSet()) { it.stationId }
            val stations = AlarmStations.get(context)
            try {
                // Then it can go even if it can't be read
                val all = if (areSaved && needed.all { it == 0L }) null else stations.all()
                val rest = all.orEmpty().filter { !areSaved || it.id in needed }.map { it.nameless() }
                if (rest != all) stations.replaceAll(rest)
            } catch (e: Exception) {
                android.util.Log.w("ScheduleRepository", "The stations of the alarms can't be read: ${e.javaClass.simpleName}")
            }
            LentSettings.deleteUnlessNeeded(context)
        }

        /** The rule of the app, or its proxy. */
        internal fun settingsChanged(context: Context) {
            val app = context.applicationContext
            RadioDatabase.openOrNull()?.let { appScope.launch(Dispatchers.IO) { follow(app, it) } }
        }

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
            settingsChanged(context)
        }

        /**
         * Whether to tell the user, with R.string.schedule_encrypted_library_note, that the
         * address, proxy and login of scheduled stations and the recording times are
         * also stored outside the library that is encrypted with their password.
         */
        fun needsEncryptionNote(context: Context): Boolean =
            LibraryLock.isEncrypted(context)

        /** Whether [needsEncryptionNote] will matter once the library, which is open now, is encrypted. */
        suspend fun hasSchedules(context: Context): Boolean =
            RadioDatabase.getDatabase(context).scheduledRecordingDao().getAll().isNotEmpty()
    }
}
