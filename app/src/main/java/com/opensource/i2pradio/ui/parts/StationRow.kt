package com.opensource.i2pradio.ui.parts

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.ui.player.RouteSignIcon
import com.opensource.i2pradio.ui.state.Way
import com.opensource.i2pradio.ui.state.encrypts
import com.opensource.i2pradio.ui.theme.RadioShapes
import com.opensource.i2pradio.ui.theme.RadioText
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.ui.theme.RadioType
import com.opensource.i2pradio.ui.theme.foreign
import com.opensource.i2pradio.ui.theme.radioString
import com.opensource.i2pradio.ui.theme.strong

@get:StringRes
val Way.word
    get() = when (this) {
        Way.TOR -> R.string.way_tor
        Way.I2P -> R.string.way_i2p
        Way.PROXY -> R.string.way_proxy
        Way.DIRECT -> R.string.way_normal
        Way.BLOCKED -> R.string.way_blocked
        Way.NEEDS_I2P -> R.string.way_needs_i2p
    }

/** Whether this is the station on the radio, and what the radio is doing. */
enum class RowNow(@param:StringRes val word: Int?) {
    OTHER(null), PLAYING(R.string.row_playing), CONNECTING(R.string.row_connecting)
}

/**
 * A button at the end of a row, and an action of the row for TalkBack. Without an [icon] it is
 * only the action: "Like" on a station that is not liked.
 */
@Immutable
data class RowAction(
    val label: String, val icon: ImageVector?, val filled: Boolean = false, val strong: Boolean = false,
    val enabled: Boolean = true, val onClick: () -> Unit
)

/** Whether somebody on the way can read or change the stream. */
fun isOpenHttp(station: RadioStation, way: Way): Boolean = way.encrypts(station.streamUrl) == false

/**
 * Facts with commas between them. Each may be in another script, but they follow each other in the
 * direction of the app. So the whole must not go through [foreign] again.
 */
@Composable
fun joined(vararg facts: String): String =
    facts.filter { it.isNotBlank() }.map { foreign(it) }.joinToString(radioString(R.string.list_separator))

/** The genre and the country. "Other" is what the app calls a genre that nobody gave. */
@Composable
fun aboutStation(station: RadioStation): String = columnsOf(station).let { joined(it.first, it.second) }

fun columnsOf(station: RadioStation): Pair<String, String> = station.genre.takeUnless { it == "Other" }.orEmpty() to station.country

/**
 * One station in a list. The second line starts with the way that will really be used, if it is
 * not the usual one. It is never cut. [about] is what gives way: genre and country, or the codec, as [joined] makes it.
 */
