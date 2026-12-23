package com.opensource.i2pradio.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.Network
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.data.SortOrder
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.parts.ActionChip
import com.opensource.i2pradio.ui.parts.ChoiceChip
import com.opensource.i2pradio.ui.parts.Glyph
import com.opensource.i2pradio.ui.parts.ListLine
import com.opensource.i2pradio.ui.parts.PrimaryButton
import com.opensource.i2pradio.ui.parts.RadioField
import com.opensource.i2pradio.ui.parts.RadioIcons
import com.opensource.i2pradio.ui.parts.RadioSheet
import com.opensource.i2pradio.ui.parts.SecondaryButton
import com.opensource.i2pradio.ui.parts.SectionTitle
import com.opensource.i2pradio.ui.parts.StationArt
import com.opensource.i2pradio.ui.parts.aboutStation
import com.opensource.i2pradio.ui.player.RouteSign
import com.opensource.i2pradio.ui.player.RouteSignIcon
import com.opensource.i2pradio.ui.state.RouteTold
import com.opensource.i2pradio.ui.state.RouteUiState
import com.opensource.i2pradio.ui.state.told
import com.opensource.i2pradio.ui.theme.RadioShapes
import com.opensource.i2pradio.ui.theme.RadioText
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.ui.theme.RadioType
import com.opensource.i2pradio.ui.theme.foreign
import com.opensource.i2pradio.ui.theme.radioString
import java.util.Locale

/** A number and its noun, with the digits 0 to 9 like all others. */
@Composable
internal fun counted(id: Int, count: Int): String = String.format(Locale.ROOT, pluralStringResource(id, count), count.toString())

@Composable
internal fun LibrarySheets(model: LibraryModel, page: LibraryPage, shell: LibraryShell, onRadio: OnRadio, route: RouteUiState) {
    val close = { model.sheet = null }
    when (val sheet = model.sheet) {
        null -> Unit
        LibrarySheet.Add -> AddSheet(shell, close)
        LibrarySheet.Show -> ShowSheet(model, page, close)
        LibrarySheet.Delete -> DeleteSheet(model, close)
        is LibrarySheet.Station -> {
            val station = remember(page, sheet) { page.stations.firstOrNull { it.id == sheet.id } }
            if (station == null) LaunchedEffect(sheet) { close() }
            else StationSheet(model, page, station, shell, remember(station, onRadio, route) { route.told(station, onRadio.isIt(station)) }, close)
        }
    }
}

@Composable
private fun AddSheet(shell: LibraryShell, onClose: () -> Unit) {
    val context = LocalContext.current
    fun then(what: () -> Unit) = { onClose(); what() }
    RadioSheet(radioString(R.string.lib_add), onClose) {
        ListLine(radioString(R.string.lib_by_address), detail = radioString(R.string.lib_by_address_detail), icon = RadioIcons.link, onClick = then(shell::addStation))
        ListLine(radioString(R.string.lib_find_one), detail = radioString(R.string.lib_find_detail), icon = RadioIcons.search, onClick = then { shell.find("") })
        ListLine(radioString(R.string.lib_import_file), detail = "CSV, JSON, M3U, PLS", icon = RadioIcons.import, onClick = then(shell::importFile))
        // It is the user who has switched this directory off.
        if (!PreferencesHelper.isRadioRegistryApiDisabled(context)) for (network in listOf(Network.TOR, Network.I2P)) {
            AllOf(network, then { shell.importNetwork(network) })
        }
    }
}

@Composable
private fun AllOf(network: Network, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().clip(RadioShapes.field).clickable(role = Role.Button, onClick = onClick)
        .heightIn(min = 62.dp).padding(horizontal = 6.dp, vertical = 8.dp),
    Arrangement.spacedBy(16.dp), Alignment.CenterVertically
) {
    RouteSignIcon(if (network == Network.TOR) RouteSign.TOR else RouteSign.I2P, 24.dp, RadioTheme.colors.ink)
    Column(Modifier.weight(1f)) {
        RadioText(radioString(R.string.lib_add_all, radioString(network.word)), style = RadioType.rowName)
        RadioText(radioString(R.string.lib_add_all_detail), Modifier.padding(top = 1.dp), RadioType.meta, RadioTheme.colors.ink2)
    }
    Glyph(RadioIcons.right, 18.dp, RadioTheme.colors.ink2)
}

