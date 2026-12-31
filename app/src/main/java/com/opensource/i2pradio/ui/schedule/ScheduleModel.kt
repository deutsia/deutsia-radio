package com.opensource.i2pradio.ui.schedule

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.data.ScheduledRecording
import com.opensource.i2pradio.recording.RecordingScheduler
import com.opensource.i2pradio.recording.ScheduleAccess
import com.opensource.i2pradio.recording.ScheduleItem
import com.opensource.i2pradio.recording.ScheduleNeed
import com.opensource.i2pradio.recording.ScheduleRepository
import com.opensource.i2pradio.ui.library.Onward
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What screens with scheduled recordings ask of the app around them. */
interface ScheduleShell {
    /** Opens the page for a new one. [station] has to be in the library. */
    fun schedule(station: RadioStation?)
    fun edit(schedule: ScheduleItem)
    /** Lets Android ask, or opens the screen of the phone where it can be allowed. */
    fun allow(need: ScheduleNeed)
}

/** The scheduled recordings, and the page for one of them. It outlives the screen when that is turned. */
class ScheduleModel(private val app: Application) : AndroidViewModel(app) {
    private val repository = ScheduleRepository(app)
    private val shown = MutableStateFlow<List<ScheduleItem>?>(null)
    private var reading: Job? = null

    /** Null until the library is open. */
    val items: StateFlow<List<ScheduleItem>?> = shown.asStateFlow()

    /** What Android does not allow now. */
    var missing by mutableStateOf(emptyList<ScheduleNeed>())
        private set

    /** What the user is asked to allow, one after the other. */
    var asks by mutableStateOf(emptyList<ScheduleNeed>())
        private set

    /** The library has a change that the alarms do not know. */
    var isNotSynced by mutableStateOf(false)
        private set

    /** Null while the page is closed. */
    var form by mutableStateOf<ScheduleForm?>(null)
        private set
    private var began: ScheduleForm? = null

    /** Only after somebody has tried to save. */
    var errors by mutableStateOf(emptyMap<ScheduleField, Int>())
        private set
    var asksToDiscard by mutableStateOf(false)
        private set
    /** The names of the stations that are recorded at the same time as this one. */
    var overlaps by mutableStateOf(emptyList<String>())
        private set
    private var comparing: Job? = null
    private var saving: Job? = null

    private val saved = MutableStateFlow(false)
    /** The page was closed because it is saved. For the screen that is there then, which can be another one than began it. */
    val isSaved: StateFlow<Boolean> = saved.asStateFlow()

    /** Something was open since the app started, so an older state of the screen knows less than this. */
    private var wasOpen = false

    /** What waits for the answer to the question about changes. Null: back to where the user came from. */
    var onward: Onward? = null

    /** Where the user came from, and goes back to. */
    var fromPlayer = false

    /** After every login too: the list belongs to the library that was open when it was read. */
    fun libraryOpened() {
        reading?.cancel()
        reading = viewModelScope.launch { repository.observeItems().collect { shown.value = it } }
        compare()
    }

    fun libraryLocked() {
        reading?.cancel()
        comparing?.cancel()
        shown.value = null
        overlaps = emptyList()
    }

    /** The screen is seen again. Android does not tell when something was allowed or forbidden meanwhile. */
    fun resumed() {
        RecordingScheduler.refresh(app)
        look()
    }

    private fun look() {
        missing = ScheduleAccess.missing(app)
        asks = asks.filter { it in missing }
    }

    fun open(form: ScheduleForm, fromPlayer: Boolean = false) {
        this.form = form
        this.fromPlayer = fromPlayer
        wasOpen = true
        began = form
        errors = emptyMap()
        asksToDiscard = false
        look()
        compare()
    }

    /** After the app was ended behind another one. */
    fun restore(saved: List<String>?, fromPlayer: Boolean) {
        if (wasOpen || saved == null) return
        open(ScheduleForm.restored(saved) ?: return, fromPlayer)
        // Nobody knows any more whether it was changed.
        began = null
    }

    fun change(form: ScheduleForm) {
        this.form = form
        if (errors.isNotEmpty()) errors = form.errors(System.currentTimeMillis()).let { now -> errors.filter { (field, text) -> now[field] == text } }
        compare()
    }

    private fun compare() {
        comparing?.cancel()
        val form = form
        if (form == null || !form.isEnabled || form.errors(System.currentTimeMillis()).keys.any { it != ScheduleField.STATION } || RadioDatabase.isLocked(app)) {
            overlaps = emptyList()
            return
        }
        comparing = viewModelScope.launch {
            overlaps = withContext(Dispatchers.IO) { attempt { repository.overlaps(form.recording()) } }.orEmpty().map(::nameOf).distinct()
        }
    }

    fun nameOf(schedule: ScheduledRecording) = shown.value?.firstOrNull { it.schedule.id == schedule.id }?.stationName ?: schedule.stationName

    /** Null if the library was closed meanwhile. */
    private suspend fun <T> attempt(what: suspend () -> T): T? = try {
        what()
    } catch (e: CancellationException) {
        if (RadioDatabase.isLocked(app)) null else throw e
    } catch (_: IllegalStateException) {
        null
    }

    /** False if the page stays open because of a question. */
    fun askToClose(onward: Onward? = null): Boolean {
        this.onward = onward
        if (form == null) return true
        if (form == began) {
            close()
            return true
        }
        asksToDiscard = onward != null || !asksToDiscard
        return false
    }

    fun keepEditing() {
        asksToDiscard = false
        onward = null
    }

    fun close() {
        form = null
        began = null
        errors = emptyMap()
        overlaps = emptyList()
        asksToDiscard = false
    }

    /** Closes the page once it is saved, see [isSaved]. Then the user is asked for what is still missing. */
    fun save() {
        val form = form ?: return
        errors = form.errors(System.currentTimeMillis())
        if (errors.isNotEmpty() || saving?.isActive == true) return
        saving = viewModelScope.launch {
            // Locked meanwhile: the page is still there after the login.
            if (form.isEnabled && !(attempt { repository.hasStation(form.stationId) } ?: return@launch)) {
                errors = mapOf(ScheduleField.STATION to R.string.sch_station_gone)
                return@launch
            }
            val done = attempt { repository.save(form.recording()) } ?: return@launch
            close()
            saved.value = true
            after(done.isSynced, asks = form.isEnabled)
        }
    }

    /** The screen has shown that it is saved. */
    fun savedSeen() {
        saved.value = false
    }

    fun setEnabled(id: Long, isEnabled: Boolean) = run(asks = isEnabled) { repository.setEnabled(id, isEnabled) }
    fun delete(id: Long) = run { repository.delete(id) }
    fun syncAgain() = run { repository.sync() }

    private fun run(asks: Boolean = false, change: suspend () -> Boolean) {
        viewModelScope.launch { attempt { change() }?.let { after(it, asks) } }
    }

    private fun after(isSynced: Boolean, asks: Boolean) {
        isNotSynced = !isSynced
        look()
        if (asks) this.asks = missing
    }

    fun leaveNotSynced() {
        isNotSynced = false
    }

    /** The user has answered, whatever it was. It is asked again when the next one is saved. */
    fun asked() {
        asks = asks.drop(1)
    }
}
