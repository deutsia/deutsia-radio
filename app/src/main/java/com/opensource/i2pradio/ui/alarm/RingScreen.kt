package com.opensource.i2pradio.ui.alarm

import android.provider.Settings
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.opensource.i2pradio.R
import com.opensource.i2pradio.alarm.AlarmNotifications
import com.opensource.i2pradio.alarm.AlarmRepository
import com.opensource.i2pradio.alarm.AlarmRing
import com.opensource.i2pradio.alarm.Sound
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.net.LogoOwner
import com.opensource.i2pradio.ui.parts.Glyph
import com.opensource.i2pradio.ui.parts.PlateLook
import com.opensource.i2pradio.ui.parts.RadioIcons
import com.opensource.i2pradio.ui.parts.StationArt
import com.opensource.i2pradio.ui.player.RouteSign
import com.opensource.i2pradio.ui.player.RouteSignIcon
import com.opensource.i2pradio.ui.player.sign
import com.opensource.i2pradio.ui.schedule.dayAt
import com.opensource.i2pradio.ui.schedule.dayText
import com.opensource.i2pradio.ui.shell.clock
import com.opensource.i2pradio.ui.theme.RadioShapes
import com.opensource.i2pradio.ui.theme.RadioText
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.ui.theme.RadioType
import com.opensource.i2pradio.ui.theme.foreign
import com.opensource.i2pradio.ui.theme.numbers
import com.opensource.i2pradio.ui.theme.radioString
import com.opensource.i2pradio.ui.theme.scriptRuns
import com.opensource.i2pradio.ui.theme.strong
import com.opensource.i2pradio.ui.theme.withScripts

/** An alarm that rings, with only two buttons. [ring] is null while nothing is known but the time [at]. */
@Composable
fun RingScreen(at: Long, ring: AlarmRing?, onStop: () -> Unit, onSnooze: () -> Unit) {
    val c = RadioTheme.colors
    val plays = ring?.sound == Sound.STATION
    val onPhone = ring?.sound == Sound.PHONE || ring?.sound == Sound.PHONE_QUIET
    val reason = ring?.trouble?.takeIf { !plays }?.let(AlarmNotifications::textOf)
    val failed = onPhone || reason != null
    val name = ring?.stationName
    val plate = remember(name, ring?.plateId) { name?.let { PlateLook.of(ring.plateId.orEmpty(), it) } }
    val onAir = plate?.takeIf { !failed }?.let { c.onAir(it.color) }
    val quiet = onAir?.on2 ?: c.offOn2
    // Read only while drawing
    val body = animateColorAsState(onAir?.body ?: c.off, tween(300), label = "body")
    val disc = animateColorAsState(plate?.let { c.plate(it.color).ground } ?: c.dial, tween(300), label = "disc")
    val rise = rememberRise()

    BoxWithConstraints(Modifier.fillMaxSize().background(c.page).safeDrawingPadding().padding(start = 12.dp, top = 4.dp, end = 12.dp, bottom = 8.dp)) {
        val beside = maxWidth > maxHeight
        val low = beside && maxHeight < 560.dp || maxHeight / LocalDensity.current.fontScale < 600.dp
        val shape = RoundedCornerShape(44.dp)

        val time = @Composable {
            if (failed) Clock(at, null, quiet)
            else Clock(at, Modifier.graphicsLayer { translationY = rise.value * 190.dp.toPx() }.drawBehind { drawCircle(disc.value) }, c.onDial)
        }
        val who: (@Composable () -> Unit)? = if (name == null && reason == null) null else ({ Who(ring, plate, plays, reason, quiet, failed, low) })
        val sounds: (@Composable () -> Unit)? = when {
            onPhone -> ({ PhoneSounds(quiet, low) })
            plays && ring.song != null -> ({ Song(ring.song, ring.artist, quiet) })
            else -> null
        }
        val above = @Composable { clock: (@Composable () -> Unit)?, modifier: Modifier ->
            Stack(
                clock, if (failed) sounds else who, if (failed) who else sounds, secondGoes = !failed,
                // The song goes before the circle gets smaller. The phone's sound stays a little longer.
                keep = { width -> if (failed) 88.dp else discSize(width) },
                gap = if (low) 12.dp else if (failed) 25.dp else 19.dp, modifier
            )
        }
        CompositionLocalProvider(LocalContentColor provides (onAir?.on ?: c.offOn)) {
            Box(
                Modifier.fillMaxSize().clip(shape).drawBehind { drawRect(body.value) }
                    .then(if (reason != null) Modifier.border(4.dp, c.badEdge, shape) else Modifier)
                    .padding(start = 16.dp, top = if (failed && !low) 26.dp else if (low) 16.dp else 18.dp, end = 16.dp, bottom = 16.dp).testTag("radio"),
                Alignment.Center
            ) {
                if (beside) Row(Modifier.widthIn(max = 1000.dp).fillMaxHeight(), Arrangement.spacedBy(24.dp), Alignment.CenterVertically) {
                    Box(Modifier.weight(0.45f), Alignment.Center) { time() }
                    Column(Modifier.weight(0.55f).heightIn(max = 520.dp)) {
                        above(null, Modifier.weight(1f).padding(bottom = 12.dp))
                        Buttons(low, onStop, onSnooze)
                    }
                } else Column(Modifier.widthIn(max = 520.dp)) {
                    above(time, Modifier.weight(1f).padding(bottom = 12.dp))
                    Buttons(low, onStop, onSnooze)
                }
            }
        }
    }
}

