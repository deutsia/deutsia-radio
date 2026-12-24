package com.opensource.i2pradio.ui.browse

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opensource.i2pradio.R
import com.opensource.i2pradio.ui.library.Message
import com.opensource.i2pradio.ui.library.TextAction
import com.opensource.i2pradio.ui.library.counted
import com.opensource.i2pradio.ui.parts.Glyph
import com.opensource.i2pradio.ui.parts.IconAction
import com.opensource.i2pradio.ui.parts.RadioIcons
import com.opensource.i2pradio.ui.parts.SearchField
import com.opensource.i2pradio.ui.theme.RadioShapes
import com.opensource.i2pradio.ui.theme.RadioText
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.ui.theme.RadioType
import com.opensource.i2pradio.ui.theme.numbers
import com.opensource.i2pradio.ui.theme.radioString
import kotlin.math.roundToInt

/** Back and the name of a page that lies over the list. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PageHeader(title: String, onBack: () -> Unit, action: @Composable () -> Unit = {}) = FlowRow(
    // With large text the action goes below the title.
    Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(start = 8.dp, end = 8.dp, top = 6.dp),
    Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically
) {
    Row(Modifier.heightIn(min = 54.dp), verticalAlignment = Alignment.CenterVertically) {
        IconAction(RadioIcons.back, radioString(R.string.lib_back), onBack)
        RadioText(title, Modifier.padding(horizontal = 4.dp).semantics { heading() }, RadioType.heading)
    }
    action()
}

/** All countries, with how many stations each has. */
@Composable
internal fun PlacesPage(countries: List<Country>, chosen: String?, pinned: Set<String>, list: LazyListState, onChoose: (String?) -> Unit, onPin: (String) -> Unit, onBack: () -> Unit) {
    var words by rememberSaveable { mutableStateOf("") }
    var editing by rememberSaveable { mutableStateOf(false) }
    val locale = appLocale()
    val letters = remember(countries, locale) { lettersOf(countries.map { it.name }, locale) }
    val found = remember(countries, words) {
        val part = words.trim().lowercase()
        countries.filter { part in it.name.lowercase() || it.code.equals(part, ignoreCase = true) }
    }
    val searching = words.isNotBlank()
    val top = countries.filter { it.code in pinned }
    // A heading, everywhere, the pinned ones, and a second heading.
    val before = top.size + 3
    // Not when the page is only made anew, for example because the phone was turned.
    var searched by remember { mutableStateOf(searching) }
    LaunchedEffect(searching) {
        if (searching != searched) list.scrollToItem(0)
        searched = searching
    }
    Column(Modifier.fillMaxSize()) {
        PageHeader(radioString(R.string.find_places), onBack) {
            TextAction(radioString(if (editing) R.string.lib_done else R.string.find_edit_pinned), { editing = !editing })
        }
        SearchField(
            words, { words = it }, radioString(R.string.find_country), Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 10.dp),
            closeLabel = if (words.isEmpty()) null else radioString(R.string.lib_search_close), onClose = { words = "" }
        )
        Box(Modifier.weight(1f).fillMaxWidth()) {
            val end = if (searching) 0.dp else 40.dp
            LazyColumn(Modifier.fillMaxSize().testTag("places"), list, PaddingValues(bottom = 20.dp)) {
                val row: @Composable (Country, String?) -> Unit = { country, letter ->
                    PlaceRow(country.name, country.stations, country.code == chosen, end, letter, if (editing) country.code in pinned else null) {
                        if (editing) onPin(country.code) else onChoose(country.code)
                    }
                }
                if (searching) {
                    if (found.isEmpty()) item("none") { Message(radioString(R.string.find_no_country), "") }
                } else {
                    item("pinned") { Label(R.string.find_pinned) }
                    item("everywhere") { PlaceRow(radioString(R.string.find_everywhere), null, chosen == null, end, null, null) { onChoose(null) } }
                    itemsIndexed(top, { _, it -> "pinned " + it.code }) { _, country -> row(country, null) }
                    item("all") { Label(R.string.find_all_by_name) }
                }
                itemsIndexed(if (searching) found else countries, { _, it -> it.code }) { i, country ->
                    row(country, if (searching || (i > 0 && letters[i - 1] == letters[i])) null else letters[i])
                }
            }
            if (!searching && countries.isNotEmpty()) LetterIndex(letters, list, before, Modifier.align(Alignment.CenterEnd))
        }
    }
}

@Composable
private fun Label(text: Int) = RadioText(
    radioString(text), Modifier.padding(start = 20.dp, end = 60.dp, top = 10.dp, bottom = 4.dp).semantics { heading() }, RadioType.chip, RadioTheme.colors.ink2
)

