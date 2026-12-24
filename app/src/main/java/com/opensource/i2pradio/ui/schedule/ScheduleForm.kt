package com.opensource.i2pradio.ui.schedule

import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.data.ScheduledRecording
import com.opensource.i2pradio.recording.ScheduleTiming
import java.util.TimeZone

enum class ScheduleField { STATION, DAYS, TIME }

/** What the page for one scheduled recording holds. */
data class ScheduleForm(
    /** 0 for a new one. */
    val id: Long = 0,
    /** 0 while none is chosen. */
    val stationId: Long = 0,
    val stationName: String = "",
    val weekly: Boolean = false,
    /** Bits as in [ScheduleTiming.weekdays]. Kept while [weekly] is off. */
    val weekdays: Int = 0,
    val epochDay: Long = 0,
    val startMinute: Int = 0,
    val endMinute: Int = 0,
    val timeZone: String = TimeZone.getDefault().id,
    val isEnabled: Boolean = true
) {
    val isNew get() = id == 0L
    val timing get() = ScheduleTiming(if (weekly) weekdays else 0, epochDay, startMinute, endMinute, timeZone)
    val endsNextDay get() = endMinute < startMinute

    fun with(station: RadioStation) = copy(stationId = station.id, stationName = station.name)

    /** Changing to "every week" begins with the day that was chosen. */
    fun weekly(on: Boolean) = copy(weekly = on, weekdays = if (on && weekdays == 0) 1 shl ScheduleTiming.weekday(epochDay) else weekdays)
    fun toggled(day: Int) = copy(weekdays = weekdays xor (1 shl day))

    /** The end keeps its distance, so that a later start does not turn an hour into a whole day. */
    fun startingAt(minute: Int) = copy(startMinute = minute, endMinute = (minute + endMinute - startMinute).mod(ScheduleTiming.DAY_MINUTES))

    /** The recording that runs now or comes next, if what is typed says when. */
    fun next(now: Long) = if (weekly && weekdays == 0) null else timing.nextWindow(now)

    fun errors(now: Long): Map<ScheduleField, Int> = buildMap {
        if (stationId == 0L) put(ScheduleField.STATION, R.string.sch_no_station)
        when {
            startMinute == endMinute -> put(ScheduleField.TIME, R.string.sch_same_time)
            weekly && weekdays == 0 -> put(ScheduleField.DAYS, R.string.sch_no_days)
            next(now) == null -> put(ScheduleField.TIME, R.string.sch_over)
        }
    }

    fun recording() = ScheduledRecording(id, stationId, stationName, timing, isEnabled)

    fun saved() = arrayListOf(
        "$id", "$stationId", stationName, "$weekly", "$weekdays", "$epochDay", "$startMinute", "$endMinute", timeZone, "$isEnabled"
    )

    companion object {
        /** The next full hour, once. */
        fun new(now: Long, station: RadioStation?, zone: TimeZone = TimeZone.getDefault()): ScheduleForm {
            val minutes = (now + zone.getOffset(now)) / 60_000
            val start = (minutes / 60 + 1) * 60
            val minute = (start % ScheduleTiming.DAY_MINUTES).toInt()
            return ScheduleForm(
                epochDay = start / ScheduleTiming.DAY_MINUTES, startMinute = minute, endMinute = (minute + 60) % ScheduleTiming.DAY_MINUTES, timeZone = zone.id
            ).let { if (station == null) it else it.with(station) }
        }

        /** [today] is the day that is offered if one that runs every week is changed to run once. */
        fun of(schedule: ScheduledRecording, stationName: String, today: Long) = with(schedule) {
            ScheduleForm(
                id, stationId, stationName, timing.isWeekly, timing.weekdays, if (timing.isWeekly) today else timing.epochDay,
                timing.startMinute, timing.endMinute, timing.timeZone, isEnabled
            )
        }

        fun restored(saved: List<String>): ScheduleForm? = runCatching {
            ScheduleForm(
                saved[0].toLong(), saved[1].toLong(), saved[2], saved[3].toBooleanStrict(), saved[4].toInt(), saved[5].toLong(), saved[6].toInt(),
                saved[7].toInt(), saved[8], saved[9].toBooleanStrict()
            )
        }.getOrNull()
    }
}
