package com.opensource.i2pradio.ui.alarm

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.opensource.i2pradio.R
import com.opensource.i2pradio.alarm.AlarmItem
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.recording.ScheduleNeed
import com.opensource.i2pradio.ui.library.Message
import com.opensource.i2pradio.ui.library.RedButton
import com.opensource.i2pradio.ui.parts.ConnectedGroup
import com.opensource.i2pradio.ui.parts.Glyph
import com.opensource.i2pradio.ui.parts.IconAction
import com.opensource.i2pradio.ui.parts.Note
import com.opensource.i2pradio.ui.parts.PrimaryButton
import com.opensource.i2pradio.ui.parts.RadioIcons
import com.opensource.i2pradio.ui.parts.RadioSheet
import com.opensource.i2pradio.ui.parts.SecondaryButton
import com.opensource.i2pradio.ui.parts.StationArt
import com.opensource.i2pradio.ui.parts.SwitchMark
import com.opensource.i2pradio.ui.parts.wallClock
import com.opensource.i2pradio.ui.parts.word
import com.opensource.i2pradio.ui.player.RouteSignIcon
import com.opensource.i2pradio.ui.player.Wheel
import com.opensource.i2pradio.ui.schedule.Days
import com.opensource.i2pradio.ui.schedule.Field
import com.opensource.i2pradio.ui.schedule.ScheduleQuestion
import com.opensource.i2pradio.ui.schedule.StationPicker
import com.opensource.i2pradio.ui.schedule.Wrong
import com.opensource.i2pradio.ui.schedule.dayAndTime
import com.opensource.i2pradio.ui.schedule.daysText
import com.opensource.i2pradio.ui.schedule.timeText
import com.opensource.i2pradio.ui.schedule.toAllow
import com.opensource.i2pradio.ui.state.RouteUiState
import com.opensource.i2pradio.ui.state.Way
import com.opensource.i2pradio.ui.theme.RadioShapes
import com.opensource.i2pradio.ui.theme.RadioText
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.ui.theme.RadioType
import com.opensource.i2pradio.ui.theme.foreign
import com.opensource.i2pradio.ui.theme.numbers
import com.opensource.i2pradio.ui.theme.radioString
import com.opensource.i2pradio.ui.theme.strong

/** Every alarm with its switch. A tap opens its page. */
@Composable
fun AlarmList(model: AlarmModel, route: RouteUiState, onNew: () -> Unit, onClose: () -> Unit, onAllow: (ScheduleNeed) -> Unit) = Page(
    radioString(R.string.alarm_list), onClose, { IconAction(RadioIcons.plus, radioString(R.string.alarm_new), onNew) }
) {
    val items by model.items.collectAsStateWithLifecycle()
    val alarms = items ?: return@Page
    if (alarms.isEmpty()) return@Page Message(radioString(R.string.alarm_none), radioString(R.string.alarm_fallback)) {
        PrimaryButton(radioString(R.string.alarm_new), onNew, Modifier.testTag("new alarm"), RadioIcons.plus)
    }
    val next = alarms.mapNotNull { it.next }.minOrNull()
    if (next != null) {
        NextRing(radioString(R.string.alarm_next), next)
        Problems(model, onAllow)
    }
    alarms.forEach { AlarmCard(it, route, { on -> model.setEnabled(it.alarm.id, on) }) { model.edit(AlarmForm.of(it.alarm)) } }
    if (model.needsLibraryNote && alarms.any { it.alarm.isEnabled }) Note(radioString(R.string.alarm_library_note), icon = RadioIcons.lock)
}

