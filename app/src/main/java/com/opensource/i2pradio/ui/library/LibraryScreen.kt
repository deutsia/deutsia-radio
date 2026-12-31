package com.opensource.i2pradio.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.Network
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.data.SortOrder
import com.opensource.i2pradio.ui.parts.ChoiceChip
import com.opensource.i2pradio.ui.parts.ColumnHeads
import com.opensource.i2pradio.ui.parts.ConnectedGroup
import com.opensource.i2pradio.ui.parts.Glyph
import com.opensource.i2pradio.ui.parts.IconAction
import com.opensource.i2pradio.ui.parts.RadioIcons
import com.opensource.i2pradio.ui.parts.RowAction
import com.opensource.i2pradio.ui.parts.RowNow
import com.opensource.i2pradio.ui.parts.SearchField
import com.opensource.i2pradio.ui.parts.SecondaryButton
import com.opensource.i2pradio.ui.parts.StationRow
import com.opensource.i2pradio.ui.parts.columnsOf
import com.opensource.i2pradio.ui.shell.ShellFrame
import com.opensource.i2pradio.ui.shell.clock
import com.opensource.i2pradio.ui.state.PlaybackUiState
import com.opensource.i2pradio.ui.state.RouteUiState
import com.opensource.i2pradio.ui.state.Way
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
import kotlinx.coroutines.delay

/** What the library needs from the screen that it lies on. */
interface LibraryShell {
    fun play(station: RadioStation)
    fun openPlayer()
    fun like(station: RadioStation)
    fun edit(station: RadioStation)
    /** Plans a recording, of [station] unless it is null. */
    fun schedule(station: RadioStation?)
    /** The list of alarms. */
    fun openAlarms()
    fun addStation()
    /** In the directories. Without words only their place is shown. */
    fun find(words: String)
    fun importFile()
    fun importNetwork(network: Network)
}

/** The station on the radio, without what changes every second. */
@Immutable
data class OnRadio(val station: RadioStation?, val now: RowNow) {
    fun isIt(other: RadioStation) = station != null &&
        if (station.id > 0) station.id == other.id else station.streamUrl == other.streamUrl
}

fun PlaybackUiState.onRadio() = OnRadio(
    station, if (phase.onAir) RowNow.PLAYING else if (phase.connecting) RowNow.CONNECTING else RowNow.OTHER
)

/** The way of a station in the library, and what the radio does with it. */
@Composable
internal fun wayOf(station: RadioStation, onRadio: OnRadio, route: RouteUiState): Way {
    val current = onRadio.isIt(station)
    return remember(station, current, route) { route.wayOf(station, current) }
}

internal fun OnRadio.nowOf(station: RadioStation) = if (isIt(station)) now else RowNow.OTHER

@Composable
fun LibraryScreen(
    model: LibraryModel, shell: LibraryShell, playback: State<PlaybackUiState>, route: RouteUiState, list: LazyListState, orderList: LazyListState,
    /** When the next alarm rings. */
    nextAlarm: Long? = null
) {
    val onRadio by remember(playback) { derivedStateOf { playback.value.onRadio() } }
    val page = model.page
    Box(Modifier.fillMaxSize().background(RadioTheme.colors.page)) {
        when {
            page == null -> Opening()
            model.genresOpen -> GenresPage(model, page)
            model.order != null -> OrderList(model, onRadio, route, orderList)
            page.stations.isEmpty() -> Empty(shell) { model.sheet = LibrarySheet.Add }
            else -> StationList(model, page, shell, onRadio, route, list, nextAlarm)
        }
        val ground = RadioTheme.colors.page
        Column(
            Modifier.align(Alignment.BottomCenter)
                .then(if (model.selected != null) Modifier.background(Brush.verticalGradient(0f to ground.copy(alpha = 0f), 0.35f to ground)).padding(top = 28.dp) else Modifier)
                .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
            Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally
        ) {
            if (page != null) model.undo?.let { UndoBar(it.station.name, model::takeBack) }
            model.selected?.let { DeleteBar(it.size) { model.sheet = LibrarySheet.Delete } }
        }
    }
    if (page != null) LibrarySheets(model, page, shell, onRadio, route)
}

