package com.opensource.i2pradio.ui.schedule

import android.icu.text.DateFormatSymbols
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.recording.NotArmed
import com.opensource.i2pradio.recording.RunPhase
import com.opensource.i2pradio.recording.RunReason
import com.opensource.i2pradio.recording.RunState
import com.opensource.i2pradio.recording.ScheduleItem
import com.opensource.i2pradio.recording.ScheduleNeed
import com.opensource.i2pradio.recording.ScheduleNotifications
import com.opensource.i2pradio.recording.ScheduleRun
import com.opensource.i2pradio.recording.ScheduleState
import com.opensource.i2pradio.recording.ScheduleTiming
import com.opensource.i2pradio.recording.ScheduledRecordingService
import com.opensource.i2pradio.ui.parts.ActionChip
import com.opensource.i2pradio.ui.parts.Glyph
import com.opensource.i2pradio.ui.parts.PrimaryButton
import com.opensource.i2pradio.ui.parts.RadioIcons
import com.opensource.i2pradio.ui.parts.RadioSheet
import com.opensource.i2pradio.ui.parts.SecondaryButton
import com.opensource.i2pradio.ui.parts.SwitchMark
import com.opensource.i2pradio.ui.parts.wallClock
import com.opensource.i2pradio.ui.shell.clock
import com.opensource.i2pradio.ui.state.Way
import com.opensource.i2pradio.ui.state.willUse
import com.opensource.i2pradio.ui.theme.RadioShapes
import com.opensource.i2pradio.ui.theme.RadioText
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.ui.theme.RadioType
import com.opensource.i2pradio.ui.theme.foreign
import com.opensource.i2pradio.ui.theme.numbers
import com.opensource.i2pradio.ui.theme.radioString

/** How it is with a schedule now. [bad] is said in red before the rest. */
internal class ScheduleTold(val text: String, val bad: String? = null)

@Composable
internal fun told(item: ScheduleItem): ScheduleTold = when (item.state) {
    ScheduleState.OFF -> ScheduleTold(radioString(R.string.sch_off))
    // Of one that never began nothing is known, for example because its station was deleted
    ScheduleState.FINISHED -> if (item.lastRun == null) ScheduleTold("", radioString(R.string.schedule_result_missed)) else ScheduleTold(radioString(R.string.sch_finished))
    ScheduleState.ARMED -> ScheduleTold(item.window?.let { radioString(R.string.sch_next, dateAndTime(it.startMillis)) }.orEmpty())
    ScheduleState.RECORDING -> {
        val until = item.window?.let { foreign(clock(LocalContext.current, it.endMillis)) }.orEmpty()
        val doing = when (item.phase) {
            null, RunPhase.CONNECTING -> radioString(R.string.notification_connecting)
            RunPhase.RECORDING -> radioString(R.string.schedule_recording_until, until)
            RunPhase.WAITING_FOR_ROUTE -> radioString(R.string.schedule_waiting_for_route)
            RunPhase.WAITING_FOR_STATION -> radioString(R.string.schedule_waiting_for_station, until)
            RunPhase.WAITING_FOR_STORAGE -> radioString(R.string.schedule_reason_cannot_save)
        }
        val way = if (item.phase == RunPhase.WAITING_FOR_ROUTE) null else when (item.status?.network) {
            null -> null
            ProxyType.NONE -> Way.DIRECT
            ProxyType.TOR -> Way.TOR
            ProxyType.I2P -> Way.I2P
            ProxyType.CUSTOM -> Way.PROXY
        }?.let {
            // Not "through" before anything comes from there.
            if (item.phase != RunPhase.RECORDING) it.willUse.id else when (it) {
                Way.TOR -> R.string.sheet_through_tor
                Way.I2P -> R.string.sheet_through_i2p
                Way.PROXY -> R.string.sheet_through_proxy
                else -> R.string.route_direct
            }
        }
        ScheduleTold(listOfNotNull(doing, way?.let { radioString(it) }).joinToString("\n"))
    }
    ScheduleState.NOT_ARMED -> when (item.notArmed) {
        NotArmed.EXACT_ALARMS_DENIED -> ScheduleTold(radioString(R.string.sch_needs_alarms), radioString(R.string.sch_not_on_time))
        NotArmed.STATION_GONE -> ScheduleTold(radioString(R.string.sch_station_gone), radioString(R.string.sch_wont_start_sentence))
        NotArmed.STORAGE_DENIED -> ScheduleTold(radioString(R.string.sch_needs_storage), radioString(R.string.sch_wont_start_sentence))
        NotArmed.BACKGROUND_RESTRICTED -> ScheduleTold(radioString(R.string.sch_needs_background), radioString(R.string.sch_wont_start_sentence))
        NotArmed.NOT_SAVED -> ScheduleTold(radioString(R.string.schedule_sync_failed), radioString(R.string.sch_wont_start_sentence))
        null -> ScheduleTold("", radioString(R.string.sch_wont_start_sentence))
    }
}

