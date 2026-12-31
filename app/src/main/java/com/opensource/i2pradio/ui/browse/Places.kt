package com.opensource.i2pradio.ui.browse

import android.icu.text.AlphabeticIndex
import android.icu.text.RelativeDateTimeFormatter
import android.icu.text.NumberFormat
import android.icu.util.ULocale
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import com.opensource.i2pradio.data.radiobrowser.CountryInfo
import java.text.Collator
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** [stations] is null until the directory has said it. */
@Immutable
data class Country(val code: String, val name: String, val stations: Int?)

/** Nobody lives there, and no station is there. */
private val EMPTY = setOf("AQ", "BV", "GS", "HM", "TF", "UM")

/** The name of a country in the language of the app. [other] is for a code that the phone does not know. */
internal fun countryName(code: String, locale: Locale, other: String = code): String =
    if (code.length != 2) other else Locale("", code).getDisplayCountry(locale).takeUnless { it.isEmpty() || it.equals(code, ignoreCase = true) } ?: other

/** By name. Until the directory has sent its list, these are all countries that there are. [chosen] is always one of them. */
internal fun countries(known: List<CountryInfo>?, locale: Locale, chosen: String? = null): List<Country> {
    val words = Collator.getInstance(locale)
    val all = known?.filter { it.iso3166_1.length == 2 }?.groupBy { it.iso3166_1.uppercase() }?.map { (code, same) ->
        Country(code, countryName(code, locale, same.first().name), same.sumOf { it.stationCount })
    } ?: Locale.getISOCountries().filter { it !in EMPTY }.map { Country(it, countryName(it, locale), null) }
    val missing = chosen?.takeIf { code -> all.none { it.code == code } }?.let { Country(it, countryName(it, locale), if (known == null) null else 0) }
    return (all + listOfNotNull(missing)).map { it to words.getCollationKey(it.name) }.sortedBy { it.second }.map { it.first }
}

@Composable
internal fun appLocale(): Locale = LocalConfiguration.current.locales[0]

@Composable
internal fun countriesOf(known: List<CountryInfo>?, chosen: String?): List<Country> {
    val locale = appLocale()
    return remember(known, locale, chosen) { countries(known, locale, chosen) }
}

/** The letter under which each name stands, as the language of the app orders its names. */
internal fun lettersOf(names: List<String>, locale: Locale): List<String> {
    val index = AlphabeticIndex<Unit>(locale).buildImmutableIndex()
    return names.map { index.getBucket(index.getBucketIndex(it)).label }
}

/** 5210 as 5,210, in the digits that the whole app uses. Not Locale.ROOT, with which Android 7.0 crashes here. */
internal fun grouped(number: Int): String = String.format(Locale.US, "%,d", number)

private fun daysBetween(then: Long, now: Long): Int {
    fun midnight(at: Long) = Calendar.getInstance().run {
        timeInMillis = at
        set(Calendar.HOUR_OF_DAY, 12); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        timeInMillis
    }
    return Math.round((midnight(now) - midnight(then)) / 86_400_000.0).toInt()
}

/** When something was, by the days that lie between. */
internal sealed interface Day {
    data object Today : Day
    data object Yesterday : Day
    data class Before(val name: String) : Day
}

internal fun dayOf(then: Long, now: Long, locale: Locale): Day = when (val days = daysBetween(then, now)) {
    // A clock that was set back.
    in Int.MIN_VALUE..0 -> Day.Today
    1 -> Day.Yesterday
    else -> Day.Before(
        SimpleDateFormat(if (days < 7) "EEEE" else android.text.format.DateFormat.getBestDateTimePattern(locale, "dMMMM"), locale)
            .apply { numberFormat = java.text.NumberFormat.getIntegerInstance(Locale.ROOT).apply { isGroupingUsed = false } }.format(Date(then))
    )
}

/** "2 hours ago" */
internal fun ago(then: Long, now: Long, locale: Locale): String {
    val minutes = ((now - then) / 60_000).coerceAtLeast(1)
    val (count, unit) = when {
        minutes < 60 -> minutes to RelativeDateTimeFormatter.RelativeUnit.MINUTES
        minutes < 60 * 24 -> minutes / 60 to RelativeDateTimeFormatter.RelativeUnit.HOURS
        else -> minutes / (60 * 24) to RelativeDateTimeFormatter.RelativeUnit.DAYS
    }
    return RelativeDateTimeFormatter.getInstance(ULocale.forLocale(locale), NumberFormat.getInstance(ULocale.ENGLISH))
        .format(count.toDouble(), RelativeDateTimeFormatter.Direction.LAST, unit)
}
