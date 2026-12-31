package com.opensource.i2pradio.ui.schedule

import android.icu.text.DateFormatSymbols
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.recording.ScheduleNeed
import com.opensource.i2pradio.recording.ScheduleRepository
import com.opensource.i2pradio.ui.library.RedButton
import com.opensource.i2pradio.ui.parts.ConnectedGroup
import com.opensource.i2pradio.ui.parts.Glyph
import com.opensource.i2pradio.ui.parts.IconAction
import com.opensource.i2pradio.ui.parts.Note
import com.opensource.i2pradio.ui.parts.PrimaryButton
import com.opensource.i2pradio.ui.parts.RadioField
import com.opensource.i2pradio.ui.parts.RadioIcons
import com.opensource.i2pradio.ui.parts.RadioSheet
import com.opensource.i2pradio.ui.parts.SecondaryButton
import com.opensource.i2pradio.ui.parts.StationArt
import com.opensource.i2pradio.ui.parts.SwitchLine
import com.opensource.i2pradio.ui.parts.wallClock
import com.opensource.i2pradio.ui.player.Wheel
import com.opensource.i2pradio.ui.shell.ShellFrame
import com.opensource.i2pradio.ui.state.RouteUiState
import com.opensource.i2pradio.ui.state.Way
import com.opensource.i2pradio.ui.state.willUse
import com.opensource.i2pradio.ui.theme.RadioShapes
import com.opensource.i2pradio.ui.theme.RadioText
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.ui.theme.RadioType
import com.opensource.i2pradio.ui.theme.foreign
import com.opensource.i2pradio.ui.theme.numbers
import com.opensource.i2pradio.ui.theme.radioString
import java.util.TimeZone

private enum class Picking { STATION, DAY, START, END, DELETE }