private val NotArmed.need
    get() = when (this) {
        NotArmed.EXACT_ALARMS_DENIED -> ScheduleNeed.EXACT_ALARMS
        NotArmed.STORAGE_DENIED -> ScheduleNeed.STORAGE
        NotArmed.BACKGROUND_RESTRICTED -> ScheduleNeed.BACKGROUND
        NotArmed.STATION_GONE, NotArmed.NOT_SAVED -> null
    }

/** What helps, or stops a recording that runs. Nothing if there is nothing to do. */
@Composable
private fun Help(item: ScheduleItem, model: ScheduleModel, shell: ScheduleShell) {
    val context = LocalContext.current
    val need = item.notArmed?.need
    when {
        item.state == ScheduleState.RECORDING ->
            ActionChip(radioString(R.string.notification_action_stop), { ScheduledRecordingService.stop(context, item.schedule.id) }, Modifier.testTag("stop"))
        need != null -> ActionChip(radioString(R.string.sch_allow), { shell.allow(need) })
        item.notArmed == NotArmed.NOT_SAVED -> ActionChip(radioString(R.string.sheet_try_again), model::syncAgain)
    }
}

@Composable
private fun Told(told: ScheduleTold, modifier: Modifier = Modifier) {
    val c = RadioTheme.colors
    RadioText(buildAnnotatedString {
        if (told.bad != null) {
            withStyle(SpanStyle(c.badText, fontWeight = FontWeight.SemiBold)) { append(told.bad) }
            append(' ')
        }
        append(told.text)
    }, modifier, RadioType.meta, c.ink2)
}

/** One line for the record sheet. A tap opens its page. */
@Composable
internal fun ScheduleLine(item: ScheduleItem, model: ScheduleModel, shell: ScheduleShell, onOpen: () -> Unit) {
    val told = told(item)
    Row(
        Modifier.fillMaxWidth().clip(RadioShapes.field).clickable(role = Role.Button, onClick = onOpen).padding(horizontal = 6.dp, vertical = 8.dp),
        Arrangement.spacedBy(16.dp), Alignment.CenterVertically
    ) {
        Glyph(RadioIcons.calendar, 24.dp)
        Column(Modifier.weight(1f)) {
            RadioText(whenText(item.schedule.timing), style = RadioType.rowName)
            RadioText(foreign(item.stationName), Modifier.padding(top = 1.dp), RadioType.meta, RadioTheme.colors.ink2, maxLines = 1)
            if (item.state != ScheduleState.ARMED) Told(told, Modifier.padding(top = 1.dp))
        }
        Help(item, model, shell)
    }
}

