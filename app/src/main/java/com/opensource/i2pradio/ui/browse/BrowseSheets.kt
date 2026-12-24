package com.opensource.i2pradio.ui.browse

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.radiobrowser.WebOrder
import com.opensource.i2pradio.ui.library.KNOWN_GENRES
import com.opensource.i2pradio.ui.library.LibraryModel
import com.opensource.i2pradio.ui.library.OnRadio
import com.opensource.i2pradio.ui.library.StationSheet
import com.opensource.i2pradio.ui.library.genreName
import com.opensource.i2pradio.ui.parts.ChoiceChip
import com.opensource.i2pradio.ui.parts.ListChoice
import com.opensource.i2pradio.ui.parts.ListLine
import com.opensource.i2pradio.ui.parts.PrimaryButton
import com.opensource.i2pradio.ui.parts.RadioField
import com.opensource.i2pradio.ui.parts.RadioSheet
import com.opensource.i2pradio.ui.parts.SecondaryButton
import com.opensource.i2pradio.ui.parts.SectionTitle
import com.opensource.i2pradio.ui.player.RouteSign
import com.opensource.i2pradio.ui.player.RouteSignIcon
import com.opensource.i2pradio.ui.state.RouteUiState
import com.opensource.i2pradio.ui.state.Way
import com.opensource.i2pradio.ui.state.told
import com.opensource.i2pradio.ui.theme.RadioText
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.ui.theme.foreign
import com.opensource.i2pradio.ui.theme.radioString

@Composable
internal fun BrowseSheets(model: BrowseViewModel, library: LibraryModel, shell: BrowseShell, countries: List<Country>, onRadio: OnRadio, route: RouteUiState) {
    val close = { model.sheet = null }
    val choice = model.choice
    val choose = { new: BrowseChoice -> close(); model.show(new) }
    when (val sheet = model.sheet) {
        null -> Unit
        BrowseSheet.Networks -> RadioSheet(radioString(R.string.lib_network), close) {
            model.lists.on.offers.forEach { networks ->
                ListChoice(networks.word(), choice.networks == networks, { choose(choice.copy(networks = networks)) }, leading = { NetworkSign(networks, choice.networks == networks) })
            }
        }
        BrowseSheet.Order -> RadioSheet(radioString(R.string.lib_sort_by), close) {
            ORDERS.forEach { order -> ListChoice(order.word(), choice.order == order, { choose(choice.copy(order = order)) }) }
        }
        BrowseSheet.Genre -> RadioSheet(radioString(R.string.sort_genre), close) {
            GenreChips(model, open = true) { choose(choice.copy(genre = it)) }
        }
        BrowseSheet.Filters -> Filters(model, countries, close)
        is BrowseSheet.Station -> {
            val page = library.page
            val station = remember(page, sheet) { page?.stations?.firstOrNull { it.id == sheet.id } }
            if (page == null || station == null) LaunchedEffect(sheet) { close() }
            else {
                val told = remember(station, onRadio, route) { route.told(station, onRadio.isIt(station)) }
                StationSheet(library, page, station, shell, told, close, inLibrary = false)
                // Deleting closes the sheet of the library, which is not the one that is open.
                LaunchedEffect(library.undo) { if (library.undo?.station?.id == station.id) close() }
            }
        }
        is BrowseSheet.Ask -> RadioSheet(radioString(R.string.find_ask, foreign(sheet.station.name)), close) {
            RadioText(
                radioString(R.string.find_ask_detail, radioString(if (sheet.way == Way.PROXY) R.string.sheet_through_proxy else R.string.player_direct)),
                Modifier.padding(bottom = 16.dp)
            )
            PrimaryButton(radioString(R.string.find_ask_play), {
                close()
                shell.play(sheet.station)
                model.wasPlayed(sheet.station)
            }, Modifier.fillMaxWidth())
            SecondaryButton(radioString(R.string.button_cancel), close, Modifier.fillMaxWidth().padding(top = 10.dp))
        }
    }
}

private val ORDERS = listOf(WebOrder.POPULAR, WebOrder.VOTED, WebOrder.UPDATED)

@Composable
private fun NetworkSign(networks: Networks, chosen: Boolean) {
    val c = RadioTheme.colors
    val sign = when (networks) {
        Networks.ALL -> RouteSign.OWN
        Networks.WEB -> RouteSign.DIRECT
        Networks.HIDDEN, Networks.TOR -> RouteSign.TOR
        Networks.I2P -> RouteSign.I2P
    }
    RouteSignIcon(sign, 22.dp, if (chosen) c.page else c.ink, if (chosen) c.ink else c.page)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChipFlow(content: @Composable () -> Unit) =
    FlowRow(Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 14.dp).selectableGroup(), Arrangement.spacedBy(8.dp)) { content() }