@Composable
private fun StationList(model: LibraryModel, page: LibraryPage, shell: LibraryShell, onRadio: OnRadio, route: RouteUiState, list: LazyListState, nextAlarm: Long?) {
    val frame = ShellFrame.current
    val selected = model.selected
    // Another choice begins at the top. A heart or a new station leaves the list where it is, although the rows change.
    var before by remember { mutableStateOf(page) }
    if (before !== page) {
        Snapshot.withoutReadObservation {
            if (before.view != page.view) list.requestScrollToItem(0)
            else list.requestScrollToItem(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)
        }
        before = page
    }
    // The heading above the rows comes and goes. Where it would be seen, it is.
    val headings = Pair(selected == null, model.searching)
    var had by remember { mutableStateOf(headings) }
    if (had != headings) {
        Snapshot.withoutReadObservation { if (list.firstVisibleItemIndex == 0) list.requestScrollToItem(0) }
        had = headings
    }
    Column(Modifier.fillMaxSize()) {
        if (selected != null) SelectingHeader(selected.size, model::selectNone, model::selectAll)
        else if (model.searching) SearchHeader(page.view.query, model::search, model::closeSearch)
        val like = radioString(R.string.player_like)
        val unlike = radioString(R.string.lib_unlike)
        val more = radioString(R.string.player_more)
        val select = radioString(R.string.lib_select)
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth().testTag("library"), list,
            PaddingValues(top = 4.dp, bottom = if (selected != null || model.undo != null) 92.dp else 20.dp)
        ) {
            if (selected == null) {
                // On a low screen the rail has the name of the place, and the search stands in the next line.
                if (!model.searching && !frame.low) item("title", "title") {
                    TitleHeader(nextAlarm, shell::openAlarms, others = if (frame.rail) 1 else 2) {
                        SearchAndAdd(model, add = !frame.rail)
                    }
                }
                item("choice", "choice") { ChoiceBar(model, page, search = frame.low && !model.searching, nextAlarm, shell::openAlarms) }
            }
            if (frame.columns && page.shown.isNotEmpty()) item("heads", "heads") {
                ColumnHeads(radioString(R.string.hint_genre), radioString(R.string.lib_country))
            }
            if (page.shown.isEmpty()) item("none", "none") { NoMatch(model, page, shell) }
            items(page.shown, { it.id }, { "station" }) { station ->
                val ticked = selected?.contains(station.id)
                StationRow(
                    station, wayOf(station, onRadio, route),
                    onClick = {
                        if (model.selected != null) model.select(station)
                        else if (onRadio.nowOf(station) != RowNow.OTHER) shell.openPlayer()
                        else shell.play(station)
                    },
                    Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null),
                    now = onRadio.nowOf(station), ticked = ticked, columns = if (frame.columns) columnsOf(station) else null,
                    onLongClick = { model.select(station) }, longClickLabel = select,
                    actions = if (ticked != null) emptyList() else listOf(
                        RowAction(if (station.isLiked) unlike else like, if (station.isLiked) RadioIcons.heart else null) { shell.like(station) },
                        RowAction(more, RadioIcons.more, strong = true) { model.sheet = LibrarySheet.Station(station.id) }
                    )
                )
            }
        }
    }
}

