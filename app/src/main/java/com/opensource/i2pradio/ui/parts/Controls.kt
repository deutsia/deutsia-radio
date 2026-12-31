package com.opensource.i2pradio.ui.parts

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opensource.i2pradio.ui.theme.RadioShapes
import com.opensource.i2pradio.ui.theme.RadioText
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.ui.theme.RadioType

/*
 * One rule for "selected": filled with ink, words in the colour of the page. Not selected is
 * filled with panel. An outline means that something happens, never that something is chosen.
 * The shape does not change with the selection, and there are no radio circles.
 */

private const val DISABLED = 0.38f

@Composable
fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null, enabled: Boolean = true) =
    BigButton(text, onClick, modifier, icon, enabled, outlined = false)

@Composable
fun SecondaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null, enabled: Boolean = true) =
    BigButton(text, onClick, modifier, icon, enabled, outlined = true)

@Composable
private fun BigButton(text: String, onClick: () -> Unit, modifier: Modifier, icon: ImageVector?, enabled: Boolean, outlined: Boolean) {
    val c = RadioTheme.colors
    val words = if (outlined) c.ink else c.page
    Row(
        modifier.alpha(if (enabled) 1f else DISABLED).clip(RadioShapes.round)
            .then(if (outlined) Modifier.border(2.dp, c.ink, RadioShapes.round) else Modifier.background(c.ink))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 52.dp).padding(horizontal = 24.dp, vertical = 12.dp),
        Arrangement.spacedBy(9.dp, Alignment.CenterHorizontally), Alignment.CenterVertically
    ) {
        if (icon != null) Glyph(icon, 21.dp, words)
        RadioText(text, style = RadioType.label.copy(fontSize = 16.sp, lineHeight = 20.sp), color = words, align = TextAlign.Center)
    }
}

/** An icon with the touch area of a finger. [label] is what TalkBack says. */
@Composable
fun IconAction(
    icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current, size: Dp = 24.dp, enabled: Boolean = true
) = Box(
    modifier.size(48.dp).alpha(if (enabled) 1f else DISABLED).clip(RadioShapes.round)
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .semantics { contentDescription = label },
    Alignment.Center
) { Glyph(icon, size, tint) }

/** One of several, or one that can be on. It looks 40 dp high and can be touched on 48. */
@Composable
fun ChoiceChip(
    text: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier,
    /** For a filter that a tap takes away again. */
    removable: Boolean = false,
    enabled: Boolean = true,
    /** It shows what is chosen, and a tap opens the other choices. */
    opens: Boolean = false,
    leading: (@Composable () -> Unit)? = null
) = Chip(
    text, fill = if (selected) RadioTheme.colors.ink else RadioTheme.colors.panel, border = null,
    words = if (selected) RadioTheme.colors.page else RadioTheme.colors.ink,
    modifier,
    if (opens) Modifier.clickable(enabled, role = Role.Button, onClick = onClick)
    else Modifier.selectable(selected, enabled, if (removable) Role.Button else Role.RadioButton, onClick = onClick),
    minHeight = 40.dp, leading, trailing = if (removable) RadioIcons.close else if (opens) RadioIcons.down else null
)

/** A small button. */
@Composable
fun ActionChip(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, leading: (@Composable () -> Unit)? = null) = Chip(
    text, fill = Color.Transparent, border = BorderStroke(2.dp, RadioTheme.colors.ink), words = RadioTheme.colors.ink,
    modifier, Modifier.clickable(role = Role.Button, onClick = onClick), minHeight = 44.dp, leading, trailing = null
)

@Composable
private fun Chip(
    text: String, fill: Color, border: BorderStroke?, words: Color, modifier: Modifier, action: Modifier,
    minHeight: Dp, leading: (@Composable () -> Unit)?, trailing: ImageVector?
) = Box(modifier.minimumInteractiveComponentSize()) {
    Row(
        Modifier.clip(RadioShapes.round).background(fill)
            .then(if (border != null) Modifier.border(border, RadioShapes.round) else Modifier)
            .then(action).heightIn(min = minHeight).padding(horizontal = 15.dp, vertical = 6.dp),
        Arrangement.spacedBy(6.dp), Alignment.CenterVertically
    ) {
        CompositionLocalProvider(LocalContentColor provides words) {
            leading?.invoke()
            RadioText(text, style = RadioType.chip)
            if (trailing != null) Glyph(trailing, 15.dp)
        }
    }
}