/** Plans one recording. [stations] is null while the library is not open. */
@Composable
fun SchedulePage(
    model: ScheduleModel, route: RouteUiState, stations: List<RadioStation>?, shell: ScheduleShell, onClose: () -> Unit, onSave: () -> Unit,
    /** The user does not want to keep what was changed. */
    onDiscarded: () -> Unit
) {
    val form = model.form ?: return
    val c = RadioTheme.colors
    var picking by rememberSaveable { mutableStateOf<Picking?>(null) }
    val station = remember(stations, form.stationId) { stations?.firstOrNull { it.id == form.stationId } }
    val now = wallClock(10_000)
    Column(Modifier.fillMaxSize().background(c.page), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconAction(RadioIcons.back, radioString(R.string.lib_back), onClose)
            RadioText(
                radioString(if (form.isNew) R.string.sch_new else R.string.sch_edit), Modifier.weight(1f).padding(horizontal = 4.dp).semantics { heading() }, RadioType.heading
            )
            if (!form.isNew) IconAction(RadioIcons.trash, radioString(R.string.sch_delete), { picking = Picking.DELETE }, tint = c.badText)
        }
        val whenAndWhat = @Composable {
            Field(
                radioString(R.string.sch_station),
                if (form.stationId == 0L) radioString(R.string.sch_choose_station) else foreign(station?.name ?: form.stationName),
                Modifier.fillMaxWidth().testTag("station"),
                error = model.errors[ScheduleField.STATION]?.let { radioString(it) }
                    ?: if (form.stationId != 0L && stations != null && station == null) radioString(R.string.sch_station_gone) else null,
                leading = station?.let { { StationArt(it, 44.dp) } }
            ) { picking = Picking.STATION }
            ConnectedGroup(
                listOf(radioString(R.string.sch_once), radioString(R.string.sch_weekly)), if (form.weekly) 1 else 0, { model.change(form.weekly(it == 1)) },
                Modifier.fillMaxWidth(), fill = true
            )
            if (form.weekly) Days(form.weekdays) { model.change(form.toggled(it)) }
            else Field(radioString(R.string.sch_day), dayText(form.epochDay), Modifier.fillMaxWidth().testTag("day")) { picking = Picking.DAY }
            model.errors[ScheduleField.DAYS]?.let { Wrong(it) }
            val ends = radioString(if (form.endsNextDay) R.string.sch_ends_next else R.string.sch_ends)
            if (LocalDensity.current.fontScale >= 1.4f) {
                Field(radioString(R.string.sch_starts), timeText(form.startMinute), Modifier.fillMaxWidth().testTag("starts")) { picking = Picking.START }
                Field(ends, timeText(form.endMinute), Modifier.fillMaxWidth().testTag("ends")) { picking = Picking.END }
            } else Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Field(radioString(R.string.sch_starts), timeText(form.startMinute), Modifier.weight(1f).testTag("starts")) { picking = Picking.START }
                Field(ends, timeText(form.endMinute), Modifier.weight(1f).testTag("ends")) { picking = Picking.END }
            }
            model.errors[ScheduleField.TIME]?.let { Wrong(it) }
            if (form.timeZone != TimeZone.getDefault().id) RadioText(
                radioString(R.string.sch_zone, foreign(form.timeZone.replace('_', ' '))), Modifier.padding(horizontal = 4.dp), RadioType.meta, c.ink2
            )
            if (!form.isNew) SwitchLine(radioString(R.string.sch_on), form.isEnabled, { model.change(form.copy(isEnabled = it)) })
        }
        val result = @Composable {
            Next(form, station, route, now)
            if (model.overlaps.isNotEmpty()) RadioText(
                radioString(R.string.sch_overlap, namesOf(model.overlaps)), Modifier.padding(horizontal = 4.dp).semantics { liveRegion = LiveRegionMode.Polite },
                RadioType.meta, c.ink2
            )
            val need = model.missing.firstOrNull { it.isRequired }
            if (need != null) Note(radioString(need.why), icon = if (need == ScheduleNeed.EXACT_ALARMS) RadioIcons.waiting else RadioIcons.info)
            if (ScheduleRepository.needsEncryptionNote(LocalContext.current)) Note(radioString(R.string.schedule_encrypted_library_note), icon = RadioIcons.lock)
            PrimaryButton(radioString(R.string.button_save), onSave, Modifier.fillMaxWidth().padding(top = 4.dp).testTag("save"))
            if (need != null) SecondaryButton(radioString(need.toAllow), { shell.allow(need) }, Modifier.fillMaxWidth())
        }
        val gap = Arrangement.spacedBy(10.dp)
        val edges = Modifier.padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 28.dp)
        // Beside each other what comes of a change is seen at once, also on a low screen.
        if (ShellFrame.current.halves) Row(Modifier.weight(1f).widthIn(max = 960.dp).fillMaxWidth()) {
            Column(Modifier.weight(1.1f).verticalScroll(rememberScrollState()).then(edges), gap) { whenAndWhat() }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).then(edges), gap) { result() }
        } else Column(Modifier.weight(1f).widthIn(max = 600.dp).verticalScroll(rememberScrollState()).then(edges), gap) {
            whenAndWhat()
            result()
        }
    }
    val close = { picking = null }
    when (picking) {
        null -> Unit
        Picking.STATION -> StationPicker(stations.orEmpty(), form.stationId, close) {
            model.change(form.with(it))
            close()
        }
        Picking.DAY -> DayPicker(form.epochDay, dayAt(now), close) {
            model.change(form.copy(epochDay = it))
            close()
        }
        Picking.START -> TimePicker(R.string.sch_starts, form.startMinute, close) { model.change(form.startingAt(it)) }
        Picking.END -> TimePicker(R.string.sch_ends, form.endMinute, close) { model.change(form.copy(endMinute = it)) }
        Picking.DELETE -> RadioSheet(radioString(R.string.sch_delete_title), close) {
            RadioText(radioString(R.string.sch_delete_detail), Modifier.padding(bottom = 18.dp))
            RedButton(radioString(R.string.sch_delete), RadioIcons.trash) {
                close()
                model.delete(form.id)
                model.close()
                onDiscarded()
            }
            SecondaryButton(radioString(R.string.button_cancel), close, Modifier.fillMaxWidth().padding(top = 10.dp))
        }
    }
    if (model.asksToDiscard) RadioSheet(radioString(R.string.edit_discard_title), model::keepEditing) {
        PrimaryButton(radioString(R.string.edit_keep), model::keepEditing, Modifier.fillMaxWidth().padding(bottom = 10.dp))
        RedButton(radioString(R.string.edit_discard), null) {
            model.close()
            onDiscarded()
        }
    }
}

@Composable
internal fun Wrong(text: Int) =
    RadioText(radioString(text), Modifier.padding(horizontal = 4.dp).semantics { liveRegion = LiveRegionMode.Polite }, RadioType.meta, RadioTheme.colors.badText)

