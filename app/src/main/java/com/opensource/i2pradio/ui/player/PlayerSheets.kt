package com.opensource.i2pradio.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.VerticalSlider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.opensource.i2pradio.R
import com.opensource.i2pradio.audio.EqualizerManager
import com.opensource.i2pradio.ui.parts.ActionChip
import com.opensource.i2pradio.ui.parts.ChoiceChip
import com.opensource.i2pradio.ui.parts.IconAction
import com.opensource.i2pradio.ui.parts.ListLine
import com.opensource.i2pradio.ui.parts.Note
import com.opensource.i2pradio.ui.parts.PrimaryButton
import com.opensource.i2pradio.ui.parts.RadioIcons
import com.opensource.i2pradio.ui.parts.RadioSheet
import com.opensource.i2pradio.ui.parts.SecondaryButton
import com.opensource.i2pradio.ui.parts.SwitchLine
import com.opensource.i2pradio.ui.parts.wallClock
import com.opensource.i2pradio.ui.shell.clock
import com.opensource.i2pradio.ui.state.RecordLook
import com.opensource.i2pradio.ui.state.lengthText
import com.opensource.i2pradio.ui.theme.RadioShapes
import com.opensource.i2pradio.ui.theme.RadioText
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.ui.theme.RadioType
import com.opensource.i2pradio.ui.theme.foreign
import com.opensource.i2pradio.ui.theme.numbers
import com.opensource.i2pradio.ui.theme.radioString
import com.opensource.i2pradio.ui.theme.strong
import com.opensource.i2pradio.util.SleepTimerUtils
import kotlin.math.roundToInt

private val PRESETS = listOf(10, 15, 30, 45, 60, 120, 180, 240)

/** [endsAt] is null while no timer runs. It begins with [usual] minutes. */
@Composable
fun SleepSheet(endsAt: Long?, usual: Int, onStart: (minutes: Int) -> Unit, onLonger: () -> Unit, onCancel: () -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    RadioSheet(radioString(R.string.settings_sleep_timer), onDismiss) {
        if (endsAt != null) {
            val left = (endsAt - wallClock(500)).coerceAtLeast(0)
            RadioText(
                lengthText(left + 999), Modifier.fillMaxWidth().padding(top = 14.dp),
                RadioType.display.numbers.copy(fontSize = if (left >= 3_600_000) 60.sp else 84.sp, lineHeight = 1.05.em), align = TextAlign.Center
            )
            Stops(clock(context, endsAt))
            PrimaryButton(radioString(R.string.player_sleep_longer), onLonger, Modifier.fillMaxWidth())
            SecondaryButton(radioString(R.string.timer_cancel), onCancel, Modifier.fillMaxWidth().padding(top = 10.dp))
            return@RadioSheet
        }
        var minutes by rememberSaveable { mutableIntStateOf(usual) }
        LengthWheels(minutes, Modifier.padding(bottom = 14.dp)) { minutes = it }
        Stops(clock(context, wallClock(5000) + minutes * 60_000L))
        // Four beside each other, or as many as large words leave room for.
        val columns = if (LocalDensity.current.fontScale >= 1.3f) 2 else 4
        Column(Modifier.selectableGroup().padding(bottom = 16.dp), Arrangement.spacedBy(8.dp)) {
            PRESETS.chunked(columns).forEach { row ->
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                    row.forEach { preset ->
                        val on = preset == minutes
                        val c = RadioTheme.colors
                        Box(
                            Modifier.weight(1f).clip(RadioShapes.round).background(if (on) c.ink else c.panel)
                                .selectable(on, role = Role.RadioButton) { minutes = preset }.heightIn(min = 48.dp).padding(horizontal = 4.dp),
                            Alignment.Center
                        ) {
                            RadioText(
                                if (preset < 60) radioString(R.string.mini_minutes, preset.toString()) else radioString(R.string.player_sleep_hours, (preset / 60).toString()),
                                style = RadioType.chip, color = if (on) c.page else c.ink, align = TextAlign.Center
                            )
                        }
                    }
                }
            }
        }
        PrimaryButton(radioString(R.string.player_sleep_start), { onStart(minutes) }, Modifier.fillMaxWidth(), enabled = minutes > 0)
    }
}

