package com.opensource.i2pradio.alarm

import android.content.Context
import android.media.AudioManager
import androidx.annotation.CheckResult
import androidx.core.os.UserManagerCompat
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.recording.ScheduleAccess
import com.opensource.i2pradio.recording.ScheduleNeed
import com.opensource.i2pradio.recording.ScheduleRepository
import com.opensource.i2pradio.utils.LibraryLock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.util.TimeZone

/** One line in the list of alarms. */
data class AlarmItem(
    val alarm: Alarm,
    /** Null if the alarm has none, or if it was deleted: see [isStationGone]. */
    val station: RadioStation?,
    /** When it rings next, also after a snooze. Null if it is off. */
    val next: Long?,
    /** The ring that the user left out, while that is still to come. */
    val skipped: Long?
) {
    /** It rings with the sound of the phone. */
    val isStationGone: Boolean get() = alarm.stationId != 0L && station == null

    // The generated version would print the name of the station.
    override fun toString() = "AlarmItem($alarm, next=$next)"
}

/** All that screens need for the alarms. */
class AlarmRepository(context: Context) {

    private val context = context.applicationContext

    /** What rings now or gets ready to. */
    val ring: StateFlow<AlarmRing?> get() = AlarmService.state

    /**
     * The alarms by their time. Needs an open library, for the stations. If that is locked, it ends
     * at once, so collect it again after the login.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observe(): Flow<List<AlarmItem>> {
        val library = try {
            RadioDatabase.getDatabase(context)
        } catch (e: IllegalStateException) {
            return emptyFlow()
        }
        val state = AlarmStore.get(context).state.map { alarms ->
            if (alarms.alarms.none { AlarmTags.isTag(it.stationId) }) return@map alarms
            val ids = AlarmTags.stations(AlarmTags.all(library))
            alarms.copy(alarms = alarms.alarms.map { it.copy(stationId = ids[it.stationId] ?: it.stationId) })
        }
        val stations = state.map { alarms -> alarms.alarms.map { it.stationId }.distinct() }.distinctUntilChanged()
            .flatMapLatest { ids -> if (ids.isEmpty()) flowOf(emptyList()) else library.radioDao().observeStationsByIds(ids) }
        // The next ring also moves when the time zone does.
        return combine(state, stations, AlarmScheduler.changes) { alarms, found, _ ->
            val now = System.currentTimeMillis()
            val zone = TimeZone.getDefault()
            alarms.alarms.sortedWith(compareBy({ it.minute }, { it.id })).map { alarm ->
                AlarmItem(
                    alarm, found.find { it.id == alarm.stationId },
                    alarm.takeIf { it.isEnabled }?.let { it.snoozedUntil ?: AlarmTiming.next(it, now, zone)?.at },
                    AlarmTiming.skipped(alarm, now, zone)
                )
            }
        }.catch { if (RadioDatabase.isOpen(library)) throw it }.flowOn(Dispatchers.IO).distinctUntilChanged()
    }

    /** Whether the library has it. True if that is locked, so nobody can tell. */
    suspend fun hasStation(id: Long): Boolean = withContext(Dispatchers.IO) {
        try {
            RadioDatabase.getDatabase(context).radioDao().getStationById(id) != null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            true
        }
    }

    /** @property hasStation false if the station could not be stored for the alarm. It is set, and will ring with the sound of the phone. */
    data class Saved(val id: Long, val hasStation: Boolean)

    /**
     * Add an alarm, or change the one with the same id. One that rings once gets the next day with
     * that time, unless its own is still to come.
     * @throws IllegalArgumentException unless [Alarm.isValid]
     */
    @CheckResult
    suspend fun save(alarm: Alarm): Saved {
        require(alarm.isValid) { "Not a valid time" }
        return withContext(NonCancellable + Dispatchers.IO) {
            var id = alarm.id
            val stored = alarm.copy(stationId = numberOf(alarm.stationId))
            AlarmScheduler.change(context) { state, now, zone ->
                AlarmPlan.save(state, stored, now, zone).also { new -> if (id == 0L) id = new.alarms.last().id }
            }
            Saved(id, copyStations() || alarm.stationId == 0L)
        }
    }

