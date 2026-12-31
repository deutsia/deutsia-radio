package com.opensource.i2pradio.ui.settings

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.Network
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.recording.ScheduleItem
import com.opensource.i2pradio.recording.ScheduleState
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.library.counted
import com.opensource.i2pradio.ui.parts.IconAction
import com.opensource.i2pradio.ui.parts.ListLine
import com.opensource.i2pradio.ui.parts.RadioIcons
import com.opensource.i2pradio.ui.player.PlayerSheet
import com.opensource.i2pradio.ui.schedule.ScheduleModel
import com.opensource.i2pradio.ui.schedule.ScheduleShell
import com.opensource.i2pradio.ui.schedule.dayAndTime
import com.opensource.i2pradio.ui.schedule.nextOf
import com.opensource.i2pradio.ui.state.AppRule
import com.opensource.i2pradio.ui.state.RouteUiState
import com.opensource.i2pradio.ui.state.title
import com.opensource.i2pradio.ui.theme.RadioText
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.ui.theme.RadioType
import com.opensource.i2pradio.ui.theme.foreign
import com.opensource.i2pradio.ui.theme.radioString
import com.opensource.i2pradio.util.StationImportExport.FileFormat
import com.opensource.i2pradio.utils.LibraryLock
import kotlinx.coroutines.flow.map

/** What the settings ask of the app around them. */
interface SettingsShell : ScheduleShell {
    fun openSheet(sheet: PlayerSheet)
    fun pickRecordingFolder()
    fun usualRecordingFolder()
    fun importFile()
    fun importNetwork(network: Network)
    fun pickExportFile(format: FileFormat)
    /** After another look or language. */
    fun recreate()
}

/** What the settings store, read again after every change. */
@Composable
internal fun <T> stored(read: (Context) -> T): T {
    val context = LocalContext.current.applicationContext
    val first = remember { read(context) }
    val now by remember { PreferencesHelper.changes(context).map { read(context) } }.collectAsStateWithLifecycle(first)
    return now
}

/** [stations] is null while the library is not open. */
@Composable
internal fun SettingsPages(
    model: SettingsModel, privacy: PrivacyModel, schedules: ScheduleModel, shell: SettingsShell, route: RouteUiState, stations: List<RadioStation>?, sleepEndsAt: Long?,
    /** Where recordings are saved, null for the usual place. */
    folder: String?,
    /** When the next alarm rings. */
    nextAlarm: Long?, hasAlarms: Boolean, onAlarms: () -> Unit, onConnections: () -> Unit
) = when (model.page) {
    null -> SettingsIndex(model, schedules, route, stations, nextAlarm, hasAlarms, onAlarms, onConnections)
    SettingsPage.PRIVACY -> PrivacyPage(model, privacy, shell)
    SettingsPage.SET_PASSWORD -> SetPasswordPage(model, privacy)
    SettingsPage.CHANGE_PASSWORD -> ChangePasswordPage(model, privacy)
    SettingsPage.ENCRYPT -> EncryptPage(model, privacy)
    SettingsPage.DECRYPT -> DecryptPage(model, privacy)
    SettingsPage.RECOVERY -> RecoveryPage(model, privacy)
    SettingsPage.FINGER -> FingerPage(model, privacy)
    SettingsPage.TURN_ON_LOCK -> TurnOnLockPage(model, privacy)
    SettingsPage.PLAYBACK -> PlaybackPage(model, shell, sleepEndsAt)
    SettingsPage.ANDROID_AUTO -> AndroidAutoPage(model, route)
    SettingsPage.RECORDINGS -> RecordingsPage(model, schedules, shell, folder)
    SettingsPage.APPEARANCE -> AppearancePage(model, shell)
    SettingsPage.STATIONS -> StationsPage(model, shell)
    SettingsPage.EXPORT -> ExportPage(model, shell, stations?.size)
    SettingsPage.ABOUT -> AboutPage(model)
    SettingsPage.LICENCES -> LicencesPage(model)
}

@Composable
internal fun SettingsFrame(
    title: Int, model: SettingsModel, page: SettingsPage, onBack: () -> Unit = { model.goBack() }, content: @Composable ColumnScope.() -> Unit
) = Column(
    Modifier.fillMaxSize().background(RadioTheme.colors.page), horizontalAlignment = Alignment.CenterHorizontally
) {
    SettingsTitle(title, Modifier.widthIn(max = 600.dp), onBack)
    Column(
        Modifier.weight(1f).widthIn(max = 600.dp).verticalScroll(model.scrollOf(page)).padding(start = 18.dp, end = 18.dp, bottom = 24.dp),
        content = content
    )
}

@Composable
internal fun SettingsTitle(title: Int, modifier: Modifier = Modifier, onBack: () -> Unit) = Row(
    modifier.fillMaxWidth().background(RadioTheme.colors.page).heightIn(min = 60.dp).padding(horizontal = 8.dp, vertical = 6.dp),
    verticalAlignment = Alignment.CenterVertically
) {
    IconAction(RadioIcons.back, radioString(R.string.lib_back), onBack)
    RadioText(radioString(title), Modifier.weight(1f).padding(horizontal = 4.dp).semantics { heading() }, RadioType.heading)
}

