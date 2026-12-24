package com.opensource.i2pradio.ui.connection

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.data.RadioRepository
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.i2p.I2PManager
import com.opensource.i2pradio.net.ProxySettings
import com.opensource.i2pradio.net.StreamRouter
import com.opensource.i2pradio.tor.TorManager
import com.opensource.i2pradio.tor.TorManager.TorState
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.library.counted
import com.opensource.i2pradio.ui.parts.ActionChip
import com.opensource.i2pradio.ui.parts.IconAction
import com.opensource.i2pradio.ui.parts.ListChoice
import com.opensource.i2pradio.ui.parts.ListLine
import com.opensource.i2pradio.ui.parts.PrimaryButton
import com.opensource.i2pradio.ui.parts.RadioIcons
import com.opensource.i2pradio.ui.parts.RadioSheet
import com.opensource.i2pradio.ui.parts.SecondaryButton
import com.opensource.i2pradio.ui.parts.text
import com.opensource.i2pradio.ui.player.RouteSign
import com.opensource.i2pradio.ui.player.RouteSignIcon
import com.opensource.i2pradio.ui.shell.clock
import com.opensource.i2pradio.ui.shell.torFacts
import com.opensource.i2pradio.ui.shell.ShellFrame
import com.opensource.i2pradio.ui.state.AppRule
import com.opensource.i2pradio.ui.state.RouteUiState
import com.opensource.i2pradio.ui.state.SheetAction
import com.opensource.i2pradio.ui.state.Way
import com.opensource.i2pradio.ui.state.title
import com.opensource.i2pradio.ui.state.torLine
import com.opensource.i2pradio.ui.theme.RadioShapes
import com.opensource.i2pradio.ui.theme.RadioText
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.ui.theme.RadioType
import com.opensource.i2pradio.ui.theme.foreign
import com.opensource.i2pradio.ui.theme.radioString
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The first card of the settings: the chosen rule, what it does to the [stations] of the library, and the way to change it. */
@Composable
fun ConnectionCard(route: RouteUiState, stations: List<RadioStation>?, onChange: () -> Unit) {
    val c = RadioTheme.colors
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(32.dp)).background(c.off).padding(18.dp)) {
        RadioText(radioString(R.string.conn_title), style = RadioType.meta, color = c.offOn2)
        RadioText(radioString(route.rule.title), Modifier.padding(top = 4.dp, bottom = 14.dp).semantics { heading() }, RadioType.route, c.offOn)
        remember(route, stations) { route.factsOf(stations.orEmpty()) }.forEach { Fact(it) }
        Box(
            Modifier.padding(top = 10.dp).fillMaxWidth().clip(RadioShapes.round).background(c.offOn).clickable(role = Role.Button, onClick = onChange)
                .heightIn(min = 50.dp).padding(horizontal = 24.dp, vertical = 12.dp),
            Alignment.Center
        ) { RadioText(radioString(R.string.button_change), style = RadioType.label, color = c.off, align = TextAlign.Center) }
    }
}

/** Some stations of one kind of address that go the same way. */
@Immutable
internal data class StationsOnWay(val address: ProxyType, val way: Way, val count: Int)

internal fun RouteUiState.factsOf(stations: List<RadioStation>): List<StationsOnWay> =
    stations.groupingBy { StreamRouter.pinToNetwork(ProxyType.NONE, ProxySettings(), it.streamUrl).first to wayOf(it) }.eachCount()
        .map { (key, count) -> StationsOnWay(key.first, key.second, count) }
        .sortedWith(compareBy<StationsOnWay> { listOf(ProxyType.NONE, ProxyType.TOR, ProxyType.I2P).indexOf(it.address) }.thenByDescending { it.count })

@Composable
private fun Fact(fact: StationsOnWay) = Row(
    Modifier.fillMaxWidth().semantics(mergeDescendants = true) { }.heightIn(min = 30.dp).padding(vertical = 3.dp),
    Arrangement.spacedBy(10.dp), Alignment.CenterVertically
) {
    val c = RadioTheme.colors
    RouteSignIcon(fact.way.sign, 17.dp, c.offOn, c.off)
    RadioText(
        counted(
            when (fact.address) {
                ProxyType.TOR -> R.plurals.set_onion_stations
                ProxyType.I2P -> R.plurals.set_i2p_stations
                else -> R.plurals.set_web_stations
            }, fact.count
        ), Modifier.weight(1f), RadioType.label.copy(fontWeight = FontWeight.Normal), c.offOn
    )
    RadioText(
        radioString(
            when (fact.way) {
                Way.TOR -> R.string.way_tor
                Way.I2P -> R.string.way_i2p
                Way.PROXY -> R.string.way_proxy
                Way.DIRECT -> R.string.set_ip_visible
                Way.BLOCKED -> R.string.way_blocked
                Way.NEEDS_I2P -> R.string.set_cannot_play
            }
        ), Modifier.weight(0.8f), RadioType.label, c.offOn, TextAlign.End
    )
}

