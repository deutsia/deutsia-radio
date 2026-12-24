package com.opensource.i2pradio.ui.gallery

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.opensource.i2pradio.ui.parts.ActionChip
import com.opensource.i2pradio.ui.parts.ChoiceChip
import com.opensource.i2pradio.ui.parts.ConnectedGroup
import com.opensource.i2pradio.ui.parts.IconAction
import com.opensource.i2pradio.ui.parts.ListChoice
import com.opensource.i2pradio.ui.parts.ListLine
import com.opensource.i2pradio.ui.parts.Note
import com.opensource.i2pradio.ui.parts.PlateLook
import com.opensource.i2pradio.ui.parts.PlatePattern
import com.opensource.i2pradio.ui.parts.PrimaryButton
import com.opensource.i2pradio.ui.parts.RadioField
import com.opensource.i2pradio.ui.parts.RadioIcons
import com.opensource.i2pradio.ui.parts.RadioSheet
import com.opensource.i2pradio.ui.parts.RouteStripBar
import com.opensource.i2pradio.ui.parts.RowAction
import com.opensource.i2pradio.ui.parts.RowNow
import com.opensource.i2pradio.ui.parts.SecondaryButton
import com.opensource.i2pradio.ui.parts.SectionTitle
import com.opensource.i2pradio.net.LogoOwner
import com.opensource.i2pradio.ui.parts.StationArt
import com.opensource.i2pradio.ui.parts.StationRow
import com.opensource.i2pradio.ui.parts.SwitchLine
import com.opensource.i2pradio.ui.player.RouteSign
import com.opensource.i2pradio.ui.player.RouteSignIcon
import com.opensource.i2pradio.ui.state.RadioStates
import com.opensource.i2pradio.ui.state.RouteUiState
import com.opensource.i2pradio.ui.theme.RadioShapes
import com.opensource.i2pradio.ui.theme.RadioText
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.ui.theme.RadioType
import com.opensource.i2pradio.ui.theme.StationColor
import com.opensource.i2pradio.ui.theme.numbers

@Composable
fun Gallery(section: String, onSection: (String) -> Unit) = Column(
    Modifier.statusBarsPadding().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 24.dp)
) {
    when (section) {
        "strips" -> Strips()
        "parts" -> Parts()
        "choices" -> Choices()
        "recording" -> Strips(recordingSamples)
        "live" -> Live()
        "blocked" -> Library(torMissing)
        "filter" -> {
            Library(throughTor)
            Filter { onSection("library") }
        }
        else -> Library(throughTor)
    }
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(12.dp), Arrangement.spacedBy(8.dp)) {
        listOf("library", "blocked", "strips", "parts", "choices", "filter", "recording", "live").forEach {
            ChoiceChip(it, it == section, { onSection(it) })
        }
    }
}

