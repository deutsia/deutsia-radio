package com.opensource.i2pradio.ui.browse

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.data.radiobrowser.LanguageInfo
import com.opensource.i2pradio.data.radiobrowser.WebOrder
import com.opensource.i2pradio.data.radiobrowser.withLibraryState
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.library.LibraryModel
import com.opensource.i2pradio.ui.library.LibraryShell
import com.opensource.i2pradio.ui.library.MessageBar
import com.opensource.i2pradio.ui.library.OnRadio
import com.opensource.i2pradio.ui.library.TextAction
import com.opensource.i2pradio.ui.library.UndoBar
import com.opensource.i2pradio.ui.library.WaitingRow
import com.opensource.i2pradio.ui.library.counted
import com.opensource.i2pradio.ui.library.genreName
import com.opensource.i2pradio.ui.library.nowOf
import com.opensource.i2pradio.ui.library.onRadio
import com.opensource.i2pradio.ui.library.wayOf
import com.opensource.i2pradio.ui.library.word
import com.opensource.i2pradio.ui.parts.ActionChip
import com.opensource.i2pradio.ui.parts.ChoiceChip
import com.opensource.i2pradio.ui.parts.Glyph
import com.opensource.i2pradio.ui.parts.IconAction
import com.opensource.i2pradio.ui.parts.Knob
import com.opensource.i2pradio.ui.parts.PrimaryButton
import com.opensource.i2pradio.ui.parts.RadioIcons
import com.opensource.i2pradio.ui.parts.RowAction
import com.opensource.i2pradio.ui.parts.RowNow
import com.opensource.i2pradio.ui.parts.SearchField
import com.opensource.i2pradio.ui.parts.SecondaryButton
import com.opensource.i2pradio.ui.parts.StationRow
import com.opensource.i2pradio.ui.parts.columnsOf
import com.opensource.i2pradio.ui.parts.joined
import com.opensource.i2pradio.ui.parts.wallClock
import com.opensource.i2pradio.ui.settings.stored
import com.opensource.i2pradio.ui.shell.ShellFrame
import com.opensource.i2pradio.ui.shell.clock
import com.opensource.i2pradio.ui.state.AppRule
import com.opensource.i2pradio.ui.state.PlaybackUiState
import com.opensource.i2pradio.ui.state.RouteUiState
import com.opensource.i2pradio.ui.state.StripAction
import com.opensource.i2pradio.ui.state.title
import com.opensource.i2pradio.ui.theme.RadioShapes
import com.opensource.i2pradio.ui.theme.RadioText
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.ui.theme.RadioType
import com.opensource.i2pradio.ui.theme.foreign
import com.opensource.i2pradio.ui.theme.radioString
import java.util.Locale
import kotlinx.coroutines.flow.first

/** What Browse needs from the screen that it lies on. */
interface BrowseShell : LibraryShell {
    fun openLibrary()
    fun act(action: StripAction)
    /** Where the user chooses how the app connects. */
    fun openConnections()
    /** Where the directories are switched on and off. */
    fun openPrivacy()
    /** The switch for what was played. */
    fun openHistory()
}

/** The library, to find the stations of a directory in it. */
@Immutable
internal class Own(val stations: List<RadioStation>) {
    private val byAddress = stations.associateBy { it.streamUrl }
    private val byUuid = stations.filter { it.radioBrowserUuid != null }.associateBy { it.radioBrowserUuid }

    fun of(station: RadioStation): RadioStation? = byAddress[station.streamUrl] ?: byUuid[station.radioBrowserUuid]
}

/** Below this height the tuner is folded away at first. */
private val LOW = 840.dp
private const val FEW = 3