/** Everything about a schedule, for the page about recordings. */
@Composable
internal fun ScheduleCard(item: ScheduleItem, items: List<ScheduleItem>, model: ScheduleModel, shell: ScheduleShell) {
    val c = RadioTheme.colors
    val schedule = item.schedule
    Column(
        Modifier.fillMaxWidth().clip(RadioShapes.card).background(c.panel).clickable(onClickLabel = radioString(R.string.button_edit), role = Role.Button) { shell.edit(item) }
            .padding(horizontal = 12.dp, vertical = 8.dp).testTag("schedule")
    ) {
        Row(Modifier.fillMaxWidth().heightIn(min = 62.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(start = 6.dp, top = 8.dp, bottom = 8.dp)) {
                RadioText(foreign(item.stationName), style = RadioType.rowName)
                RadioText(whenText(schedule.timing), Modifier.padding(top = 1.dp), RadioType.meta, c.ink2)
            }
            // What is over cannot be switched on again, only planned anew. A touch beside the switch opens the page.
            if (item.state != ScheduleState.FINISHED) {
                val name = foreign(item.stationName)
                Box(
                    Modifier.clip(RadioShapes.field).toggleable(schedule.isEnabled, role = Role.Switch) { model.setEnabled(schedule.id, it) }
                        .size(64.dp, 48.dp).semantics { contentDescription = name },
                    Alignment.Center
                ) { SwitchMark(schedule.isEnabled) }
            }
        }
        Column(Modifier.padding(start = 6.dp, end = 6.dp, bottom = 8.dp), Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Told(told(item), Modifier.weight(1f))
                Help(item, model, shell)
            }
            item.lastRun?.takeIf { it.state != RunState.RUNNING }?.let { Result(it) }
            val others = item.overlaps.mapNotNull { id -> items.firstOrNull { it.schedule.id == id }?.stationName }.distinct()
            if (others.isNotEmpty()) RadioText(radioString(R.string.sch_overlap, namesOf(others)), style = RadioType.meta, color = c.ink2)
        }
    }
}

@Composable
internal fun namesOf(names: List<String>): String = names.map { foreign(it) }.joinToString(radioString(R.string.list_separator))

/** How the last one went: "Recording saved, 27 Dec 20:00, 60 of 60 min" and what was wrong. */
@Composable
private fun Result(run: ScheduleRun) {
    val c = RadioTheme.colors
    val wanted = run.reason == RunReason.STOPPED || run.reason == RunReason.CHANGED
    val good = run.state == RunState.SAVED || run.state == RunState.PARTLY && wanted
    val planned = ((run.window.endMillis - run.window.startMillis) / 60_000).toString()
    val how = radioString(
        if (good) R.string.schedule_result_saved else if (run.state == RunState.PARTLY) R.string.schedule_result_partly else R.string.schedule_result_missed
    )
    RadioText(
        listOfNotNull(
            how, dayAndTimeOf(run.window.startMillis),
            if (run.recordedMillis > 0) radioString(R.string.sch_minutes_of, ((run.recordedMillis + 30_000) / 60_000).toString(), planned) else null
        ).joinToString(radioString(R.string.list_separator)),
        style = RadioType.meta.copy(fontWeight = FontWeight.Medium), color = if (good) c.ink else c.badText
    )
    run.reason?.let { RadioText(radioString(ScheduleNotifications.textOf(it)), style = RadioType.meta, color = c.ink2) }
    // An encrypted recording has none
    run.files.filter { it.isNotEmpty() }.forEach { RadioText(foreign(it.substringAfterLast('/')), style = RadioType.small, color = c.ink2) }
}

/** Past days have no short name that could mean the next one. */
@Composable
private fun dayAndTimeOf(millis: Long): String =
    if (dayAt(millis) == dayAt(System.currentTimeMillis())) dayAndTime(millis) else dayText(dayAt(millis), "dMMM") + " " + foreign(clock(LocalContext.current, millis))