/** [onTor] is asked about everything around Tor, also whether it may stop. [onMissesTor] shows why nothing plays and what helps. */
@Composable
fun ConnectionPages(model: ConnectionModel, route: RouteUiState, playing: Boolean, onTor: (SheetAction) -> Unit, onMissesTor: () -> Unit) {
    LaunchedEffect(model.missesTor) {
        if (model.missesTor) {
            model.toldOfTor()
            onMissesTor()
        }
    }
    // A change of the proxy that no rule uses does not change the route, so the preferences are watched.
    val context = LocalContext.current.applicationContext
    val first = remember { PreferencesHelper.getCustomProxy(context, withLogin = false) }
    val proxy by remember {
        PreferencesHelper.changes(context).map { PreferencesHelper.getCustomProxy(context) }.flowOn(Dispatchers.IO)
    }.collectAsStateWithLifecycle(first)
    when (model.page) {
        null -> Unit
        ConnectionPage.RULES -> RulesPage(model, route, proxy, onTor)
        ConnectionPage.PROXY -> ProxyPage(model, route.rule, hasProxy = proxy.host.isNotBlank())
    }
}

@Composable
internal fun ConnectionFrame(title: Int, scroll: ScrollState, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) = Column(
    Modifier.fillMaxSize().background(RadioTheme.colors.page), horizontalAlignment = Alignment.CenterHorizontally
) {
    val head = @Composable {
        Row(Modifier.widthIn(max = 600.dp).fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconAction(RadioIcons.back, radioString(R.string.lib_back), onBack)
            RadioText(radioString(title), Modifier.weight(1f).padding(horizontal = 4.dp).semantics { heading() }, RadioType.heading)
        }
    }
    // Above the keyboard of a phone on its side is only room for the field.
    val low = ShellFrame.current.low
    if (!low) head()
    Column(Modifier.weight(1f).widthIn(max = 600.dp).verticalScroll(scroll)) {
        if (low) head()
        content()
    }
}

private enum class Sheet { I2P, DATA }

@Composable
private fun RulesPage(model: ConnectionModel, route: RouteUiState, proxy: ProxySettings, onTor: (SheetAction) -> Unit) {
    val context = LocalContext.current
    var sheet by rememberSaveable { mutableStateOf<Sheet?>(null) }
    ConnectionFrame(R.string.conn_title, model.scroll ?: return, { model.goBack() }) {
        Column(Modifier.padding(horizontal = 8.dp).selectableGroup()) {
            val lost = if (route.rule == AppRule.TOR) i2pStations(route) else 0
            AppRule.entries.forEach { rule ->
                ListChoice(
                    radioString(rule.title), rule == route.rule, { model.choose(rule) },
                    detail = when (rule) {
                        AppRule.NONE -> radioString(R.string.conn_own_detail)
                        AppRule.TOR -> radioString(R.string.conn_tor_detail)
                        AppRule.TOR_AND_I2P -> radioString(R.string.conn_tor_i2p_detail)
                        AppRule.PROXY -> model.told(proxy, address = true)
                        AppRule.PROXY_TOR_AND_I2P -> radioString(R.string.conn_proxy_except_detail)
                    },
                    warning = if (rule == AppRule.TOR && lost > 0) counted(R.plurals.conn_i2p_lost, lost) else null,
                    leading = { RouteSignIcon(rule.sign, 28.dp, LocalContentColor.current) }
                )
            }
        }
        RadioText(radioString(R.string.conn_stops), Modifier.padding(horizontal = 22.dp, vertical = 12.dp), RadioType.meta, RadioTheme.colors.ink2)
        Column(
            Modifier.padding(start = 12.dp, end = 12.dp, bottom = 20.dp).clip(RadioShapes.card).background(RadioTheme.colors.panel)
                .padding(horizontal = 16.dp, vertical = 10.dp)
        ) {
            val answers by produceState(false, route.tor) {
                // While the app does not follow Tor, its stations still find one that runs.
                value = (route.tor == TorState.STOPPED || route.tor == TorState.INVIZIBLE_NOT_INSTALLED) && TorManager.answersAtUsualPort()
            }
            val tor = remember(route, answers) { route.torLine(torFacts(context), TorManager.USUAL_ADDRESS.takeIf { answers }) }
            val stops = when {
                route.tor != TorState.CONNECTED -> null
                route.rule == AppRule.TOR -> R.string.conn_tor_stops_all
                route.rule == AppRule.TOR_AND_I2P -> R.string.conn_tor_stops_except
                else -> null
            }
            ListLine(tor.title.text(), detail = stops?.let { radioString(it) } ?: tor.detail?.text(), trailing = tor.action?.let {
                { ActionChip(radioString(it.label), { onTor(it) }) }
            })
            ListLine(radioString(R.string.way_i2p), detail = i2pState(), onClick = { sheet = Sheet.I2P })
            ListLine(radioString(R.string.conn_my_proxy), detail = model.told(proxy, address = false), onClick = model::openProxy)
            ListLine(radioString(R.string.conn_data), detail = dataUsed(), onClick = { sheet = Sheet.DATA })
        }
    }
    when (sheet) {
        null -> Unit
        Sheet.I2P -> I2pSheet { sheet = null }
        Sheet.DATA -> RadioSheet(radioString(R.string.conn_data), { sheet = null }, detail = dataUsed()) {
            var asks by rememberSaveable { mutableStateOf(false) }
            if (!asks) SecondaryButton(radioString(R.string.dialog_reset_session_bandwidth), { asks = true }, Modifier.fillMaxWidth())
            else {
                RadioText(radioString(R.string.reset_bandwidth_message), Modifier.padding(bottom = 16.dp))
                PrimaryButton(radioString(R.string.button_reset), {
                    PreferencesHelper.resetSessionBandwidthUsage(context)
                    // Tells dataUsed(), which nothing else would do now.
                    LocalBroadcastManager.getInstance(context).sendBroadcast(Intent(PreferencesHelper.BROADCAST_BANDWIDTH_UPDATED))
                    asks = false
                }, Modifier.fillMaxWidth())
                SecondaryButton(radioString(R.string.button_cancel), { asks = false }, Modifier.fillMaxWidth().padding(top = 10.dp))
            }
        }
    }
}

