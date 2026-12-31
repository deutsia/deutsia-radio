package com.opensource.i2pradio.ui.library

import android.app.Application
import android.content.res.Resources
import android.net.Uri
import android.util.Log
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.data.RadioRepository
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.data.RadioStationPasswordHelper
import com.opensource.i2pradio.ui.LocaleHelper
import com.opensource.i2pradio.ui.PasswordQuestion
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.schedule.ScheduleForm
import com.opensource.i2pradio.ui.shell.Tab
import com.opensource.i2pradio.ui.showToast
import com.opensource.i2pradio.util.appScope
import com.opensource.i2pradio.utils.OldSettings
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Where the user goes when the page for a station is left. */
sealed interface Onward {
    /** [section] is one of the settings. */
    data class Place(val tab: Tab, val section: String? = null) : Onward

    /** [station] is null for a new one. */
    data class Edit(val station: RadioStation?, val fromPlayer: Boolean) : Onward

    data class Schedule(val form: ScheduleForm, val fromPlayer: Boolean) : Onward

    /** The list of them. */
    data class Alarms(val fromPlayer: Boolean) : Onward
}

/** The page for one station. It outlives the screen when that is turned. */
class EditorModel(private val app: Application) : AndroidViewModel(app) {
    /** Null while the page is closed. */
    var form by mutableStateOf<StationForm?>(null)
        private set

    /** What the page began with. */
    private var began: StationForm? = null

    /** Only after somebody has tried to save. */
    var errors by mutableStateOf(emptyMap<FormField, Int>())
        private set

    /** Counted, because the page goes to the first error again with every try. */
    var tries by mutableStateOf(0)
        private set
    var asksToDiscard by mutableStateOf(false)
        private set

    /** What waits for the answer to that. Null: back to where the user came from. */
    var onward: Onward? = null

    /** Where the user came from, and goes back to. */
    var fromPlayer = false

    /** The password was changed on this page. Only that is saved with the screen, not the password. */
    var isPasswordTyped = false
        private set

    /** It was typed before the app was ended, and has to be typed again. */
    var isPasswordLost by mutableStateOf(false)
        private set

    /** The user has tried to save without it. The next time the station is saved like that. */
    private var isPasswordAsked = false

    /** The picture that is being copied for this page. */
    private var copying: Deferred<String?>? = null

    /** By station: what still brings a picture to one that was saved. */
    private val coming = ConcurrentHashMap<Long, Job>()

    private val torOfApp get() = PreferencesHelper.isEmbeddedTorEnabled(app)

    /** [station] is null for a new one. */
    fun open(resources: Resources, station: RadioStation?, fromPlayer: Boolean = false) {
        begin(
            if (station == null) StationForm()
            else StationForm.of(station, RadioStationPasswordHelper.getPasswordOrNull(app, station))
                .let { it.copy(genre = it.genre.ifEmpty { null }?.let(resources::genreName).orEmpty()) }
        )
        this.fromPlayer = fromPlayer
        began = form
    }

    private fun begin(form: StationForm) {
        this.form = form
        errors = emptyMap()
        tries = 0
        asksToDiscard = false
        isPasswordTyped = false
        isPasswordLost = false
        isPasswordAsked = false
        dropPicture()
    }

    /** After the app was ended behind another one, such as the one that shows pictures. */
    fun restore(saved: List<String>?, fromPlayer: Boolean, isPasswordTyped: Boolean) {
        if (form != null || saved == null) return
        begin(StationForm.restored(saved) ?: return)
        this.fromPlayer = fromPlayer
        if (isPasswordTyped) {
            this.isPasswordTyped = true
            isPasswordLost = true
            // Not null: the stored one may be for another proxy.
            form = form?.copy(password = "")
        }
        libraryOpened()
    }

