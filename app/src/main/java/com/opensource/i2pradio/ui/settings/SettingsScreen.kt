package com.opensource.i2pradio.ui.settings

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.Network
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.recording.ScheduleItem
import com.opensource.i2pradio.recording.ScheduleState
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.connection.ConnectionCard
import com.opensource.i2pradio.ui.library.counted
import com.opensource.i2pradio.ui.parts.IconAction
import com.opensource.i2pradio.ui.parts.RadioIcons
import com.opensource.i2pradio.ui.player.PlayerSheet
import com.opensource.i2pradio.ui.schedule.ScheduleModel
import com.opensource.i2pradio.ui.schedule.ScheduleShell
import com.opensource.i2pradio.ui.schedule.dayAndTime
import com.opensource.i2pradio.ui.schedule.nextOf
import com.opensource.i2pradio.ui.shell.ShellFrame
import com.opensource.i2pradio.ui.state.RouteUiState
import com.opensource.i2pradio.ui.theme.RadioShapes
import com.opensource.i2pradio.ui.theme.RadioText
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.ui.theme.RadioType
import com.opensource.i2pradio.ui.theme.foreign
import com.opensource.i2pradio.ui.theme.numbers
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
    folder: String?, onConnections: () -> Unit
) = when (model.page) {
    null -> SettingsIndex(model, schedules, route, stations, onConnections)
    SettingsPage.PRIVACY -> PrivacyPage(model, privacy, shell)
    SettingsPage.SET_PASSWORD -> SetPasswordPage(model, privacy)
    SettingsPage.CHANGE_PASSWORD -> ChangePasswordPage(model, privacy)
    SettingsPage.ENCRYPT -> EncryptPage(model, privacy)
    SettingsPage.DECRYPT -> DecryptPage(model, privacy)
    SettingsPage.RECOVERY -> RecoveryPage(model, privacy)
    SettingsPage.FINGER -> FingerPage(model, privacy)
    SettingsPage.PLAYBACK -> PlaybackPage(model, shell, route, sleepEndsAt)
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
private fun SettingsIndex(model: SettingsModel, schedules: ScheduleModel, route: RouteUiState, stations: List<RadioStation>?, onConnections: () -> Unit) {
    val context = LocalContext.current
    Column(
        Modifier.fillMaxSize().background(RadioTheme.colors.page).verticalScroll(model.scrollOf(null)), horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(Modifier.widthIn(max = 880.dp).padding(start = 12.dp, end = 12.dp, bottom = 20.dp)) {
            RadioText(radioString(R.string.tab_settings), Modifier.padding(start = 8.dp, top = 4.dp, bottom = 10.dp).semantics { heading() }, RadioType.title)
            ConnectionCard(route, stations, onConnections)
            Spacer(Modifier.height(8.dp))
            val lock = stored(::lockOf)
            val retries = stored { if (PreferencesHelper.isAutoReconnectEnabled(it)) PreferencesHelper.getReconnectDurationMinutes(it) else null }
            val equalizer = stored(PreferencesHelper::isEqualizerEnabled)
            val items by schedules.items.collectAsStateWithLifecycle()
            val open = { page: SettingsPage -> { model.open(page) } }
            Tiles(
                {
                    Tile(
                        radioString(R.string.set_privacy), radioString(if (lock.asks) R.string.set_lock_on else R.string.set_lock_off),
                        radioString(if (lock.encrypted) R.string.set_encrypted else R.string.set_not_encrypted), it, onClick = open(SettingsPage.PRIVACY)
                    )
                },
                {
                    Tile(
                        radioString(R.string.settings_playback),
                        if (retries != null) radioString(R.string.set_retries, retries.toString()) else radioString(R.string.set_no_retries),
                        radioString(if (equalizer) R.string.set_equalizer_on else R.string.set_equalizer_off), it, onClick = open(SettingsPage.PLAYBACK)
                    )
                },
                { ScheduleTile(items.orEmpty(), it, open(SettingsPage.RECORDINGS)) },
                { AppearanceTile(it, open(SettingsPage.APPEARANCE)) },
                {
                    Tile(
                        radioString(R.string.set_stations), stations?.let { counted(R.plurals.lib_stations, it.size) }.orEmpty(),
                        radioString(R.string.set_stations_detail), it, onClick = open(SettingsPage.STATIONS)
                    )
                },
                {
                    Tile(
                        radioString(R.string.set_about), foreign(remember { versionOf(context) }), radioString(R.string.set_about_detail), it,
                        onClick = open(SettingsPage.ABOUT)
                    )
                }
            )
        }
    }
}

/** Two beside each other, three on wide screens, or one if the words are large. */
@Composable
private fun Tiles(vararg tiles: @Composable (Modifier) -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    val columns = if (ShellFrame.current.columns) 3 else if (LocalDensity.current.fontScale >= 1.4f) 1 else 2
    tiles.asList().chunked(columns).forEach { row ->
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), Arrangement.spacedBy(8.dp)) {
            row.forEach { it(Modifier.weight(1f).fillMaxHeight()) }
        }
    }
}