@Composable
fun BrowseScreen(model: BrowseViewModel, library: LibraryModel, shell: BrowseShell, playback: State<PlaybackUiState>, route: RouteUiState) {
    val onRadio by remember(playback) { derivedStateOf { playback.value.onRadio() } }
    val all = library.page?.stations
    // Null until the library is read. It may know that a station needs a proxy, so none is shown or played before.
    val own = remember(all) { all?.let(::Own) }
    val countries = countriesOf(model.lists.countries, model.choice.place)
    val row = Rows(model, shell, own, onRadio, route)
    val drawn = model.drawn
    if (drawn != null && own != null) LaunchedEffect(drawn) { row.choose(drawn, own) }
    Box(Modifier.fillMaxSize().background(RadioTheme.colors.page)) {
        when {
            model.page == BrowsePage.PLAYED -> PlayedPage(model, row, shell::openHistory)
            model.lists.on.none -> Off(shell)
            model.page == BrowsePage.PLACES && model.lists.on.web -> PlacesPage(
                countries, model.choice.place, model.pinned, model.placeList,
                onChoose = {
                    model.goBack()
                    model.show(model.choice.copy(place = it))
                }, model::pin, { model.goBack() }
            )
            else -> Lists(model, shell, own, route, row, countries)
        }
        Column(Modifier.align(Alignment.BottomCenter).padding(12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
            library.undo?.let { UndoBar(it.station.name, library::takeBack) }
            model.message?.let { MessageBar(radioString(it), radioString(R.string.button_ok)) { model.message = null } }
        }
    }
    BrowseSheets(model, library, shell, countries, onRadio, route)
}

/** How a station of a directory is shown, played and saved, the same in every list here. */
internal class Rows(val model: BrowseViewModel, val shell: BrowseShell, private val own: Own?, private val onRadio: OnRadio, private val route: RouteUiState) {
    fun play(station: RadioStation) {
        model.message = null
        shell.play(station)
        model.wasPlayed(station)
    }

    /** The end of "Surprise me", with what plays and how the app connects at this moment. */
    fun choose(drawn: Drawn, own: Own) {
        model.endSurprise()
        fun known(found: Found) = found.station.withLibraryState(own.of(found.station))
        val now = onRadio.station?.takeIf { onRadio.now != RowNow.OTHER }?.let { route.wayOf(it, current = true) }
        when (val found = drawn.pick(onRadio.station?.streamUrl, now) { route.wayOf(known(it)) }) {
            is Surprise.Plays -> play(known(found.found))
            is Surprise.Asks -> known(found.found).let { model.sheet = BrowseSheet.Ask(it, route.wayOf(it)) }
            Surprise.Nothing -> model.message = R.string.find_none_choice
            is Surprise.Failed -> model.message = when (found.trouble) {
                Trouble.NO_ANSWER -> R.string.find_failed
                Trouble.OFFLINE -> R.string.find_no_internet
                Trouble.BLOCKED -> R.string.route_nothing_sent
            }
        }
    }

    @Composable
    fun Row(catalog: RadioStation, about: Pair<String, String>, inLibrary: Boolean = false) {
        if (own == null) return WaitingRow(catalog.name.length)
        val saved = own.of(catalog)
        val station = remember(catalog, saved) { catalog.withLibraryState(saved) }
        val save = radioString(R.string.find_save)
        val options = radioString(R.string.find_saved)
        StationRow(
            station, wayOf(station, onRadio, route),
            onClick = { if (onRadio.nowOf(station) != RowNow.OTHER) shell.openPlayer() else play(station) },
            now = onRadio.nowOf(station), about = joined(about.first, about.second),
            columns = about.takeIf { ShellFrame.current.columns },
            actions = listOf(
                if (saved == null) RowAction(save, RadioIcons.plus, strong = true) { shell.like(catalog) }
                else RowAction(options, if (inLibrary) RadioIcons.more else RadioIcons.check, filled = !inLibrary) { model.sheet = BrowseSheet.Station(saved.id) }
            )
        )
    }
}

private fun quality(station: RadioStation) = listOf(
    station.codec.uppercase().takeUnless { it == "UNKNOWN" }.orEmpty(), if (station.bitrate > 0) station.bitrate.toString() else ""
).filter { it.isNotBlank() }.joinToString(" ")

@Composable
private fun aboutWeb(found: Found, inOnePlace: Boolean): Pair<String, String> {
    val locale = appLocale()
    val where = if (inOnePlace) found.city else remember(found, locale) { countryName(found.station.countryCode, locale, found.station.country) }
    return quality(found.station) to where
}

@Composable
private fun aboutHidden(found: Found): Pair<String, String> {
    val genre = LocalContext.current.resources.genreName(found.station.genre).takeUnless { found.station.genre == "Other" }
    val state = found.online?.let { radioString(if (it) R.string.find_online else R.string.find_offline) }
    return state.orEmpty() to genre.orEmpty()
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun Lists(model: BrowseViewModel, shell: BrowseShell, own: Own?, route: RouteUiState, row: Rows, countries: List<Country>) {
    val c = RadioTheme.colors
    val lists = model.lists
    val choice = lists.choice
    val list = model.list
    val web = lists.web
    val asksWeb = lists.on.web && choice.networks.web
    val asksHidden = lists.on.hidden && choice.networks.hidden
    val mine = remember(own, choice) { own?.stations.orEmpty().findIn(choice) }
    // A search shows a saved station once, where it is most at home.
    fun List<Found>.others() = if (choice.searching) filter { own?.of(it.station) == null } else this
    val hidden = remember(lists.hidden.stations, choice, own) { lists.hidden.stations.fitting(choice).others() }
    val found = remember(web.stations, choice.searching, own) { web.stations.others() }

    val low = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() } < LOW
    val tuner = lists.on.web && !choice.searching && (!low || model.tunerOpen)
    val chips = if (tuner) 2 else 1
    val stuck by remember(chips) {
        derivedStateOf { list.firstVisibleItemIndex > chips || (list.firstVisibleItemIndex == chips && list.firstVisibleItemScrollOffset > 0) }
    }
    val end by remember {
        derivedStateOf { list.layoutInfo.run { totalItemsCount > 0 && (visibleItemsInfo.lastOrNull()?.index ?: 0) >= totalItemsCount - 12 } }
    }
    LaunchedEffect(end, web.loading, web.stations.size) { if (end) lists.more() }

    // One message for everything, if there is nothing else to say.
    val asked = listOfNotNull(lists.hidden.takeIf { asksHidden }, web.takeIf { asksWeb })
    val loading = own == null || asked.any { it.loading }
    val nothing = mine.isEmpty() && (!asksHidden || hidden.isEmpty()) && (!asksWeb || found.isEmpty())
    val allFailed = asked.isNotEmpty() && asked.all { it.trouble != null && (it.stations.isEmpty() || it.keptAt != null) } ||
        nothing && !loading && asked.any { it.trouble != null }
    val trouble = if (allFailed) web.trouble.takeIf { asksWeb } ?: lists.hidden.trouble else null
    val hiddenShown = asksHidden && (hidden.isNotEmpty() || (lists.hidden.waits && choice.place == null) || (lists.hidden.trouble != null && !allFailed))
    // One list alone needs no heading.
    val sections = hiddenShown && asksWeb || choice.searching

    val pull = rememberPullToRefreshState()
    PullToRefreshBox(
        lists.refreshing, lists::refresh, Modifier.fillMaxSize(), pull,
        indicator = {
            PullToRefreshDefaults.Indicator(pull, lists.refreshing, Modifier.align(Alignment.TopCenter), containerColor = c.ink, color = c.page)
        }
    ) {
        LazyColumn(
            Modifier.fillMaxSize().testTag("browse"), list,
            PaddingValues(bottom = if (model.message != null) 92.dp else 20.dp)
        ) {
            item("search", "search") { Search(model) }
            if (tuner) item("tuner", "tuner") {
                val everywhere = radioString(R.string.find_everywhere)
                Tuner(
                    remember(countries, everywhere) { listOf(Stop(null, everywhere)) + countries.map { Stop(it.code, it.name) } },
                    choice.place, { model.show(choice.copy(place = it)) }, { model.open(BrowsePage.PLACES) },
                    Modifier.padding(start = 12.dp, end = 12.dp, top = 10.dp)
                )
            }
            stickyHeader("chips", "chips") {
                Box(Modifier.fillMaxWidth().background(c.page)) { Chips(model, countries, stuck = stuck, tuner = tuner && !stuck, low = low) }
            }

            if (trouble != null) {
                item("trouble", "message") { Troubled(trouble, route, shell) { lists.retryHidden(); lists.retryWeb() } }
            } else if (nothing && !loading) {
                item("none", "message") { Nothing(model, shell, both = asksHidden && asksWeb) }
            }

            if (mine.isNotEmpty()) {
                val shown = if (model.ownOpen) mine else mine.take(FEW)
                item("own title", "title") {
                    Heading(radioString(R.string.find_in_library)) {
                        if (shown.size < mine.size) SeeAll { model.ownOpen = true }
                    }
                }
                items(shown, { "own ${it.id}" }, { "station" }) { row.Row(it, columnsOf(it), inLibrary = true) }
            }

            if (hiddenShown) hiddenSection(model, lists.hidden, hidden, choice, sections, allFailed, row)
            if (asksWeb) webSection(model, web, found, choice, sections, allFailed, nothing, row)
        }
    }
}

private fun LazyListScope.hiddenSection(
    model: BrowseViewModel, shelf: Shelf, stations: List<Found>, choice: BrowseChoice, sections: Boolean, allFailed: Boolean, row: Rows
) {
    val few = choice.networks == Networks.ALL
    val shown = if (few) stations.take(FEW) else stations
    item("hidden title", "title") {
        if (sections) Heading(radioString(R.string.find_hidden_directory), state(shelf)) {
            if (shown.size < stations.size) SeeAll(model::seeHidden)
            else if (choice.searching && shelf.ended) RadioText(
                radioString(R.string.find_found, stations.size.toString()), Modifier.padding(end = 8.dp), RadioType.chip, RadioTheme.colors.ink2
            )
        } else ListHead(
            when {
                shelf.waits -> radioString(R.string.find_searching)
                shelf.trouble != null && shelf.keptAt == null -> ""
                else -> counted(R.plurals.lib_stations, stations.size)
            }, kept(shelf)
        ) { if (stations.isNotEmpty()) SurpriseChip(model) }
    }
    if (shelf.waits) items(if (few) 2 else 6, { "hidden waits $it" }, { "waiting" }) { WaitingRow(it) }
    if (shelf.trouble != null && !allFailed) item("hidden trouble", "trouble") { SmallTrouble(shelf.trouble, model.lists::retryHidden) }
    items(shown, { "hidden ${it.key}" }, { "station" }) { row.Row(it.station, aboutHidden(it)) }
}

private fun LazyListScope.webSection(
    model: BrowseViewModel, shelf: Shelf, stations: List<Found>, choice: BrowseChoice, sections: Boolean, allFailed: Boolean, nothing: Boolean, row: Rows
) {
    if (shelf.stations.isEmpty() && !shelf.loading && allFailed) return
    // The message above says it already.
    if (nothing && !shelf.loading && shelf.trouble == null) return
    if (sections && (stations.isNotEmpty() || shelf.waits || shelf.trouble != null)) item("web title", "title") {
        Heading(radioString(R.string.find_web_directory), state(shelf)) {
            if (choice.searching && !shelf.waits) Sort(model)
        }
    }
    if (!sections || !(shelf.waits || choice.searching)) item("web head", "head") {
        ListHead(if (shelf.waits) radioString(R.string.find_searching) else null, if (sections) null else kept(shelf), { Sort(model) }) {
            if (!shelf.waits && shelf.keptAt == null) SurpriseChip(model)
        }
    }
    if (shelf.waits) items(6, { "web waits $it" }, { "waiting" }) { WaitingRow(it) }
    items(stations, { "web ${it.key}" }, { "station" }) { row.Row(it.station, aboutWeb(it, choice.place != null)) }
    if (shelf.loading && stations.isNotEmpty()) item("web more", "waiting") { WaitingRow(0) }
    if (shelf.trouble != null && !allFailed) item("web trouble", "trouble") { SmallTrouble(shelf.trouble, model.lists::retryWeb) }
    if (shelf.ended && stations.isNotEmpty()) item("web end", "end") {
        RadioText(
            counted(R.plurals.find_end, stations.size), Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 18.dp).semantics { liveRegion = LiveRegionMode.Polite },
            RadioType.meta, RadioTheme.colors.ink2, TextAlign.Center
        )
    }
}

