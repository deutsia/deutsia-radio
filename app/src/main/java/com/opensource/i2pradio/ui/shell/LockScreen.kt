package com.opensource.i2pradio.ui.shell

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.ui.parts.Glyph
import com.opensource.i2pradio.ui.parts.RadioField
import com.opensource.i2pradio.ui.parts.RadioIcons
import com.opensource.i2pradio.ui.player.Aerial
import com.opensource.i2pradio.ui.player.AerialColors
import com.opensource.i2pradio.ui.player.AerialState
import com.opensource.i2pradio.ui.player.DialColors
import com.opensource.i2pradio.ui.player.LockDial
import com.opensource.i2pradio.ui.player.rememberAerialMotion
import com.opensource.i2pradio.ui.theme.LocalRadioColors
import com.opensource.i2pradio.ui.theme.Mode
import com.opensource.i2pradio.ui.theme.RadioShapes
import com.opensource.i2pradio.ui.theme.RadioText
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.ui.theme.RadioType
import com.opensource.i2pradio.ui.theme.radioString

/** What the lock says and offers. */
@Immutable
data class LockUi(
    @StringRes val title: Int = R.string.lock_title,
    @StringRes val text: Int,
    /** Without it there is only the button, for example to try again. */
    val asksPassword: Boolean = true,
    val fingerprint: Boolean = false,
    val busy: Boolean = false,
    val error: String? = null,
    @StringRes val action: Int = R.string.auth_unlock_button
)

/**
 * The radio is the lock. It stands high, and the aerial makes room for the keyboard, so that the
 * field stays in sight.
 */
@Composable
fun LockScreen(ui: LockUi, password: String, onPassword: (String) -> Unit, onUnlock: () -> Unit, onFingerprint: () -> Unit) {
    val c = RadioTheme.colors
    var shows by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    // The question for the finger comes up by itself, and a keyboard would stand in its way.
    LaunchedEffect(ui.asksPassword) { if (ui.asksPassword && !ui.fingerprint) focus.requestFocus() }
    BoxWithConstraints(Modifier.fillMaxSize().background(c.page)) {
        val narrow = maxWidth < 380.dp
        val pad = if (narrow) 16.dp else 20.dp
        val header = (maxHeight - 460.dp).coerceIn(56.dp, 268.dp)
        val aerial = minOf(header, 118.dp)
        val motion = rememberAerialMotion(ProxyType.NONE, AerialState.UP)
        val screen = maxWidth
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            Box(Modifier.fillMaxWidth().height(header), Alignment.BottomStart) {
                Aerial(
                    motion, AerialState.UP, screen, aerial, AerialColors(c.ink, c.safeText, c.badText, c.page),
                    Modifier.height(aerial)
                )
            }
            // On the radio the field has its colours, which are those of a dark page.
            val onRadio = c.copy(mode = Mode.DARK, ink = c.offOn, ink2 = c.offOn2, panel = c.offOn.copy(alpha = 0.12f))
            CompositionLocalProvider(LocalRadioColors provides onRadio, LocalContentColor provides c.offOn) {
                Column(
                    Modifier.padding(start = 12.dp, end = 12.dp, bottom = 16.dp).fillMaxWidth()
                        .background(c.off, RoundedCornerShape(44.dp)).padding(start = pad, end = pad, top = 24.dp, bottom = 20.dp)
                ) {
                    RadioText(radioString(ui.title), Modifier.semantics { heading() }, RadioType.title)
                    RadioText(
                        radioString(if (ui.busy) R.string.lock_checking else ui.text),
                        Modifier.padding(top = 4.dp).semantics { liveRegion = LiveRegionMode.Polite }, RadioType.body, c.offOn2
                    )
                    if (ui.asksPassword) RadioField(
                        radioString(R.string.auth_password_hint), password, { if (!ui.busy) onPassword(it) },
                        Modifier.padding(top = 20.dp), ui.error,
                        KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                        if (shows) VisualTransformation.None else PasswordVisualTransformation(),
                        actions = KeyboardActions(onDone = { onUnlock() }),
                        field = Modifier.focusRequester(focus).testTag("password"), leftToRight = true, minHeight = 66.dp
                    ) else if (ui.error != null) RadioText(ui.error, Modifier.padding(top = 12.dp), RadioType.meta, onRadio.badText)
                    Controls(ui, shows, { shows = !shows }, onUnlock, onFingerprint, narrow, Modifier.padding(top = 20.dp))
                }
            }
        }
    }
}

@Composable
private fun Controls(
    ui: LockUi, shows: Boolean, onShow: () -> Unit, onUnlock: () -> Unit, onFingerprint: () -> Unit, narrow: Boolean, modifier: Modifier
) = BoxWithConstraints(modifier.fillMaxWidth()) {
    val c = RadioTheme.colors
    val show = radioString(if (shows) R.string.lock_hide else R.string.lock_show)
    val finger = radioString(R.string.lock_fingerprint)
    val unlock = radioString(ui.action)
    val said = listOfNotNull(show.takeIf { ui.asksPassword }, finger.takeIf { ui.fingerprint }, unlock)
    val dial = if (narrow) 168.dp else 192.dp
    val beside = maxWidth - dial - 12.dp
    // The icons go before a word is broken, and then the dial goes under the bars.
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val widest = with(density) { said.flatMap { it.split(' ') }.maxOf { measurer.measure(it, RadioType.label).size.width }.toDp() } + 2.dp
    val stacked = widest > beside - SIDE * 2
    val icons = stacked || widest <= beside - SIDE * 2 - ICON - GAP
    val bars = @Composable { width: Dp ->
        Column(Modifier.width(width), Arrangement.spacedBy(13.dp)) {
            if (ui.asksPassword) Bar(show, RadioIcons.eye.takeIf { icons }, true, onShow)
            if (ui.fingerprint) Bar(finger, RadioIcons.fingerprint.takeIf { icons }, !ui.busy, onFingerprint)
            Bar(unlock, RadioIcons.lock.takeIf { icons }, !ui.busy, onUnlock, Modifier.testTag("unlock"))
        }
    }
    val round = @Composable { LockDial(unlock, ui.busy, DialColors(c.dial, c.knob, c.mark, c.ink), dial, onUnlock) }
    if (stacked) Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(20.dp), Alignment.CenterHorizontally) {
        bars(this@BoxWithConstraints.maxWidth)
        round()
    } else Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        bars(beside)
        round()
    }
}

private val SIDE = 13.dp
private val ICON = 20.dp
private val GAP = 8.dp

@Composable
private fun Bar(text: String, icon: ImageVector?, enabled: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val c = RadioTheme.colors
    Row(
        modifier.fillMaxWidth().alpha(if (enabled) 1f else 0.5f).clip(RadioShapes.round).background(c.dial)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 58.dp).padding(horizontal = SIDE, vertical = 6.dp),
        Arrangement.spacedBy(GAP), Alignment.CenterVertically
    ) {
        if (icon != null) Glyph(icon, ICON, c.onDial)
        RadioText(text, style = RadioType.label, color = c.onDial)
    }
}
