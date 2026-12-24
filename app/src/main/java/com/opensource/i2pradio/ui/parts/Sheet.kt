package com.opensource.i2pradio.ui.parts

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opensource.i2pradio.ui.theme.RadioShapes
import com.opensource.i2pradio.ui.theme.RadioText
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.ui.theme.RadioType

/** Slides up over the screen. What does not fit scrolls. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RadioSheet(
    title: String, onDismiss: () -> Unit, modifier: Modifier = Modifier, leading: (@Composable () -> Unit)? = null,
    detail: String? = null, detailSpeaks: Boolean = false,
    /** False if it needs an answer. Then only its buttons close it. */
    canDismiss: Boolean = true,
    content: @Composable ColumnScope.() -> Unit
) {
    val c = RadioTheme.colors
    ModalBottomSheet(
        onDismiss, modifier, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { canDismiss || it != SheetValue.Hidden }),
        sheetGesturesEnabled = canDismiss,
        properties = ModalBottomSheetProperties(shouldDismissOnBackPress = canDismiss, shouldDismissOnClickOutside = canDismiss),
        sheetMaxWidth = 560.dp, shape = RadioShapes.sheet,
        containerColor = c.page, contentColor = c.ink, tonalElevation = 0.dp, scrimColor = Color.Black.copy(alpha = 0.6f),
        dragHandle = { Box(Modifier.padding(top = 12.dp, bottom = 16.dp).size(40.dp, 4.dp).background(c.ink2, RadioShapes.round)) }
    ) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(start = 20.dp, end = 20.dp, bottom = 20.dp)) {
            Row(Modifier.padding(bottom = 12.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                leading?.invoke()
                Column(Modifier.weight(1f)) {
                    RadioText(title, Modifier.semantics { heading() }, RadioType.heading)
                    if (detail != null) RadioText(
                        detail, Modifier.padding(top = 3.dp).then(if (detailSpeaks) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier),
                        RadioType.meta, c.ink2
                    )
                }
            }
            content()
        }
    }
}

/** Between the groups of a sheet or page. */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) =
    RadioText(text, modifier.semantics { heading() }, RadioType.section)

/** Something to know before going on, beside what it is about. [lead] says it in one sentence. */
@Composable
fun Note(text: String, modifier: Modifier = Modifier, lead: String? = null, warning: Boolean = false, icon: ImageVector = if (warning) RadioIcons.warning else RadioIcons.info) {
    val c = RadioTheme.colors
    val edge = if (warning) c.badText else c.ink
    Row(
        modifier.fillMaxWidth().border(2.dp, edge, RadioShapes.strip).padding(horizontal = 14.dp, vertical = 12.dp),
        Arrangement.spacedBy(12.dp)
    ) {
        Glyph(icon, 22.dp, edge)
        RadioText(
            buildAnnotatedString {
                if (lead != null) {
                    withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(lead) }
                    append(' ')
                }
                append(text)
            },
            Modifier.weight(1f), RadioType.body.copy(fontSize = 14.5.sp, lineHeight = 20.sp)
        )
    }
}