/** From 1 to 0, once when the screen opens. */
@Composable
private fun rememberRise(): Animatable<Float, *> {
    val resolver = LocalContext.current.contentResolver
    var isUp by rememberSaveable { mutableStateOf(Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f) }
    val rise = remember { Animatable(if (isUp) 0f else 1f) }
    LaunchedEffect(Unit) {
        isUp = true
        rise.animateTo(0f, tween(1_100, easing = CubicBezierEasing(0.2f, 0.8f, 0.3f, 1f)))
    }
    return rise
}

private fun discSize(width: Dp) = minOf(width * 0.895f, 440.dp)

/**
 * From above: [clock], [first] and [second], with [gap] between them. Without room for all, one of the two goes, the
 * second if [secondGoes], before the clock has less than [keep] of its width. The clock takes what is left.
 */
@Composable
private fun Stack(
    clock: (@Composable () -> Unit)?, first: (@Composable () -> Unit)?, second: (@Composable () -> Unit)?, secondGoes: Boolean,
    keep: (Dp) -> Dp, gap: Dp, modifier: Modifier
) = Layout(listOf(clock ?: {}, first ?: {}, second ?: {}), modifier.fillMaxWidth()) { (clocks, firsts, seconds), constraints ->
    val room = constraints.maxHeight
    val space = gap.roundToPx()
    val loose = constraints.copy(minWidth = 0, minHeight = 0)
    var above = firsts.map { it.measure(loose) }
    var below = seconds.map { it.measure(loose) }
    fun taken() = (above + below).sumOf { it.height + space }
    fun leaves(least: Dp) = room - taken() >= if (clocks.isEmpty()) -space else least.roundToPx()
    if (!leaves(keep(constraints.maxWidth.toDp()))) if (secondGoes) below = emptyList() else above = emptyList()
    if (!leaves(72.dp)) {
        above = emptyList()
        below = emptyList()
    }
    val time = clocks.map { it.measure(Constraints(maxWidth = constraints.maxWidth, maxHeight = (room - taken()).coerceAtLeast(0))) }
    val all = time + above + below
    val height = all.sumOf { it.height } + space * (all.size - 1).coerceAtLeast(0)
    // Like in the design the rest of the room is above the buttons, unless that is very much.
    val spare = if (clocks.isEmpty() || above.isEmpty() && below.isEmpty()) 0 else 160.dp.roundToPx()
    layout(constraints.maxWidth, room) {
        var y = ((room - height - spare) / 2).coerceAtLeast(0)
        for (part in all) {
            if (part in time) part.place((constraints.maxWidth - part.width) / 2, y) else part.placeRelative(0, y)
            y += part.height + space
        }
    }
}

