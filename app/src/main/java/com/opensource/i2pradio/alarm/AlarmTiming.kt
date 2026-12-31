package com.opensource.i2pradio.alarm

import com.opensource.i2pradio.recording.ScheduleTiming
import java.util.TimeZone

/** One time at which an alarm rings. [day] is null after a snooze. */
data class Ring(val at: Long, val day: Long?)

/**
 * When an alarm rings. [ScheduleTiming] knows how to deal with nights in which the clock is
 * changed: a time that is skipped rings as much later, one that comes twice rings the first time.
 */
object AlarmTiming {
    /** How late an alarm still rings, for example when the phone was off, and how long it rings if nobody reacts. */
    const val LATE_MILLIS = 30 * 60_000L

    /** The rings of [alarm] from two days ago on, for two weeks. */
    private fun rings(alarm: Alarm, now: Long, zone: TimeZone): Sequence<Ring> {
        if (!alarm.isEnabled || !alarm.isValid) return emptySequence()
        val today = today(now, zone)
        // This week's may be skipped, so two weeks.
        val days = if (alarm.isWeekly) (today - 2..today + 15).asSequence() else sequenceOf(alarm.epochDay)
        return days
            .filter { !alarm.isWeekly || alarm.weekdays shr ScheduleTiming.weekday(it) and 1 == 1 }
            .mapNotNull { day -> timeOn(day, alarm.minute, zone)?.let { Ring(it, day) } }
    }

    /** A ring on the same day, but this much after the last one, is that of another morning: the phone went over the date line. */
    private const val AGAIN_MILLIS = 12 * 60 * 60_000L

    private fun isLeftOut(alarm: Alarm, ring: Ring): Boolean {
        val isDone = ring.day == alarm.doneDay && (alarm.doneAt == null || ring.at - alarm.doneAt < AGAIN_MILLIS)
        return isDone || ring.day == alarm.skippedDay
    }

    fun today(now: Long, zone: TimeZone): Long = Math.floorDiv(now + zone.getOffset(now), DAY_MILLIS)

    private fun timeOn(day: Long, minute: Int, zone: TimeZone): Long? =
        ScheduleTiming(0, day, minute, (minute + 1) % ScheduleTiming.DAY_MINUTES, zone.id).nextWindow(Long.MIN_VALUE)?.startMillis

    /** The next ring after [now]. A snooze comes on top of it, see [Alarm.snoozedUntil]. */
    fun next(alarm: Alarm, now: Long, zone: TimeZone): Ring? = rings(alarm, now, zone).firstOrNull { it.at > now && !isLeftOut(alarm, it) }

    /** The last ring up to [now], unless it is done or was skipped. It should be ringing, or it was missed. */
    fun last(alarm: Alarm, now: Long, zone: TimeZone): Ring? =
        rings(alarm, now, zone).lastOrNull { it.at <= now }?.takeUnless { isLeftOut(alarm, it) }

    /** When it would ring next, if the user had not skipped that. */
    fun skipped(alarm: Alarm, now: Long, zone: TimeZone): Long? =
        alarm.skippedDay?.let { timeOn(it, alarm.minute, zone) }?.takeIf { it > now }

    /** Without the day that was skipped before, if that is over. It counts as done, so that it doesn't come back. */
    fun withoutOldSkip(alarm: Alarm, now: Long, zone: TimeZone): Alarm {
        val day = alarm.skippedDay ?: return alarm
        val at = timeOn(day, alarm.minute, zone)
        if (at != null && at > now) return alarm
        // It may have rung since. A day far ahead is from a clock that was wrong.
        val hasRungSince = alarm.doneDay != null && alarm.doneDay in day..today(now, zone) + 1
        return if (hasRungSince) alarm.copy(skippedDay = null) else alarm.copy(doneDay = day, doneAt = at, skippedDay = null)
    }

    /** The day on which it is [minute] next. */
    fun nextDay(minute: Int, now: Long, zone: TimeZone): Long {
        val today = today(now, zone)
        return (today - 1..today + 2).first { day -> timeOn(day, minute, zone).let { it != null && it > now } }
    }

    private const val DAY_MILLIS = ScheduleTiming.DAY_MINUTES * 60_000L
}
