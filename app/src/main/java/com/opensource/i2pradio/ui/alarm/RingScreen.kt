package com.opensource.i2pradio.ui.alarm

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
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
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.ui.parts.Glyph
import com.opensource.i2pradio.ui.parts.LogoColors
import com.opensource.i2pradio.ui.parts.RadioIcons
import com.opensource.i2pradio.ui.parts.StationArt
import com.opensource.i2pradio.ui.player.Aerial
import com.opensource.i2pradio.ui.player.AerialColors
import com.opensource.i2pradio.ui.player.AerialState
import com.opensource.i2pradio.ui.player.rememberAerialMotion
import com.opensource.i2pradio.ui.schedule.dayAt
import com.opensource.i2pradio.ui.schedule.dayText
import com.opensource.i2pradio.ui.shell.clock
import com.opensource.i2pradio.ui.theme.RadioText
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.ui.theme.RadioType
import com.opensource.i2pradio.ui.theme.foreign
import com.opensource.i2pradio.ui.theme.numbers
import com.opensource.i2pradio.ui.theme.radioString

/** An alarm that rings. It looks like the player, and has only two buttons. [ring] is null while nothing is known but the time [at]. */
@Composable
fun RingScreen(at: Long, ring: AlarmRing?, onStop: () -> Unit, onSnooze: () -> Unit) {
    val c = RadioTheme.colors
    val plays = ring?.sound == Sound.STATION
    val trouble = ring?.trouble?.takeIf { !plays }?.let(AlarmNotifications::textOf)
    BoxWithConstraints(Modifier.fillMaxSize().background(c.page).safeDrawingPadding()) {
        val beside = maxWidth > maxHeight
        val density = LocalDensity.current
        // Large words need the room of the drawings.
        val low = maxHeight < 560.dp || !beside && maxHeight / density.fontScale < 560.dp
        val clock = clockOf(at)
        // As large as fits in one line, whatever the size of the other words.
        val room = (if (beside) maxWidth * 0.42f else maxWidth) - 40.dp
        val large = with(density) { minOf(if (low || beside) 64.dp else 88.dp, room / (clock.length * 0.56f)).toSp() }
        val time = @Composable {
            Column(Modifier.padding(horizontal = 20.dp)) {
                RadioText(
                    clock, Modifier.semantics { heading() }.testTag("time"),
                    RadioType.display.numbers.copy(fontSize = large, lineHeight = 1.05.em), maxLines = 1
                )
                RadioText(dayText(dayAt(at)), Modifier.padding(start = 4.dp), color = c.ink2)
                if (trouble != null) RadioText(radioString(trouble), Modifier.padding(start = 4.dp, top = 14.dp).testTag("trouble"), RadioType.route, c.badText)
                else if (plays) ring.network?.let {
                    RadioText(radioString(it.way), Modifier.padding(start = 4.dp, top = 14.dp), RadioType.route, if (it.hides) c.safeText else c.ink)
                }
            }
        }
        val radio = @Composable { modifier: Modifier -> Radio(ring, plays, trouble != null, !low, modifier, onStop, onSnooze) }
        if (beside) Row(Modifier.fillMaxSize().padding(12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { time() }
            radio(Modifier.weight(1.2f).fillMaxHeight())
        } else Column(Modifier.fillMaxSize().padding(top = if (low) 4.dp else 20.dp)) {
            time()
            if (!low && (plays || trouble != null)) ring?.network?.let { AerialOver(it, if (trouble != null) AerialState.BLOCKED else AerialState.UP, this@BoxWithConstraints.maxWidth) }
            radio(Modifier.weight(1f).fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = if (low) 10.dp else if (plays || trouble != null) 0.dp else 20.dp, bottom = 12.dp))
        }
    }
}

@Composable
private fun AerialOver(network: ProxyType, state: AerialState, width: Dp) {
    val c = RadioTheme.colors
    // As in the player, the foot of the rod is behind the edge of the radio.
    Box(Modifier.heightIn(max = 84.dp)) {
        Aerial(rememberAerialMotion(network, state), state, width, 84.dp, AerialColors(c.ink, c.safeText, c.badText, c.page))
    }
}

/** The radio with what it plays, in the colour of its station. */
@Composable
private fun Radio(ring: AlarmRing?, plays: Boolean, failed: Boolean, showsArt: Boolean, modifier: Modifier, onStop: () -> Unit, onSnooze: () -> Unit) {
    val c = RadioTheme.colors
    val name = ring?.stationName
    val station = remember(name, ring?.stationId) { name?.let { RadioStation(id = ring.stationId, name = it, streamUrl = "") } }
    val look = station?.takeIf { plays }?.let { c.onAir(LogoColors.of(it)) }
    val body = look?.body ?: c.off
    val shape = RoundedCornerShape(44.dp)
    CompositionLocalProvider(LocalContentColor provides (look?.on ?: c.offOn)) {
        Column(
            modifier.clip(shape).background(body).then(if (failed) Modifier.border(4.dp, c.badEdge, shape) else Modifier).padding(16.dp),
            Arrangement.spacedBy(10.dp)
        ) {
            // The buttons stay whatever does not fit.
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(4.dp), Arrangement.spacedBy(14.dp)) {
                if (station != null && showsArt) StationArt(station, 84.dp)
                val what = if (plays && name != null) foreign(name) else if (ring == null) null else when (ring.sound) {
                    Sound.PHONE, Sound.PHONE_QUIET -> radioString(R.string.alarm_sound_plays)
                    else -> null
                }
                if (what != null) RadioText(what, Modifier.testTag("what"), if (showsArt) RadioType.tuning else RadioType.heading)
                if (!plays && name != null) RadioText(foreign(name), color = look?.on2 ?: c.offOn2)
            }
            Button(radioString(R.string.alarm_snooze_minutes, AlarmRepository.SNOOZE_MINUTES.toString()), RadioIcons.sleep, 84.dp, RadioType.heading, c.dial, c.onDial, null, "snooze", onSnooze)
            Button(radioString(R.string.notification_action_stop), RadioIcons.stop, 72.dp, RadioType.heading.copy(fontSize = 20.sp), c.knob, c.dial, c.dial, "stop", onStop)
        }
    }
}

private val BUTTON = RoundedCornerShape(32.dp)

@Composable
private fun Button(text: String, icon: ImageVector, height: Dp, style: TextStyle, fill: Color, words: Color, edge: Color?, tag: String, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().clip(BUTTON).background(fill).then(if (edge != null) Modifier.border(2.dp, edge, BUTTON) else Modifier)
        .clickable(role = Role.Button, onClick = onClick).heightIn(min = height).padding(horizontal = 16.dp, vertical = 10.dp).testTag(tag),
    Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally), Alignment.CenterVertically
) {
    Glyph(icon, 22.dp, words)
    RadioText(text, style = style, color = words, align = TextAlign.Center)
}

@Composable
private fun clockOf(at: Long) = foreign(clock(LocalContext.current, at))

private val ProxyType.hides get() = this == ProxyType.TOR || this == ProxyType.I2P

private val ProxyType.way
    get() = when (this) {
        ProxyType.NONE -> R.string.way_direct
        ProxyType.TOR -> R.string.sheet_through_tor
        ProxyType.I2P -> R.string.sheet_through_i2p
        ProxyType.CUSTOM -> R.string.sheet_through_proxy
    }