@Composable
private fun AlarmCard(item: AlarmItem, route: RouteUiState, onSwitch: (Boolean) -> Unit, onOpen: () -> Unit) {
    val c = RadioTheme.colors
    val alarm = item.alarm
    val ink = if (alarm.isEnabled) c.ink else c.ink2
    val time = timeText(alarm.minute)
    Column(
        Modifier.fillMaxWidth().clip(RadioShapes.card).background(c.panel).clickable(onClickLabel = radioString(R.string.button_edit), role = Role.Button, onClick = onOpen)
            .padding(start = 18.dp, end = 12.dp, top = 10.dp, bottom = 14.dp).testTag("alarm")
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            RadioText(time, Modifier.weight(1f), RadioType.title.numbers.copy(fontSize = 40.sp, lineHeight = 46.sp), ink)
            Box(
                Modifier.clip(RadioShapes.field).toggleable(alarm.isEnabled, role = Role.Switch, onValueChange = onSwitch)
                    .size(64.dp, 48.dp).semantics { contentDescription = time },
                Alignment.Center
            ) { SwitchMark(alarm.isEnabled) }
        }
        RadioText(if (alarm.isWeekly) daysText(alarm.weekdays) else radioString(R.string.sch_once), style = RadioType.chip, color = ink)
        Row(Modifier.padding(top = 8.dp, end = 6.dp), Arrangement.spacedBy(9.dp), Alignment.CenterVertically) {
            val station = item.station
            if (station != null) StationArt(station, 28.dp)
            RadioText(
                if (station != null) foreign(station.name) else radioString(if (item.isStationGone) R.string.alarm_station_gone else R.string.alarm_phone_sound),
                Modifier.weight(1f), RadioType.chip, if (item.isStationGone) c.badText else ink, maxLines = 2
            )
            if (station != null) WayMark(route.wayOf(station))
        }
    }
}

/** Sign and word of a way. */
@Composable
private fun WayMark(way: Way) = Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
    val c = RadioTheme.colors
    val color = if (way.works) c.ink else c.badText
    RouteSignIcon(way.sign, 15.dp, color, c.panel)
    RadioText(radioString(way.word), style = RadioType.meta.strong, color = color)
}

/** Sets one alarm. [stations] is null while the library is not open. */
@Composable
fun AlarmPage(
    model: AlarmModel, route: RouteUiState, stations: List<RadioStation>?, onClose: () -> Unit, onAllow: (ScheduleNeed) -> Unit,
    /** The page is done, and nothing on it is kept. */
    onLeft: () -> Unit
) {
    val form = model.form ?: return
    val c = RadioTheme.colors
    var picking by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    val station = remember(stations, form.stationId) { stations?.firstOrNull { it.id == form.stationId } }
    Page(
        radioString(if (form.isNew) R.string.alarm_new else R.string.alarm_title), onClose,
        { if (!form.isNew) IconAction(RadioIcons.trash, radioString(R.string.alarm_delete), { deleting = true }, tint = c.badText) }
    ) {
        TimeWheels(form.minute) { model.change(form.at(it)) }
        ConnectedGroup(
            listOf(radioString(R.string.sch_once), radioString(R.string.sch_weekly)), if (form.weekly) 1 else 0, { model.change(form.weekly(it == 1)) },
            Modifier.fillMaxWidth(), fill = true
        )
        if (form.weekly) Days(form.weekdays) { model.change(form.toggled(it)) }
        if (model.showsErrors && form.lacksDays) Wrong(R.string.sch_no_days)
        Field(
            radioString(R.string.sch_station), if (form.stationId == 0L) radioString(R.string.sch_choose_station) else foreign(station?.name.orEmpty()),
            Modifier.fillMaxWidth().testTag("station"),
            error = when {
                form.stationId == 0L -> if (model.showsErrors) radioString(R.string.sch_no_station) else null
                stations != null && station == null -> radioString(R.string.sch_station_gone)
                else -> null
            },
            leading = station?.let { { StationArt(it, 44.dp) } }, trailing = station?.let { { WayMark(route.wayOf(it)) } }
        ) { picking = true }
        form.next(wallClock(5_000))?.let { NextRing(radioString(R.string.alarm_rings), it) }
        RadioText(radioString(R.string.alarm_fallback), Modifier.padding(horizontal = 4.dp), RadioType.meta, c.ink2)
        Problems(model, onAllow)
        if (model.needsLibraryNote) Note(radioString(R.string.alarm_library_note), icon = RadioIcons.lock)
        PrimaryButton(radioString(R.string.button_save), model::save, Modifier.fillMaxWidth().padding(top = 4.dp).testTag("save"))
    }
    if (picking) StationPicker(stations.orEmpty(), form.stationId, { picking = false }) {
        model.change(form.copy(stationId = it.id))
        picking = false
    }
    if (deleting) RadioSheet(radioString(R.string.alarm_delete_title), { deleting = false }) {
        RedButton(radioString(R.string.alarm_delete), RadioIcons.trash) {
            model.delete(form.id)
            onLeft()
        }
        SecondaryButton(radioString(R.string.button_cancel), { deleting = false }, Modifier.fillMaxWidth().padding(top = 10.dp))
    }
    if (model.asksToDiscard) RadioSheet(radioString(R.string.edit_discard_title), model::keepEditing) {
        PrimaryButton(radioString(R.string.edit_keep), model::keepEditing, Modifier.fillMaxWidth().padding(bottom = 10.dp))
        RedButton(radioString(R.string.edit_discard), null, onLeft)
    }
}