/** The title is not broken in any language: first the time of the next alarm goes, then the letters get smaller. */
@Composable
private fun TitleHeader(nextAlarm: Long?, onAlarms: (() -> Unit)?, others: Int, actions: @Composable () -> Unit) = BoxWithConstraints(
    Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 6.dp)
) {
    val title = radioString(R.string.tab_radios)
    val time = nextAlarm?.let { foreign(clock(LocalContext.current, it)) }
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val (size, short) = remember(title, time, maxWidth, others, density) {
        fun width(text: String, style: TextStyle) = with(density) {
            measurer.measure(AnnotatedString(text).withScripts(style, scriptRuns(text)), style, softWrap = false, maxLines = 1).size.width.toDp()
        }
        val room = maxWidth - 48.dp * others
        val large = RadioType.title.fontSize.value.toInt()
        if (time != null && width(title, titleOf(large)) + width(time, TIME) + 52.dp <= room) large to false
        else ((large downTo SMALL_TITLE).firstOrNull { width(title, titleOf(it)) + 48.dp <= room } ?: SMALL_TITLE) to true
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 54.dp), verticalAlignment = Alignment.CenterVertically) {
        RadioText(title, Modifier.weight(1f).semantics { heading() }, titleOf(size))
        if (onAlarms != null) AlarmAction(nextAlarm, onAlarms, short)
        actions()
    }
}

private fun titleOf(size: Int) = RadioType.title.run { copy(fontSize = size.sp, lineHeight = lineHeight * (size / fontSize.value)) }
private const val SMALL_TITLE = 18
private val TIME = RadioType.chip.strong.numbers

/** The way to the alarms. It shows the time of the next one if there is room for it. */
@Composable
private fun AlarmAction(
    next: Long?, onClick: () -> Unit,
    // Large words need the room.
    short: Boolean = LocalDensity.current.fontScale > 1.1f || LocalConfiguration.current.screenWidthDp < 360
) {
    val name = radioString(R.string.alarm_list)
    if (next == null) return IconAction(RadioIcons.alarm, name, onClick, Modifier.testTag("alarms"))
    val time = foreign(clock(LocalContext.current, next))
    Row(
        Modifier.testTag("alarms").clip(RadioShapes.round).background(RadioTheme.colors.panel).clickable(role = Role.Button, onClick = onClick)
            .clearAndSetSemantics {
                contentDescription = "$name, $time"
                role = Role.Button
                onClick { onClick(); true }
            }
            .heightIn(min = 48.dp).padding(horizontal = 12.dp),
        Arrangement.spacedBy(6.dp), Alignment.CenterVertically
    ) {
        Glyph(RadioIcons.alarm, 22.dp)
        if (!short) RadioText(time, style = TIME, maxLines = 1)
    }
}

@Composable
private fun SearchAndAdd(model: LibraryModel, add: Boolean) {
    IconAction(RadioIcons.search, radioString(R.string.lib_search), model::openSearch)
    // The rail has it otherwise.
    if (add) IconAction(RadioIcons.plus, radioString(R.string.lib_add), { model.sheet = LibrarySheet.Add })
}

@Composable
private fun SearchHeader(query: String, onSearch: (String) -> Unit, onClose: () -> Unit) {
    val focus = remember { FocusRequester() }
    // The words of the model come back a moment later, which must not undo what was typed meanwhile.
    var words by remember { mutableStateOf(query) }
    LaunchedEffect(Unit) { if (query.isEmpty()) focus.requestFocus() }
    SearchField(
        words, { words = it; onSearch(it) }, radioString(R.string.lib_search_hint),
        Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 4.dp), focus,
        closeLabel = radioString(R.string.lib_search_close), onClose = onClose
    )
}

@Composable
internal fun SelectingHeader(count: Int, onNone: () -> Unit, onAll: () -> Unit) = FlowRow(
    Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(start = 8.dp, end = 8.dp, top = 6.dp),
    Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically
) {
    // Large text needs a line for each.
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconAction(RadioIcons.close, radioString(R.string.button_cancel), onNone)
        RadioText(
            radioString(R.string.lib_selected, count.toString()),
            Modifier.padding(horizontal = 4.dp).semantics { heading(); liveRegion = LiveRegionMode.Polite }, RadioType.heading
        )
    }
    TextAction(radioString(R.string.lib_select_all), onAll)
}

/** Words that can be touched, beside a heading. */
@Composable
internal fun TextAction(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) = Box(
    modifier.clip(RadioShapes.round).clickable(role = Role.Button, onClick = onClick).heightIn(min = 48.dp).padding(horizontal = 14.dp),
    Alignment.Center
) { RadioText(text, style = RadioType.label) }