/** Everything that the list depends on, in one place. */
@Composable
private fun Filters(model: BrowseViewModel, countries: List<Country>, close: () -> Unit) {
    val choice = model.choice
    val on = model.lists.on
    RadioSheet(radioString(R.string.find_filters), close) {
        if (on.offers.size > 1) {
            SectionTitle(radioString(R.string.lib_network))
            ChipFlow { on.offers.forEach { ChoiceChip(it.word(), it == choice.networks, { model.show(choice.copy(networks = it)) }) } }
        }
        if (on.web) ListLine(
            radioString(R.string.find_place), Modifier.padding(bottom = 6.dp),
            detail = choice.place?.let { code -> countries.firstOrNull { it.code == code }?.name ?: code } ?: radioString(R.string.find_everywhere),
            onClick = { close(); model.open(BrowsePage.PLACES) }
        )
        SectionTitle(radioString(R.string.sort_genre))
        GenreChips(model, open = false) { model.show(choice.copy(genre = it)) }
        if (on.web) {
            SectionTitle(radioString(R.string.find_language))
            LanguageChips(model)
        }
        if (on.web && choice.networks.web) {
            SectionTitle(radioString(R.string.lib_sort_by))
            ChipFlow { ORDERS.forEach { ChoiceChip(it.word(), it == choice.order, { model.show(choice.copy(order = it)) }) } }
        }
        if (choice.filtered || choice.networks != on.widest) SecondaryButton(
            radioString(R.string.lib_clear_filters), { model.show(BrowseChoice(query = choice.query)) }, Modifier.fillMaxWidth().padding(bottom = 10.dp)
        )
        PrimaryButton(radioString(R.string.lib_done), close, Modifier.fillMaxWidth())
    }
}

private const val SOME = 12

/** The genres that the app knows, and the most frequent tags of the web directory. */
@Composable
private fun ColumnScope.GenreChips(model: BrowseViewModel, open: Boolean, onChoose: (String?) -> Unit) {
    val resources = LocalContext.current.resources
    val chosen = model.choice.genre
    LaunchedEffect(Unit) { model.lists.loadTags() }
    val tags = model.lists.tags
    val genres = remember(tags, chosen, LocalConfiguration.current) {
        val known = KNOWN_GENRES.map { it to resources.genreName(it) }
        val more = tags.orEmpty().map { it.name to it.name }
        (listOfNotNull(chosen?.let { it to resources.genreName(it) }) + known + more).distinctBy { resources.genreName(it.first).lowercase() }
    }
    SomeChips(genres, chosen, radioString(R.string.find_any_genre), radioString(R.string.search_genres), open, onChoose)
}

@Composable
private fun ColumnScope.LanguageChips(model: BrowseViewModel) {
    LaunchedEffect(Unit) { model.lists.loadLanguages() }
    val known = model.lists.languages
    val locale = appLocale()
    val chosen = model.choice.language
    val languages = remember(known, chosen, locale) {
        (listOfNotNull(chosen) + known.orEmpty().map { it.name }).distinct().map { it to languageName(it, known, locale) }
    }
    SomeChips(languages, chosen, radioString(R.string.find_any_language), radioString(R.string.find_language), open = false) { model.show(model.choice.copy(language = it)) }
}

/** The first ones, and all of them with a field to find one. A pair is what is asked for and what is shown. */
@Composable
private fun ColumnScope.SomeChips(all: List<Pair<String, String>>, chosen: String?, any: String, find: String, open: Boolean, onChoose: (String?) -> Unit) {
    var words by rememberSaveable { mutableStateOf("") }
    if (all.size > SOME) RadioField(find, words, { words = it }, Modifier.padding(top = 8.dp))
    val part = words.trim()
    val shown = if (part.isEmpty()) all.take(if (open) 60 else SOME) else all.filter { it.second.contains(part, ignoreCase = true) || it.first.contains(part, ignoreCase = true) }.take(40)
    ChipFlow {
        if (part.isEmpty()) ChoiceChip(any, chosen == null, { onChoose(null) })
        shown.forEach { (key, name) -> ChoiceChip(foreign(name), key == chosen, { onChoose(if (key == chosen) null else key) }) }
    }
}