private const val USUAL_GENRES = 9

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ShowSheet(model: LibraryModel, page: LibraryPage, onClose: () -> Unit) {
    val view = page.view
    val chips = @Composable { content: @Composable () -> Unit ->
        FlowRow(Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 14.dp).selectableGroup(), Arrangement.spacedBy(8.dp)) { content() }
    }
    RadioSheet(radioString(R.string.lib_show_sort), onClose) {
        SectionTitle(radioString(R.string.lib_network))
        chips {
            ChoiceChip(radioString(R.string.lib_every), view.networks.isEmpty(), { model.show(view.copy(networks = emptySet())) })
            Network.entries.forEach { network ->
                val on = network in view.networks
                ChoiceChip(radioString(network.word), on, {
                    val now = if (on) view.networks - network else view.networks + network
                    // All three are the same as none.
                    model.show(view.copy(networks = if (now.size == Network.entries.size) emptySet() else now))
                }, leading = {
                    RouteSignIcon(
                        when (network) {
                            Network.WEB -> RouteSign.DIRECT
                            Network.TOR -> RouteSign.TOR
                            Network.I2P -> RouteSign.I2P
                        }, 15.dp, if (on) RadioTheme.colors.page else RadioTheme.colors.ink
                    )
                })
            }
        }
        val genres = genresOf(page.genres)
        if (genres.size > 1) {
            SectionTitle(radioString(R.string.sort_genre))
            Genres(genres, view.genres) { model.show(view.copy(genres = it)) }
        }
        if (genres.any { !it.isOther }) ListLine(
            radioString(R.string.manage_genres), detail = radioString(R.string.lib_manage_detail),
            onClick = { onClose(); model.genresOpen = true }
        )
        SectionTitle(radioString(R.string.lib_sort_by), Modifier.padding(top = 8.dp))
        chips {
            SortOrder.entries.forEach { sort -> ChoiceChip(sort.word(), sort == view.sort, { model.sort(sort) }) }
        }
        if (view.sort == SortOrder.CUSTOM) ListLine(
            radioString(R.string.lib_reorder), Modifier.alpha(if (view.whole) 1f else 0.6f),
            detail = radioString(if (view.whole) R.string.lib_reorder_detail else R.string.lib_reorder_whole), icon = RadioIcons.grip,
            onClick = if (view.whole) model::startOrder else null
        )
        RadioText(radioString(R.string.lib_follow), Modifier.padding(bottom = 12.dp), RadioType.meta, RadioTheme.colors.ink2)
        PrimaryButton(counted(R.plurals.lib_show_count, page.shown.size), onClose, Modifier.fillMaxWidth())
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Genres(genres: List<Genre>, chosen: Set<String>, onChoose: (Set<String>) -> Unit) {
    var all by rememberSaveable { mutableStateOf(false) }
    var words by rememberSaveable { mutableStateOf("") }
    // The most frequent ones, and what is chosen. Not anew with every touch, or the chips would jump about.
    val usual = remember(genres) {
        genres.sortedByDescending { it.stations }.take(USUAL_GENRES).toSet() + genres.filter { genre -> genre.written.any(chosen::contains) }
    }
    val few = genres.size <= USUAL_GENRES + 2
    if (all && genres.size > 20) RadioField(
        radioString(R.string.search_genres), words, { words = it }, Modifier.padding(top = 8.dp)
    )
    FlowRow(Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 6.dp), Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        genres.filter { if (few || all) it.name.contains(words.trim(), ignoreCase = true) else it in usual }.forEach { genre ->
            val on = genre.written.any(chosen::contains)
            ChoiceChip(foreign(genre.name), on, { onChoose(if (on) chosen - genre.written else chosen + genre.written) })
        }
        if (!few) ActionChip(
            if (all) radioString(R.string.lib_fewer_genres) else radioString(R.string.lib_all_genres, genres.size.toString()),
            { all = !all; words = "" }
        )
    }
}

@Composable
private fun DeleteSheet(model: LibraryModel, onClose: () -> Unit) {
    val count = model.selected?.size
    if (count == null) return LaunchedEffect(Unit) { onClose() }
    RadioSheet(counted(R.plurals.lib_delete_ask, count), onClose) {
        RadioText(radioString(R.string.lib_delete_detail), Modifier.padding(bottom = 16.dp))
        RedButton(radioString(R.string.lib_delete_count, count.toString()), RadioIcons.trash, model::deleteSelected)
        SecondaryButton(radioString(R.string.button_cancel), onClose, Modifier.fillMaxWidth().padding(top = 10.dp))
    }
}

