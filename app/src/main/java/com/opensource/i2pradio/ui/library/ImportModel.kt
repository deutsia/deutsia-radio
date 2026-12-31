package com.opensource.i2pradio.ui.library

import android.app.Application
import android.content.res.Resources
import android.net.Uri
import android.util.Log
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.Network
import com.opensource.i2pradio.data.RadioRepository
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.data.radioregistry.RadioRegistryRepository
import com.opensource.i2pradio.data.radioregistry.RadioRegistryResult
import com.opensource.i2pradio.ui.parts.Note
import com.opensource.i2pradio.ui.parts.PrimaryButton
import com.opensource.i2pradio.ui.parts.RadioIcons
import com.opensource.i2pradio.ui.parts.RadioSheet
import com.opensource.i2pradio.ui.parts.SecondaryButton
import com.opensource.i2pradio.ui.parts.SwitchLine
import com.opensource.i2pradio.ui.showToast
import com.opensource.i2pradio.ui.theme.RadioText
import com.opensource.i2pradio.ui.theme.radioString
import com.opensource.i2pradio.util.StationImportExport
import com.opensource.i2pradio.util.appScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface Import {
    /** [network] is null for a file. */
    data class Reading(val network: Network?) : Import
    data class Failed(val text: String) : Import
    class Found(val network: Network?, val stations: List<RadioStation>, val format: String, val warnings: List<String>) : Import

    /** All [existing] stations would go. */
    class Replace(val found: Found, val existing: Int) : Import
}

/** Stations from a file or from the directory of Tor and I2P stations, from the library and from the settings. */
class ImportModel(private val app: Application) : AndroidViewModel(app) {
    var state by mutableStateOf<Import?>(null)
        private set
    private var job: Job? = null

    fun close() {
        job?.cancel()
        state = null
    }

    /** Does not need the library, which may be locked again when the picker has closed. */
    fun read(uri: Uri, texts: Resources) = load(null, texts) {
        val read = StationImportExport.importFromUri(app, uri)
        if (read.stations.isEmpty()) Import.Failed(read.errors.joinToString("\n").ifEmpty { texts.getString(R.string.no_stations_in_file) })
        else Import.Found(null, read.stations, read.format?.displayName ?: texts.getString(R.string.format_unknown), read.errors)
    }

    fun download(network: Network, texts: Resources) = load(network, texts) {
        val directory = RadioRegistryRepository(app)
        val name = texts.getString(network.word)
        when (val answer = if (network == Network.TOR) directory.downloadAllTorStations() else directory.downloadAllI2pStations()) {
            is RadioRegistryResult.Success ->
                if (answer.data.isEmpty()) Import.Failed(texts.getString(R.string.no_stations_found_in_list, name))
                else Import.Found(network, answer.data.map { it.toRadioStation() }, name, emptyList())
            else -> Import.Failed(texts.getString(R.string.failed_to_fetch_stations, name))
        }
    }

    private fun load(network: Network?, texts: Resources, read: suspend () -> Import) {
        job?.cancel()
        state = Import.Reading(network)
        job = viewModelScope.launch {
            state = withContext(Dispatchers.IO) {
                try {
                    read()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Import.Failed(texts.getString(R.string.import_error_message, e.message))
                }
            }
        }
    }

    fun askToReplace(found: Import.Found) {
        job = viewModelScope.launch { state = Import.Replace(found, RadioRepository(app).getAllStationsSync().size) }
    }

    /** Goes on if the screen goes. */
    fun add(found: Import.Found, replace: Boolean, texts: Resources) {
        state = null
        val library = RadioRepository(app)
        appScope.launch {
            var failed = false
            val message = try {
                val added = library.importStations(found.stations, replace)
                val skipped = found.stations.size - added
                if (skipped > 0) texts.getString(R.string.imported_stations_with_skipped, added, skipped)
                else texts.getString(R.string.imported_stations_success, added)
            } catch (e: Exception) {
                // A library that was closed meanwhile also throws a CancellationException. Nobody may miss that.
                currentCoroutineContext().ensureActive()
                Log.e("ImportModel", "Import failed, the library is unchanged: ${e.javaClass.simpleName}")
                failed = true
                texts.getString(R.string.import_error_message, e.message)
            }
            showToast(app, message, isFailure = failed)
        }
    }
}

@Composable
fun ImportSheets(model: ImportModel) {
    val texts = LocalContext.current.resources
    val close = model::close
    when (val state = model.state) {
        null -> Unit
        is Import.Reading -> RadioSheet(titleOf(state.network), close) {
            RadioText(
                radioString(if (state.network == null) R.string.lib_import_reading else R.string.lib_import_loading),
                Modifier.padding(bottom = 16.dp).semantics { liveRegion = LiveRegionMode.Polite }
            )
            SecondaryButton(radioString(R.string.button_cancel), close, Modifier.fillMaxWidth())
        }
        is Import.Failed -> RadioSheet(radioString(R.string.dialog_import_failed), close) {
            RadioText(state.text, Modifier.padding(bottom = 16.dp))
            PrimaryButton(radioString(R.string.button_ok), close, Modifier.fillMaxWidth())
        }
        is Import.Found -> RadioSheet(titleOf(state.network), close) {
            var replace by remember(state) { mutableStateOf(false) }
            RadioText(
                counted(R.plurals.lib_stations, state.stations.size) + if (state.network == null) radioString(R.string.list_separator) + state.format else "",
                Modifier.padding(bottom = 8.dp)
            )
            if (state.warnings.isNotEmpty()) Note(
                state.warnings.take(3).joinToString("\n") +
                    if (state.warnings.size > 3) "\n" + radioString(R.string.more_warnings, state.warnings.size - 3).trim() else "",
                Modifier.padding(bottom = 8.dp), warning = true
            )
            // The lists of the directory are only ever added.
            if (state.network == null) SwitchLine(
                radioString(R.string.import_replace_existing), replace, { replace = it }, detail = radioString(R.string.import_replace_hint)
            )
            PrimaryButton(
                radioString(R.string.button_import), { if (replace) model.askToReplace(state) else model.add(state, false, texts) },
                Modifier.fillMaxWidth().padding(top = 8.dp), RadioIcons.import
            )
        }
        is Import.Replace -> RadioSheet(radioString(R.string.import_replace_confirm_title), close) {
            RadioText(radioString(R.string.import_replace_confirm_message, state.existing), Modifier.padding(bottom = 16.dp))
            RedButton(radioString(R.string.button_replace_and_import), null) { model.add(state.found, true, texts) }
            SecondaryButton(radioString(R.string.button_cancel), close, Modifier.fillMaxWidth().padding(top = 10.dp))
        }
    }
}

@Composable
private fun titleOf(network: Network?) =
    if (network == null) radioString(R.string.dialog_import_stations) else radioString(R.string.lib_add_all, radioString(network.word))
