package com.opensource.i2pradio.ui.library

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.opensource.i2pradio.R
import com.opensource.i2pradio.ui.parts.Glyph
import com.opensource.i2pradio.ui.parts.IconAction
import com.opensource.i2pradio.ui.parts.RadioIcons
import com.opensource.i2pradio.ui.player.Dial
import com.opensource.i2pradio.ui.player.DialColors
import com.opensource.i2pradio.ui.player.DialFace
import com.opensource.i2pradio.ui.player.DialWords
import com.opensource.i2pradio.ui.shell.ShellFrame
import com.opensource.i2pradio.ui.theme.RadioShapes
import com.opensource.i2pradio.ui.theme.RadioText
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.ui.theme.RadioType
import com.opensource.i2pradio.ui.theme.radioString

/** A radio without stations. Its three bars are the three ways to get one. */
@Composable
internal fun Empty(shell: LibraryShell, onAdd: () -> Unit) {
    val c = RadioTheme.colors
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(start = 20.dp, end = 8.dp, top = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RadioText(radioString(R.string.tab_radios), Modifier.weight(1f).semantics { heading() }, RadioType.title)
            if (!ShellFrame.current.rail) IconAction(RadioIcons.plus, radioString(R.string.lib_add), onAdd)
        }
        Column(Modifier.widthIn(max = 480.dp).fillMaxWidth()) {
            Rod(Modifier.fillMaxWidth().height(124.dp))
            BoxWithConstraints(
                Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 20.dp).clip(RoundedCornerShape(if (LocalDensity.current.fontScale > 1.3f) 36.dp else 40.dp))
                    .background(c.off).padding(start = 18.dp, end = 18.dp, top = 24.dp, bottom = 20.dp)
            ) {
                val dial = (maxWidth * 0.52f).coerceAtMost(192.dp)
                Column {
                    RadioText(radioString(R.string.lib_empty), Modifier.semantics { heading() }, RadioType.title, c.offOn)
                    RadioText(radioString(R.string.lib_empty_detail), Modifier.padding(top = 10.dp, bottom = 20.dp), color = c.offOn2)
                    val bars = @Composable { modifier: Modifier ->
                        Column(modifier, Arrangement.spacedBy(13.dp)) {
                            Bar(RadioIcons.search, radioString(R.string.lib_find_one)) { shell.find("") }
                            Bar(RadioIcons.link, radioString(R.string.lib_add_url), shell::addStation)
                            Bar(RadioIcons.import, radioString(R.string.button_import), shell::importFile)
                        }
                    }
                    // Large words need the whole width.
                    if (LocalDensity.current.fontScale >= 1.4f) {
                        bars(Modifier.fillMaxWidth())
                        DeadDial(dial, Modifier.padding(top = 16.dp).align(Alignment.CenterHorizontally))
                    } else Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        bars(Modifier.weight(1f))
                        DeadDial(dial, Modifier)
                    }
                }
            }
        }
    }
}

@Composable
private fun DeadDial(size: Dp, modifier: Modifier) {
    val c = RadioTheme.colors
    Dial(
        stations = 0, index = 0, face = DialFace.Empty, words = DialWords("", "", null, null),
        colors = DialColors(c.dial, c.onDial, c.mark, c.offOn), size = size, textStyle = RadioType.label,
        onCentre = {}, onRelease = {}, onNext = {}, onPrevious = {}, modifier = modifier.clearAndSetSemantics {}
    )
}

/** The aerial without a sign: there is no route yet. */
@Composable
private fun Rod(modifier: Modifier) {
    val ink = RadioTheme.colors.ink
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Canvas(modifier) {
        fun at(x: Float, y: Dp) = Offset(if (rtl) size.width - x else x, y.toPx())
        val foot = at(size.width / 2 - 6.dp.toPx(), 124.dp)
        val tip = at(size.width - 94.dp.toPx(), 38.dp)
        drawLine(ink, foot, tip, 16.dp.toPx(), StrokeCap.Round)
        drawCircle(ink, 21.dp.toPx(), tip)
    }
}

@Composable
private fun Bar(icon: ImageVector, text: String, onClick: () -> Unit) {
    val c = RadioTheme.colors
    Row(
        Modifier.fillMaxWidth().clip(RadioShapes.round).background(c.dial).clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 58.dp).padding(horizontal = 12.dp, vertical = 6.dp),
        Arrangement.spacedBy(7.dp), Alignment.CenterVertically
    ) {
        Glyph(icon, 21.dp, c.onDial)
        RadioText(text, style = RadioType.label, color = c.onDial)
    }
}