/** Looks like a field, and a tap opens the choices. */
@Composable
internal fun Field(
    label: String, value: String, modifier: Modifier, error: String? = null, leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null, onClick: () -> Unit
) = Column(modifier) {
    val c = RadioTheme.colors
    Row(
        Modifier.fillMaxWidth().clip(RadioShapes.field).background(c.panel).then(if (error != null) Modifier.border(2.dp, c.badText, RadioShapes.field) else Modifier)
            .clickable(role = Role.Button, onClick = onClick).semantics { if (error != null) error(error) }
            .heightIn(min = 58.dp).padding(horizontal = if (leading != null) 12.dp else 16.dp, vertical = 9.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically
    ) {
        leading?.invoke()
        Column(Modifier.weight(1f)) {
            RadioText(label, style = RadioType.small, color = c.ink2)
            RadioText(value, style = RadioType.rowName.numbers)
        }
        trailing?.invoke()
        Glyph(RadioIcons.down, 15.dp, c.ink2)
    }
    if (error != null) RadioText(error, Modifier.padding(start = 16.dp, top = 4.dp).semantics { liveRegion = LiveRegionMode.Polite }, RadioType.meta, c.badText)
}

@Composable
internal fun Days(chosen: Int, onToggle: (Int) -> Unit) {
    val c = RadioTheme.colors
    val names = weekdayNames()
    // Two letters where the language has them, or one.
    val short = weekdayNames(DateFormatSymbols.SHORT).takeIf { all -> all.all { it.length <= 3 } } ?: weekdayNames(DateFormatSymbols.NARROW)
    // Seven large words are too much for one line.
    val rows = if (LocalDensity.current.fontScale >= 1.4f) 4 else 7
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        weekOrder().chunked(rows).forEach { part ->
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(4.dp)) {
                part.forEach { day ->
                    val on = chosen shr day and 1 == 1
                    Box(
                        Modifier.weight(1f).clip(RadioShapes.round).background(if (on) c.ink else c.panel).toggleable(on, role = Role.Checkbox) { onToggle(day) }
                            .heightIn(min = 48.dp).semantics(mergeDescendants = true) { contentDescription = names[day] },
                        Alignment.Center
                    ) { RadioText(short[day], style = RadioType.chip, color = if (on) c.page else c.ink, align = TextAlign.Center, maxLines = 1) }
                }
                repeat(rows - part.size) { Box(Modifier.weight(1f)) }
            }
        }
    }
}

/** When it runs, how long, how large and on which way, in words. */
@Composable
private fun Next(form: ScheduleForm, station: RadioStation?, route: RouteUiState, now: Long) {
    val c = RadioTheme.colors
    val next = if (form.isEnabled) form.next(now) else null
    Column(Modifier.fillMaxWidth().clip(RadioShapes.choice).background(c.off).padding(horizontal = 18.dp, vertical = 14.dp)) {
        RadioText(radioString(R.string.sch_next_title), style = RadioType.meta, color = c.offOn2)
        RadioText(
            if (next != null) dateAndTime(next.startMillis) else radioString(R.string.sch_no_next), Modifier.padding(vertical = 2.dp).testTag("next"),
            RadioType.heading.numbers.copy(fontSize = RadioType.heading.fontSize * 0.92f), c.offOn
        )
        if (next == null) return@Column
        val seconds = (next.endMillis - next.startMillis) / 1000
        RadioText(
            listOfNotNull(
                radioString(R.string.mini_minutes, (seconds / 60).toString()),
                station?.bitrate?.takeIf { it > 0 }?.let { radioString(R.string.sch_about_mb, (it * seconds / 8000).coerceAtLeast(1).toString()) }
            ).joinToString(radioString(R.string.list_separator)), style = RadioType.meta, color = c.offOn2
        )
        if (station != null) RadioText(
            radioString(
                when (val way = route.wayOf(station)) {
                    Way.BLOCKED -> R.string.route_station_invalid
                    Way.NEEDS_I2P -> R.string.player_needs_i2p
                    // Also while Tor or the proxy is not there: it waits for them.
                    else -> way.willUse.id
                }
            ), style = RadioType.meta, color = c.offOn2
        )
    }
}