/** A single line of the font is never lower. */
private const val LINE = 1.25f
/** What digits leave empty at the bottom of it. */
private const val EMPTY = 0.12f

/** The time in one line and the date, as large as fits. [disc] draws the circle round them, if there is one. */
@Composable
private fun Clock(at: Long, disc: Modifier?, dateColor: Color) = BoxWithConstraints {
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val time = foreign(clock(LocalContext.current, at))
    val side = minOf(discSize(maxWidth), maxHeight)
    val wide = if (disc != null) side * 0.82f else maxWidth * 0.96f
    val dateStyle = RadioType.body.copy(fontWeight = FontWeight.Medium, lineHeight = 1.4.em)
    // It grows with the words of the phone, but not out of the circle.
    val dateSize = with(density) { 16.sp.toDp() }.let { if (disc != null) minOf(it, side * 0.11f) else it }
    val long = dayText(dayAt(at))
    val isShort = measurer.width(long, dateStyle, dateSize, density) > wide
    val date = if (isShort) dayText(dayAt(at), "EEEdMMM") else long
    val dateFits = dateSize * (wide / measurer.width(date, dateStyle, dateSize, density)).coerceAtMost(1f)

    val timeStyle = RadioType.display.numbers.copy(lineHeight = LINE.em)
    val fits = 100.dp * (wide / measurer.width(time, timeStyle, 100.dp, density))
    val large = if (disc != null) side * 0.31f else minOf(maxWidth * 0.37f, 170.dp, ((maxHeight - dateFits * 1.4f - 2.dp) / (LINE - EMPTY)).coerceAtLeast(1.dp))
    val size = minOf(large, fits)
    Column(
        if (disc != null) Modifier.size(side).then(disc) else Modifier,
        Arrangement.spacedBy(size * -EMPTY, Alignment.CenterVertically), Alignment.CenterHorizontally
    ) {
        val color = if (disc != null) dateColor else LocalContentColor.current
        RadioText(
            time, Modifier.semantics { heading() }.testTag("time"),
            timeStyle.copy(fontSize = with(density) { size.toSp() }), color, maxLines = 1
        )
        RadioText(date, Modifier.testTag("date"), dateStyle.copy(fontSize = with(density) { dateFits.toSp() }), dateColor, maxLines = 1)
    }
}

private fun TextMeasurer.width(text: String, style: TextStyle, size: Dp, density: Density): Dp = with(density) {
    val sized = style.copy(fontSize = size.toSp())
    measure(AnnotatedString(text).withScripts(sized, scriptRuns(text)), sized, softWrap = false, maxLines = 1).size.width.toDp().coerceAtLeast(1.dp)
}

/** The station with its way, or with what is wrong with it. */
@Composable
private fun Who(ring: AlarmRing, plate: PlateLook?, plays: Boolean, reason: Int?, quiet: Color, boxed: Boolean, low: Boolean) {
    val c = RadioTheme.colors
    val ground = c.offOn.copy(alpha = 0.1f).compositeOver(c.off)
    Row(
        Modifier.fillMaxWidth().then(if (boxed) Modifier.clip(RadioShapes.playingRow).background(ground).padding(horizontal = 12.dp, vertical = 10.dp) else Modifier),
        Arrangement.spacedBy(13.dp), Alignment.CenterVertically
    ) {
        // Only the drawn plate: a logo would have to be asked for.
        if (plate != null) StationArt(null, LogoOwner(isHidden = true), plate, if (boxed) 52.dp else 56.dp)
        Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
            ring.stationName?.let { RadioText(foreign(it), Modifier.testTag("name"), RadioType.rowName, maxLines = if (low) 1 else 2) }
            if (reason != null) Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                RouteSignIcon(RouteSign.BLOCKED, 15.dp, c.offBad, ground)
                RadioText(radioString(reason), Modifier.testTag("reason"), RadioType.meta.strong, c.offBad)
            } else Way(ring.network, if (plays) ring.genre?.let { foreign(it) } else radioString(R.string.row_connecting), quiet)
        }
    }
}

