package com.opensource.i2pradio.ui.parts

import android.content.Context
import android.text.BidiFormatter
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opensource.i2pradio.R
import com.opensource.i2pradio.ui.player.RouteSignIcon
import com.opensource.i2pradio.ui.shell.clock
import com.opensource.i2pradio.ui.state.At
import com.opensource.i2pradio.ui.state.RouteStrip
import com.opensource.i2pradio.ui.state.Say
import com.opensource.i2pradio.ui.state.StripAction
import com.opensource.i2pradio.ui.state.StripLook
import com.opensource.i2pradio.ui.theme.RadioShapes
import com.opensource.i2pradio.ui.theme.RadioText
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.ui.theme.RadioType
import com.opensource.i2pradio.ui.theme.foreign
import com.opensource.i2pradio.ui.theme.radioString
import java.util.Locale

@Composable
fun Say.text(): String = radioString(id, *args.map {
    when (it) {
        is Say -> it.text()
        is At -> foreign(clock(LocalContext.current, it.millis))
        else -> foreign(it.toString())
    }
}.toTypedArray())

/** For places outside the screens, such as a notification. [context] has the language of the app. */
fun Say.text(context: Context): String = String.format(Locale.ROOT, context.getString(id), *args.map {
    when (it) {
        is Say -> it.text(context)
        is At -> clock(context, it.millis)
        // The plain name is not marked: displays in cars and headsets would show the marks.
        else -> if (id == R.string.sheet_name) it else BidiFormatter.getInstance(context.resources.configuration.locales[0]).unicodeWrap(it.toString())
    }
}.toTypedArray())

private val CELL = 50.dp
private val TITLE = RadioType.label.copy(lineHeight = 19.sp)
private val DETAIL = RadioType.meta.copy(fontSize = 13.sp, lineHeight = 17.sp)

/**
 * The line under the status bar of every screen that says where the traffic goes. Words are never
 * cut: it grows. [folded] hides the second line while a list scrolls, unless that is a warning.
 */
@Composable
fun RouteStripBar(
    strip: RouteStrip, onOpen: () -> Unit, onAction: (StripAction) -> Unit,
    modifier: Modifier = Modifier, folded: Boolean = false,
    /** In place of the arrow, or beside a button that then gets a row of its own. */
    trailing: (@Composable () -> Unit)? = null
) {
    val c = RadioTheme.colors
    val look = strip.look
    val blocked = look == StripLook.BLOCKED
    val ground = when (look) {
        StripLook.PROTECTED -> c.safe
        StripLook.QUIET -> c.panel
        StripLook.DIRECT, StripLook.CONNECTING -> c.page
        StripLook.BLOCKED -> c.bad
    }
    val words = when (look) {
        StripLook.PROTECTED -> c.onSafe
        StripLook.BLOCKED -> c.onBad
        else -> c.ink
    }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val edge = when (look) {
        StripLook.DIRECT -> Modifier.border(2.dp, c.ink, RadioShapes.strip)
        StripLook.CONNECTING -> Modifier.dashed(c.ink)
        // The white cell and the white button tell it from the green strip without any colour.
        StripLook.BLOCKED -> Modifier.drawBehind {
            drawRect(Color.White, Offset(if (rtl) size.width - CELL.toPx() else 0f, 0f), Size(CELL.toPx(), size.height))
        }
        else -> Modifier
    }
    CompositionLocalProvider(LocalContentColor provides words) {
        Row(
            modifier.fillMaxWidth().clip(RadioShapes.strip).background(ground).then(edge)
                .semantics { liveRegion = if (blocked) LiveRegionMode.Assertive else LiveRegionMode.Polite }
                .clickable(role = Role.Button, onClick = onOpen)
                .heightIn(min = if (blocked) 60.dp else 48.dp)
                .padding(start = if (blocked) 0.dp else 16.dp, end = if (blocked) 8.dp else 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (blocked) {
                Box(Modifier.width(CELL), Alignment.Center) { RouteSignIcon(strip.sign, 30.dp, c.bad, Color.White) }
            } else {
                RouteSignIcon(strip.sign, 26.dp, if (strip.signHides) c.safeText else words, ground)
            }
            Words(strip, folded, onAction, trailing, Modifier.weight(1f).padding(start = 13.dp))
            if (!blocked && trailing == null) Glyph(RadioIcons.right, 19.dp)
        }
    }
}

@Composable
private fun Words(
    strip: RouteStrip, folded: Boolean, onAction: (StripAction) -> Unit, trailing: (@Composable () -> Unit)?, modifier: Modifier
) = BoxWithConstraints(modifier) {
    val title = strip.title.text()
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val label = strip.action?.let { radioString(it.label) }
    val blocked = strip.look == StripLook.BLOCKED
    val beside = trailing == null && (label == null || remember(title, label, maxWidth, density) {
        with(density) {
            val button = measurer.measure(label, BUTTON).size.width + (16.dp * 2 + 13.dp).roundToPx()
            measurer.fits(title, TITLE, constraints.maxWidth - button)
        }
    })
    val said = @Composable { m: Modifier ->
        Column(m.padding(vertical = 7.dp)) {
            RadioText(title, style = TITLE)
            strip.detail?.let { detail ->
                AnimatedVisibility(!folded || !strip.folds) { RadioText(detail.text(), style = DETAIL) }
            }
        }
    }
    val button = @Composable { m: Modifier ->
        if (label != null) Box(
            m.clip(RadioShapes.round).background(if (blocked) Color.White else RadioTheme.colors.ink).clickable(role = Role.Button) { onAction(strip.action!!) }
                .heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 6.dp),
            Alignment.Center
        ) { RadioText(label, style = BUTTON, color = if (blocked) RadioTheme.colors.onDial else RadioTheme.colors.page, align = TextAlign.Center) }
    }
    if (beside) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(13.dp), Alignment.CenterVertically) {
            said(Modifier.weight(1f))
            button(Modifier.padding(vertical = 6.dp))
        }
    } else Column {
        if (trailing == null) said(Modifier) else Row(verticalAlignment = Alignment.CenterVertically) {
            said(Modifier.weight(1f))
            trailing()
        }
        button(Modifier.fillMaxWidth().padding(bottom = 8.dp, end = 5.dp))
    }
}

private val BUTTON = RadioType.label.copy(fontSize = 15.sp, lineHeight = 17.5.sp)

/** Whether the words fit on two lines without breaking one of them. */
private fun TextMeasurer.fits(text: String, style: TextStyle, width: Int): Boolean =
    width > 0 && measure(text, style, constraints = Constraints(maxWidth = width)).lineCount <= 2 &&
        text.split(' ').all { measure(it, style, maxLines = 1).size.width <= width }

private fun Modifier.dashed(color: Color) = drawWithContent {
    drawContent()
    val line = 2.dp.toPx()
    val dash = 6.dp.toPx()
    drawRoundRect(
        color, Offset(line / 2, line / 2), Size(size.width - line, size.height - line), CornerRadius(17.dp.toPx()),
        style = Stroke(line, pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash, dash * 0.6f)))
    )
}