private val AppRule.sign
    get() = when (this) {
        AppRule.NONE -> RouteSign.OWN
        AppRule.TOR, AppRule.TOR_AND_I2P -> RouteSign.TOR
        AppRule.PROXY, AppRule.PROXY_TOR_AND_I2P -> RouteSign.PROXY
    }

/** Which proxy it is, and whether it worked when it was tested. */
@Composable
private fun ConnectionModel.told(proxy: ProxySettings, address: Boolean): String {
    if (proxy.host.isBlank()) return radioString(R.string.conn_proxy_missing)
    val check = checkOf(proxy)
    val host = proxy.host.trim().let { if (':' in it && !it.startsWith("[")) "[$it]" else it }
    return listOf(
        foreign(if (address) "${proxy.protocol} $host:${proxy.port}" else proxy.protocol),
        if (check == null) radioString(R.string.conn_not_tested)
        else radioString(if (check.works) R.string.conn_worked else R.string.conn_failed, foreign(clock(LocalContext.current, check.at)))
    ).joinToString(radioString(R.string.list_separator))
}

/** How many stations of the library have an address that Tor cannot open. 0 while the library is locked. */
@Composable
private fun i2pStations(route: RouteUiState): Int {
    val context = LocalContext.current.applicationContext
    val count by produceState(0) {
        value = withContext(Dispatchers.IO) {
            runCatching { RadioRepository(context).getAllStationsSync().count { route.wayOf(it) == Way.NEEDS_I2P } }.getOrDefault(0)
        }
    }
    return count
}

@Composable
private fun I2pSheet(onDismiss: () -> Unit) {
    val state = i2pState()
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    RadioSheet(
        radioString(R.string.way_i2p), onDismiss, detail = if (checking) radioString(R.string.i2p_status_checking) else state, detailSpeaks = true
    ) {
        RadioText(radioString(R.string.conn_i2p_what, foreign("${I2PManager.getHost()}:${I2PManager.getPort()}")), Modifier.padding(bottom = 16.dp))
        PrimaryButton(radioString(R.string.conn_i2p_check), {
            if (!checking) scope.launch {
                checking = true
                val done = CompletableDeferred<Unit>()
                I2PManager.checkNow { done.complete(Unit) }
                // Mostly the answer is there at once, and nobody would see or hear that it was asked for.
                delay(CHECK_SHOWN_MILLIS)
                done.await()
                checking = false
            }
        }, Modifier.fillMaxWidth())
    }
}

private const val CHECK_SHOWN_MILLIS = 800L

@Composable
private fun i2pState(): String {
    var state by remember { mutableStateOf(I2PManager.state) }
    DisposableEffect(Unit) {
        val listener = { it: I2PManager.I2PState -> state = it }
        I2PManager.addStateListener(listener)
        I2PManager.checkNow()
        onDispose { I2PManager.removeStateListener(listener) }
    }
    return when (state) {
        I2PManager.I2PState.UNKNOWN -> radioString(R.string.i2p_status_checking)
        I2PManager.I2PState.AVAILABLE -> radioString(R.string.conn_i2p_answers, foreign("${I2PManager.getHost()}:${I2PManager.getPort()}"))
        I2PManager.I2PState.UNAVAILABLE -> radioString(R.string.i2p_status_unavailable)
    }
}

@Composable
private fun dataUsed(): String {
    val context = LocalContext.current
    fun read() = PreferencesHelper.getSessionBandwidthUsage(context) to PreferencesHelper.getTotalBandwidthUsage(context)
    var used by remember { mutableStateOf(read()) }
    DisposableEffect(Unit) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) { used = read() }
        }
        val broadcasts = LocalBroadcastManager.getInstance(context)
        broadcasts.registerReceiver(receiver, IntentFilter(PreferencesHelper.BROADCAST_BANDWIDTH_UPDATED))
        onDispose { broadcasts.unregisterReceiver(receiver) }
    }
    return radioString(
        R.string.conn_data_detail, foreign(PreferencesHelper.formatBandwidth(used.first)), foreign(PreferencesHelper.formatBandwidth(used.second))
    )
}
