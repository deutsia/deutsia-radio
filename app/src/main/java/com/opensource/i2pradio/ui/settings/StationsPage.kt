package com.opensource.i2pradio.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.Network
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.library.counted
import com.opensource.i2pradio.ui.parts.ListChoice
import com.opensource.i2pradio.ui.parts.ListLine
import com.opensource.i2pradio.ui.parts.Note
import com.opensource.i2pradio.ui.parts.PrimaryButton
import com.opensource.i2pradio.ui.parts.RadioIcons
import com.opensource.i2pradio.ui.theme.RadioText
import com.opensource.i2pradio.ui.theme.radioString
import com.opensource.i2pradio.util.StationImportExport.FileFormat
import java.util.Locale

@Composable
internal fun StationsPage(model: SettingsModel, shell: SettingsShell) = SettingsFrame(R.string.set_stations, model, SettingsPage.STATIONS) {
    ListLine(
        radioString(R.string.lib_import_file), detail = radioString(R.string.settings_import_from_file_description), icon = RadioIcons.import, onClick = shell::importFile
    )
    // Without the directory there is nothing to add them from.
    if (!stored(PreferencesHelper::isRadioRegistryApiDisabled)) listOf(Network.TOR to R.string.way_tor, Network.I2P to R.string.way_i2p).forEach { (network, name) ->
        ListLine(
            radioString(R.string.lib_add_all, radioString(name)), detail = radioString(R.string.lib_add_all_detail), icon = RadioIcons.plus,
            onClick = { shell.importNetwork(network) }
        )
    }
    ListLine(
        radioString(R.string.settings_export_stations), detail = radioString(R.string.settings_export_stations_description), icon = RadioIcons.export,
        onClick = { model.open(SettingsPage.EXPORT) }
    )
}

/** [stations] is null while the library is not open. */
@Composable
internal fun ExportPage(model: SettingsModel, shell: SettingsShell, stations: Int?) {
    var format by rememberSaveable { mutableStateOf(FileFormat.JSON) }
    SettingsFrame(R.string.settings_export_stations, model, SettingsPage.EXPORT) {
        RadioText(
            radioString(R.string.set_export_what, counted(R.plurals.lib_stations, stations ?: 0)), Modifier.padding(start = 6.dp, end = 6.dp, bottom = 12.dp)
        )
        Column(Modifier.selectableGroup()) {
            listOf(FileFormat.JSON, FileFormat.CSV, FileFormat.M3U, FileFormat.PLS).forEach {
                ListChoice(
                    it.extension.uppercase(Locale.ROOT), it == format, { format = it }, detail = radioString(
                        when (it) {
                            FileFormat.JSON -> R.string.set_export_json
                            FileFormat.CSV -> R.string.set_export_csv
                            else -> R.string.set_export_playlist
                        }
                    )
                )
            }
        }
        Note(radioString(R.string.set_export_warning), Modifier.padding(vertical = 14.dp), lead = radioString(R.string.set_export_warning_lead), warning = true)
        PrimaryButton(radioString(R.string.set_export_choose), { shell.pickExportFile(format) }, Modifier.fillMaxWidth(), enabled = stations != null)
    }
}
