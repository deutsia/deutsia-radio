package com.opensource.i2pradio.ui.parts

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.opensource.i2pradio.ui.theme.RadioShapes
import com.opensource.i2pradio.ui.theme.RadioText
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.ui.theme.RadioType

/** The round field that searches the list under it. [label] stands in it while it is empty. */
@Composable
fun SearchField(
    words: String, onWords: (String) -> Unit, label: String, modifier: Modifier = Modifier,
    focus: FocusRequester = remember { FocusRequester() },
    /** Without it there is no cross. */
    closeLabel: String? = null, onClose: () -> Unit = {}
) {
    val c = RadioTheme.colors
    val keyboard = LocalSoftwareKeyboardController.current
    UnlearnedIfEncrypted {
        Row(
            modifier.clip(RadioShapes.round).background(c.panel).heightIn(min = 52.dp).padding(start = 18.dp, end = if (closeLabel == null) 18.dp else 2.dp),
            Arrangement.spacedBy(12.dp), Alignment.CenterVertically
        ) {
            Glyph(RadioIcons.search, 22.dp, if (words.isEmpty()) c.ink2 else c.ink)
            BasicTextField(
                words, onWords,
                Modifier.weight(1f).focusRequester(focus).testTag("search").semantics { contentDescription = label },
                textStyle = RadioType.body.copy(fontWeight = RadioType.rowName.fontWeight, color = c.ink),
                singleLine = true, cursorBrush = SolidColor(c.ink),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() })
            ) { field ->
                Box(Modifier.padding(vertical = 8.dp), Alignment.CenterStart) {
                    if (words.isEmpty()) RadioText(label, Modifier.clearAndSetSemantics {}, RadioType.body, c.ink2, maxLines = 2)
                    field()
                }
            }
            if (closeLabel != null) IconAction(RadioIcons.close, closeLabel, onClose, size = 20.dp)
        }
    }
}