/** Two to four choices that belong together. [fill] shares out the whole width. */
@Composable
fun ConnectedGroup(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier, fill: Boolean = false) {
    // Large words do not fit side by side, and a broken word is worse than a taller group.
    val stacked = options.size > 2 && LocalDensity.current.fontScale >= 1.4f
    val item = @Composable { i: Int, m: Modifier ->
        val on = i == selected
        val first = if (i == 0) 22.dp else 8.dp
        val last = if (i == options.lastIndex) 22.dp else 8.dp
        val shape = if (stacked) RoundedCornerShape(first, first, last, last) else RoundedCornerShape(first, last, last, first)
        Box(
            m.clip(shape).background(if (on) RadioTheme.colors.ink else RadioTheme.colors.panel)
                .selectable(on, role = Role.RadioButton) { onSelect(i) }
                // The gaps are too narrow to grow into, so the group itself is as high as a finger needs.
                .heightIn(min = 48.dp).padding(horizontal = if (fill) 6.dp else 15.dp, vertical = 6.dp),
            Alignment.Center
        ) {
            RadioText(options[i], style = RadioType.chip, color = if (on) RadioTheme.colors.page else RadioTheme.colors.ink, align = TextAlign.Center)
        }
    }
    if (stacked) {
        Column(modifier.selectableGroup(), Arrangement.spacedBy(3.dp)) { options.indices.forEach { item(it, Modifier.fillMaxWidth()) } }
    } else {
        Row(modifier.height(IntrinsicSize.Min).selectableGroup(), Arrangement.spacedBy(3.dp)) {
            options.indices.forEach { item(it, (if (fill) Modifier.weight(1f) else Modifier).fillMaxHeight()) }
        }
    }
}

/** One of a list, with an explanation. [warning] is something that goes wrong with this choice. */
@Composable
fun ListChoice(
    title: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier,
    detail: String? = null, warning: String? = null, leading: (@Composable () -> Unit)? = null
) {
    val c = RadioTheme.colors
    CompositionLocalProvider(LocalContentColor provides if (selected) c.page else c.ink) {
        Row(
            modifier.fillMaxWidth().clip(RadioShapes.choice).background(if (selected) c.ink else Color.Transparent)
                .selectable(selected, role = Role.RadioButton, onClick = onClick)
                .heightIn(min = if (detail != null) 66.dp else 50.dp).padding(horizontal = 14.dp, vertical = 11.dp),
            Arrangement.spacedBy(14.dp), Alignment.CenterVertically
        ) {
            leading?.invoke()
            Column(Modifier.weight(1f)) {
                RadioText(title, style = RadioType.label.copy(fontSize = 16.sp, lineHeight = 19.5.sp))
                if (detail != null) RadioText(
                    detail, Modifier.padding(top = 3.dp), RadioType.meta,
                    if (selected) c.page.copy(alpha = 0.86f) else c.ink2
                )
                if (warning != null) Row(Modifier.padding(top = 6.dp), Arrangement.spacedBy(7.dp)) {
                    Glyph(RadioIcons.warning, 17.dp)
                    RadioText(warning, style = RadioType.meta.copy(fontWeight = RadioType.label.fontWeight))
                }
            }
            if (selected) Glyph(RadioIcons.check, 22.dp)
        }
    }
}

/** A line of a sheet or page. */
@Composable
fun ListLine(
    title: String, modifier: Modifier = Modifier, detail: String? = null, icon: ImageVector? = null,
    onClick: (() -> Unit)? = null, trailing: (@Composable () -> Unit)? = null
) = Row(
    modifier.fillMaxWidth().clip(RadioShapes.field)
        .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
        .heightIn(min = 62.dp).padding(horizontal = 6.dp, vertical = 8.dp),
    Arrangement.spacedBy(16.dp), Alignment.CenterVertically
) {
    if (icon != null) Glyph(icon, 24.dp)
    LineWords(title, detail, Modifier.weight(1f))
    if (trailing != null) trailing() else if (onClick != null) Glyph(RadioIcons.right, 18.dp, RadioTheme.colors.ink2)
}

/**
 * The whole line switches, so the switch itself is only a picture. If it can't be used, only that picture fades:
 * the words say why, and have to be readable.
 */
