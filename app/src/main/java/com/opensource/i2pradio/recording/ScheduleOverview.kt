package com.opensource.i2pradio.recording

import com.opensource.i2pradio.data.ScheduledRecording

enum class ScheduleState {
    /** Switched off by the user. */
    OFF,
    /** Ready, and [ScheduleItem.window] says when it runs. */
    ARMED,
    /** Will not run, or not on time. [ScheduleItem.notArmed] says why. */
    NOT_ARMED,
    /** Now. [ScheduleItem.status] says how it goes. */
    RECORDING,
    /** A recording that runs once, and that is over. */
    FINISHED
}

enum class NotArmed {
    /** The station was deleted. */
    STATION_GONE,
    /** The alarms could not be told, for example because the storage is full. [ScheduleRepository.sync] tries again. */
    NOT_SAVED,
    /** See [ScheduleNeed.STORAGE]. */
    STORAGE_DENIED,
    /** See [ScheduleNeed.BACKGROUND]. */
    BACKGROUND_RESTRICTED,
    /** See [ScheduleNeed.EXACT_ALARMS]. It may still start, but late. */
    EXACT_ALARMS_DENIED
}

/** One line in the list of schedules. */
data class ScheduleItem(
    val schedule: ScheduledRecording,
    /** As the station is called now. */
    val stationName: String,
    val state: ScheduleState,
    val notArmed: NotArmed? = null,
    /** The recording that runs now or comes next. Null when switched off or over. */
    val window: RecordingWindow? = null,
    val status: RunStatus? = null,
    /** The last recording, or the one that runs. */
    val lastRun: ScheduleRun? = null,
    /** Other enabled schedules that record at the same time at least once. Both are recorded. */
    val overlaps: List<Long> = emptyList()
) {
    val phase: RunPhase? get() = status?.phase
}

/** Everything that the state of a schedule depends on, apart from the schedule. */
internal data class ScheduleConditions(
    val now: Long,
    val missing: List<ScheduleNeed> = emptyList(),
    val isStoreCurrent: Boolean = true,
    val running: Map<Long, RunStatus> = emptyMap(),
    val histories: Map<Long, ScheduleHistory> = emptyMap()
)

internal object ScheduleOverview {

    /** @param stationNames of the stations that are in the library, by their id */
    fun of(
        schedules: List<ScheduledRecording>, stationNames: Map<Long, String>, conditions: ScheduleConditions
    ): List<ScheduleItem> = schedules.map { schedule ->
        val status = conditions.running[schedule.id]
        val run = conditions.histories[schedule.id]?.run
        var window = if (schedule.isEnabled) schedule.timing.nextWindow(conditions.now) else null
        // It is over before its end if the user stopped it.
        if (status == null && window != null && run?.window == window && run.state != RunState.RUNNING && run.reason != RunReason.CHANGED) {
            window = schedule.timing.nextWindow(window.endMillis)
        }
        val notArmed = if (window == null || status != null) null else notArmed(schedule, stationNames, conditions)
        ScheduleItem(
            schedule = schedule,
            stationName = stationNames[schedule.stationId] ?: schedule.stationName,
            state = when {
                status != null -> ScheduleState.RECORDING
                !schedule.isEnabled -> ScheduleState.OFF
                window == null -> ScheduleState.FINISHED
                notArmed != null -> ScheduleState.NOT_ARMED
                else -> ScheduleState.ARMED
            },
            notArmed = notArmed,
            window = window,
            status = status,
            lastRun = run,
            overlaps = if (schedule.isEnabled) overlaps(schedule, schedules, conditions.now).map { it.id } else emptyList()
        )
    }

    private fun notArmed(schedule: ScheduledRecording, stationNames: Map<Long, String>, conditions: ScheduleConditions) = when {
        schedule.stationId !in stationNames -> NotArmed.STATION_GONE
        !conditions.isStoreCurrent -> NotArmed.NOT_SAVED
        ScheduleNeed.STORAGE in conditions.missing -> NotArmed.STORAGE_DENIED
        ScheduleNeed.BACKGROUND in conditions.missing -> NotArmed.BACKGROUND_RESTRICTED
        ScheduleNeed.EXACT_ALARMS in conditions.missing -> NotArmed.EXACT_ALARMS_DENIED
        else -> null
    }

    /** The enabled ones among [others] that record at the same time as [schedule] at least once from [now] on. */
    fun overlaps(schedule: ScheduledRecording, others: List<ScheduledRecording>, now: Long): List<ScheduledRecording> =
        others.filter { it.id != schedule.id && it.isEnabled && doOverlap(schedule.timing, it.timing, now) }

    private fun doOverlap(one: ScheduleTiming, other: ScheduleTiming, now: Long): Boolean {
        // Look at each recording of one that runs once, or at a whole week if both go on for ever.
        val (few, many) = if (one.isWeekly && !other.isWeekly) other to one else one to other
        return generateSequence(few.nextWindow(now)) { few.nextWindow(it.endMillis) }
            .take(DAYS)
            .any { window ->
                val met = many.nextWindow(maxOf(window.startMillis, now))
                met != null && met.startMillis < window.endMillis
            }
    }

    private const val DAYS = 7
}