/** The large word is what is set now. */
@Composable
private fun Tile(
    title: String, value: String, detail: String, modifier: Modifier = Modifier, warning: Boolean = false,
    sign: (@Composable () -> Unit)? = null, onClick: () -> Unit
) {
    val c = RadioTheme.colors
    Column(
        modifier.clip(RoundedCornerShape(24.dp)).background(c.panel).clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 104.dp).padding(horizontal = 16.dp, vertical = 13.dp),
        Arrangement.SpaceBetween
    ) {
        RadioText(title, Modifier.padding(bottom = 10.dp), RadioType.meta, c.ink2)
        Column {
            // A long word stands below the sign instead of being cut in two.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                sign?.invoke()
                RadioText(value, style = RadioType.heading.numbers.copy(fontSize = 21.sp, lineHeight = 25.sp), color = if (warning) c.badText else c.ink)
            }
            RadioText(detail, Modifier.padding(top = 2.dp), RadioType.meta, maxLines = 2)
        }
    }
}

@Composable
private fun ScheduleTile(items: List<ScheduleItem>, modifier: Modifier, onClick: () -> Unit) {
    val next = nextOf(items)
    Tile(
        radioString(R.string.set_recordings),
        when (next?.state) {
            null -> radioString(R.string.set_nothing_scheduled)
            ScheduleState.RECORDING -> radioString(R.string.set_recording_now)
            ScheduleState.NOT_ARMED -> radioString(R.string.sch_wont_start)
            else -> next.window?.let { dayAndTime(it.startMillis) }.orEmpty()
        },
        if (next != null) foreign(next.stationName) else radioString(R.string.set_recordings_detail),
        modifier, warning = next?.state == ScheduleState.NOT_ARMED, onClick = onClick
    )
}

@Composable
private fun AppearanceTile(modifier: Modifier, onClick: () -> Unit) {
    val c = RadioTheme.colors
    val look = stored(::choicesOf)
    val mode = radioString(
        when (look.mode) {
            ThemeChoice.SYSTEM -> R.string.set_follows_system
            ThemeChoice.LIGHT -> R.string.settings_theme_light
            ThemeChoice.DARK -> R.string.settings_theme_dark
        }
    )
    Tile(
        radioString(R.string.set_appearance_short), radioString(if (look.wallpaper) R.string.set_wallpaper else look.scheme.title),
        listOfNotNull(mode, look.language.takeIf { it in LANGUAGES }?.let { languageName(it) }).joinToString(radioString(R.string.list_separator)), modifier,
        sign = {
            Box(Modifier.size(45.dp, 19.dp).clearAndSetSemantics { }) {
                listOf(c.page, c.mark, c.ink).forEachIndexed { i, color -> Box(Modifier.offset(x = (i * 13).dp).size(19.dp).background(color, RadioShapes.round)) }
            }
        },
        onClick = onClick
    )
}