internal class LockTold(val asks: Boolean, val encrypted: Boolean)

/** The same rule by which the app asks for the password when it opens. */
internal fun lockOf(context: Context): LockTold {
    val encrypted = LibraryLock.isEncrypted(context)
    val asks = LibraryLock.hasPassword(context) &&
        (encrypted || PreferencesHelper.isAppLockEnabled(context) && PreferencesHelper.isRequireAuthOnLaunch(context))
    return LockTold(asks, encrypted)
}

@Composable
private fun SettingsIndex(
    model: SettingsModel, schedules: ScheduleModel, route: RouteUiState, stations: List<RadioStation>?, nextAlarm: Long?, hasAlarms: Boolean, onAlarms: () -> Unit, onConnections: () -> Unit
) {
    val context = LocalContext.current
    val comma = radioString(R.string.list_separator)
    val lock = stored(::lockOf)
    val look = stored(::choicesOf)
    val inCar = stored(PreferencesHelper::isAndroidAutoEnabled)
    val items by schedules.items.collectAsStateWithLifecycle()
    @Composable
    fun Line(title: Int, detail: String, icon: ImageVector, page: SettingsPage) =
        ListLine(radioString(title), detail = detail, icon = icon, onClick = { model.open(page) })
    Column(
        Modifier.fillMaxSize().background(RadioTheme.colors.page).verticalScroll(model.scrollOf(null)), horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(Modifier.widthIn(max = 600.dp).padding(start = 14.dp, end = 14.dp, bottom = 20.dp)) {
            RadioText(radioString(R.string.tab_settings), Modifier.padding(start = 6.dp, top = 12.dp, bottom = 10.dp).semantics { heading() }, RadioType.title)
            Line(
                R.string.set_appearance, listOfNotNull(
                    radioString(
                        when (look.mode) {
                            ThemeChoice.SYSTEM -> R.string.set_follows_system
                            ThemeChoice.LIGHT -> R.string.settings_theme_light
                            ThemeChoice.DARK -> R.string.settings_theme_dark
                        }
                    ), radioString(if (look.wallpaper) R.string.set_wallpaper else look.scheme.title), look.language.takeIf { it in LANGUAGES }?.let { languageName(it) }
                ).joinToString(comma), RadioIcons.image, SettingsPage.APPEARANCE
            )
            Line(
                R.string.settings_playback, listOf(R.string.settings_auto_reconnect, R.string.settings_sleep_timer, R.string.equalizer).map { radioString(it) }.joinToString(comma),
                RadioIcons.sound, SettingsPage.PLAYBACK
            )
            Line(R.string.set_recordings, scheduled(items.orEmpty()), RadioIcons.record, SettingsPage.RECORDINGS)
            ListLine(
                radioString(R.string.alarm_list), detail = nextAlarm?.let { dayAndTime(it) } ?: radioString(if (hasAlarms) R.string.sch_off else R.string.alarm_none), icon = RadioIcons.alarm,
                onClick = onAlarms
            )
            Line(
                R.string.set_auto_title,
                if (route.rule != AppRule.NONE) radioString(R.string.set_auto_blocked)
                else if (inCar) radioString(R.string.set_on) else radioString(R.string.settings_android_auto_description),
                RadioIcons.car, SettingsPage.ANDROID_AUTO
            )
            Line(
                R.string.set_stations, stations?.let { counted(R.plurals.lib_stations, it.size) } ?: radioString(R.string.set_stations_detail),
                RadioIcons.import, SettingsPage.STATIONS
            )
            ListLine(
                radioString(R.string.conn_title), detail = radioString(R.string.set_connection_detail, radioString(route.rule.title)), icon = RadioIcons.link,
                onClick = onConnections
            )
            Line(
                R.string.set_privacy, listOf(if (lock.asks) R.string.set_lock_on else R.string.set_lock_off, if (lock.encrypted) R.string.set_encrypted else R.string.set_not_encrypted)
                    .map { radioString(it) }.joinToString(comma), RadioIcons.lock, SettingsPage.PRIVACY
            )
            Line(R.string.set_about, foreign(remember { versionOf(context) }), RadioIcons.info, SettingsPage.ABOUT)
        }
    }
}

/** The next recording, or what the page is for. */
@Composable
private fun scheduled(items: List<ScheduleItem>): String {
    val next = nextOf(items) ?: return radioString(R.string.set_recordings_detail)
    val state = when (next.state) {
        ScheduleState.RECORDING -> radioString(R.string.set_recording_now)
        ScheduleState.NOT_ARMED -> radioString(R.string.sch_wont_start)
        else -> next.window?.let { dayAndTime(it.startMillis) }
    }
    return listOfNotNull(state, foreign(next.stationName)).joinToString(radioString(R.string.list_separator))
}