private val SortOrder.word
    get() = when (this) {
        SortOrder.DEFAULT -> R.string.sort_default
        SortOrder.NAME -> R.string.sort_name
        SortOrder.RECENTLY_PLAYED -> R.string.sort_recent
        SortOrder.GENRE -> R.string.sort_genre
        SortOrder.CUSTOM -> R.string.lib_your_order
        SortOrder.RANDOM -> R.string.lib_random
    }

@Composable
internal fun SortOrder.word(): String = radioString(word)

internal val Network.word
    get() = when (this) {
        Network.WEB -> R.string.lib_web
        Network.TOR -> R.string.way_tor
        Network.I2P -> R.string.way_i2p
    }

/** "Tor and I2P", "Jazz or Ambient", "Jazz and 2 more" */
@Composable
private fun List<String>.together(two: Int): String = when (size) {
    1 -> foreign(first())
    2 -> radioString(two, foreign(first()), foreign(last()))
    else -> radioString(R.string.lib_and_more, foreign(first()), (size - 1).toString())
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChoiceBar(model: LibraryModel, page: LibraryPage, search: Boolean, nextAlarm: Long?, onAlarms: () -> Unit) {
    val view = page.view
    val sort = view.sort.word()
    val said = radioString(R.string.lib_show_sort_said, sort)
    val open = { model.sheet = LibrarySheet.Show }
    Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 6.dp, bottom = 8.dp)) {
        FlowRow(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
            ConnectedGroup(
                listOf(radioString(R.string.lib_all, page.all.toString()), radioString(R.string.lib_liked, page.liked.toString())),
                if (view.liked) 1 else 0, { model.show(view.copy(liked = it == 1)) }
            )
            val sorting = @Composable { Row(
                Modifier.testTag("sort").clip(RadioShapes.round).clickable(role = Role.Button, onClick = open)
                    .clearAndSetSemantics {
                        contentDescription = said
                        role = Role.Button
                        onClick { open(); true }
                    }
                    .heightIn(min = 48.dp).padding(horizontal = 8.dp),
                Arrangement.spacedBy(8.dp), Alignment.CenterVertically
            ) {
                Glyph(RadioIcons.sort, 20.dp)
                RadioText(if (view.sort == SortOrder.DEFAULT) radioString(R.string.lib_sort_by) else sort, style = RadioType.label.copy(fontWeight = RadioType.chip.fontWeight))
                Glyph(RadioIcons.down, 13.dp)
            } }
            if (search) Row(verticalAlignment = Alignment.CenterVertically) {
                sorting()
                AlarmAction(nextAlarm, onAlarms)
                IconAction(RadioIcons.search, radioString(R.string.lib_search), model::openSearch)
            } else sorting()
        }
        if (view.filters) FlowRow(Modifier.padding(top = 4.dp), Arrangement.spacedBy(6.dp)) {
            if (view.networks.isNotEmpty()) {
                val names = view.networks.sorted().map { radioString(it.word) }
                FilterChip(names.together(R.string.lib_and)) { model.show(view.copy(networks = emptySet())) }
            }
            if (view.genres.isNotEmpty()) {
                FilterChip(genreNames(view.genres).together(R.string.lib_or)) { model.show(view.copy(genres = emptySet())) }
            }
        }
    }
}

@Composable
private fun FilterChip(text: String, onRemove: () -> Unit) {
    val said = radioString(R.string.lib_filter_said, text)
    ChoiceChip(text, true, onRemove, Modifier.clearAndSetSemantics {
        contentDescription = said
        role = Role.Button
        onClick { onRemove(); true }
    }, removable = true)
}