@Composable
internal fun StationSheet(
    model: LibraryModel, page: LibraryPage, station: RadioStation, shell: LibraryShell, told: RouteTold, onClose: () -> Unit,
    /** Whether the list under it is the library, where a station can be moved and selected. */
    inLibrary: Boolean = true
) {
    val c = RadioTheme.colors
    fun then(what: () -> Unit) = { onClose(); what() }
    val about = aboutStation(station).ifEmpty { null }
    RadioSheet(foreign(station.name), onClose, leading = { StationArt(station, 62.dp) }, detail = about) {
        RouteBox(station, told)
        Column(Modifier.padding(top = 10.dp, bottom = 10.dp), Arrangement.spacedBy(8.dp)) {
            if (inLibrary && page.view.whole && page.view.sort == SortOrder.CUSTOM) {
                val at = page.shown.indexOfFirst { it.id == station.id }
                // The list lies under the sheet, so this is where the station is seen to move.
                RadioText(
                    radioString(R.string.lib_your_order) + radioString(R.string.list_separator) + placeOf(at, page.shown.size),
                    Modifier.padding(start = 2.dp).testTag("place").semantics { liveRegion = LiveRegionMode.Polite }, RadioType.meta, c.ink2
                )
                Tiles {
                    Tile(radioString(R.string.lib_move_up), RadioIcons.arrowUp, it, at > 0) { model.moveBy(station.id, -1) }
                    Tile(radioString(R.string.lib_move_down), RadioIcons.arrowDown, it, at < page.shown.lastIndex) { model.moveBy(station.id, 1) }
                }
            }
            Tiles {
                Tile(
                    radioString(if (station.isLiked) R.string.player_liked else R.string.player_like),
                    if (station.isLiked) RadioIcons.heart else RadioIcons.heartEmpty, it
                ) { shell.like(station) }
                Tile(radioString(R.string.button_edit), RadioIcons.pencil, it, onClick = then { shell.edit(station) })
                Tile(radioString(R.string.sch_tile), RadioIcons.calendar, it, onClick = then { shell.schedule(station) })
            }
        }
        // What a long press on the row does.
        if (inLibrary) Line(radioString(R.string.lib_select), RadioIcons.check, c.ink, "select", then { model.select(station) })
        val accessibility = LocalAccessibilityManager.current
        Line(radioString(R.string.button_delete), RadioIcons.trash, c.badText, "delete") {
            // Some people need longer, and tell the system so.
            val time = LibraryModel.UNDO_MS
            model.delete(station, accessibility?.calculateRecommendedTimeoutMillis(time, containsText = true, containsControls = true) ?: time)
        }
    }
}

@Composable
private fun Line(text: String, icon: ImageVector, color: Color, tag: String, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().clip(RadioShapes.field).clickable(role = Role.Button, onClick = onClick).testTag(tag)
        .heightIn(min = 56.dp).padding(horizontal = 8.dp),
    Arrangement.spacedBy(16.dp), Alignment.CenterVertically
) {
    Glyph(icon, 22.dp, color)
    RadioText(text, style = RadioType.rowName, color = color)
}

/** The way of the station, in the look that the strip above has for it. */
@Composable
private fun RouteBox(station: RadioStation, told: RouteTold) {
    val c = RadioTheme.colors
    val codec = listOf(station.codec.ifBlank { station.codecHint }.uppercase(), if (station.bitrate > 0) station.bitrate.toString() else "")
        .filter { it.isNotBlank() && it != "UNKNOWN" }.joinToString(" ")
    val safety = told.encrypted?.let { radioString(if (it) R.string.lib_encrypted else R.string.row_unencrypted) }
    val detail = listOfNotNull(safety, codec.ifEmpty { null }).joinToString(radioString(R.string.list_separator))
    Row(
        Modifier.fillMaxWidth().then(
            // An outline is the sign of an open way, on the strip too.
            if (told.way.hides && told.works) Modifier.background(c.panel, RadioShapes.strip)
            else Modifier.border(2.dp, if (told.works) c.ink else c.badText, RadioShapes.strip)
        ).padding(horizontal = 16.dp, vertical = 10.dp),
        Arrangement.spacedBy(13.dp), Alignment.CenterVertically
    ) {
        RouteSignIcon(told.sign, 26.dp, if (!told.works) c.badText else if (told.hidden) c.safeText else c.ink, c.page)
        Column(Modifier.weight(1f)) {
            RadioText(radioString(told.title.id), style = RadioType.label)
            if (detail.isNotEmpty()) RadioText(detail, style = RadioType.meta)
        }
    }
}

@Composable
private fun Tiles(content: @Composable (Modifier) -> Unit) = Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), Arrangement.spacedBy(8.dp)) {
    content(Modifier.weight(1f).fillMaxHeight())
}

@Composable
private fun Tile(text: String, icon: ImageVector, modifier: Modifier, enabled: Boolean = true, onClick: () -> Unit) = Column(
    modifier.alpha(if (enabled) 1f else 0.38f).clip(RadioShapes.choice).background(RadioTheme.colors.panel)
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick).heightIn(min = 82.dp).padding(horizontal = 8.dp, vertical = 12.dp),
    Arrangement.spacedBy(7.dp, Alignment.CenterVertically), Alignment.CenterHorizontally
) {
    Glyph(icon, 24.dp)
    RadioText(text, style = RadioType.label.copy(fontSize = RadioType.chip.fontSize), align = TextAlign.Center)
}