@Composable
fun SwitchLine(title: String, on: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier, detail: String? = null, enabled: Boolean = true) = Row(
    modifier.fillMaxWidth().clip(RadioShapes.field)
        .toggleable(on, enabled = enabled, role = Role.Switch, onValueChange = onChange)
        .heightIn(min = 62.dp).padding(horizontal = 6.dp, vertical = 8.dp),
    Arrangement.spacedBy(16.dp), Alignment.CenterVertically
) {
    LineWords(title, detail, Modifier.weight(1f), if (enabled) LocalContentColor.current else RadioTheme.colors.ink2)
    Box(Modifier.alpha(if (enabled) 1f else DISABLED)) { SwitchMark(on) }
}

/** How a switch looks. What is around it has to be the switch. */
@Composable
fun SwitchMark(on: Boolean) {
    val c = RadioTheme.colors
    Box(
        Modifier.size(52.dp, 32.dp).then(
            if (on) Modifier.background(c.ink, RadioShapes.round) else Modifier.border(2.dp, c.ink2, RadioShapes.round)
        ),
        Alignment.CenterStart
    ) {
        if (on) Box(Modifier.offset(x = 24.dp).size(24.dp).background(c.mark, RoundedCornerShape(7.dp)))
        else Box(Modifier.offset(x = 7.dp).size(18.dp).background(c.ink2, RadioShapes.round))
    }
}

@Composable
private fun LineWords(title: String, detail: String?, modifier: Modifier, color: Color = LocalContentColor.current) = Column(modifier) {
    RadioText(title, style = RadioType.rowName.copy(fontSize = 16.sp), color = color)
    if (detail != null) RadioText(detail, Modifier.padding(top = 1.dp), RadioType.meta, RadioTheme.colors.ink2)
}

/** The label stays above what is typed, and the error under it is linked for TalkBack. */
@Composable
fun RadioField(
    label: String, value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier,
    error: String? = null, keyboard: KeyboardOptions = KeyboardOptions.Default,
    visual: VisualTransformation = VisualTransformation.None, singleLine: Boolean = true,
    actions: KeyboardActions = KeyboardActions.Default,
    /** Without a word of its own: a modifier for the text itself, such as one that asks for the focus. */
    field: Modifier = Modifier,
    /** An address, a port or a login: never mirrored, or "http://host/" would begin with its last slash. */
    leftToRight: Boolean = false,
    /** At the end of the field, such as a button that opens a list. */
    trailing: (@Composable () -> Unit)? = null,
    minHeight: Dp = 58.dp
) {
    val c = RadioTheme.colors
    val touches = remember { MutableInteractionSource() }
    val focused by touches.collectIsFocusedAsState()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Column(modifier) {
        Box(contentAlignment = Alignment.CenterEnd) {
            UnlearnedIfEncrypted {
                BasicTextField(
                    value, onChange,
                    // The label below becomes part of the field. As its description it could be read instead of the text.
                    field.fillMaxWidth().semantics(mergeDescendants = true) {
                        if (error != null) error(error)
                    },
                    textStyle = RadioType.body.copy(fontWeight = RadioType.rowName.fontWeight, color = c.ink).let {
                        // It stays under its label.
                        if (leftToRight) it.copy(textDirection = TextDirection.Ltr, textAlign = if (rtl) TextAlign.Right else TextAlign.Left) else it
                    },
                    keyboardOptions = keyboard, keyboardActions = actions, visualTransformation = visual, singleLine = singleLine,
                    interactionSource = touches, cursorBrush = SolidColor(c.ink)
                ) { text ->
                    val edge = if (error != null) c.badText else if (focused) c.ink else null
                    Column(
                        Modifier.fillMaxWidth().clip(RadioShapes.field).background(c.panel)
                            .then(if (edge != null) Modifier.border(2.dp, edge, RadioShapes.field) else Modifier)
                            .heightIn(min = minHeight).padding(start = 16.dp, end = if (trailing == null) 16.dp else 52.dp, top = 9.dp, bottom = 9.dp)
                    ) {
                        RadioText(label, style = RadioType.small, color = c.ink2)
                        text()
                    }
                }
            }
            if (trailing != null) Box(Modifier.padding(end = 4.dp)) { trailing() }
        }
        if (error != null) RadioText(error, Modifier.padding(start = 16.dp, top = 4.dp), RadioType.meta, c.badText)
    }
}