    /** The password was not in the saved state. */
    fun libraryOpened() {
        val waiting = form?.takeIf { !it.isNew && it.password == null } ?: return
        if (RadioDatabase.isLocked(app)) return
        viewModelScope.launch {
            val station = withContext(Dispatchers.IO) { runCatching { RadioRepository(app).getStationById(waiting.id) }.getOrNull() } ?: return@launch
            val password = RadioStationPasswordHelper.getPasswordOrNull(app, station)
            form = form?.let { if (it.id == waiting.id && it.password == null) it.copy(password = password) else it }
        }
    }

    fun change(form: StationForm) {
        if (form.password != this.form?.password) {
            isPasswordTyped = true
            isPasswordLost = false
        }
        if (form.cover != this.form?.cover) dropPicture()
        this.form = form
        // An error goes when it is corrected. New ones wait for the next try.
        if (errors.isNotEmpty()) errors = form.errors(torOfApp).let { now -> errors.filter { (field, text) -> now[field] == text } }
    }

    /** False if the page stays open because of a question. */
    fun askToClose(onward: Onward? = null): Boolean {
        this.onward = onward
        if (form == null) return true
        if (form == began || began == null && form?.isNew == true && form?.copy(chosen = null) == StationForm()) {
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
        asksToDiscard = false
        dropPicture()
    }

    private fun dropPicture() {
        copying?.cancel()
        copying = null
    }

    /**
     * Shows what has to be corrected. Without errors the page is closed, and [onSaved] gets what is in the library then.
     * A station that was deleted meanwhile does not come back as a new one, without its heart and its history: [onGone].
     */
    fun save(resources: Resources, onGone: () -> Unit, onSaved: (RadioStation) -> Unit) {
        val form = form ?: return
        val torOfApp = torOfApp
        errors = form.errors(torOfApp)
        if (errors.isEmpty() && isPasswordLost && !isPasswordAsked && form.way == ProxyType.CUSTOM) {
            isPasswordAsked = true
            errors = mapOf(FormField.PASSWORD to R.string.auth_enter_password)
        }
        tries++
        if (errors.isNotEmpty()) return
        val written = form.copy(genre = form.genre.trim().ifEmpty { null }?.let(resources::genreToWrite).orEmpty())
        val repository = RadioRepository(app)
        val isCoverUntouched = form.cover == form.wasCover
        val picture = copying
        copying = null
        // This one was chosen later.
        if (picture != null) coming.remove(form.id)?.cancel()
        close()
        // Not in this page's scope, which can end now.
        appScope.launch {
            var isPasswordMissing = false
            val saved = writing.withLock {
                // As it is now: it may have been liked or moved since the page was opened, or a picture came.
                val now = if (written.isNew) null else repository.getStationById(written.id) ?: return@launch withContext(Dispatchers.Main) { onGone() }
                val station = (if (now != null && isCoverUntouched) written.copy(cover = now.coverArtUri.orEmpty()) else written).applyTo(now, torOfApp).let {
                    if (it.getProxyTypeEnum() != ProxyType.CUSTOM) it.copy(proxyPassword = "")
                    else if (written.password == null) it
                    else try {
                        RadioStationPasswordHelper.withNewPassword(app, it, written.password)
                    } catch (e: OldSettings.UnreadableException) {
                        Log.e("EditorModel", "The password can't be saved", e)
                        isPasswordMissing = true
                        // The rest is saved. The old password is not for another proxy.
                        if (it.proxyHost == now?.proxyHost && it.proxyPort == now.proxyPort) it else it.copy(proxyPassword = "")
                    }
                }
                if (now == null) station.copy(id = repository.insertStation(station)) else station.also { repository.updateStation(it) }
            }
            withContext(Dispatchers.Main) { onSaved(saved) }
            if (picture != null) coming[saved.id] = appScope.launch { addPicture(saved, picture, onSaved) }
            if (isPasswordMissing) PasswordQuestion.notSaved(app) { addPassword(repository, saved, written.password.orEmpty(), onSaved) }
        }
    }

    /** The station was saved while it was still copied. Not if it has another one meanwhile. */
    private suspend fun addPicture(saved: RadioStation, picture: Deferred<String?>, onSaved: (RadioStation) -> Unit) {
        val copy = picture.await() ?: return tellNoPicture()
        while (true) {
            // The app may have been left, which locks an encrypted library. The changes also tell when it is open again.
            RadioDatabase.changes.onSubscription { emit(Unit) }.first { !RadioDatabase.isLocked(app) }
            var library: RadioDatabase? = null
            try {
                library = RadioDatabase.getDatabase(app)
                val repository = RadioRepository(app)
                val station = writing.withLock {
                    repository.getStationById(saved.id)?.takeIf { it.coverArtUri == saved.coverArtUri || it.coverArtUri == copy }
                        ?.copy(coverArtUri = copy)?.also { repository.updateStation(it) }
                }
                // Closed meanwhile: it may be lost without any error.
                if (!RadioDatabase.isOpen(library)) continue
                if (station != null) withContext(Dispatchers.Main) { onSaved(station) }
                return
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                if (library == null || !RadioDatabase.isOpen(library)) continue
                Log.e("EditorModel", "The picture can't be saved", e)
                return tellNoPicture()
            }
        }
    }

    private suspend fun tellNoPicture() =
        showToast(app, LocaleHelper.applyLanguage(app).getString(R.string.error_import_image_failed), Toast.LENGTH_LONG, isFailure = true)

    /** The station was saved without it. Not if it has another proxy meanwhile, because the password is not for that one. */
    private suspend fun addPassword(repository: RadioRepository, saved: RadioStation, password: String, onSaved: (RadioStation) -> Unit): Boolean {
        fun RadioStation.proxy() = listOf(proxyType, proxyHost, proxyPort, proxyUsername)
        val now = repository.getStationById(saved.id)?.takeIf { it.proxy() == saved.proxy() } ?: return true
        val station = try {
            withContext(Dispatchers.IO) { RadioStationPasswordHelper.withNewPassword(app, now, password) }
        } catch (e: OldSettings.UnreadableException) {
            Log.e("EditorModel", "The password can't be saved", e)
            return false
        }
        repository.updateStation(station)
        withContext(Dispatchers.Main) { onSaved(station) }
        return true
    }

    /**
     * Pickers lend a picture only until the app is ended, so it is copied. Pictures that no station
     * uses any more are left where they are, as they always were.
     */
    fun useImage(uri: Uri) {
        dropPicture()
        // Not in this page's scope: the station can be saved before the picture is there.
        val picture = appScope.async(Dispatchers.IO) { copyOf(uri) }
        copying = picture
        viewModelScope.launch {
            val copy = picture.await()
            // The page was closed, saved or changed.
            if (copying !== picture) return@launch
            copying = null
            if (copy == null) errors = errors + (FormField.COVER to R.string.error_import_image_failed)
            else {
                errors = errors - FormField.COVER
                form = form?.copy(cover = copy)
            }
        }
    }

    private fun copyOf(uri: Uri): String? = try {
        app.contentResolver.openInputStream(uri)?.use { it.readBytes() }?.let { bytes ->
            val type = when (app.contentResolver.getType(uri)?.lowercase()) {
                "image/png" -> "png"
                "image/jpeg", "image/jpg" -> "jpg"
                "image/gif" -> "gif"
                "image/webp" -> "webp"
                else -> "img"
            }
            val file = File(File(app.filesDir, "imported_covers").apply { mkdirs() }, "${UUID.randomUUID()}.$type")
            file.writeBytes(bytes)
            Uri.fromFile(file).toString()
        }
    } catch (e: Exception) {
        Log.w("EditorModel", "Picture not read", e)
        null
    }

    private companion object {
        /** Whoever writes a station reads all of it first, and nothing may come between. */
        val writing = Mutex()
    }
}
