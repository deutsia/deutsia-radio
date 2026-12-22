package com.opensource.i2pradio.recording

import java.util.TimeZone

/** Both in milliseconds since 1970. The end is not included. */
data class RecordingWindow(val startMillis: Long, val endMillis: Long)

/**
 * When a scheduled recording runs: once, or every week on some days, from one time
 * of day to another. The times belong to [timeZone], where the programme is made,
 * so a journey doesn't move them.
 */
data class ScheduleTiming(
    /** Bit 0 is Monday, bit 6 Sunday. 0: only once, on [epochDay]. */
    val weekdays: Int = 0,
    /** The date of a recording that runs once, in days since 1 January 1970. */
    val epochDay: Long = 0,
    /** Minutes after midnight. */
    val startMinute: Int,
    /** Minutes after midnight. Before [startMinute]: on the next day. */
    val endMinute: Int,
    /** An ID like Europe/Berlin. */
    val timeZone: String = TimeZone.getDefault().id
) {
    val isWeekly: Boolean get() = weekdays != 0

    val isValid: Boolean
        get() = weekdays in 0..ALL_DAYS && epochDay in 0..MAX_EPOCH_DAY && startMinute in 0 until DAY_MINUTES &&
            endMinute in 0 until DAY_MINUTES && startMinute != endMinute

    /**
     * The recording that runs at [now] or else the next one, or null if there is none
     * any more. To skip one, ask again with its end.
     */
    fun nextWindow(now: Long): RecordingWindow? {
        if (!isValid) return null
        val zone = zone()
        if (!isWeekly) return windowOn(epochDay, zone).takeIf { it.endMillis > now }
        val today = Math.floorDiv(now + zone.getOffset(now), DAY_MILLIS)
        // Yesterday's can go on past midnight. A week later every day has had its turn.
        return (today - 1..today + 8)
            .filter { weekdays shr weekday(it) and 1 == 1 }
            .map { windowOn(it, zone) }
            .firstOrNull { it.endMillis > now }
    }

    private fun windowOn(day: Long, zone: TimeZone): RecordingWindow {
        val lastDay = if (endMinute > startMinute) day else day + 1
        val start = instants(day, startMinute, zone).first()
        val end = instants(lastDay, endMinute, zone).last()
        // Begins in the skipped hour, which moves it past the end.
        val length = Math.floorMod(endMinute - startMinute, DAY_MINUTES) * MINUTE_MILLIS
        return RecordingWindow(start, if (end > start) end else start + length)
    }

    /**
     * When a clock in [zone] shows this time. Twice when it is set back: a recording
     * takes the first for its start and the last for its end, to miss nothing. Never
     * when it is set forward: then this is as much later as the clock jumps.
     */
    private fun instants(day: Long, minute: Int, zone: TimeZone): List<Long> {
        val utc = day * DAY_MILLIS + minute * MINUTE_MILLIS
        val before = zone.getOffset(utc - DAY_MILLIS)
        val after = zone.getOffset(utc + DAY_MILLIS)
        return listOf(before, after).distinct()
            .filter { zone.getOffset(utc - it) == it }
            .map { utc - it }.sorted()
            .ifEmpty { listOf(utc - before) }
    }

    /** Java answers GMT for a zone it doesn't know, which would be wrong without a word. */
    private fun zone(): TimeZone =
        TimeZone.getTimeZone(timeZone).takeIf { it.id == timeZone } ?: TimeZone.getDefault()

    companion object {
        const val ALL_DAYS = 0b1111111
        const val DAY_MINUTES = 24 * 60
        private const val MINUTE_MILLIS = 60_000L
        private const val DAY_MILLIS = DAY_MINUTES * MINUTE_MILLIS
        private const val MAX_EPOCH_DAY = 1_000_000L

        /** 0 is Monday, the bit in [weekdays]. 1 January 1970 was a Thursday. */
        fun weekday(epochDay: Long): Int = Math.floorMod(epochDay + 3, 7L).toInt()
    }
}
