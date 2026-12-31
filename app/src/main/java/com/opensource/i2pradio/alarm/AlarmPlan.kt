package com.opensource.i2pradio.alarm

import java.util.TimeZone

/**
 * What to do about the alarms at one moment. Free of Android, as is everything here, so that all
 * of it can be tested.
 */
class AlarmPlan private constructor(
    /** To be stored: what is over is cleared away. What is [due] is not yet marked as ringing, see [begin]. */
    val state: AlarmState,
    /** The alarms that should begin to ring. */
    val due: Map<Long, Ring>,
    /** When alarms should have rung, and it is too late now. To be told to the user. */
    val missed: List<Long>,
    /** Nobody stopped the alarm that began then. */
    val unheard: Long?,
    val next: Next?
) {
    /** The next time at which anything rings. */
    data class Next(val at: Long, val ids: Set<Long>)

    /** Whether something rings now, or should. */
    val rings: Boolean get() = state.ringing != null || due.isNotEmpty()

    /** When to look for the station of [next]. May be over. */
    val prepareAt: Long? get() = next?.let { it.at - PREPARE_MILLIS }

    companion object {
        /** Tor may need a minute to start and another for the station. */
        const val PREPARE_MILLIS = 3 * 60_000L

        fun of(state: AlarmState, now: Long, zone: TimeZone): AlarmPlan {
            val isOver = state.ringing != null && now - state.ringing.joinedAt >= AlarmTiming.LATE_MILLIS
            val ringing = state.ringing?.takeUnless { isOver }
            val due = mutableMapOf<Long, Ring>()
            val missed = mutableListOf<Long>()
            val alarms = state.alarms.map { old ->
                if (!old.isEnabled || (ringing != null && old.id in ringing.ids)) return@map old
                var alarm = old
                val snooze = old.snoozedUntil
                if (snooze != null && snooze <= now) {
                    if (now - snooze < AlarmTiming.LATE_MILLIS) due[old.id] = Ring(snooze, null) else {
                        missed += snooze
                        alarm = alarm.copy(snoozedUntil = null)
                    }
                }
                val last = AlarmTiming.last(alarm, now, zone)
                if (last != null && now - last.at < AlarmTiming.LATE_MILLIS) {
                    due[old.id] = last
                } else if (last != null) {
                    if (last.at > state.lookedAt) missed += last.at
                    if (!alarm.isWeekly && alarm.snoozedUntil == null) alarm = alarm.copy(isEnabled = false)
                }
                if (old.id in due) alarm else settled(alarm)
            }
            val coming = alarms.filter { it.isEnabled }.flatMap { alarm ->
                listOfNotNull(alarm.snoozedUntil?.takeIf { it > now }, AlarmTiming.next(alarm, now, zone)?.at).map { it to alarm.id }
            }
            val at = coming.minOfOrNull { it.first }
            return AlarmPlan(
                // What is due counts as missed if it doesn't come to ring.
                // Without alarms there is nothing to write down.
                if (alarms.isEmpty()) AlarmState() else AlarmState(alarms, ringing, (due.values.minOfOrNull { it.at } ?: (now + 1)) - 1),
                due, missed.distinct(), state.ringing?.since?.takeIf { isOver },
                at?.let { Next(it, coming.filter { ring -> ring.first == at }.map { ring -> ring.second }.toSet()) }
            )
        }

        /** One that rings once is off when it has. */
        private fun settled(alarm: Alarm): Alarm =
            if (!alarm.isWeekly && alarm.snoozedUntil == null && alarm.epochDay == alarm.doneDay) alarm.copy(isEnabled = false) else alarm

        /** What is due rings from now on, together with what rings already. */
        fun begin(plan: AlarmPlan, now: Long): AlarmState {
            if (plan.due.isEmpty()) return plan.state
            val ringing = plan.state.ringing
            return plan.state.copy(
                alarms = plan.state.alarms.map { alarm ->
                    val ring = plan.due[alarm.id]
                    if (ring == null) alarm else when (ring.day) {
                        null -> alarm.copy(snoozedUntil = null)
                        else -> alarm.copy(doneDay = ring.day, doneAt = ring.at, snoozedUntil = null)
                    }
                },
                ringing = Ringing(ringing?.ids.orEmpty() + plan.due.keys, ringing?.since ?: plan.due.values.minOf { it.at }, now, ringing?.starts ?: 1),
                lookedAt = now
            )
        }

        /** The user has heard it. */
        fun stop(state: AlarmState): AlarmState = leave(state) { settled(it) }

        fun snooze(state: AlarmState, until: Long): AlarmState = leave(state) { it.copy(snoozedUntil = until) }

        private fun leave(state: AlarmState, change: (Alarm) -> Alarm): AlarmState {
            val ids = state.ringing?.ids ?: return state
            return state.copy(alarms = state.alarms.map { if (it.id in ids) change(it) else it }, ringing = null)
        }

        /** Add [draft], or change the one with the same id. The new time counts from now on, never for a ring that has begun. */
        fun save(state: AlarmState, draft: Alarm, now: Long, zone: TimeZone): AlarmState {
            val old = state.alarms.find { it.id == draft.id && it.id != 0L }
            val id = old?.id ?: draft.id.takeIf { it != 0L } ?: ((state.alarms.maxOfOrNull { it.id } ?: 0) + 1)
            val keepsTime = old != null && old.isEnabled && draft.isEnabled &&
                old.minute == draft.minute && old.weekdays == draft.weekdays && (draft.isWeekly || old.epochDay == draft.epochDay)
            // Only the station was changed.
            if (keepsTime) return state.withAlarm(old!!.copy(stationId = draft.stationId))
            val fresh = draft.copy(id = id, doneDay = null, doneAt = null, skippedDay = null, snoozedUntil = null)
            val alarm = when {
                fresh.isWeekly -> AlarmTiming.last(fresh.copy(isEnabled = true), now, zone).let { fresh.copy(doneDay = it?.day, doneAt = it?.at) }
                AlarmTiming.next(fresh.copy(isEnabled = true), now, zone) == null -> fresh.copy(epochDay = AlarmTiming.nextDay(fresh.minute, now, zone))
                else -> fresh
            }
            return without(state, id).withAlarm(alarm)
        }

        fun setEnabled(state: AlarmState, id: Long, isEnabled: Boolean, now: Long, zone: TimeZone): AlarmState {
            val alarm = state.alarms.find { it.id == id } ?: return state
            if (alarm.isEnabled == isEnabled) return state
            return save(state, alarm.copy(isEnabled = isEnabled), now, zone)
        }

        fun delete(state: AlarmState, id: Long): AlarmState =
            without(state, id).let { rest -> rest.copy(alarms = rest.alarms.filter { it.id != id }) }

        /** It no longer rings. */
        private fun without(state: AlarmState, id: Long): AlarmState {
            val ids = state.ringing?.ids.orEmpty() - id
            return state.copy(ringing = state.ringing?.copy(ids = ids)?.takeIf { ids.isNotEmpty() })
        }

        /**
         * Leave out what these alarms ring next: a snooze if there is one, or else the next day. No more
         * than one day, so a second call changes nothing until that is over.
         */
        fun skipNext(state: AlarmState, ids: Set<Long>, now: Long, zone: TimeZone): AlarmState = state.copy(
            alarms = state.alarms.map { alarm ->
                when {
                    alarm.id !in ids || !alarm.isEnabled -> alarm
                    alarm.snoozedUntil != null -> settled(alarm.copy(snoozedUntil = null))
                    !alarm.isWeekly -> alarm.copy(isEnabled = false)
                    AlarmTiming.skipped(alarm, now, zone) != null -> alarm
                    else -> AlarmTiming.withoutOldSkip(alarm, now, zone).let { it.copy(skippedDay = AlarmTiming.next(it, now, zone)?.day) }
                }
            }
        )

        /** The same for those whose next ring is [at]. Nothing if that has begun. */
        fun skipAt(state: AlarmState, at: Long, now: Long, zone: TimeZone): AlarmState {
            if (at <= now) return state
            val ids = state.alarms.filter { (it.snoozedUntil ?: AlarmTiming.next(it, now, zone)?.at) == at }.map { it.id }
            return skipNext(state, ids.toSet(), now, zone)
        }

        fun undoSkip(state: AlarmState, id: Long): AlarmState =
            state.copy(alarms = state.alarms.map { if (it.id == id) it.copy(skippedDay = null) else it })

        private fun AlarmState.withAlarm(alarm: Alarm): AlarmState =
            if (alarms.any { it.id == alarm.id }) copy(alarms = alarms.map { if (it.id == alarm.id) alarm else it })
            else copy(alarms = alarms + alarm)
    }
}