@Composable
private fun state(shelf: Shelf) = if (shelf.waits) radioString(R.string.find_searching) else kept(shelf)

/** "Cached 2 hours ago", or that they are from the copy of a directory that is down. */
@Composable
private fun kept(shelf: Shelf): String? = (shelf.copyAt ?: shelf.keptAt)?.let {
    radioString(if (shelf.copyAt != null) R.string.find_copy else R.string.find_kept, ago(it, wallClock(60_000), appLocale()))
}

@Composable
private fun Search(model: BrowseViewModel) {
    val focus = remember { FocusRequester() }
    val manager = LocalFocusManager.current
    // The field is ahead of the choice, which trims nothing but can be changed from elsewhere.
    var words by rememberSaveable { mutableStateOf(model.choice.query) }
    LaunchedEffect(model.choice.query) { words = model.choice.query }
    var answered by rememberSaveable { mutableIntStateOf(model.searchAsked) }
    LaunchedEffect(model.searchAsked) {
        if (model.searchAsked != answered) focus.requestFocus()
        answered = model.searchAsked
    }
    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 8.dp, top = 4.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
        SearchField(
            words, { words = it; model.search(it) }, radioString(R.string.find_hint), Modifier.weight(1f), focus,
            closeLabel = if (words.isEmpty()) null else radioString(R.string.lib_search_close),
            onClose = { words = ""; model.search(""); manager.clearFocus() }
        )
        IconAction(RadioIcons.history, radioString(R.string.find_played), { model.open(BrowsePage.PLAYED) }, size = 25.dp)
    }
}