/** Hours and minutes of a sleep timer. */
@Composable
internal fun LengthWheels(minutes: Int, modifier: Modifier = Modifier, onChange: (Int) -> Unit) {
    val last = SleepTimerUtils.MAX_DURATION_MINUTES
    // Hours stand before minutes in every language, as on the running timer.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally)) {
            Wheel(minutes / 60, 0..last / 60, 1, radioString(R.string.settings_sleep_timer_hours_label)) { onChange((it * 60 + minutes % 60).coerceAtMost(last)) }
            Wheel(minutes % 60, 0..55, 5, radioString(R.string.settings_sleep_timer_minutes_label)) { onChange((minutes / 60 * 60 + it).coerceAtMost(last)) }
        }
    }
}

@Composable
private fun Stops(at: String) = RadioText(
    // The time is no word of the sentence: "10:43 AM" also from right to left.
    radioString(R.string.timer_ends, foreign(at)), Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 16.dp),
    RadioType.body.numbers.copy(fontWeight = FontWeight.Medium), align = TextAlign.Center
)

/** A number to push up and down. A tap on the one above or below takes it. */
@Composable
internal fun Wheel(
    value: Int, range: IntRange, step: Int, label: String,
    /** After the last one comes the first again. */
    round: Boolean = step > 1,
    /** Such as "05" for minutes of a clock. */
    digits: Int = 1,
    onChange: (Int) -> Unit
) {
    val c = RadioTheme.colors
    val current by rememberUpdatedState(value)
    val change by rememberUpdatedState(onChange)
    val size = range.last - range.first + step
    fun moved(by: Int): Int? = (current + by * step).let { if (it in range) it else if (round) (it - range.first).mod(size) + range.first else null }
    fun shown(number: Int) = number.toString().padStart(digits, '0')
    var pulled by remember { mutableFloatStateOf(0f) }
    val notch = with(LocalDensity.current) { 34.dp.toPx() }
    val drag = rememberDraggableState { delta ->
        pulled += delta
        while (pulled <= -notch) { pulled += notch; moved(1)?.let(change) }
        while (pulled >= notch) { pulled -= notch; moved(-1)?.let(change) }
    }
    Column(
        Modifier.width(118.dp).draggable(drag, Orientation.Vertical, onDragStopped = { pulled = 0f })
            .clearAndSetSemantics {
                contentDescription = label
                stateDescription = value.toString()
                progressBarRangeInfo = ProgressBarRangeInfo(value.toFloat(), range.first.toFloat()..range.last.toFloat(), (range.last - range.first) / step - 1)
                setProgress { target ->
                    change(((target / step).roundToInt() * step).coerceIn(range))
                    true
                }
            },
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        val other = @Composable { by: Int ->
            val number = moved(by)
            Box(Modifier.fillMaxWidth().clip(RadioShapes.field).clickable(number != null) { number?.let(change) }.heightIn(min = 40.dp), Alignment.Center) {
                RadioText(shown(number ?: 0), Modifier.alpha(if (number == null) 0f else 1f), style = RadioType.heading.numbers.copy(fontSize = 26.sp, fontWeight = FontWeight.Medium), color = c.ink2)
            }
        }
        other(-1)
        Box(Modifier.fillMaxWidth().clip(RadioShapes.choice).background(c.panel), Alignment.Center) {
            RadioText(shown(value), style = RadioType.display.numbers.copy(fontSize = 64.sp, lineHeight = 74.sp))
        }
        other(1)
        RadioText(label, style = RadioType.body.copy(fontSize = 14.sp, fontWeight = FontWeight.Medium))
    }
}

/** [equalizer] is null on a phone that has none. */
@Composable
fun SoundSheet(
    volume: Float, muted: Boolean, equalizer: EqualizerManager?,
    onVolume: (Float) -> Unit, onMuted: (Boolean) -> Unit, onDismiss: () -> Unit
) = RadioSheet(radioString(R.string.player_sound), onDismiss) {
    val c = RadioTheme.colors
    val silent = muted || volume == 0f
    Level(radioString(R.string.cd_volume), if (muted) 0f else volume, onVolume) {
        IconAction(
            if (silent) RadioIcons.mute else RadioIcons.volume, radioString(if (silent) R.string.player_unmute else R.string.player_mute),
            { if (muted) onMuted(false) else if (volume == 0f) onVolume(1f) else onMuted(true) }
        )
    }
    RadioText(radioString(R.string.player_volume_detail), Modifier.padding(bottom = 10.dp), RadioType.meta, c.ink2)
    Box(Modifier.fillMaxWidth().height(1.5.dp).background(c.line))
    if (equalizer == null) {
        RadioText(radioString(R.string.equalizer), Modifier.padding(top = 14.dp, bottom = 8.dp), RadioType.section)
        Note(radioString(R.string.player_equalizer_missing))
    } else key(equalizer) { Equalizer(equalizer) }
}

