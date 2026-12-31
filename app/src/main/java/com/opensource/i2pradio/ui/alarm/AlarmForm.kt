package com.opensource.i2pradio.ui.alarm

import com.opensource.i2pradio.alarm.Alarm
import com.opensource.i2pradio.alarm.AlarmPlan
import com.opensource.i2pradio.alarm.AlarmState
import com.opensource.i2pradio.alarm.AlarmTiming
import com.opensource.i2pradio.data.RadioStation
import java.util.TimeZone

/** What the page for one alarm holds. */
data class AlarmForm(
    /** 0 for a new one. */
    val id: Long = 0,
    val minute: Int = USUAL_MINUTE,
    val weekly: Boolean = false,
    /** Bits as in [Alarm.weekdays]. Kept while [weekly] is off. */
    val weekdays: Int = 0,
    /** Of one that rings once, until its time is changed. 0: the next day with that time. */
    val epochDay: Long = 0,
    /** 0 while none is chosen. */
    val stationId: Long = 0
) {
    val isNew get() = id == 0L
    val lacksDays get() = weekly && weekdays == 0

    fun at(minute: Int) = if (minute == this.minute) this else copy(minute = minute, epochDay = 0)
    fun weekly(on: Boolean) = copy(weekly = on, weekdays = if (on && weekdays == 0) WORKDAYS else weekdays)
    fun toggled(day: Int) = copy(weekdays = weekdays xor (1 shl day))

    /** Saving also switches it on. */
    fun alarm() = Alarm(id, minute, if (weekly) weekdays else 0, if (weekly) 0 else epochDay, stationId)

    /** When it will ring if it is saved now. */
    fun next(now: Long, zone: TimeZone = TimeZone.getDefault()): Long? =
        if (lacksDays) null else AlarmPlan.save(AlarmState(), alarm(), now, zone).alarms.single().let { AlarmTiming.next(it, now, zone)?.at }

    fun saved() = arrayListOf("$id", "$minute", "$weekly", "$weekdays", "$epochDay", "$stationId")

    companion object {
        private const val USUAL_MINUTE = 7 * 60
        private const val WORKDAYS = 0b0011111

        fun new(station: RadioStation?) = AlarmForm(stationId = station?.id?.takeIf { it > 0 } ?: 0)

        fun of(alarm: Alarm) = with(alarm) { AlarmForm(id, minute, isWeekly, weekdays, epochDay, stationId) }

        fun restored(saved: List<String>): AlarmForm? = runCatching {
            AlarmForm(saved[0].toLong(), saved[1].toInt(), saved[2].toBooleanStrict(), saved[3].toInt(), saved[4].toLong(), saved[5].toLong())
        }.getOrNull()
    }
}