@Composable
internal fun Networks.word(): String = radioString(
    when (this) {
        Networks.ALL -> R.string.find_all_networks
        Networks.WEB -> R.string.lib_web
        Networks.HIDDEN -> R.string.find_tor_i2p
        Networks.TOR -> R.string.way_tor
        Networks.I2P -> R.string.way_i2p
    }
)

@Composable
internal fun WebOrder.word(): String = radioString(
    when (this) {
        WebOrder.VOTED -> R.string.find_voted
        WebOrder.UPDATED -> R.string.find_updated
        else -> R.string.find_popular
    }
)

/** What most people look for. All others are one touch further. */
private val USUAL = listOf("Ambient", "Classical", "Country", "EDM", "Electronic", "Hip Hop", "Jazz", "Latin", "News", "Pop", "R&B", "Rock", "Sports", "Talk")

/** The one row of filters. With the tuner above it has the genres, without it what is chosen. */
@Composable
private fun Chips(model: BrowseViewModel, countries: List<Country>, stuck: Boolean, tuner: Boolean, low: Boolean) {
    val lists = model.lists
    val choice = lists.choice
    val resources = LocalContext.current.resources
    val networks = @Composable {
        if (lists.on.offers.size > 1) ChoiceChip(
            choice.networks.word(), choice.networks != lists.on.widest, { model.sheet = BrowseSheet.Networks }, Modifier.testTag("networks"), opens = true
        )
    }
    val usual = remember(resources, LocalConfiguration.current) { USUAL.sortedBy { resources.genreName(it) } }
    // Each has its own place, so that the other look begins where it was left.
    val state = rememberLazyListState()
    val short = rememberLazyListState()
    // The search stands first in it, and must be seen whenever the header folds.
    val folded = rememberLazyListState()
    if (!stuck) LaunchedEffect(Unit) { folded.requestScrollToItem(0) }
    if (tuner) LaunchedEffect(choice.genre) {
        // A genre that was chosen elsewhere is not hidden behind the edge.
        val at = 2 + usual.indexOf(choice.genre)
        val seen = snapshotFlow { state.layoutInfo }.first { it.visibleItemsInfo.isNotEmpty() }
        val whole = seen.visibleItemsInfo.any { it.index == at && it.offset >= 0 && it.offset + it.size <= seen.viewportEndOffset }
        if (at >= 2 && !whole) state.animateScrollToItem(at - 1)
    }
    LazyRow(Modifier.fillMaxWidth().testTag("chips"), if (tuner) state else if (stuck) folded else short, PaddingValues(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 2.dp), horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
        if (tuner) {
            item("networks") { networks() }
            item("all genres") { ChoiceChip(radioString(R.string.find_all_genres), choice.genre == null, { model.show(choice.copy(genre = null)) }) }
            if (choice.genre != null && choice.genre !in USUAL) item("genre") {
                ChoiceChip(foreign(resources.genreName(choice.genre)), true, { model.show(choice.copy(genre = null)) }, removable = true)
            }
            items(usual, { it }) { genre ->
                ChoiceChip(resources.genreName(genre), choice.genre == genre, { model.show(choice.copy(genre = genre)) })
            }
        } else {
            if (stuck) item("find") {
                val label = radioString(R.string.find_hint)
                Box(
                    Modifier.padding(vertical = 4.dp).size(50.dp, 40.dp).clip(RadioShapes.round).background(RadioTheme.colors.panel)
                        .clickable(role = Role.Button, onClick = model::askForWords).semantics { contentDescription = label },
                    Alignment.Center
                ) { Glyph(RadioIcons.search, 20.dp) }
            }
            if (choice.searching && !stuck) item("networks") { networks() }
            if (lists.on.web) item("place") {
                val name = if (choice.place == null) radioString(if (choice.searching) R.string.find_any_place else R.string.find_everywhere)
                else countries.firstOrNull { it.code == choice.place }?.name ?: countryName(choice.place, appLocale())
                ChoiceChip(
                    name, choice.place != null,
                    { if (low && !stuck && !choice.searching) model.tunerOpen = true else model.open(BrowsePage.PLACES) },
                    Modifier.testTag("place"), opens = true, leading = { Knob(19.dp) }
                )
            }
            item("genre") {
                ChoiceChip(
                    choice.genre?.let { foreign(resources.genreName(it)) } ?: radioString(if (choice.searching) R.string.find_any_genre else R.string.find_all_genres),
                    choice.genre != null, { model.sheet = BrowseSheet.Genre }, Modifier.testTag("genre"), opens = true
                )
            }
            if (!choice.searching || stuck) item("networks") { networks() }
            if (stuck && lists.on.web && choice.networks.web) item("order") {
                ChoiceChip(choice.order.word(), choice.order != WebOrder.POPULAR, { model.sheet = BrowseSheet.Order }, opens = true)
            }
        }
        if (choice.language != null) item("language") {
            ChoiceChip(languageName(choice.language, lists.languages, appLocale()), true, { model.show(choice.copy(language = null)) }, removable = true)
        }
        item("more") { ChoiceChip(radioString(R.string.find_more_filters), false, { model.sheet = BrowseSheet.Filters }, opens = true) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Heading(title: String, detail: String? = null, action: @Composable () -> Unit = {}) = FlowRow(
    Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 2.dp),
    Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically
) {
    Column {
        RadioText(title, Modifier.semantics { heading() }, RadioType.section.copy(fontSize = 17.sp))
        if (detail != null) RadioText(detail, style = RadioType.meta, color = RadioTheme.colors.ink2)
    }
    action()
}

@Composable
private fun SeeAll(onClick: () -> Unit) = Row(
    Modifier.clip(RadioShapes.round).clickable(role = Role.Button, onClick = onClick).heightIn(min = 48.dp).padding(horizontal = 8.dp),
    Arrangement.spacedBy(5.dp), Alignment.CenterVertically
) {
    RadioText(radioString(R.string.find_see_all), style = RadioType.chip.copy(fontWeight = RadioType.label.fontWeight))
    Glyph(RadioIcons.right, 15.dp)
}

/** Above the rows: [title], or how they are sorted, and at the end a surprise. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ListHead(title: String?, detail: String?, start: @Composable () -> Unit = {}, action: @Composable () -> Unit) = FlowRow(
    Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 4.dp), Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically
) {
    Box(Modifier.heightIn(min = 48.dp), Alignment.CenterStart) {
        if (detail != null) RadioText(detail, Modifier.semantics { heading() }, RadioType.section)
        else if (title != null) RadioText(title, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, RadioType.label.copy(fontSize = 16.sp))
        else start()
    }
    action()
}

@Composable
private fun Sort(model: BrowseViewModel) {
    val order = model.choice.order.word()
    val said = radioString(R.string.lib_sort_by) + radioString(R.string.list_separator) + order
    Row(
        Modifier.testTag("order").clip(RadioShapes.round).clickable(role = Role.Button) { model.sheet = BrowseSheet.Order }
            .semantics { contentDescription = said }.heightIn(min = 48.dp).padding(end = 8.dp),
        Arrangement.spacedBy(7.dp), Alignment.CenterVertically
    ) {
        Glyph(RadioIcons.sort, 20.dp)
        RadioText(order, style = RadioType.label.copy(fontSize = 16.sp))
        Glyph(RadioIcons.down, 13.dp)
    }
}

@Composable
private fun SurpriseChip(model: BrowseViewModel) = ActionChip(
    radioString(if (model.surprising) R.string.find_searching else R.string.find_surprise), model::surprise, Modifier.testTag("surprise")
) { Knob(22.dp) }

/** One directory does not answer, while the others do. */
@Composable
private fun SmallTrouble(trouble: Trouble, onRetry: () -> Unit) = Column(
    Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 6.dp, bottom = 6.dp), Arrangement.spacedBy(4.dp)
) {
    RadioText(
        radioString(
            when (trouble) {
                Trouble.NO_ANSWER -> R.string.find_failed
                Trouble.OFFLINE -> R.string.find_no_internet
                Trouble.BLOCKED -> R.string.route_nothing_sent
            }
        ), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = RadioTheme.colors.ink2
    )
    TextAction(radioString(R.string.sheet_try_again), onRetry, Modifier)
}

@Composable
private fun BigMessage(title: String, detail: String, buttons: @Composable () -> Unit) = Column(
    Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 34.dp, bottom = 10.dp), Arrangement.spacedBy(10.dp)
) {
    RadioText(title, Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite }, RadioType.title.copy(fontSize = 32.sp, lineHeight = 34.sp))
    RadioText(detail, Modifier.padding(bottom = 10.dp), color = RadioTheme.colors.ink2)
    buttons()
}

