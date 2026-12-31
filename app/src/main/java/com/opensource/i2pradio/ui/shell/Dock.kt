package com.opensource.i2pradio.ui.shell

import androidx.annotation.StringRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.opensource.i2pradio.R
import com.opensource.i2pradio.recording.RecordingPhase
import com.opensource.i2pradio.ui.library.counted
import com.opensource.i2pradio.ui.parts.Glyph
import com.opensource.i2pradio.ui.parts.LogoColors
import com.opensource.i2pradio.ui.parts.RadioIcons
import com.opensource.i2pradio.ui.parts.StationArt
import com.opensource.i2pradio.ui.parts.wallClock
import com.opensource.i2pradio.ui.parts.aboutStation
import com.opensource.i2pradio.ui.parts.text
import com.opensource.i2pradio.ui.parts.word
import com.opensource.i2pradio.ui.player.PlayerPart
import com.opensource.i2pradio.ui.player.RouteSignIcon
import com.opensource.i2pradio.ui.player.miniPart
import com.opensource.i2pradio.ui.state.MiniButton
import com.opensource.i2pradio.ui.state.PlaybackUiState
import com.opensource.i2pradio.ui.state.RouteUiState
import com.opensource.i2pradio.ui.state.Way
import com.opensource.i2pradio.ui.state.lengthText
import com.opensource.i2pradio.ui.state.miniPlayer
import com.opensource.i2pradio.ui.state.minutesLeft
import com.opensource.i2pradio.ui.theme.RadioShapes
import com.opensource.i2pradio.ui.theme.RadioText
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.ui.theme.RadioType
import com.opensource.i2pradio.ui.theme.foreign
import com.opensource.i2pradio.ui.theme.numbers
import com.opensource.i2pradio.ui.theme.radioString
import com.opensource.i2pradio.ui.theme.strong
import kotlin.math.roundToInt

/** The three places, with the numbers that links into the app use. 2 was Now Playing. */
enum class Tab(val number: Int, @param:StringRes val label: Int) {
    LIBRARY(0, R.string.tab_radios), BROWSE(1, R.string.tab_browse), SETTINGS(3, R.string.tab_settings);

    val icon: ImageVector
        get() = when (this) {
            LIBRARY -> RadioIcons.library
            BROWSE -> RadioIcons.browse
            SETTINGS -> RadioIcons.settings
        }
}

/** What the mini player can ask for. */
class MiniActions(
    val open: () -> Unit, val press: (MiniButton) -> Unit, val dismiss: () -> Unit, val timer: () -> Unit
)

/** What stands under every place: the station, and the three places unless they are in a [Rail]. */
@Composable
fun Dock(
    playback: PlaybackUiState, route: RouteUiState, tab: Tab, actions: MiniActions, onTab: (Tab) -> Unit,
    /** Not where the radio has a pane, or a place beside the strip. */
    showsMini: Boolean = true, showsPlaces: Boolean = true
) = Column(Modifier.fillMaxWidth()) {
    if (showsMini) MiniPlayerBar(playback, route, actions, Modifier.padding(start = 12.dp, end = 12.dp, bottom = if (showsPlaces) 0.dp else 12.dp))
    if (showsPlaces) BottomBar(tab, onTab, Modifier.padding(horizontal = 14.dp))
}

@Composable
fun BottomBar(tab: Tab, onTab: (Tab) -> Unit, modifier: Modifier = Modifier) =
    Row(modifier.fillMaxWidth().selectableGroup().padding(top = 6.dp, bottom = 6.dp)) {
        Tab.entries.forEach { PlaceButton(it, it == tab, Modifier.weight(1f)) { onTab(it) } }
    }

/** The places at the side, with what adds a station above them. [onAdd] is null while nothing can be added. */
@Composable
fun Rail(tab: Tab, onTab: (Tab) -> Unit, onAdd: (() -> Unit)?, low: Boolean) = Column(
    Modifier.width(ShellFrame.RAIL).fillMaxHeight().verticalScroll(rememberScrollState()).padding(horizontal = 6.dp, vertical = if (low) 4.dp else 12.dp),
    horizontalAlignment = Alignment.CenterHorizontally
) {
    val c = RadioTheme.colors
    val add = radioString(R.string.lib_add)
    Box(
        Modifier.size(if (low) 50.dp else 56.dp).alpha(if (onAdd == null) 0.38f else 1f).clip(RadioShapes.strip).background(c.ink)
            .clickable(enabled = onAdd != null, role = Role.Button) { onAdd?.invoke() }.semantics { contentDescription = add },
        Alignment.Center
    ) { Glyph(RadioIcons.plus, 26.dp, c.page) }
    Spacer(Modifier.height(if (low) 6.dp else 28.dp))
    Column(Modifier.selectableGroup(), Arrangement.spacedBy(if (low) 2.dp else 12.dp)) {
        Tab.entries.forEach { PlaceButton(it, it == tab, Modifier.fillMaxWidth()) { onTab(it) } }
    }
}

