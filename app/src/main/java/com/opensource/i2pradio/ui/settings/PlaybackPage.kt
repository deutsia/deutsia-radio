package com.opensource.i2pradio.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.opensource.i2pradio.R
import com.opensource.i2pradio.auto.AndroidAutoComponentManager
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.parts.ListLine
import com.opensource.i2pradio.ui.parts.Note
import com.opensource.i2pradio.ui.parts.PrimaryButton
import com.opensource.i2pradio.ui.parts.RadioSheet
import com.opensource.i2pradio.ui.parts.SecondaryButton
import com.opensource.i2pradio.ui.parts.SectionTitle
import com.opensource.i2pradio.ui.parts.SwitchLine
import com.opensource.i2pradio.ui.parts.wallClock
import com.opensource.i2pradio.ui.player.LengthWheels
import com.opensource.i2pradio.ui.player.PlayerSheet
import com.opensource.i2pradio.ui.player.Wheel
import com.opensource.i2pradio.ui.state.AppRule
import com.opensource.i2pradio.ui.state.RouteUiState
import com.opensource.i2pradio.ui.state.lengthText
import com.opensource.i2pradio.ui.theme.RadioText
import com.opensource.i2pradio.ui.theme.radioString

private enum class Length { TRY, EVERY, SLEEP }

/** [sleepEndsAt] is null while no sleep timer runs. */
@Composable
internal fun PlaybackPage(model: SettingsModel, shell: SettingsShell, route: RouteUiState, sleepEndsAt: Long?) {
    val context = LocalContext.current
    var sheet by rememberSaveable { mutableStateOf<Length?>(null) }
    val retries = stored(PreferencesHelper::isAutoReconnectEnabled)
    val duration = stored(PreferencesHelper::getReconnectDurationMinutes)
    val interval = stored(PreferencesHelper::getReconnectIntervalSeconds)
    val sleep = stored(PreferencesHelper::getSleepTimerMinutes)
    SettingsFrame(R.string.settings_playback, model, SettingsPage.PLAYBACK) {
        SwitchLine(
            radioString(R.string.settings_auto_reconnect), retries, { PreferencesHelper.setAutoReconnectEnabled(context, it) },
            detail = radioString(R.string.settings_auto_reconnect_description)
        )
        if (retries) {
            ListLine(radioString(R.string.set_keep_trying), detail = radioString(R.string.mini_minutes, duration.toString()), onClick = { sheet = Length.TRY })
            ListLine(radioString(R.string.set_retry_every), detail = radioString(R.string.set_seconds, interval.toString()), onClick = { sheet = Length.EVERY })
        }
        SectionTitle(radioString(R.string.settings_sleep_timer), Modifier.padding(start = 6.dp, top = 14.dp, bottom = 2.dp))
        val left = sleepEndsAt?.let { (it - wallClock(1000)).coerceAtLeast(0) }
        ListLine(
            radioString(if (left == null) R.string.player_sleep_start else R.string.settings_sleep_timer),
            detail = left?.let { radioString(R.string.settings_sleep_timer_remaining, lengthText(it + 999)) }, onClick = { shell.openSheet(PlayerSheet.SLEEP) }
        )
        ListLine(radioString(R.string.set_usual_sleep), detail = lengthOf(sleep), onClick = { sheet = Length.SLEEP })
        SectionTitle(radioString(R.string.player_sound), Modifier.padding(start = 6.dp, top = 14.dp, bottom = 2.dp))
        ListLine(
            radioString(R.string.equalizer), detail = radioString(if (stored(PreferencesHelper::isEqualizerEnabled)) R.string.set_on else R.string.button_off),
            onClick = { shell.openSheet(PlayerSheet.SOUND) }
        )
        SwitchLine(
            radioString(R.string.set_messages), !stored(PreferencesHelper::isToastMessagesDisabled), { PreferencesHelper.setToastMessagesDisabled(context, !it) },
            detail = radioString(R.string.set_messages_detail)
        )
        ListLine(
            radioString(R.string.settings_android_auto), detail = radioString(
                if (route.rule != AppRule.NONE) R.string.set_auto_blocked else if (stored(PreferencesHelper::isAndroidAutoEnabled)) R.string.set_on else R.string.button_off
            ), onClick = { model.open(SettingsPage.ANDROID_AUTO) }
        )
    }
    val close = { sheet = null }
    when (sheet) {
        null -> Unit
        Length.TRY -> NumberSheet(R.string.set_keep_trying, R.string.settings_sleep_timer_minutes_label, duration, 1..30, close) {
            PreferencesHelper.setReconnectDurationMinutes(context, it)
        }
        Length.EVERY -> NumberSheet(R.string.set_retry_every, R.string.set_seconds_label, interval, 5..60, close) {
            PreferencesHelper.setReconnectIntervalSeconds(context, it)
        }
        Length.SLEEP -> RadioSheet(radioString(R.string.set_usual_sleep), close, detail = radioString(R.string.set_usual_sleep_detail)) {
            var minutes by rememberSaveable { mutableIntStateOf(sleep) }
            LengthWheels(minutes, Modifier.padding(bottom = 18.dp)) { minutes = it }
            PrimaryButton(radioString(R.string.button_save), {
                PreferencesHelper.setSleepTimerMinutes(context, minutes)
                close()
            }, Modifier.fillMaxWidth(), enabled = minutes > 0)
        }
    }
}