@Composable
private fun Way(network: ProxyType?, about: String?, quiet: Color) = Row(
    horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically
) {
    val hides = network == ProxyType.TOR || network == ProxyType.I2P
    val color = if (hides) LocalContentColor.current else quiet
    RouteSignIcon(network?.sign ?: RouteSign.CONNECTING, if (hides) 18.dp else if (network == ProxyType.NONE) 10.dp else 15.dp, color)
    if (network != null) RadioText(radioString(network.word), Modifier.testTag("way"), (if (hides) RadioType.label else RadioType.meta).strong, color, maxLines = 1)
    if (about != null) RadioText(if (network != null) "· $about" else about, Modifier.weight(1f, fill = false).testTag("about"), RadioType.meta, quiet, maxLines = 1)
}

private val SONG = RadioType.tuning.copy(fontSize = 28.sp, lineHeight = 32.sp)

@Composable
private fun Song(song: String, artist: String?, quiet: Color) = Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(3.dp)) {
    RadioText(foreign(song), Modifier.testTag("song"), SONG, maxLines = 2)
    if (artist != null) RadioText(foreign(artist), Modifier.testTag("artist"), RadioType.body.copy(fontSize = 15.5.sp), quiet, maxLines = 1)
}

@Composable
private fun PhoneSounds(quiet: Color, low: Boolean) = Column(
    Modifier.fillMaxWidth().padding(top = if (low) 0.dp else 12.dp), Arrangement.spacedBy(if (low) 2.dp else 6.dp)
) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Glyph(RadioIcons.volume, 22.dp, quiet)
        RadioText(radioString(R.string.alarm_playing_now), style = RadioType.body.copy(fontWeight = FontWeight.Medium), color = quiet)
    }
    RadioText(radioString(R.string.alarm_your_sound), Modifier.testTag("phone"), if (low) RadioType.heading else SONG)
}

@Composable
private fun Buttons(low: Boolean, onStop: () -> Unit, onSnooze: () -> Unit) {
    val c = RadioTheme.colors
    val density = LocalDensity.current
    // They are large already, and what is above them needs the room more.
    CompositionLocalProvider(LocalDensity provides if (low) Density(density.density, minOf(density.fontScale, 1.4f)) else density) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(
                Modifier.fillMaxWidth().clip(RadioShapes.round).background(c.dial).clickable(role = Role.Button, onClick = onSnooze)
                    .heightIn(min = if (low) 72.dp else 92.dp).padding(horizontal = 24.dp, vertical = 8.dp).testTag("snooze"),
                Arrangement.Center, Alignment.CenterHorizontally
            ) {
                RadioText(radioString(R.string.alarm_snooze), style = RadioType.route, color = c.onDial, align = TextAlign.Center)
                RadioText(
                    radioString(R.string.mini_minutes, AlarmRepository.SNOOZE_MINUTES.toString()), style = RadioType.chip, color = c.onDial, align = TextAlign.Center
                )
            }
            Row(
                Modifier.fillMaxWidth().clip(RadioShapes.round).border(2.dp, LocalContentColor.current, RadioShapes.round)
                    .clickable(role = Role.Button, onClick = onStop).heightIn(min = if (low) 56.dp else 64.dp).padding(horizontal = 24.dp, vertical = 8.dp).testTag("stop"),
                Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), Alignment.CenterVertically
            ) {
                Glyph(RadioIcons.stop, 24.dp)
                RadioText(radioString(R.string.notification_action_stop), style = RadioType.section.copy(fontSize = 18.sp), align = TextAlign.Center)
            }
        }
    }
}

private val ProxyType.word
    get() = when (this) {
        ProxyType.NONE -> R.string.way_normal
        ProxyType.TOR -> R.string.way_tor
        ProxyType.I2P -> R.string.way_i2p
        ProxyType.CUSTOM -> R.string.way_proxy
    }