@Composable
private fun PlaceButton(tab: Tab, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val c = RadioTheme.colors
    Column(
        modifier.clip(RadioShapes.field).selectable(on, role = Role.Tab, onClick = onClick).heightIn(min = 56.dp).padding(vertical = 2.dp),
        Arrangement.spacedBy(3.dp), Alignment.CenterHorizontally
    ) {
        Box(Modifier.size(60.dp, 31.dp).background(if (on) c.ink else Color.Transparent, RadioShapes.round), Alignment.Center) {
            Glyph(tab.icon, 24.dp, if (on) c.page else c.ink2)
        }
        FittedWord(radioString(tab.label), if (on) RadioType.small.strong else RadioType.small, if (on) c.ink else c.ink2)
    }
}

/** One word on one line. It gets smaller before it is cut. */
@Composable
private fun FittedWord(text: String, style: TextStyle, color: Color) = BoxWithConstraints(Modifier.fillMaxWidth(), Alignment.Center) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    // While a window changes its size this can have no width at all, and there are no letters of less than nothing.
    val room = (constraints.maxWidth - with(density) { 8.dp.roundToPx() }).coerceAtLeast(1)
    val fitted = remember(text, style, room, density) {
        val width = measurer.measure(text, style, maxLines = 1, density = density).size.width
        if (width <= room) style
        else (room * 0.97f / width).let { style.copy(fontSize = style.fontSize * it, lineHeight = style.lineHeight * it) }
    }
    RadioText(text, style = fitted, color = color, maxLines = 1, align = TextAlign.Center)
}