/** Seven days as bars. Solid ones will be recorded, an outline will not. The list below says the same in words. */
@Composable
internal fun WeekChart(items: List<ScheduleItem>, modifier: Modifier = Modifier) {
    val c = RadioTheme.colors
    val now = wallClock(60_000)
    val week = remember(items, now / 60_000) { weekOf(items, now) }
    val names = weekdayNames(DateFormatSymbols.ABBREVIATED)
    val row = 25.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.4f)
    Row(modifier.clearAndSetSemantics { }, Arrangement.spacedBy(10.dp)) {
        // As wide as the longest name.
        Column {
            week.forEach {
                Box(Modifier.height(row), Alignment.CenterStart) {
                    RadioText(names[ScheduleTiming.weekday(dayAt(it.startMillis + 43_200_000))], style = RadioType.small, color = c.ink2, maxLines = 1)
                }
            }
        }
        Column(Modifier.weight(1f)) {
            week.forEach { day ->
                BoxWithConstraints(Modifier.fillMaxWidth().height(row).padding(vertical = 2.5.dp).background(c.panel, RoundedCornerShape(8.dp))) {
                    day.bars.forEach { bar ->
                        val length = (maxWidth * (bar.to - bar.from)).coerceAtLeast(16.dp)
                        val shape = RoundedCornerShape(6.dp)
                        Box(
                            Modifier.align(Alignment.CenterStart).offset(x = (maxWidth * bar.from).coerceAtMost(maxWidth - length)).size(length, 10.dp)
                                .then(if (bar.willRun) Modifier.background(c.rec, shape) else Modifier.border(2.dp, c.badText, shape))
                        )
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 2.dp), Arrangement.SpaceBetween) {
                val hours = if (LocalDensity.current.fontScale >= 1.4f) listOf(0, 12, 24) else listOf(0, 6, 12, 18, 24)
                hours.forEach { RadioText("$it:00", style = RadioType.small.numbers, color = c.ink2) }
            }
        }
    }
}

internal val ScheduleNeed.why
    get() = when (this) {
        ScheduleNeed.EXACT_ALARMS -> R.string.sch_why_alarms
        ScheduleNeed.STORAGE -> R.string.sch_why_storage
        ScheduleNeed.BACKGROUND -> R.string.sch_why_background
        ScheduleNeed.NOTIFICATIONS -> R.string.sch_why_notifications
        ScheduleNeed.FULL_SCREEN -> R.string.alarm_why_full_screen
    }

internal val ScheduleNeed.toAllow
    get() = when (this) {
        ScheduleNeed.EXACT_ALARMS -> R.string.sch_allow_alarms
        ScheduleNeed.STORAGE -> R.string.sch_allow_storage
        ScheduleNeed.BACKGROUND -> R.string.sch_allow_background
        ScheduleNeed.NOTIFICATIONS -> R.string.sch_allow_notifications
        ScheduleNeed.FULL_SCREEN -> R.string.alarm_allow_full_screen
    }

/** What is asked after a schedule was saved or switched on, or if that did not reach the alarms. */
@Composable
fun ScheduleSheets(model: ScheduleModel, shell: ScheduleShell) {
    if (model.isNotSynced) RadioSheet(radioString(R.string.sch_not_synced), model::leaveNotSynced) {
        RadioText(radioString(R.string.schedule_sync_failed), Modifier.padding(bottom = 18.dp))
        PrimaryButton(radioString(R.string.sheet_try_again), {
            model.leaveNotSynced()
            model.syncAgain()
        }, Modifier.fillMaxWidth())
    }
    else ScheduleQuestion(model.asks.firstOrNull(), model::asked, onAllow = shell::allow)
}

@Composable
internal fun ScheduleQuestion(need: ScheduleNeed?, onAsked: () -> Unit, why: Int? = need?.why, onAllow: (ScheduleNeed) -> Unit) {
    // Every question gets its own sheet. One that was swiped away stays hidden, and would lie unseen over the app.
    if (need != null) key(need) {
        RadioSheet(radioString(need.toAllow), onAsked) {
            RadioText(radioString(why ?: need.why), Modifier.padding(bottom = 18.dp))
            PrimaryButton(radioString(R.string.sch_allow), {
                onAsked()
                onAllow(need)
            }, Modifier.fillMaxWidth().padding(bottom = 10.dp))
            SecondaryButton(radioString(R.string.sch_not_now), onAsked, Modifier.fillMaxWidth())
        }
    }
}