/** No directory gave anything. */
@Composable
private fun Troubled(trouble: Trouble, route: RouteUiState, shell: BrowseShell, onRetry: () -> Unit) = when (trouble) {
    Trouble.NO_ANSWER -> BigMessage(radioString(R.string.find_failed), radioString(R.string.find_failed_detail)) {
        PrimaryButton(radioString(R.string.sheet_try_again), onRetry, Modifier.fillMaxWidth())
    }
    Trouble.OFFLINE -> BigMessage(radioString(R.string.find_no_internet), radioString(R.string.find_no_internet_detail)) {
        PrimaryButton(radioString(R.string.find_open_library), shell::openLibrary, Modifier.fillMaxWidth())
        SecondaryButton(radioString(R.string.sheet_try_again), onRetry, Modifier.fillMaxWidth())
    }
    Trouble.BLOCKED -> {
        val proxy = route.rule == AppRule.PROXY || route.rule == AppRule.PROXY_TOR_AND_I2P
        BigMessage(
            radioString(if (proxy) R.string.find_no_proxy else R.string.find_no_tor),
            radioString(if (proxy) R.string.find_no_proxy_detail else R.string.find_no_tor_detail, radioString(route.rule.title))
        ) {
            // The same button as on the strip above, which has none while Tor is starting.
            route.strip(browsing = true).action?.let { action ->
                PrimaryButton(radioString(if (proxy) R.string.sheet_set_up_proxy else action.label), { shell.act(if (proxy) StripAction.SET_UP_PROXY else action) }, Modifier.fillMaxWidth())
            }
            SecondaryButton(radioString(R.string.find_how), shell::openConnections, Modifier.fillMaxWidth())
        }
    }
}

