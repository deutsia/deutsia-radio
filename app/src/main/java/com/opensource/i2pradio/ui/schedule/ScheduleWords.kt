package com.opensource.i2pradio.ui.schedule

import android.content.Context
import android.icu.text.DateFormatSymbols
import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.opensource.i2pradio.R
import com.opensource.i2pradio.recording.ScheduleTiming
import com.opensource.i2pradio.ui.browse.appLocale
import com.opensource.i2pradio.ui.shell.clock
import com.opensource.i2pradio.ui.theme.foreign
import com.opensource.i2pradio.ui.theme.radioString
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

private val UTC = TimeZone.getTimeZone("UTC")
private const val DAY_MILLIS = 86_400_000L

/** In the words of the language and the digits 0 to 9. [parts] are letters of a date pattern, in any order. */
internal fun dateText(millis: Long, parts: String, locale: Locale, zone: TimeZone = TimeZone.getDefault()): String =
    SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, parts), locale).apply {
        timeZone = zone
        numberFormat = NumberFormat.getIntegerInstance(Locale.ROOT).apply { isGroupingUsed = false }
    }.format(Date(millis))

@Composable
internal fun dayText(epochDay: Long, parts: String = "EEEEdMMMM"): String {
    val locale = appLocale()
    return remember(epochDay, parts, locale) { dateText(epochDay * DAY_MILLIS, parts, locale, UTC) }
}

/** "20:00" or "8:00 PM", as the phone writes it. */
@Composable
internal fun timeText(minute: Int): String = foreign(timeOf(LocalContext.current, minute))

private fun timeOf(context: Context, minute: Int): String =
    SimpleDateFormat(if (DateFormat.is24HourFormat(context)) "HH:mm" else "h:mm a", Locale.ENGLISH).apply { timeZone = UTC }.format(Date(minute * 60_000L))

/** "Sunday 27 December, 20:00" on the clock of this phone. */
@Composable
internal fun dateAndTime(millis: Long): String {
    val locale = appLocale()
    return listOf(remember(millis, locale) { dateText(millis, "EEEEdMMMM", locale) }, foreign(clock(LocalContext.current, millis)))
        .joinToString(radioString(R.string.list_separator))
}

/** The short one: "Today, 20:00", "Sunday 20:00" or "27 Dec 20:00". */
@Composable
internal fun dayAndTime(millis: Long): String {
    val locale = appLocale()
    val time = foreign(clock(LocalContext.current, millis))
    val away = dayAt(millis) - dayAt(System.currentTimeMillis())
    return if (away == 0L) radioString(R.string.find_today, time)
    else remember(millis, locale, away) { dateText(millis, if (away in 1..6) "EEEE" else "dMMM", locale) } + " " + time
}

/** The names of the days by the bits of [ScheduleTiming.weekdays]: 0 is Monday. */
@Composable
internal fun weekdayNames(width: Int = DateFormatSymbols.WIDE): List<String> {
    val locale = appLocale()
    return remember(locale, width) {
        val names = DateFormatSymbols.getInstance(locale).getWeekdays(DateFormatSymbols.STANDALONE, width)
        List(7) { names[if (it == 6) Calendar.SUNDAY else Calendar.MONDAY + it] }
    }
}

/** The bits in the order of a week, which does not begin with Monday everywhere. */
@Composable
internal fun weekOrder(): List<Int> {
    val locale = appLocale()
    return remember(locale) {
        val first = (Calendar.getInstance(locale).firstDayOfWeek + 5) % 7
        List(7) { (first + it) % 7 }
    }
}

private const val WORKDAYS = 0b0011111

@Composable
internal fun daysText(weekdays: Int): String {
    val days = weekOrder().filter { weekdays shr it and 1 == 1 }
    return when {
        weekdays == ScheduleTiming.ALL_DAYS -> radioString(R.string.sch_every_day)
        weekdays == WORKDAYS -> radioString(R.string.sch_weekdays)
        days.size == 1 -> weekdayNames()[days.single()]
        else -> weekdayNames(DateFormatSymbols.ABBREVIATED).let { names -> days.joinToString(radioString(R.string.list_separator)) { names[it] } }
    }
}

/** "Sunday 20:00 to 21:00" */
@Composable
internal fun whenText(timing: ScheduleTiming): String {
    val day = if (timing.isWeekly) daysText(timing.weekdays) else dayText(timing.epochDay, "EEEdMMM")
    return day + " " + radioString(R.string.sch_range, timeText(timing.startMinute), timeText(timing.endMinute))
}