@Composable
private fun Library(route: RouteUiState) {
    val arabic = LocalConfiguration.current.locales[0].language == "ar"
    val context = LocalContext.current
    val stations = remember(arabic) { sampleStations(context, arabic) }
    var shown by remember { mutableIntStateOf(0) }
    fun text(english: String, translated: String) = if (arabic) translated else english
    RouteStripBar(route.strip(), {}, {}, Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
    Row(Modifier.padding(start = 20.dp, end = 10.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        RadioText(text("Library", "المكتبة"), Modifier.weight(1f), RadioType.title)
        IconAction(RadioIcons.search, "Search", {})
        IconAction(RadioIcons.plus, "Add", {})
    }
    Row(Modifier.fillMaxWidth().padding(20.dp, 6.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        ConnectedGroup(listOf(text("All 38", "الكل 38"), text("Liked 4", "المفضلة 4")), shown, { shown = it })
        IconAction(RadioIcons.sort, "Sort", {})
    }
    stations.forEachIndexed { i, station ->
        val current = i == 1
        val playing = route.now?.way?.works == true
        StationRow(
            station, route.wayOf(station, current), {}, now = if (current && playing) RowNow.PLAYING else RowNow.OTHER,
            ticked = if (i == 10) true else null,
            actions = listOf(
                RowAction("Like", if (station.isLiked) RadioIcons.heart else null) {},
                RowAction("Menu", RadioIcons.more) {}
            )
        )
    }
}

@Composable
private fun Strips(samples: List<Triple<String, RouteUiState, Boolean>> = stripSamples) = Column(Modifier.padding(horizontal = 12.dp), Arrangement.spacedBy(6.dp)) {
    samples.forEach { (name, state, browsing) ->
        RadioText(name, Modifier.padding(top = 8.dp, start = 4.dp), RadioType.meta, RadioTheme.colors.ink2)
        RouteStripBar(state.strip(browsing), {}, {})
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Parts() = Page {
    SectionTitle("Route signs")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        RouteSign.entries.forEach { RouteSignIcon(it, 32.dp, RadioTheme.colors.ink, RadioTheme.colors.page) }
        RouteSign.entries.forEach { RouteSignIcon(it, 15.dp, RadioTheme.colors.ink, RadioTheme.colors.page) }
    }
    SectionTitle("Station colours: radio, plate, playing row")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        StationColor.entries.forEachIndexed { i, color ->
            val onAir = RadioTheme.colors.onAir(color)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(Modifier.size(72.dp).background(onAir.body, RadioShapes.choice).padding(8.dp)) {
                    val name = color.name.take(1) + color.name.drop(1).take(1).lowercase()
                    StationArt(null, LogoOwner(isHidden = false), PlateLook(name, color, PlatePattern.entries[i % 5]), 40.dp)
                }
                Box(Modifier.size(72.dp, 18.dp).background(onAir.row, RadioShapes.field), Alignment.Center) {
                    RadioText("Playing", style = RadioType.small, color = onAir.accent)
                }
            }
        }
    }
    SectionTitle("Plates and fitted logos")
    val context = LocalContext.current
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        sampleStations(context, false).forEach { StationArt(it, 56.dp) }
    }
    SectionTitle("Controls")
    var on by remember { mutableStateOf(true) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ChoiceChip("All", on, { on = true })
        ChoiceChip("Tor", !on, { on = false }, leading = { RouteSignIcon(RouteSign.TOR, 16.dp, LocalContentColor.current) })
        ChoiceChip("Ambient", true, {}, removable = true)
        ActionChip("All 34 genres", {})
    }
    SwitchLine("Ask before connecting directly", on, { on = it }, detail = "Once for each station")
    SwitchLine("Off", !on, { on = !it })
    PrimaryButton("Save", {}, Modifier.fillMaxWidth())
    SecondaryButton("Clear these settings", {}, Modifier.fillMaxWidth())
    RadioText("1:16:04 Привіт 91.9 مرحبا हैलो", style = RadioType.display.numbers)
}

@Composable
private fun Choices() = Page {
    var rule by remember { mutableIntStateOf(1) }
    val sign = @Composable { it: RouteSign -> RouteSignIcon(it, 28.dp, LocalContentColor.current) }
    Column {
        ListChoice("Each station uses its own route", rule == 0, { rule = 0 }, detail = "Web stations connect directly and see your IP address") { sign(RouteSign.OWN) }
        ListChoice(
            "Everything through Tor", rule == 1, { rule = 1 }, detail = "Searches and logos too. If Tor stops, everything stops.",
            warning = "Your 2 .i2p stations cannot play this way"
        ) { sign(RouteSign.TOR) }
        ListChoice("Tor, but I2P stations use I2P", rule == 2, { rule = 2 }, detail = "If Tor stops, only I2P stations play") { sign(RouteSign.TOR) }
        ListChoice("Everything through my proxy", rule == 3, { rule = 3 }, detail = "SOCKS5 192.168.1.20, port 1080, not tested") { sign(RouteSign.PROXY) }
    }
    var protocol by remember { mutableIntStateOf(2) }
    ConnectedGroup(listOf("HTTP", "HTTPS", "SOCKS4", "SOCKS5"), protocol, { protocol = it }, Modifier.fillMaxWidth(), fill = true)
    var host by remember { mutableStateOf("192.168.1.20") }
    RadioField("Host", host, { host = it })
    RadioField("Port", "108000", {}, error = "A port is a number from 1 to 65535")
    Note("Your phone may ask its own network for the station's address. SOCKS5 avoids this.", lead = "SOCKS4 can look names up outside the proxy.", warning = true)
    Note("Saving does not switch the proxy on.")
    ListLine("Data used", detail = "This session 84 MB, total 12.4 GB", onClick = {})
    ListLine("Tor, by InviZible Pro", detail = "Running. Stopping it stops all playback", trailing = { ActionChip("Stop", {}) })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Filter(onDismiss: () -> Unit) = RadioSheet("Show and sort", onDismiss) {
    var network by remember { mutableIntStateOf(0) }
    var genre by remember { mutableStateOf("Ambient") }
    SectionTitle("Network")
    FlowRow(Modifier.padding(bottom = 10.dp), Arrangement.spacedBy(8.dp)) {
        ChoiceChip("All", network == 0, { network = 0 })
        listOf("Web" to RouteSign.DIRECT, "Tor" to RouteSign.TOR, "I2P" to RouteSign.I2P).forEachIndexed { i, (name, sign) ->
            ChoiceChip(name, network == i + 1, { network = i + 1 }) { RouteSignIcon(sign, 16.dp, LocalContentColor.current) }
        }
    }
    SectionTitle("Genre")
    FlowRow(Modifier.padding(bottom = 10.dp), Arrangement.spacedBy(8.dp)) {
        listOf("Ambient", "Community", "Drone", "Electronic", "Folk", "Jazz", "News", "Soul", "Techno").forEach {
            ChoiceChip(it, it == genre, { genre = it })
        }
        ActionChip("All 34 genres", {})
    }
    ListLine("Manage genres", detail = "Rename or delete", onClick = {})
    PrimaryButton("Show 4 stations", onDismiss, Modifier.fillMaxWidth().padding(top = 12.dp))
}

/** The real state of the app. */
@Composable
private fun Live() = Page {
    val states = RadioStates.get(LocalContext.current)
    val playback by states.playback.collectAsStateWithLifecycle()
    val route by states.route.collectAsStateWithLifecycle()
    RouteStripBar(route.strip(), {}, {})
    playback.station?.let { StationRow(it, route.wayOf(it, current = true), {}, now = if (playback.phase.onAir) RowNow.PLAYING else RowNow.OTHER) }
    RadioText("Phase ${playback.phase}, way ${playback.way}, error ${playback.error}")
    RadioText("Song ${playback.artist} / ${playback.title} / ${playback.song}")
    RadioText("Codec ${playback.codec}, ${playback.bitrate} bit/s, since ${playback.playingSince}, sleep ${playback.sleepEndsAt}")
    RadioText("Recording ${playback.recording}, last ${playback.lastRecording}")
    RadioText("Rule ${route.rule}, Tor ${route.tor}, directories ${route.directory}")
}

@Composable
private fun Page(content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.padding(20.dp), Arrangement.spacedBy(12.dp), content = content)