@Composable
fun StationRow(
    station: RadioStation, way: Way, onClick: (() -> Unit)?, modifier: Modifier = Modifier,
    now: RowNow = RowNow.OTHER, about: String = aboutStation(station),
    /** The two facts of [about], where the list is wide enough for a column each. */
    columns: Pair<String, String>? = null,
    /** Not null while several are being selected. */
    ticked: Boolean? = null,
    onLongClick: (() -> Unit)? = null, longClickLabel: String? = null, actions: List<RowAction> = emptyList(),
    /** Before the plate, such as the handle that moves the row. */
    lead: (@Composable () -> Unit)? = null,
    /** While it is moved it lies on a ground of its own. */
    lifted: Boolean = false,
    /** For TalkBack, such as the place in the list. */
    state: String? = null,
    /** The name is never cut. Large text gets the room of the plate too, and the buttons stand above each other. */
    wholeName: Boolean = false
) {
    val c = RadioTheme.colors
    val onAir = if (now == RowNow.OTHER) null else c.onAir(remember(station, now) { LogoColors.of(station) })
    // The usual way needs no words. The player says it.
    val usual = way == Way.DIRECT
    val open = !usual && remember(station, way) { isOpenHttp(station, way) }
    val tight = wholeName && LocalDensity.current.fontScale >= 1.4f
    val buttons = actions.filter { it.icon != null }
    val said = listOfNotNull(
        station.name, now.word?.let { radioString(it) }, if (usual) null else radioString(way.word),
        if (open) radioString(R.string.row_unencrypted) else null, about.ifEmpty { null }
    ).joinToString(radioString(R.string.list_separator))
    val fill = if (ticked == true || lifted) c.panel else onAir?.row ?: Color.Transparent
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl

    // TalkBack gets one stop for the row, with the buttons at its end as actions.
    Box(modifier.clearAndSetSemantics {
        contentDescription = said
        if (ticked != null) role = Role.Checkbox else if (onClick != null) role = Role.Button
        if (ticked != null) selected = ticked
        if (onClick != null) onClick { onClick(); true }
        if (state != null) stateDescription = state
        if (onLongClick != null) onLongClick(longClickLabel) { onLongClick(); true }
        customActions = actions.filter { it.enabled }.map { CustomAccessibilityAction(it.label) { it.onClick(); true } }
    }) {
        Row(
            Modifier.padding(horizontal = 8.dp).fillMaxWidth().shadow(if (lifted) 10.dp else 0.dp, RadioShapes.playingRow)
                .clip(RadioShapes.playingRow).background(fill)
                .drawBehind {
                    if (onAir != null && ticked != true) drawRoundRect(
                        onAir.accent,
                        Offset(if (rtl) size.width - 7.dp.toPx() else 3.dp.toPx(), 17.dp.toPx()),
                        Size(4.dp.toPx(), size.height - 34.dp.toPx()), CornerRadius(2.dp.toPx())
                    )
                }
                .then(if (onClick != null) Modifier.combinedClickable(onClick = onClick, onLongClickLabel = longClickLabel, onLongClick = onLongClick) else Modifier)
                .heightIn(min = 68.dp).padding(start = if (lead == null) 12.dp else 4.dp, end = if (buttons.isEmpty() && columns == null) 12.dp else 0.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            lead?.invoke()
            if (ticked == true) Box(Modifier.size(52.dp).background(c.ink, RadioShapes.round), Alignment.Center) {
                Glyph(RadioIcons.check, 26.dp, c.page)
            } else if (!tight) StationArt(station, 52.dp)
            Column(Modifier.weight(1f).padding(start = if (tight) 4.dp else 13.dp)) {
                RadioText(foreign(station.name), style = RadioType.rowName, maxLines = if (wholeName) Int.MAX_VALUE else 2)
                SecondLine(now, onAir?.accent ?: c.ink, way, open, if (columns == null) about else "")
            }
            if (columns != null) RowColumns(columns.first, columns.second, RadioType.body.copy(fontSize = 15.sp, lineHeight = 20.sp))
            // A list with columns keeps them where they are, however many buttons a row has, also while selecting.
            if (columns != null && buttons.size < 2) Spacer(Modifier.width(48.dp * (2 - buttons.size)))
            val trailing = @Composable { buttons.forEach { TrailingButton(it.icon!!, it) } }
            if (tight) Column { trailing() } else trailing()
        }
    }
}

/** Beside the name, which has the rest of the row. */
@Composable
private fun RowScope.RowColumns(first: String, second: String, style: TextStyle) {
    val c = RadioTheme.colors
    RadioText(first, Modifier.weight(0.58f).padding(start = 16.dp), style, c.ink2, maxLines = 2)
    RadioText(second, Modifier.weight(0.52f).padding(start = 16.dp), style, c.ink2, maxLines = 2)
}

/** What the columns of [StationRow] are. TalkBack hears it in the rows. */
@Composable
fun ColumnHeads(first: String, second: String, modifier: Modifier = Modifier) = Row(
    modifier.fillMaxWidth().padding(start = 72.dp, end = 104.dp, top = 2.dp, bottom = 4.dp).clearAndSetSemantics { }
) {
    RadioText(radioString(R.string.lib_station_and_route), Modifier.weight(1f).padding(start = 13.dp), RadioType.meta, RadioTheme.colors.ink2, maxLines = 1)
    RowColumns(first, second, RadioType.meta)
}

@Composable
private fun TrailingButton(icon: ImageVector, action: RowAction) {
    val c = RadioTheme.colors
    Box(
        Modifier.size(48.dp).alpha(if (action.enabled) 1f else 0.38f).clip(RadioShapes.round)
            .clickable(enabled = action.enabled, onClick = action.onClick),
        Alignment.Center
    ) {
        if (action.filled) Box(Modifier.size(34.dp).background(c.ink, RadioShapes.round), Alignment.Center) {
            Glyph(icon, 19.dp, c.page)
        } else Glyph(icon, 21.dp, if (action.strong) c.ink else c.ink2)
    }
}

/**
 * State, way and about, with dots between them. State and way are always whole and go to a new
 * line if they must. About takes what is left of a line, and a line of its own only if that is
 * too little to say anything.
 */
@Composable
private fun SecondLine(now: RowNow, accent: Color, way: Way, open: Boolean, about: String) {
    val c = RadioTheme.colors
    val meta = RadioType.meta
    val state = now.word
    val scale = LocalDensity.current.fontScale
    // Beside words of twice the size, three letters and an ellipsis would be all that is left.
    val large = scale >= 1.5f
    val sign = 15.dp * scale.coerceIn(1f, 1.4f)
    Layout(
        content = {
            if (state != null) RadioText(radioString(state), style = meta.strong, color = accent)
            if (way != Way.DIRECT) CompositionLocalProvider(LocalContentColor provides if (way.works) c.ink else c.badText) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    RouteSignIcon(way.sign, if (way.works) sign else sign - 1.dp, LocalContentColor.current, c.page)
                    RadioText(radioString(way.word), style = meta.strong)
                    if (open) Glyph(RadioIcons.lockOpen, sign - 1.dp, c.ink2)
                }
            }
            if (about.isNotEmpty()) RadioText(about, style = meta, color = c.ink2, maxLines = if (large) 2 else 1)
            repeat(2) { RadioText("·", style = meta, color = c.ink2) }
        },
        modifier = Modifier.padding(top = 2.dp)
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val gap = 5.dp.roundToPx()
        val dots = measurables.takeLast(2).map { it.measure(Constraints()) }
        val dot = dots[0].width + gap * 2
        val parts = measurables.dropLast(2)
        val whole = if (about.isEmpty()) parts.size else parts.size - 1
        var x = 0
        var y = 0
        var line = 0
        var dotsUsed = 0
        val places = mutableListOf<Pair<Placeable, IntOffset>>()
        parts.forEachIndexed { i, part ->
            val rest = width - x - if (x > 0) dot else 0
            val wants = part.maxIntrinsicWidth(Constraints.Infinity)
            val fits = wants <= rest || (i >= whole && !large && rest >= 56.dp.roundToPx())
            if (x > 0) {
                if (fits) {
                    val d = dots[dotsUsed++]
                    places += d to IntOffset(x + gap, y)
                    x += dot
                } else {
                    x = 0
                    y += line
                    line = 0
                }
            }
            val placed = part.measure(Constraints(maxWidth = (width - x).coerceAtLeast(0)))
            places += placed to IntOffset(x, y)
            x += placed.width
            line = maxOf(line, placed.height)
        }
        layout(width, y + line) { places.forEach { (p, at) -> p.placeRelative(at) } }
    }
}