/** The directories answered, but nothing fits. */
@Composable
private fun Nothing(model: BrowseViewModel, shell: BrowseShell, both: Boolean) {
    val choice = model.choice
    BigMessage(
        if (choice.searching) radioString(R.string.find_none, foreign(choice.words)) else radioString(R.string.find_none_choice),
        radioString(if (!choice.searching) R.string.find_none_choice_detail else if (both) R.string.find_none_both else R.string.find_none_one)
    ) {
        if (choice.filtered || choice.networks != model.lists.on.widest) PrimaryButton(
            radioString(R.string.lib_clear_filters), { model.show(BrowseChoice(query = choice.query, order = choice.order)) }, Modifier.fillMaxWidth()
        )
        if (choice.searching) SecondaryButton(radioString(R.string.find_add_url), shell::addStation, Modifier.fillMaxWidth(), RadioIcons.link)
    }
}

@Composable
private fun Off(shell: BrowseShell) = Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
    RadioText(radioString(R.string.tab_browse), Modifier.padding(start = 20.dp, end = 20.dp, top = 14.dp).semantics { heading() }, RadioType.title)
    Box(Modifier.padding(top = 20.dp)) {
        BigMessage(radioString(R.string.find_off), radioString(R.string.find_off_detail)) {
            PrimaryButton(radioString(R.string.lib_add_url), shell::addStation, Modifier.fillMaxWidth(), RadioIcons.link)
            SecondaryButton(radioString(R.string.find_open_privacy), shell::openPrivacy, Modifier.fillMaxWidth())
        }
    }
}

