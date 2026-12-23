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
import androidx.compose.ui.semantics.contentDescription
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
import com.opensource.i2pradio.ui.parts.SecondaryButton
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
    /** The question for the finger is up. A keyboard would stand in its way. */
    val asksFinger: Boolean = false,
    val busy: Boolean = false,
    val error: String? = null,
    @StringRes val action: Int = R.string.auth_unlock_button,
    /** Instead of [text] while it is [busy]. */
    @StringRes val checking: Int = R.string.lock_checking,
    /** The ways out when no password helps any more. */
    val offersNewLibrary: Boolean = false,
    val offersNoLock: Boolean = false
)

/**
 * The radio is the lock. It stands high, and the aerial makes room for the keyboard, so that the
 * field stays in sight.
 */
@Composable
fun LockScreen(
    ui: LockUi, password: String, onPassword: (String) -> Unit, onUnlock: () -> Unit, onFingerprint: () -> Unit,
    onNewLibrary: () -> Unit = {}, onRemoveLock: () -> Unit = {}
) {
    val c = RadioTheme.colors
    var shows by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    // Also after the question for the finger was closed, to type instead.
    LaunchedEffect(ui.asksPassword, ui.asksFinger) { if (ui.asksPassword && !ui.asksFinger) focus.requestFocus() }
    BoxWithConstraints(Modifier.fillMaxSize().background(c.page)) {
        val narrow = maxWidth < 380.dp
        val pad = if (narrow) 16.dp else 20.dp
        val words = Words(
            radioString(if (shows) R.string.lock_hide else R.string.lock_show).takeIf { ui.asksPassword },
            radioString(R.string.lock_fingerprint).takeIf { ui.fingerprint }, radioString(ui.action)
        )
        val fit = fit(words, maxWidth - (12.dp + pad) * 2, if (narrow) 168.dp else 192.dp)
        // What is left over the radio, so that the whole radio is on a screen of 360 x 800.
        val header = (maxHeight - if (fit.stacked) 650.dp else 460.dp).coerceIn(56.dp, 268.dp)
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
                    val line = radioString(if (ui.busy) ui.checking else ui.text)
                    RadioText(
                        line,
                        Modifier.padding(top = 4.dp).semantics {
                            liveRegion = LiveRegionMode.Polite
                            // It speaks of its own accord, and the error below does not.
                            ui.error?.let { contentDescription = "$it $line" }
                        }, RadioType.body, c.offOn2
                    )
                    if (ui.asksPassword) RadioField(
                        radioString(R.string.auth_password_hint), password, { if (!ui.busy) onPassword(it) },
                        Modifier.padding(top = 20.dp), ui.error,
                        KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                        if (shows) VisualTransformation.None else PasswordVisualTransformation(),
                        actions = KeyboardActions(onDone = { onUnlock() }),
                        field = Modifier.focusRequester(focus).testTag("password"), leftToRight = true, minHeight = 66.dp
                    ) else if (ui.error != null) RadioText(ui.error, Modifier.padding(top = 12.dp), RadioType.meta, onRadio.badText)
                    Controls(ui, words, fit, { shows = !shows }, onUnlock, onFingerprint, Modifier.padding(top = 20.dp))
                    val wayOut = Modifier.padding(top = 12.dp).fillMaxWidth()
                    if (ui.offersNoLock) SecondaryButton(radioString(R.string.lock_remove), onRemoveLock, wayOut, enabled = !ui.busy)
                    if (ui.offersNewLibrary) SecondaryButton(radioString(R.string.library_new), onNewLibrary, wayOut, enabled = !ui.busy)
                }
            }
        }
    }
}

/** On the bars. One that is null has no bar. */
private class Words(val show: String?, val finger: String?, val unlock: String)

private class Fit(val dial: Dp, val icons: Boolean, val stacked: Boolean)

/** When words are long the dial gets smaller, then the icons go, and only then the dial goes under the bars. */
@Composable
private fun fit(words: Words, width: Dp, dial: Dp): Fit {
    val measurer = rememberTextMeasurer()
    // No word is broken.
    val longest = with(LocalDensity.current) {
        listOfNotNull(words.show, words.finger, words.unlock).flatMap { it.split(' ') }
            .maxOf { measurer.measure(it, RadioType.label).size.width }.toDp()
    } + 2.dp
    val left = width - BESIDE - SIDE * 2 - longest
    val leftWithIcons = left - ICON - GAP
    return when {
        leftWithIcons >= SMALLEST_DIAL -> Fit(minOf(dial, leftWithIcons), icons = true, stacked = false)
        left >= SMALLEST_DIAL -> Fit(minOf(dial, left), icons = false, stacked = false)
        else -> Fit(SMALLEST_DIAL, icons = true, stacked = true)
    }
}

@Composable
private fun Controls(
    ui: LockUi, words: Words, fit: Fit, onShow: () -> Unit, onUnlock: () -> Unit, onFingerprint: () -> Unit, modifier: Modifier
) {
    val c = RadioTheme.colors
    val bars = @Composable { bars: Modifier ->
        Column(bars, Arrangement.spacedBy(13.dp)) {
            if (words.show != null) Bar(words.show, RadioIcons.eye.takeIf { fit.icons }, true, onShow)
            if (words.finger != null) Bar(words.finger, RadioIcons.fingerprint.takeIf { fit.icons }, !ui.busy, onFingerprint)
            Bar(words.unlock, RadioIcons.lock.takeIf { fit.icons }, !ui.busy, onUnlock, Modifier.testTag("unlock"))
        }
    }
    val round = @Composable { LockDial(words.unlock, ui.busy, DialColors(c.dial, c.knob, c.mark, c.ink), fit.dial, onUnlock) }
    if (fit.stacked) Column(modifier.fillMaxWidth(), Arrangement.spacedBy(20.dp), Alignment.CenterHorizontally) {
        bars(Modifier.fillMaxWidth())
        round()
    } else Row(modifier.fillMaxWidth(), Arrangement.spacedBy(BESIDE), Alignment.CenterVertically) {
        bars(Modifier.weight(1f))
        round()
    }
}

private val SMALLEST_DIAL = 140.dp
private val BESIDE = 12.dp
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