/** [pinned] is null while the places are chosen and not pinned. */
@Composable
private fun PlaceRow(name: String, stations: Int?, chosen: Boolean, end: Dp, letter: String?, pinned: Boolean?, onClick: () -> Unit) {
    val c = RadioTheme.colors
    val large = LocalDensity.current.fontScale > 1.3f
    val count = stations?.let { counted(R.plurals.lib_stations, it) }
    val pin = pinned?.let { radioString(if (it) R.string.find_unpin else R.string.find_pin, name) }
    // TalkBack goes from letter to letter by its headings.
    val said = listOfNotNull(letter, pin ?: name, count).joinToString(radioString(R.string.list_separator))
    CompositionLocalProvider(LocalContentColor provides if (chosen) c.page else c.ink) {
        Row(
            Modifier.fillMaxWidth().padding(start = 8.dp, end = 12.dp + end).clip(RadioShapes.playingRow)
                .background(if (chosen) c.ink else Color.Transparent)
                .then(if (pinned == null) Modifier.selectable(chosen, role = Role.RadioButton, onClick = onClick) else Modifier.clickable(role = Role.Button, onClick = onClick))
                .semantics { if (letter != null) heading(); contentDescription = said }
                .heightIn(min = 54.dp).padding(horizontal = 12.dp, vertical = 6.dp),
            Arrangement.spacedBy(12.dp), Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f).clearAndSetSemantics {}) {
                RadioText(name, style = RadioType.tuning.copy(fontSize = if (large) 19.sp else 28.sp, lineHeight = if (large) 23.sp else 31.sp))
                if (large && stations != null) RadioText(grouped(stations), style = RadioType.body.numbers, color = if (chosen) c.page else c.ink2)
            }
            if (!large && stations != null) RadioText(
                grouped(stations), Modifier.clearAndSetSemantics {}, RadioType.body.copy(fontSize = 15.sp).numbers, if (chosen) c.page else c.ink2
            )
            if (pinned != null) Glyph(if (pinned) RadioIcons.check else RadioIcons.plus, 20.dp) else if (chosen) Glyph(RadioIcons.check, 20.dp)
        }
    }
}

/** One control for the finger, not a row of small targets. It steps through the letters that some name begins with. */
@Composable
private fun LetterIndex(letters: List<String>, list: LazyListState, before: Int, modifier: Modifier) {
    val c = RadioTheme.colors
    val all = remember(letters) { letters.distinct() }
    val firsts = remember(letters) { all.map(letters::indexOf) }
    // A place among these letters. Others can come while the finger is still down.
    var finger by remember(all) { mutableStateOf<Int?>(null) }
    val seen by remember(letters, before) {
        derivedStateOf {
            val row = list.firstVisibleItemIndex - before
            if (row < 0) null else all.indexOf(letters[row.coerceAtMost(letters.lastIndex)])
        }
    }
    val target by rememberUpdatedState(before)
    LaunchedEffect(all, finger) { finger?.let { list.scrollToItem(target + firsts[it]) } }
    BoxWithConstraints(
        modifier.padding(end = 8.dp, top = 4.dp, bottom = 16.dp).fillMaxHeight().width(44.dp).clip(RadioShapes.choice).background(c.panel)
            .testTag("letters").clearAndSetSemantics {}
            .pointerInput(all) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    fun at(y: Float) = ((y / size.height) * all.size).toInt().coerceIn(all.indices)
                    try {
                        finger = at(down.position.y)
                        down.consume()
                        while (true) {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            finger = at(change.position.y)
                            change.consume()
                            if (!change.pressed) break
                        }
                    } finally {
                        finger = null
                    }
                }
            }
    ) {
        val density = LocalDensity.current
        // A dot stands for the letters that have no room.
        val slot = with(density) { 17.sp.toDp() }
        val step = remember(all, maxHeight, slot) { generateSequence(1) { it + 1 }.first { slot * ((all.size + it - 1) / it * if (it > 1) 2 else 1) <= maxHeight - 28.dp || it > all.size } }
        Column(Modifier.fillMaxSize().padding(vertical = 12.dp), Arrangement.SpaceBetween, Alignment.CenterHorizontally) {
            for (i in all.indices step step) {
                RadioText(all[i], style = RadioType.small, color = c.ink2, maxLines = 1)
                if (step > 1 && i + step < all.size) RadioText("·", style = RadioType.small, color = c.ink2)
            }
        }
    }
    val shown = finger ?: seen
    if (shown != null) BoxWithConstraints(modifier.padding(end = 3.dp, top = 4.dp, bottom = 16.dp).fillMaxHeight().width(54.dp).clearAndSetSemantics {}) {
        val room = with(LocalDensity.current) { (maxHeight - 54.dp).toPx() }
        Box(
            Modifier.offset { IntOffset(0, (room * shown / (all.size - 1).coerceAtLeast(1)).roundToInt()) }.requiredSize(54.dp).background(c.ink, RadioShapes.round),
            Alignment.Center
        ) { RadioText(all[shown], style = RadioType.heading.copy(fontSize = with(LocalDensity.current) { 24.dp.toSp() }), color = c.page, maxLines = 1) }
    }
}