@Composable
fun MiniPlayerBar(playback: PlaybackUiState, route: RouteUiState, actions: MiniActions, modifier: Modifier = Modifier) {
    val station = playback.station ?: return
    val mini = remember(playback, route) { miniPlayer(playback, route) } ?: return
    // The usual way needs no words. The player says it.
    val way = mini.way.takeUnless { it == Way.DIRECT }
    val c = RadioTheme.colors
    val onAir = if (playback.phase.onAir) c.onAir(remember(station, playback.phase) { LogoColors.of(station) }) else null
    val body by animateColorAsState(onAir?.body ?: c.off, label = "mini")
    val words = onAir?.on ?: c.offOn
    val quiet = onAir?.on2 ?: c.offOn2

    val recording = playback.recording
    val now = wallClock(if (recording?.phase == RecordingPhase.RECORDING) 500 else if (playback.sleepEndsAt != null) 5_000 else null)
    val length = recording?.lengthAt(now)?.let(::lengthText)
    val minutes = playback.sleepEndsAt?.let { minutesLeft(it, now).toString() }

    val detail = mini.detail?.text() ?: aboutStation(station)
    val title = mini.title.text()
    val said = listOfNotNull(
        title, way?.let { radioString(it.word) }, detail.ifEmpty { null },
        length?.let { radioString(R.string.mini_recording_said, it) }
    ).joinToString(radioString(R.string.list_separator))
    val open = radioString(R.string.mini_open)
    val close = radioString(R.string.mini_close)

    // Two extras beside the station, or large words, leave nothing of its name. Then they stand below.
    val scale = LocalDensity.current.fontScale
    val large = scale >= 1.3f
    val stacked = length != null && minutes != null || (length ?: minutes) != null && large
    val extras = @Composable {
        if (length != null) Extra({ Box(Modifier.size(9.dp).background(c.rec, RadioShapes.round)) }, length)
        if (minutes != null) Extra({ Glyph(RadioIcons.sleep, 13.dp) }, radioString(R.string.mini_minutes, minutes))
    }

    var menu by remember { mutableStateOf(false) }
    var pulled by remember { mutableFloatStateOf(0f) }
    var height by remember { mutableFloatStateOf(1f) }
    val far = with(LocalDensity.current) { 28.dp.toPx() }
    val drag = rememberDraggableState { pulled += it }

    CompositionLocalProvider(LocalContentColor provides words) {
        Box(
            modifier.fillMaxWidth()
                .offset { IntOffset(0, pulled.coerceIn(-far / 2, height).roundToInt()) }
                .onSizeChanged { height = it.height.toFloat() }
                .miniPart(PlayerPart.BODY).clip(RadioShapes.card).background(body)
                .draggable(drag, Orientation.Vertical, onDragStopped = { speed ->
                    val way = pulled
                    pulled = 0f
                    if (way < -far || way < 0 && speed < -1500) actions.open()
                    else if (way > far * 1.5f || way > far / 2 && speed > 1500) actions.dismiss()
                })
        ) {
            Row(
                Modifier.fillMaxWidth()
                    .combinedClickable(onLongClick = { menu = true }, onClick = actions.open)
                    .clearAndSetSemantics {
                        contentDescription = said
                        role = Role.Button
                        onClick(open) { actions.open(); true }
                        onLongClick { menu = true; true }
                        customActions = listOf(CustomAccessibilityAction(close) { actions.dismiss(); true })
                    }
                    .heightIn(min = 76.dp).padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                Arrangement.spacedBy(12.dp), Alignment.CenterVertically
            ) {
                Box(Modifier.miniPart(PlayerPart.PLATE)) { StationArt(station, 50.dp) }
                Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
                    // A state is never cut, a song may be.
                    RadioText(title, style = RadioType.rowName.copy(fontSize = RadioType.body.fontSize), maxLines = if (mini.title.id != R.string.sheet_name) 4 else if (large && mini.detail == null) 2 else 1)
                    CompositionLocalProvider(LocalContentColor provides quiet) {
                        Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                            way?.let {
                                RouteSignIcon(it.sign, 15.dp * scale.coerceIn(1f, 1.4f), LocalContentColor.current, body)
                                RadioText(radioString(it.word), style = RadioType.meta.strong, maxLines = 1)
                                if (detail.isNotEmpty() && !large) RadioText("·", style = RadioType.meta)
                            }
                            if (way == null || !large) RadioText(detail, Modifier.weight(1f), RadioType.meta, maxLines = if (mini.way == null) 4 else 1)
                            if (!stacked) extras()
                        }
                        // Beside large words there is no room, and the name of the station is more than decoration.
                        if (way != null && large && detail.isNotEmpty()) RadioText(detail, style = RadioType.meta, maxLines = 2)
                        if (stacked) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { extras() }
                    }
                }
                Spacer(Modifier.size(60.dp))
            }
            // Beside the line it belongs to, but with room for a finger, which a word alone has not.
            if (minutes != null) Box(
                Modifier.matchParentSize().padding(start = if (stacked) 74.dp else 0.dp, end = 74.dp),
                if (stacked) Alignment.BottomStart else Alignment.BottomEnd
            ) {
                val timer = counted(R.plurals.mini_timer_said, minutes.toInt())
                Box(
                    Modifier.clip(RadioShapes.round).clickable(role = Role.Button, onClick = actions.timer)
                        .clearAndSetSemantics {
                            contentDescription = timer
                            role = Role.Button
                            onClick { actions.timer(); true }
                        }.height(44.dp)
                ) {
                    Row(Modifier.alpha(0f).padding(horizontal = 6.dp), Arrangement.spacedBy(12.dp)) { extras() }
                }
            }
            MiniDial(mini.button, Modifier.align(Alignment.CenterEnd).padding(end = 8.dp)) { actions.press(mini.button) }
            DropdownMenu(menu, { menu = false }, containerColor = c.panel) {
                listOf(open to actions.open, close to actions.dismiss).forEach { (label, act) ->
                    DropdownMenuItem({ RadioText(label, color = c.ink) }, { menu = false; act() })
                }
            }
        }
    }
}

@Composable
private fun Extra(sign: @Composable () -> Unit, text: String) =
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        sign()
        RadioText(text, style = RadioType.meta.strong.numbers, maxLines = 1)
    }

/** The dial of the radio, so small that only its middle is left. */
@Composable
private fun MiniDial(button: MiniButton, modifier: Modifier, onClick: () -> Unit) {
    val c = RadioTheme.colors
    val label = radioString(button.label)
    Box(
        modifier.miniPart(PlayerPart.DIAL).size(60.dp).clip(RadioShapes.round).background(c.dial)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        Alignment.Center
    ) {
        when (button) {
            MiniButton.STOP -> Glyph(RadioIcons.stop, 32.dp, c.onDial)
            MiniButton.PLAY -> Glyph(RadioIcons.play, 28.dp, c.onDial)
            MiniButton.START_TOR -> Box(Modifier.width(54.dp).clearAndSetSemantics { }) {
                FittedWord(radioString(R.string.mini_start), RadioType.label, c.onDial)
            }
        }
    }
}