@Composable
internal fun lengthOf(minutes: Int): String = listOfNotNull(
    if (minutes >= 60) radioString(R.string.player_sleep_hours, (minutes / 60).toString()) else null,
    if (minutes % 60 > 0 || minutes < 60) radioString(R.string.mini_minutes, (minutes % 60).toString()) else null
).joinToString(" ")

@Composable
private fun NumberSheet(title: Int, unit: Int, now: Int, range: IntRange, onDismiss: () -> Unit, onSave: (Int) -> Unit) =
    RadioSheet(radioString(title), onDismiss) {
        var value by rememberSaveable { mutableIntStateOf(now.coerceIn(range)) }
        Row(Modifier.fillMaxWidth().padding(bottom = 18.dp), Arrangement.Center, Alignment.CenterVertically) {
            Wheel(value, range, 1, radioString(unit)) { value = it }
        }
        PrimaryButton(radioString(R.string.button_save), {
            onSave(value)
            onDismiss()
        }, Modifier.fillMaxWidth())
    }

private enum class Consent { CAR, HIDDEN }

/** Nothing is shown in the car before the user has read what Google sees then. Hiding it again needs no question. */
@Composable
internal fun AndroidAutoPage(model: SettingsModel, route: RouteUiState) {
    val context = LocalContext.current
    var asks by rememberSaveable { mutableStateOf<Consent?>(null) }
    val blocked = route.rule != AppRule.NONE
    val on = stored(PreferencesHelper::isAndroidAutoEnabled) && !blocked
    val hidden = stored(PreferencesHelper::isAndroidAutoProxyStationsAllowed)
    SettingsFrame(R.string.set_auto_title, model, SettingsPage.ANDROID_AUTO) {
        SwitchLine(
            radioString(R.string.set_auto_show), on, { if (it) asks = Consent.CAR else AndroidAutoComponentManager.setAndroidAutoEnabled(context, false) },
            detail = radioString(R.string.settings_android_auto_description), enabled = !blocked
        )
        // The choice is kept, and counts again without the rule.
        if (blocked) Note(radioString(R.string.conn_closes_auto, radioString(R.string.route_own)), Modifier.padding(vertical = 10.dp))
        if (on) {
            Note(radioString(R.string.set_auto_note), Modifier.padding(vertical = 10.dp))
            SwitchLine(
                radioString(R.string.set_auto_hidden), hidden,
                { if (it) asks = Consent.HIDDEN else PreferencesHelper.setAndroidAutoProxyStationsAllowed(context, false) },
                detail = radioString(R.string.settings_aa_allow_proxy_stations_description)
            )
        }
    }
    val close = { asks = null }
    when (asks) {
        null -> Unit
        Consent.CAR -> ConsentSheet(
            radioString(R.string.android_auto_warning_title), radioString(R.string.android_auto_warning_message, radioString(R.string.route_own)),
            radioString(R.string.android_auto_warning_enable), radioString(R.string.android_auto_warning_cancel), close
        ) { AndroidAutoComponentManager.setAndroidAutoEnabled(context, true) }
        Consent.HIDDEN -> ConsentSheet(
            radioString(R.string.aa_allow_proxy_warning_title), radioString(R.string.aa_allow_proxy_warning_message),
            radioString(R.string.aa_allow_proxy_warning_enable), radioString(R.string.aa_allow_proxy_warning_cancel), close
        ) { PreferencesHelper.setAndroidAutoProxyStationsAllowed(context, true) }
    }
}

@Composable
private fun ConsentSheet(title: String, text: String, yes: String, no: String, onDismiss: () -> Unit, onYes: () -> Unit) = RadioSheet(title, onDismiss) {
    RadioText(text, Modifier.padding(bottom = 18.dp))
    PrimaryButton(yes, {
        onDismiss()
        onYes()
    }, Modifier.fillMaxWidth().padding(bottom = 10.dp))
    SecondaryButton(no, onDismiss, Modifier.fillMaxWidth())
}