/** A line with a name, a slider from 0 to 1 and its number. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Level(label: String, value: Float, onChange: (Float) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, end: (@Composable () -> Unit)? = null) {
    val c = RadioTheme.colors
    val number = (value * 100).roundToInt()
    val large = LocalDensity.current.fontScale >= 1.3f
    val slider = @Composable { m: Modifier ->
        Slider(
            value, onChange, m.semantics { contentDescription = label }, enabled,
            colors = SliderDefaults.colors(
                thumbColor = c.ink, activeTrackColor = c.ink, inactiveTrackColor = c.panel,
                disabledThumbColor = c.ink, disabledActiveTrackColor = c.ink, disabledInactiveTrackColor = c.panel
            )
        )
    }
    Column(modifier) {
        if (large) RadioText(label, style = RadioType.body.copy(fontWeight = FontWeight.Medium))
        Row(Modifier.fillMaxWidth().heightIn(min = 50.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            if (!large) RadioText(label, Modifier.width(86.dp), RadioType.label.copy(fontWeight = FontWeight.Medium), maxLines = 2)
            slider(Modifier.weight(1f))
            RadioText(
                if (number == 0) radioString(R.string.settings_sleep_timer_off) else number.toString(), Modifier.widthIn(min = 30.dp),
                RadioType.meta.numbers, c.ink2, TextAlign.End, 1
            )
            end?.invoke()
        }
    }
}

@Composable
private fun Equalizer(manager: EqualizerManager) {
    // The manager is not observable, so everything here is read again when something was changed.
    var on by remember { mutableStateOf(manager.isEnabled()) }
    var preset by remember { mutableIntStateOf(manager.getCurrentPreset().toInt()) }
    var bands by remember { mutableStateOf(manager.getAllBandLevels().toList()) }
    var bass by remember { mutableIntStateOf(manager.getBassBoostStrength().toInt()) }
    var surround by remember { mutableIntStateOf(manager.getVirtualizerStrength().toInt()) }
    SwitchLine(radioString(R.string.equalizer), on, { on = it; manager.setEnabled(it) })
    Column(Modifier.alpha(if (on) 1f else 0.38f)) {
        val custom = radioString(R.string.equalizer_preset_custom)
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup().padding(bottom = 14.dp),
            Arrangement.spacedBy(7.dp)
        ) {
            // Says what the bands are. Moving one of them is the way to it.
            ChoiceChip(custom, preset !in manager.presetNames.indices, {}, enabled = false)
            manager.presetNames.forEachIndexed { i, name ->
                ChoiceChip(presetName(name), preset == i, {
                    manager.usePreset(i.toShort())
                    preset = i
                    bands = manager.getAllBandLevels().toList()
                }, enabled = on)
            }
        }
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
            bands.forEachIndexed { i, level ->
                Band(EqualizerManager.FIXED_BAND_FREQUENCIES[i], level.toInt(), manager.bandLevelRange, on) {
                    manager.setBandLevel(i.toShort(), it.toShort())
                    preset = -1
                    bands = manager.getAllBandLevels().toList()
                }
            }
        }
        if (manager.isBassBoostSupported) Level(radioString(R.string.player_bass), bass / 1000f, {
            bass = (it * 1000).roundToInt()
            manager.setBassBoostStrength(bass.toShort())
        }, Modifier.padding(top = 8.dp), on)
        if (manager.isVirtualizerSupported) Level(radioString(R.string.player_surround), surround / 1000f, {
            surround = (it * 1000).roundToInt()
            manager.setVirtualizerStrength(surround.toShort())
        }, enabled = on)
        SecondaryButton(radioString(R.string.player_reset), {
            manager.resetToFlat()
            manager.setBassBoostStrength(0)
            manager.setVirtualizerStrength(0)
            preset = -1
            bass = 0
            surround = 0
            bands = manager.getAllBandLevels().toList()
        }, Modifier.fillMaxWidth().padding(top = 8.dp), enabled = on)
    }
}

/** The system names its presets in English. */
@Composable
private fun presetName(name: String): String = when (name) {
    "Flat" -> radioString(R.string.equalizer_preset_flat)
    "Rock" -> radioString(R.string.equalizer_preset_rock)
    "Pop" -> radioString(R.string.equalizer_preset_pop)
    "Classical" -> radioString(R.string.equalizer_preset_classical)
    "Jazz" -> radioString(R.string.equalizer_preset_jazz)
    else -> name
}

