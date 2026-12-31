package com.opensource.i2pradio.ui.alarm

import android.app.Application
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.opensource.i2pradio.R
import com.opensource.i2pradio.alarm.AlarmItem
import com.opensource.i2pradio.alarm.AlarmRepository
import com.opensource.i2pradio.recording.ScheduleNeed
import com.opensource.i2pradio.ui.LocaleHelper
import com.opensource.i2pradio.ui.library.Onward
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** The alarms, their list and the page for one of them. It outlives the screen when that is turned. */
class AlarmModel(private val app: Application) : AndroidViewModel(app) {
    private val repository = AlarmRepository(app)
    private val shown = MutableStateFlow<List<AlarmItem>?>(null)
    private var reading: Job? = null

    /** Null until the library is open. */
    val items: StateFlow<List<AlarmItem>?> = shown.asStateFlow()

    /** The list is open, perhaps under the page for one of them. */
    var listOpen by mutableStateOf(false)
        private set

    /** Null while the page is closed. */
    var form by mutableStateOf<AlarmForm?>(null)
        private set
    private var began: AlarmForm? = null
    val isOpen get() = listOpen || form != null

    /** Somebody has tried to save, so the page says what is missing. */
    var showsErrors by mutableStateOf(false)
        private set
    var asksToDiscard by mutableStateOf(false)
        private set

    /** What Android does not allow now. */
    var missing by mutableStateOf(emptyList<ScheduleNeed>())
        private set

    /** What the user is asked to allow, one after the other. */
    var asks by mutableStateOf(emptyList<ScheduleNeed>())
        private set
    var needsLibraryNote by mutableStateOf(false)
        private set
    private var saving: Job? = null

    private val saved = MutableStateFlow(false)
    /** The page was closed because it is saved. For the screen that is there then, which can be another one than began it. */
    val isSaved: StateFlow<Boolean> = saved.asStateFlow()

    /** What waits for the answer to the question about changes. Null: back to where the user came from. */
    var onward: Onward? = null

    /** Where the user came from, and goes back to. */
    var fromPlayer = false

    /** Something was open since the app started, so an older state of the screen knows less than this. */
    private var wasOpen = false

    /** After every login too: the list belongs to the library that was open when it was read. */
    fun libraryOpened() {
        reading?.cancel()
        reading = viewModelScope.launch { repository.observe().collect { shown.value = it } }
        look()
    }

    fun libraryLocked() {
        reading?.cancel()
        shown.value = null
    }

    /** The screen is seen again. Android does not tell when something was allowed or forbidden meanwhile. */
    fun resumed() = look()

    private fun look() {
        missing = repository.missing()
        asks = asks.filter { it in missing }
        needsLibraryNote = repository.needsLibraryNote()
    }

    /** The list. */
    fun open(fromPlayer: Boolean) {
        listOpen = true
        this.fromPlayer = fromPlayer
        form = null
        look()
        wasOpen = true
    }

    fun edit(form: AlarmForm) {
        this.form = form
        began = form
        showsErrors = false
        asksToDiscard = false
    }

    /** Not any more once it is being saved, that would be lost. */
    fun change(form: AlarmForm) {
        if (saving?.isActive != true) this.form = form
    }

    fun state(): ArrayList<String>? = if (!isOpen) null else arrayListOf("$listOpen").apply { form?.let { addAll(it.saved()) } }

    /** After the app was ended behind another one. */
    fun restore(saved: List<String>?, fromPlayer: Boolean) {
        if (wasOpen || saved == null) return
        open(fromPlayer)
        form = AlarmForm.restored(saved.drop(1))
        listOpen = saved[0].toBoolean()
        // Nobody knows any more whether it was changed.
        began = null
    }

    /** False if something stays open: the question about changes, or the list under the page. */
    fun askToClose(onward: Onward? = null): Boolean {
        this.onward = onward
        // It closes by itself in a moment.
        if (form != null && saving?.isActive == true) return false
        if (form != null && form != began) {
            asksToDiscard = onward != null || !asksToDiscard
            return false
        }
        return leave()
    }

    /** Closes the page, and the list too unless the user goes back to it. */
    fun leave(): Boolean {
        val toList = form != null && listOpen && onward == null
        form = null
        began = null
        showsErrors = false
        asksToDiscard = false
        if (!toList) listOpen = false
        return !toList
    }

    fun keepEditing() {
        asksToDiscard = false
        onward = null
    }

    /** Closes the page once it is saved, see [isSaved]. Then the user is asked for what is still missing. */
    fun save() {
        val form = form ?: return
        showsErrors = true
        if (form.lacksDays || form.stationId == 0L || saving?.isActive == true) return
        saving = viewModelScope.launch {
            // The page says so already.
            if (!repository.hasStation(form.stationId)) return@launch
            val done = repository.save(form.alarm())
            // Not another page that was opened since.
            if (this@AlarmModel.form == form) saved.value = true
            after(done.hasStation)
        }
    }

    /** The screen has shown that it is saved. */
    fun savedSeen() {
        saved.value = false
    }

    fun setEnabled(id: Long, isEnabled: Boolean) {
        viewModelScope.launch {
            val hasStation = repository.setEnabled(id, isEnabled)
            if (isEnabled) after(hasStation)
        }
    }

    fun delete(id: Long) {
        viewModelScope.launch {
            // Or it would come back.
            saving?.join()
            repository.delete(id)
        }
    }

    private fun after(hasStation: Boolean) {
        look()
        asks = missing
        if (!hasStation) Toast.makeText(app, LocaleHelper.applyLanguage(app).getString(R.string.alarm_not_copied), Toast.LENGTH_LONG).show()
    }

    /** The user has answered, whatever it was. It is asked again when the next one is saved. */
    fun asked() {
        asks = asks.drop(1)
    }
}