@Composable
internal fun StationPicker(stations: List<RadioStation>, chosen: Long, onDismiss: () -> Unit, onChoose: (RadioStation) -> Unit) =
    RadioSheet(radioString(R.string.sch_choose_station), onDismiss) {
        val c = RadioTheme.colors
        var words by rememberSaveable { mutableStateOf("") }
        if (stations.isEmpty()) RadioText(radioString(R.string.lib_empty), Modifier.padding(bottom = 12.dp), color = c.ink2)
        else RadioField(radioString(R.string.lib_search), words, { words = it }, Modifier.padding(bottom = 8.dp))
        val found = remember(stations, words) {
            stations.filter { it.name.contains(words.trim(), ignoreCase = true) || it.genre.contains(words.trim(), ignoreCase = true) }.sortedBy { it.name.lowercase() }
        }
        found.take(SHOWN).forEach { station ->
            val on = station.id == chosen
            Row(
                Modifier.fillMaxWidth().clip(RadioShapes.choice).background(if (on) c.ink else c.page).selectable(on, role = Role.RadioButton) { onChoose(station) }
                    .heightIn(min = 60.dp).padding(horizontal = 8.dp, vertical = 7.dp),
                Arrangement.spacedBy(14.dp), Alignment.CenterVertically
            ) {
                StationArt(station, 44.dp)
                RadioText(foreign(station.name), Modifier.weight(1f), RadioType.rowName, if (on) c.page else c.ink)
                if (on) Glyph(RadioIcons.check, 20.dp, c.page)
            }
        }
        // The sheet lays out all of them at once.
        if (found.size > SHOWN) RadioText(radioString(R.string.sch_more_stations), Modifier.padding(8.dp), RadioType.meta, c.ink2)
    }

private const val SHOWN = 60

/** One month. Days that are over cannot be chosen. */
@Composable
private fun DayPicker(chosen: Long, today: Long, onDismiss: () -> Unit, onChoose: (Long) -> Unit) = RadioSheet(radioString(R.string.sch_day), onDismiss) {
    val c = RadioTheme.colors
    var month by rememberSaveable { mutableLongStateOf(maxOf(chosen, today)) }
    val order = weekOrder()
    val first = monthMoved(month, 0)
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        // Mirrored with the calendar: earlier days stand on the right from right to left.
        IconAction(RadioIcons.back, radioString(R.string.sch_month_before), { month = monthMoved(month, -1) }, enabled = first > today)
        RadioText(dayText(month, "MMMMyyyy"), Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }, RadioType.label, align = TextAlign.Center)
        IconAction(RadioIcons.right, radioString(R.string.sch_month_after), { month = monthMoved(month, 1) }, enabled = first < today + 365)
    }
    val names = weekdayNames(DateFormatSymbols.NARROW)
    Row(Modifier.fillMaxWidth()) {
        order.forEach { RadioText(names[it], Modifier.weight(1f), RadioType.small, c.ink2, TextAlign.Center) }
    }
    monthAround(month, order.first()).chunked(7).forEach { week ->
        Row(Modifier.fillMaxWidth()) {
            List(7) { week.getOrNull(it) }.forEach { day ->
                if (day == null) Box(Modifier.weight(1f)) else {
                    val on = day == chosen
                    val said = dayText(day)
                    val number = (day - first + 1).toString()
                    Box(
                        Modifier.weight(1f).alpha(if (day < today) 0.38f else 1f).clip(RadioShapes.round).background(if (on) c.ink else c.page)
                            .selectable(on, day >= today, Role.RadioButton) { onChoose(day) }.heightIn(min = 48.dp).semantics(mergeDescendants = true) { contentDescription = said },
                        Alignment.Center
                    ) {
                        RadioText(
                            number, style = RadioType.chip.numbers.copy(fontWeight = if (day == today || on) FontWeight.Bold else FontWeight.Medium),
                            color = if (on) c.page else c.ink, align = TextAlign.Center
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TimePicker(title: Int, minute: Int, onDismiss: () -> Unit, onChoose: (Int) -> Unit) = RadioSheet(radioString(title), onDismiss) {
    var chosen by rememberSaveable { mutableIntStateOf(minute) }
    RadioText(timeText(chosen), Modifier.fillMaxWidth().padding(bottom = 8.dp), RadioType.route.numbers, align = TextAlign.Center)
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(Modifier.fillMaxWidth().padding(bottom = 18.dp), Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally)) {
            Wheel(chosen / 60, 0..23, 1, radioString(R.string.settings_sleep_timer_hours_label), round = true, digits = 2) { chosen = it * 60 + chosen % 60 }
            Wheel(chosen % 60, 0..59, 1, radioString(R.string.settings_sleep_timer_minutes_label), round = true, digits = 2) { chosen = chosen / 60 * 60 + it }
        }
    }
    PrimaryButton(radioString(R.string.lib_done), {
        onChoose(chosen)
        onDismiss()
    }, Modifier.fillMaxWidth())
}