@Composable
private fun NoMatch(model: LibraryModel, page: LibraryPage, shell: LibraryShell) {
    val view = page.view
    val words = view.query.isNotBlank()
    // Nothing was ever liked, or nothing of what the filters let through.
    val nothingLiked = !words && !view.filters
    Message(
        radioString(if (nothingLiked) R.string.lib_none_liked else R.string.lib_no_match),
        radioString(if (nothingLiked) R.string.lib_none_liked_detail else if (view.liked) R.string.lib_no_match_liked else R.string.lib_no_match_detail)
    ) {
        if (view.liked && !nothingLiked && page.all > 0) SecondaryButton(radioString(R.string.lib_all, page.all.toString()), { model.show(view.copy(liked = false)) })
        if (view.filters) SecondaryButton(radioString(R.string.lib_clear_filters), { model.show(view.withoutFilters()) })
        if (words) SecondaryButton(radioString(R.string.lib_search_directory), { shell.find(view.query.trim()) }, icon = RadioIcons.search)
    }
}

/** Where a list would be. */
@Composable
internal fun Message(title: String, detail: String, actions: @Composable () -> Unit = {}) = Column(
    Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 40.dp), Arrangement.spacedBy(10.dp)
) {
    RadioText(title, Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite }, RadioType.route)
    RadioText(detail, Modifier.padding(bottom = 8.dp), color = RadioTheme.colors.ink2)
    actions()
}

/** Above the dock, for as long as it can be taken back. */
@Composable
internal fun UndoBar(name: String, onUndo: () -> Unit) =
    MessageBar(radioString(R.string.lib_deleted, foreign(name)), radioString(R.string.lib_undo), onUndo)

@Composable
internal fun MessageBar(text: String, action: String, onAction: () -> Unit) {
    val c = RadioTheme.colors
    CompositionLocalProvider(LocalContentColor provides c.page) {
        Row(
            Modifier.widthIn(max = 560.dp).fillMaxWidth().clip(RadioShapes.strip).background(c.ink).semantics { liveRegion = LiveRegionMode.Polite }
                .heightIn(min = 56.dp).padding(start = 18.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RadioText(text, Modifier.weight(1f), RadioType.body.copy(fontSize = 15.sp), maxLines = 3)
            TextAction(action, onAction)
        }
    }
}

@Composable
private fun DeleteBar(count: Int, onDelete: () -> Unit) =
    RedButton(radioString(R.string.lib_delete_count, count.toString()), RadioIcons.trash, onDelete)

@Composable
internal fun RedButton(text: String, icon: ImageVector?, onClick: () -> Unit) {
    val c = RadioTheme.colors
    Row(
        Modifier.fillMaxWidth().clip(RadioShapes.round).background(c.bad).clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 56.dp).padding(horizontal = 24.dp, vertical = 12.dp),
        Arrangement.spacedBy(9.dp, Alignment.CenterHorizontally), Alignment.CenterVertically
    ) {
        if (icon != null) Glyph(icon, 21.dp, c.onBad)
        RadioText(text, style = RadioType.label.copy(fontSize = 16.sp), color = c.onBad)
    }
}

/** While an encrypted library is opened. It must never look like an empty one. */
@Composable
fun Opening() {
    // A library without a password is there at once, and would only flicker.
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(250)
        shown = true
    }
    val c = RadioTheme.colors
    Column(Modifier.fillMaxSize().background(c.page)) {
        TitleHeader(null, null, others = 2) {}
        if (!shown) return@Column
        RadioText(
            radioString(R.string.lib_opening), Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 16.dp).semantics { liveRegion = LiveRegionMode.Polite },
            color = c.ink2
        )
        repeat(6) { WaitingRow(it) }
    }
}

/** Where a station will be. */
@Composable
internal fun WaitingRow(i: Int) = Row(
    Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
    Arrangement.spacedBy(13.dp), Alignment.CenterVertically
) {
    val panel = RadioTheme.colors.panel
    Box(Modifier.size(52.dp).background(panel, RadioShapes.field))
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(150.dp + (i * 37 % 70).dp, 13.dp).background(panel, RadioShapes.round))
        Box(Modifier.size(90.dp + (i * 23 % 50).dp, 11.dp).background(panel, RadioShapes.round))
    }
}
