package com.opensource.i2pradio.recording

/** A recording that should run now. */
data class DueRecording(val snapshot: ScheduleSnapshot, val window: RecordingWindow, val history: ScheduleHistory)

/**
 * What to do about the schedules at one moment: which recordings must run, when to look
 * again, and which ones are over without anybody having noticed. Free of Android, so that
 * all of it can be tested.
 */
class SchedulePlan private constructor(
    val due: List<DueRecording>,
    /** When the next recording starts, or one that is due should have ended. */
    val wakeAt: Long?,
    val histories: Map<Long, ScheduleHistory>,
    /** The recordings that were cut off or missed, to be told to the user. */
    val lost: List<Pair<ScheduleSnapshot, ScheduleRun>>
) {
    companion object {
        /** Look a little after the end, when a recording that did run has closed its files. */
        const val AFTER_END_MILLIS = 60_000L

        /**
         * @param running the schedules that are being recorded
         * @param mayStartOnTime whether alarms are exact
         */
        fun of(
            snapshots: List<ScheduleSnapshot>,
            histories: Map<Long, ScheduleHistory>,
            running: Set<Long>,
            now: Long,
            mayStartOnTime: Boolean
        ): SchedulePlan {
            val due = mutableListOf<DueRecording>()
            val lost = mutableListOf<Pair<ScheduleSnapshot, ScheduleRun>>()
            val wakeUps = mutableListOf<Long>()
            val ids = snapshots.map { it.scheduleId }.toSet()
            // Without a snapshot nothing is planned, so nothing can be missed.
            val updated = histories.mapValues { (id, history) ->
                if (id in ids) history else history.copy(planned = null, plannedAt = 0, run = cutOff(history.run, id in running, now))
            }.toMutableMap()

            for (snapshot in snapshots) {
                val id = snapshot.scheduleId
                val history = histories[id] ?: ScheduleHistory()
                var run = cutOff(history.run, id in running, now)
                val missed = history.planned?.let { lastOver(snapshot.timing, it, now) }
                    ?.takeIf { it != run?.window && id !in running }
                if (missed != null) {
                    run = ScheduleRun(
                        missed, RunState.MISSED, if (mayStartOnTime) RunReason.NOT_STARTED else RunReason.NOT_ALLOWED
                    )
                }
                if (run != null && run != history.run) lost += snapshot to run

                var next = snapshot.timing.nextWindow(now)
                val isDone = next != null && run?.window == next && run.state != RunState.RUNNING && run.reason != RunReason.CHANGED
                if (isDone) next = snapshot.timing.nextWindow(next!!.endMillis)
                // Only asked whether that was after the start. Any other time would just tell when the app was used.
                val plannedAt = (if (next == history.planned) history.plannedAt else now).takeIf { next != null && it > next.startMillis } ?: 0
                val planned = history.copy(planned = next, plannedAt = plannedAt, run = run)
                updated[id] = planned
                if (next == null) continue
                if (next.startMillis > now) {
                    wakeUps += next.startMillis
                } else {
                    due += DueRecording(snapshot, next, planned)
                    wakeUps += next.endMillis + AFTER_END_MILLIS
                    snapshot.timing.nextWindow(next.endMillis)?.let { wakeUps += it.startMillis }
                }
            }
            return SchedulePlan(due, wakeUps.minOrNull(), updated, lost)
        }

        private fun cutOff(run: ScheduleRun?, isRunning: Boolean, now: Long): ScheduleRun? =
            if (run?.state == RunState.RUNNING && !isRunning && run.window.endMillis <= now) {
                run.copy(
                    state = if (run.recordedMillis > 0) RunState.PARTLY else RunState.MISSED,
                    reason = RunReason.APP_STOPPED
                )
            } else {
                run
            }

        /** The last recording that is over, beginning with [first]. Null if that one isn't. */
        private fun lastOver(timing: ScheduleTiming, first: RecordingWindow, now: Long): RecordingWindow? {
            if (first.endMillis > now) return null
            var last = first
            // Not if the times were changed since: the new ones say nothing about the past.
            if (timing.nextWindow(first.startMillis) != first) return first
            while (true) {
                last = timing.nextWindow(last.endMillis)?.takeIf { it.endMillis <= now } ?: return last
            }
        }
    }
}
