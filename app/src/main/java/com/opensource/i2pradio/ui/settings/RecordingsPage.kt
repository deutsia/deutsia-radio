package com.opensource.i2pradio.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.opensource.i2pradio.R
import com.opensource.i2pradio.recording.ScheduleRepository
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.parts.ActionChip
import com.opensource.i2pradio.ui.parts.ListLine
import com.opensource.i2pradio.ui.parts.Note
import com.opensource.i2pradio.ui.parts.RadioIcons
import com.opensource.i2pradio.ui.parts.SecondaryButton
import com.opensource.i2pradio.ui.parts.SectionTitle
import com.opensource.i2pradio.ui.parts.SwitchLine
import com.opensource.i2pradio.ui.schedule.ScheduleCard
import com.opensource.i2pradio.ui.schedule.ScheduleModel
import com.opensource.i2pradio.ui.schedule.WeekChart
import com.opensource.i2pradio.ui.schedule.inOrder
import com.opensource.i2pradio.ui.schedule.nextOf
import com.opensource.i2pradio.ui.theme.RadioText
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.ui.theme.foreign
import com.opensource.i2pradio.ui.theme.radioString
import com.opensource.i2pradio.utils.LibraryLock

/** [folder] is null for the usual one. */
@Composable
internal fun RecordingsPage(model: SettingsModel, schedules: ScheduleModel, shell: SettingsShell, folder: String?) {
    val context = LocalContext.current
    val items by schedules.items.collectAsStateWithLifecycle()
    SettingsFrame(R.string.set_recordings, model, SettingsPage.RECORDINGS) {
        RecordingList(folder, items?.map { it.state })
        SectionTitle(radioString(R.string.schedule_channel_name), Modifier.padding(start = 6.dp, top = 20.dp, bottom = 10.dp))
        val planned = remember(items) { items?.let(::inOrder) }
        if (planned != null) {
            if (planned.isEmpty()) RadioText(radioString(R.string.sch_none), Modifier.padding(horizontal = 6.dp), color = RadioTheme.colors.ink2)
            else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (nextOf(planned) != null) WeekChart(planned, Modifier.padding(horizontal = 6.dp).padding(bottom = 6.dp))
                planned.forEach { ScheduleCard(it, planned, schedules, shell) }
                if (ScheduleRepository.needsEncryptionNote(context)) Note(radioString(R.string.schedule_encrypted_library_note), icon = RadioIcons.lock)
            }
        }
        SecondaryButton(radioString(R.string.sch_new), { shell.schedule(null) }, Modifier.fillMaxWidth().padding(top = 12.dp), RadioIcons.calendar)
        SectionTitle(radioString(R.string.set_while_playing), Modifier.padding(start = 6.dp, top = 20.dp, bottom = 2.dp))
        val all = stored(PreferencesHelper::isRecordAllStationsEnabled)
        val keep = stored(PreferencesHelper::isRecordAcrossStationsEnabled) || all
        SwitchLine(radioString(R.string.player_record_keep), keep, {
            PreferencesHelper.setRecordAcrossStations(context, it)
            if (!it) PreferencesHelper.setRecordAllStations(context, false)
        })
        if (keep) SwitchLine(
            radioString(R.string.player_record_all), all, { PreferencesHelper.setRecordAllStations(context, it) }, detail = radioString(R.string.player_record_all_detail)
        )
        if (stored(LibraryLock::isEncrypted)) ListLine(radioString(R.string.player_record_folder), Modifier.testTag("folder"), detail = radioString(R.string.rec_in_app))
        else ListLine(
            radioString(R.string.player_record_folder), Modifier.testTag("folder"),
            detail = folder?.let { foreign(it) } ?: radioString(R.string.settings_recording_directory_default), onClick = shell::pickRecordingFolder
        )
        if (folder != null && !stored(LibraryLock::isEncrypted)) ActionChip(radioString(R.string.player_record_folder_usual), shell::usualRecordingFolder)
    }
}
