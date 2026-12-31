package com.opensource.i2pradio.ui.schedule

import com.opensource.i2pradio.recording.ScheduleItem
import com.opensource.i2pradio.recording.ScheduleState
import com.opensource.i2pradio.recording.ScheduleTiming
import java.util.Calendar
import java.util.TimeZone

/** The one that runs, or else the one that comes next, also if it will not start. */
internal fun nextOf(items: List<ScheduleItem>): ScheduleItem? =
    items.firstOrNull { it.state == ScheduleState.RECORDING }
        ?: items.filter { it.state == ScheduleState.ARMED || it.state == ScheduleState.NOT_ARMED }.minByOrNull { it.window?.startMillis ?: Long.MAX_VALUE }

/** The one that runs, then what comes, then what is switched off or over. */
internal fun inOrder(items: List<ScheduleItem>): List<ScheduleItem> = items.sortedWith(
    compareBy({ it.state != ScheduleState.RECORDING }, { it.state == ScheduleState.OFF }, { it.state == ScheduleState.FINISHED }, { it.window?.startMillis ?: 0L })
)

/** A part of a day, from 0 to 1. */
internal data class Bar(val from: Float, val to: Float, val willRun: Boolean)

internal data class DayOfWeek(val startMillis: Long, val bars: List<Bar>)

/** Today and the six days after it, with everything that is planned for them. */
internal fun weekOf(items: List<ScheduleItem>, now: Long, zone: TimeZone = TimeZone.getDefault()): List<DayOfWeek> {
    val calendar = Calendar.getInstance(zone).apply {
        timeInMillis = now
        listOf(Calendar.HOUR_OF_DAY, Calendar.MINUTE, Calendar.SECOND, Calendar.MILLISECOND).forEach { set(it, 0) }
    }
    val starts = List(8) { calendar.timeInMillis.also { calendar.add(Calendar.DAY_OF_MONTH, 1) } }
    val windows = items.filter { it.state == ScheduleState.ARMED || it.state == ScheduleState.NOT_ARMED || it.state == ScheduleState.RECORDING }.flatMap { item ->
        generateSequence(item.window) { item.schedule.timing.nextWindow(it.endMillis) }
            .takeWhile { it.startMillis < starts.last() }.map { it to (item.state != ScheduleState.NOT_ARMED) }.toList()
    }
    return starts.zipWithNext { start, end ->
        val length = (end - start).toFloat()
        DayOfWeek(start, windows.filter { (window) -> window.startMillis < end && window.endMillis > start }.map { (window, willRun) ->
            Bar(((window.startMillis - start) / length).coerceAtLeast(0f), ((window.endMillis - start) / length).coerceAtMost(1f), willRun)
        })
    }
}

private const val DAY_MILLIS = 86_400_000L

/** The date at this moment, in days since 1970. */
internal fun dayAt(millis: Long, zone: TimeZone = TimeZone.getDefault()): Long = Math.floorDiv(millis + zone.getOffset(millis), DAY_MILLIS)

/** The days of the month around [epochDay], with nulls before the first one so that each stands under its weekday. [firstDay]: 0 is Monday. */
internal fun monthAround(epochDay: Long, firstDay: Int): List<Long?> {
    val calendar = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
        timeInMillis = epochDay * DAY_MILLIS
        set(Calendar.DAY_OF_MONTH, 1)
    }
    val first = Math.floorDiv(calendar.timeInMillis, DAY_MILLIS)
    val before = Math.floorMod(ScheduleTiming.weekday(first) - firstDay, 7)
    return List(before) { null } + List(calendar.getActualMaximum(Calendar.DAY_OF_MONTH)) { first + it }
}

/** The first day of the next month, or of the one before. */
internal fun monthMoved(epochDay: Long, by: Int): Long = Calendar.getInstance(TimeZone.getTimeZone("UTC")).run {
    timeInMillis = epochDay * DAY_MILLIS
    set(Calendar.DAY_OF_MONTH, 1)
    add(Calendar.MONTH, by)
    Math.floorDiv(timeInMillis, DAY_MILLIS)
}