    /** What is stored for a station: never its id if the library is encrypted. */
    private fun numberOf(stationId: Long): Long = if (stationId == 0L || !LibraryLock.isEncrypted(context)) stationId else try {
        AlarmTags.make(RadioDatabase.getDatabase(context), listOf(stationId), RadioDatabase::isOpen)?.get(stationId)
    } catch (e: Exception) {
        android.util.Log.w("AlarmRepository", "No tag for a station: ${e.javaClass.simpleName}")
        null
    } ?: AlarmTags.later(stationId)

    /** @return as [Saved.hasStation] */
    @CheckResult
    suspend fun setEnabled(id: Long, isEnabled: Boolean): Boolean = withContext(NonCancellable + Dispatchers.IO) {
        AlarmScheduler.change(context) { state, now, zone -> AlarmPlan.setEnabled(state, id, isEnabled, now, zone) }
        copyStations()
    }

    suspend fun delete(id: Long) = withContext(NonCancellable + Dispatchers.IO) {
        AlarmScheduler.change(context) { state, _, _ -> AlarmPlan.delete(state, id) }
        copyStations()
        Unit
    }

    /** Leave out the next ring, or end a snooze. One that rings once is switched off. */
    suspend fun skipNext(id: Long) = change { state, now, zone -> AlarmPlan.skipNext(state, setOf(id), now, zone) }

    suspend fun undoSkip(id: Long) = change { state, _, _ -> AlarmPlan.undoSkip(state, id) }

    /** Ends everything that rings. */
    suspend fun stop() = withContext(NonCancellable + Dispatchers.IO) { AlarmScheduler.stop(context) }

    suspend fun snooze(minutes: Int = SNOOZE_MINUTES) = withContext(NonCancellable + Dispatchers.IO) { AlarmScheduler.snooze(context, minutes) }

    private suspend fun change(change: (AlarmState, Long, TimeZone) -> AlarmState) = withContext(NonCancellable + Dispatchers.IO) {
        AlarmScheduler.change(context, change)
        Unit
    }

    /** Both kinds of copies are always written together, see [ScheduleRepository.syncAlarms]. */
    private suspend fun copyStations(): Boolean = try {
        ScheduleRepository(context).syncAlarms()
    } catch (e: Exception) {
        android.util.Log.w("AlarmRepository", "The library can't be read: ${e.javaClass.simpleName}")
        false
    }

    /** What Android does not allow now. Ask again when the screen resumes, see [ScheduleAccess.settings]. */
    fun missing(): List<ScheduleNeed> = ScheduleAccess.missing(context, NEEDS).let { missing ->
        // Also if only those of alarms are switched off.
        NEEDS.filter { it in missing || it == ScheduleNeed.NOTIFICATIONS && AlarmNotifications.areOff(context) }
    }

    /** How loud alarms are on this phone, from 0 to 1. The app does not change it. */
    fun volume(): Float = context.getSystemService(AudioManager::class.java).run {
        getStreamVolume(AudioManager.STREAM_ALARM).toFloat() / getStreamMaxVolume(AudioManager.STREAM_ALARM)
    }

    /** Whether to show R.string.alarm_library_note. */
    fun needsLibraryNote(): Boolean = UserManagerCompat.isUserUnlocked(context) && LibraryLock.isEncrypted(context)

    companion object {
        const val SNOOZE_MINUTES = 10
        private val NEEDS = listOf(ScheduleNeed.EXACT_ALARMS, ScheduleNeed.BACKGROUND, ScheduleNeed.NOTIFICATIONS, ScheduleNeed.FULL_SCREEN)
    }
}