/** One slider that stands upright and is filled from its middle. [level] and [range] are in hundredths of a decibel. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Band(hertz: Int, level: Int, range: ShortArray, enabled: Boolean, onChange: (Int) -> Unit) {
    val c = RadioTheme.colors
    val bounds = range[0].toFloat()..range[1].toFloat()
    val change by rememberUpdatedState(onChange)
    val state = remember(range[0], range[1]) { SliderState(level.toFloat(), 0, bounds) }
    if (!state.isDragging && state.value.roundToInt() != level) state.value = level.toFloat()
    val decibels = (level / 100f).roundToInt().let { if (it > 0) "+$it" else it.toString() }
    val said = radioString(R.string.player_band, hertz.toString())
    Column(Modifier.width(56.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        RadioText(decibels, Modifier.clearAndSetSemantics { }, RadioType.meta.numbers.strong)
        VerticalSlider(
            state,
            {
                state.value = it
                change(it.roundToInt())
            },
            Modifier.height(150.dp).semantics { contentDescription = said; stateDescription = "$decibels dB" }, enabled,
            topToBottom = false,
            thumb = {
                Box(Modifier.size(40.dp, 14.dp).background(c.ink, RadioShapes.round), Alignment.Center) {
                    Box(Modifier.size(3.dp, 9.dp).background(c.mark, RadioShapes.round))
                }
            },
            track = {
                val part = (state.value - bounds.start) / (bounds.endInclusive - bounds.start)
                Box(Modifier.width(10.dp).fillMaxHeight().clip(RadioShapes.round).background(c.panel)) {
                    val from = minOf(part, 0.5f)
                    val long = maxOf(part, 0.5f) - from
                    Column(Modifier.fillMaxHeight()) {
                        if (1 - from - long > 0f) Box(Modifier.weight(1 - from - long))
                        if (long > 0f) Box(Modifier.width(10.dp).weight(long).background(c.ink))
                        if (from > 0f) Box(Modifier.weight(from))
                    }
                }
            }
        )
        RadioText(
            if (hertz >= 1000) (hertz / 1000f).toString().removeSuffix(".0") + "k" else hertz.toString(),
            Modifier.padding(top = 4.dp).clearAndSetSemantics { }, RadioType.meta, c.ink2
        )
    }
}

/** What the record sheet can change. */
class RecordActions(
    val start: () -> Unit, val stop: () -> Unit, val keep: (Boolean) -> Unit, val oneFile: (Boolean) -> Unit,
    val pickFolder: () -> Unit, val usualFolder: () -> Unit
)

/** [folder] is null for the usual one, [isSealed] if there is none because recordings stay in the app. [schedules] is below what is about the station that plays. */
@Composable
fun RecordSheet(
    station: String?, look: RecordLook, keep: Boolean, oneFile: Boolean, folder: String?, isSealed: Boolean, actions: RecordActions, onDismiss: () -> Unit,
    schedules: @Composable () -> Unit = {}
) = RadioSheet(
    if (station != null) radioString(R.string.player_record_station, foreign(station)) else radioString(R.string.player_record), onDismiss
) {
    val c = RadioTheme.colors
    when (look) {
        RecordLook.NOT_NOW -> Note(radioString(R.string.player_record_nothing), Modifier.padding(bottom = 6.dp))
        RecordLook.READY -> Box(
            Modifier.fillMaxWidth().padding(bottom = 6.dp).clip(RadioShapes.round).background(c.rec)
                .clickable(role = Role.Button, onClick = actions.start).heightIn(min = 60.dp).padding(horizontal = 24.dp, vertical = 12.dp),
            Alignment.Center
        ) { RadioText(radioString(R.string.player_record_now), style = RadioType.label.copy(fontSize = 16.sp), color = c.onRec, align = TextAlign.Center) }
        else -> PrimaryButton(radioString(R.string.player_record_stop), actions.stop, Modifier.fillMaxWidth().padding(bottom = 6.dp), RadioIcons.stop)
    }
    SwitchLine(radioString(R.string.player_record_keep), keep, actions.keep)
    if (keep) SwitchLine(
        radioString(R.string.player_record_all), oneFile, actions.oneFile, detail = radioString(R.string.player_record_all_detail)
    )
    if (isSealed) ListLine(radioString(R.string.player_record_folder), Modifier.testTag("folder"), detail = radioString(R.string.rec_in_app))
    else ListLine(
        radioString(R.string.player_record_folder), Modifier.testTag("folder"),
        detail = folder?.let { foreign(it) } ?: radioString(R.string.settings_recording_directory_default), onClick = actions.pickFolder
    )
    if (folder != null && !isSealed) ActionChip(radioString(R.string.player_record_folder_usual), actions.usualFolder)
    schedules()
}
