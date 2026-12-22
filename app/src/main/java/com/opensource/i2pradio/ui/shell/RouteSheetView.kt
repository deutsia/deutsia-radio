package com.opensource.i2pradio.ui.shell

import android.content.Context
import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.RadioRepository
import com.opensource.i2pradio.tor.TorManager
import com.opensource.i2pradio.tor.TorManager.TorState
import com.opensource.i2pradio.ui.parts.ActionChip
import com.opensource.i2pradio.ui.parts.Glyph
import com.opensource.i2pradio.ui.parts.ListLine
import com.opensource.i2pradio.ui.parts.PrimaryButton
import com.opensource.i2pradio.ui.parts.RadioIcons
import com.opensource.i2pradio.ui.parts.RadioSheet
import com.opensource.i2pradio.ui.parts.SecondaryButton
import com.opensource.i2pradio.ui.parts.text
import com.opensource.i2pradio.ui.player.RouteSign
import com.opensource.i2pradio.ui.player.RouteSignIcon
import com.opensource.i2pradio.ui.state.RouteSheet
import com.opensource.i2pradio.ui.state.RouteUiState
import com.opensource.i2pradio.ui.state.SheetAction
import com.opensource.i2pradio.ui.state.TorFacts
import com.opensource.i2pradio.ui.state.Way
import com.opensource.i2pradio.ui.state.needsTor
import com.opensource.i2pradio.ui.state.sheet
import com.opensource.i2pradio.ui.state.stopQuestion
import com.opensource.i2pradio.ui.state.title
import com.opensource.i2pradio.ui.theme.RadioText
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.ui.theme.RadioType
import com.opensource.i2pradio.ui.theme.radioString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** A time of day with the digits 0 to 9, in the 12 or 24 hours of the phone. */
fun clock(context: Context, millis: Long): String =
    SimpleDateFormat(if (DateFormat.is24HourFormat(context)) "HH:mm" else "h:mm a", Locale.ENGLISH).format(Date(millis))

fun torFacts(context: Context) = TorFacts(
    invizible = TorManager.getInstalledInviZiblePackage(context)?.let(TorManager::getInviZibleDisplayName),
    lastConnected = TorManager.lastConnectedAt.takeIf { it > 0 }?.let { clock(context, it) },
    startingSince = TorManager.startingSince.takeIf { it > 0 }?.let { clock(context, it) },
    wasLost = TorManager.wasLost
)

/**
 * What the strip opens. [onAction] gets everything but the question whether Tor may stop under a
 * rule, which is asked here. [onStopTor] is told whether the playback has to stop first.
 */
@Composable
fun RouteSheetView(
    state: RouteUiState, playing: Boolean, onAction: (SheetAction) -> Unit, onStopTor: (alsoPlayback: Boolean) -> Unit,
    onChange: () -> Unit, onDismiss: () -> Unit, asksFirst: Boolean = false, facts: TorFacts? = null
) {
    var asks by rememberSaveable { mutableStateOf(asksFirst) }
    // Tor that is gone answers the question. It must not come back with the next Tor.
    LaunchedEffect(state.tor, state.needsTor) { if (!state.needsTor || state.tor != TorState.CONNECTED) asks = false }
    if (asks && state.needsTor && state.tor == TorState.CONNECTED) {
        val question = state.stopQuestion(playing)
        RouteSheetFrame(question, onDismiss) {
            val both = question.actions.isNotEmpty()
            PrimaryButton(radioString(R.string.sheet_keep_tor), { asks = false }, Modifier.fillMaxWidth())
            SecondaryButton(
                radioString(if (both) R.string.sheet_stop_tor_and_playback else R.string.sheet_stop_tor),
                { asks = false; onStopTor(both) }, Modifier.fillMaxWidth().padding(top = 10.dp)
            )
        }
        return
    }
    val context = LocalContext.current
    val known = facts ?: remember(state) { torFacts(context) }
    val sheet = remember(state, known) { state.sheet(known) }
    val act = { action: SheetAction ->
        if (action != SheetAction.STOP_TOR) onAction(action)
        else if (state.needsTor) asks = true
        else onStopTor(false)
    }
    val rule = radioString(state.rule.title)
    RouteSheetFrame(sheet, onDismiss) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            sheet.actions.forEachIndexed { i, action ->
                if (i == 0 && action != SheetAction.CANCEL) PrimaryButton(radioString(action.label), { act(action) }, Modifier.fillMaxWidth())
                else SecondaryButton(radioString(action.label), { act(action) }, Modifier.fillMaxWidth())
            }
        }
        Column(Modifier.padding(top = if (sheet.actions.isEmpty()) 0.dp else 8.dp)) {
            sheet.recording?.let { ListLine(it.text(), detail = radioString(R.string.sheet_recording_detail)) }
            sheet.tor?.let { line ->
                ListLine(line.title.text(), detail = line.detail?.text(), trailing = line.action?.let {
                    { ActionChip(radioString(it.label), { act(it) }) }
                })
            }
            sheet.invizible?.let {
                ListLine(it.title.text(), detail = it.detail?.text(), onClick = { onAction(SheetAction.OPEN_INVIZIBLE) })
            }
            if (sheet.others) Others(state)
        }
        if (sheet.actions.isEmpty()) {
            PrimaryButton(radioString(R.string.sheet_change), onChange, Modifier.fillMaxWidth().padding(top = 8.dp))
        } else ListLine(radioString(R.string.sheet_change), detail = rule, onClick = onChange)
    }
}

@Composable
private fun RouteSheetFrame(sheet: RouteSheet, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    val c = RadioTheme.colors
    val sign = when {
        sheet.sign == RouteSign.BLOCKED -> c.badText
        sheet.signHides -> c.safeText
        else -> c.ink
    }
    RadioSheet(sheet.title.text(), onDismiss, leading = { RouteSignIcon(sheet.sign, 38.dp, sign, c.page) }) {
        Column(Modifier.padding(bottom = 16.dp), Arrangement.spacedBy(6.dp)) {
            sheet.body.forEach { RadioText(it.text(), style = RadioType.body.copy(lineHeight = RadioType.body.lineHeight)) }
        }
        content()
    }
}

/** Without a rule the saved stations go their own ways, and the searches go directly. */
@Composable
private fun Others(state: RouteUiState) {
    val context = LocalContext.current.applicationContext
    // Null while it is read, and while an encrypted list is locked.
    val direct by produceState<Int?>(null, state.rule, state.inputs) {
        value = withContext(Dispatchers.IO) {
            runCatching { RadioRepository(context).getAllStationsSync().count { state.wayOf(it) == Way.DIRECT } }.getOrNull()
        }
    }
    val detail = listOfNotNull(
        direct?.let { radioString(R.string.sheet_others_detail, it.toString()) } ?: radioString(R.string.route_others_own),
        if (state.directory == Way.DIRECT) radioString(R.string.route_searches_direct) else null
    )
    ListLine(radioString(R.string.sheet_others), detail = detail.joinToString("\n"))
}

/** What the timer in the mini player opens. */
@Composable
fun TimerSheet(endsAt: Long, onCancel: () -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    RadioSheet(
        radioString(R.string.timer_ends, clock(context, endsAt)), onDismiss,
        leading = { Glyph(RadioIcons.sleep, 30.dp) }
    ) { SecondaryButton(radioString(R.string.timer_cancel), onCancel, Modifier.fillMaxWidth()) }
}
