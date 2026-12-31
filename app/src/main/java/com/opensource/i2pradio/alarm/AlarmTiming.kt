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

    /** After this the day of a ring can only come again as another morning, so nobody has to know any more that it was done. */
    private const val PAST_MILLIS = AGAIN_MILLIS + LATE_MILLIS

    /** A clock that is set back by less does not make an alarm ring twice. */
    private const val AHEAD_MILLIS = 2 * 60 * 60_000L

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

    /** The first ring after [after], also one that is over at [now]. */
    fun firstAfter(alarm: Alarm, after: Long, now: Long, zone: TimeZone): Long? = rings(alarm, now, zone).firstOrNull { it.at > after && !isLeftOut(alarm, it) }?.at

    /** Only for one that rings every week: without its day, one that rings once would ring again. */
    fun withoutPast(alarm: Alarm, now: Long, zone: TimeZone): Alarm {
        fun isPast(at: Long?) = at != null && now - at >= PAST_MILLIS
        if (!alarm.isWeekly) return alarm
        val done = if (isPast(alarm.doneAt)) alarm.copy(doneDay = null, doneAt = null) else alarm
        return if (isPast(alarm.skippedDay?.let { timeOn(it, alarm.minute, zone) })) done.copy(skippedDay = null) else done
    }

    /** It was due at a time that is far from now: the clock was wrong. The real ring of that day is still to come, also if that is the only one. */
    fun withoutAhead(alarm: Alarm, now: Long): Alarm {
        if (alarm.doneAt == null || alarm.doneAt - now <= AHEAD_MILLIS) return alarm
        // One that rings once is set for a day ahead at most. Further away it was set with the wrong clock, and has rung as it should.
        val isBack = mayComeBack(alarm) && alarm.doneAt - now < 2 * DAY_MILLIS
        return alarm.copy(isEnabled = alarm.isEnabled || isBack, doneDay = null, doneAt = null)
    }

    /** One that rings once, and is off because it has. If the user switches it off, nothing is done. */
    fun mayComeBack(alarm: Alarm): Boolean = !alarm.isEnabled && !alarm.isWeekly && alarm.doneAt != null && alarm.doneDay == alarm.epochDay

    /** After a day without a look nobody waits for that any more. Not compared with the ring: a wrong clock may be years after it. */
    fun withoutOldOnce(alarm: Alarm, lookedAt: Long, now: Long): Alarm =
        if (mayComeBack(alarm) && now - lookedAt >= DAY_MILLIS) alarm.copy(doneDay = null, doneAt = null) else alarm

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