/** In the 12 or 24 hours of the phone. */
@Composable
private fun TimeWheels(minute: Int, onChange: (Int) -> Unit) {
    val hour = minute / 60
    val hours = radioString(R.string.settings_sleep_timer_hours_label)
    val by24 = DateFormat.is24HourFormat(LocalContext.current)
    // Hours stand before minutes in every language.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally)) {
            if (by24) Wheel(hour, 0..23, 1, hours, round = true, digits = 2) { onChange(it * 60 + minute % 60) }
            else Wheel((hour + 11) % 12 + 1, 1..12, 1, hours, round = true) { onChange((it % 12 + hour / 12 * 12) * 60 + minute % 60) }
            Wheel(minute % 60, 0..59, 1, radioString(R.string.settings_sleep_timer_minutes_label), round = true, digits = 2) { onChange(hour * 60 + it) }
        }
        if (!by24) Row(Modifier.fillMaxWidth(), Arrangement.Center) {
            ConnectedGroup(listOf("AM", "PM"), hour / 12, { onChange((hour % 12 + it * 12) * 60 + minute % 60) })
        }
    }
}

@Composable
private fun Page(title: String, onClose: () -> Unit, action: @Composable () -> Unit, content: @Composable ColumnScope.() -> Unit) = Column(
    Modifier.fillMaxSize().background(RadioTheme.colors.page), horizontalAlignment = Alignment.CenterHorizontally
) {
    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        IconAction(RadioIcons.back, radioString(R.string.lib_back), onClose)
        RadioText(title, Modifier.weight(1f).padding(horizontal = 4.dp).semantics { heading() }, RadioType.heading)
        action()
    }
    Column(
        Modifier.weight(1f).widthIn(max = 600.dp).verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 28.dp),
        Arrangement.spacedBy(10.dp), content = content
    )
}

/** "Tuesday 07:00, in 9 h 13 min" */
@Composable
private fun NextRing(title: String, at: Long) {
    val c = RadioTheme.colors
    Column(Modifier.fillMaxWidth().clip(RadioShapes.choice).background(c.off).padding(horizontal = 18.dp, vertical = 14.dp)) {
        RadioText(title, style = RadioType.meta, color = c.offOn2)
        RadioText(
            dayAndTime(at), Modifier.padding(vertical = 2.dp).testTag("next"),
            RadioType.heading.numbers.copy(fontSize = RadioType.heading.fontSize * 0.92f), c.offOn
        )
        val minutes = ((at - wallClock(5_000) + 59_999) / 60_000).coerceAtLeast(1)
        if (minutes < 24 * 60) RadioText(
            if (minutes < 60) radioString(R.string.alarm_in_minutes, minutes.toString())
            else radioString(R.string.alarm_in_hours, (minutes / 60).toString(), (minutes % 60).toString()),
            style = RadioType.meta.numbers, color = c.offOn2
        )
    }
}

/** What keeps alarms from being heard, and what helps. */
@Composable
private fun Problems(model: AlarmModel, onAllow: (ScheduleNeed) -> Unit) {
    model.missing.firstOrNull()?.let {
        Note(radioString(it.whyForAlarm), warning = it.isRequired)
        SecondaryButton(radioString(it.toAllow), { onAllow(it) }, Modifier.fillMaxWidth())
    }
}

private val ScheduleNeed.whyForAlarm
    get() = when (this) {
        ScheduleNeed.BACKGROUND -> R.string.alarm_why_background
        ScheduleNeed.NOTIFICATIONS -> R.string.alarm_why_notifications
        ScheduleNeed.FULL_SCREEN -> R.string.alarm_why_full_screen
        ScheduleNeed.EXACT_ALARMS, ScheduleNeed.STORAGE -> R.string.alarm_why_exact
    }

/** What is asked after an alarm was saved or switched on. */
@Composable
fun AlarmQuestions(model: AlarmModel, onAllow: (ScheduleNeed) -> Unit) =
    model.asks.firstOrNull().let { ScheduleQuestion(it, model::asked, it?.whyForAlarm, onAllow) }