/** What was played from here. No directory is asked for it. */
@Composable
private fun PlayedPage(model: BrowseViewModel, row: Rows, onSettings: () -> Unit) {
    val played = model.played
    val kept = stored(PreferencesHelper::keepsHistory)
    val now = wallClock(60_000)
    val locale = appLocale()
    val context = LocalContext.current
    Column(Modifier.fillMaxSize()) {
        PageHeader(radioString(R.string.find_played), { model.goBack() })
        LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("played"), model.playedList, PaddingValues(bottom = 20.dp)) {
            if (!kept) item("off") {
                BigMessage(radioString(R.string.find_played_off), radioString(R.string.find_played_off_detail)) {
                    SecondaryButton(radioString(R.string.find_open_privacy), onSettings, Modifier.fillMaxWidth())
                }
            } else if (played?.isEmpty() == true) item("none") {
                BigMessage(radioString(R.string.find_played_none), radioString(R.string.find_played_none_detail)) {}
            }
            if (kept && !played.isNullOrEmpty()) {
                item("note") {
                    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                        RadioText(radioString(R.string.find_played_note), Modifier.weight(1f), RadioType.chip.copy(fontWeight = RadioType.body.fontWeight), RadioTheme.colors.ink2)
                        ActionChip(radioString(R.string.find_clear), model::clearPlayed)
                    }
                }
                items(played, { it.station.radioBrowserUuid ?: it.station.streamUrl }, { "station" }) {
                    row.Row(
                        it.station, when (val day = remember(it, now, locale) { dayOf(it.at, now, locale) }) {
                            Day.Today -> radioString(R.string.find_today, clock(context, it.at))
                            Day.Yesterday -> radioString(R.string.find_yesterday)
                            is Day.Before -> day.name
                        } to ""
                    )
                }
            }
        }
    }
}

/** "GERMAN" and "german" are one. [code] helps to say it in the language of the app. */
internal fun languageName(written: String, known: List<LanguageInfo>?, locale: Locale): String {
    val code = known?.firstOrNull { it.name == written }?.code.orEmpty()
    val name = if (code.isEmpty()) written else Locale(code).getDisplayLanguage(locale).takeUnless { it.isEmpty() || it == code } ?: written
    return name.replaceFirstChar { it.titlecase(locale) }
}
