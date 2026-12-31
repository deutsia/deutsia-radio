package com.opensource.i2pradio.ui

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import com.opensource.i2pradio.LateStart
import com.opensource.i2pradio.PlayIntentFactory
import com.opensource.i2pradio.RadioService
import com.opensource.i2pradio.data.RadioRepository
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.recording.RecordingSession
import com.opensource.i2pradio.ui.state.RadioStates
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Recording state to track the current recording status.
 * Survives configuration changes (e.g., screen rotation).
 */
data class RecordingState(
    val isRecording: Boolean = false,
    val startTimeMillis: Long = 0L,
    /** Which recording this is about, see [RecordingSession.id]. */
    val recordingId: Long = 0L
) {
    /**
     * The service says that recording [endedId] is over, or was refused. It can be
     * an earlier one that has just finished its file. If another recording is
     * running that this screen does not know about, show that one.
     */
    fun afterEnd(endedId: Long, runningId: Long = 0L, runningSince: Long = 0L): RecordingState = when {
        isRecording && endedId != recordingId -> this
        runningId != 0L && runningId != endedId -> RecordingState(true, runningSince, runningId)
        else -> RecordingState()
    }

    /** The service is making recording [runningId], perhaps since before this screen was opened. */
    fun whileRunning(runningId: Long, runningSince: Long): RecordingState =
        if (isRecording && recordingId == runningId) this else RecordingState(true, runningSince, runningId)
}

/**
 * Cover art update event - triggers UI refresh with cache invalidation
 */
data class CoverArtUpdate(
    val coverArtUri: String?,
    val stationId: Long = -1L,
    val timestamp: Long = System.currentTimeMillis() // For cache invalidation
)

class RadioViewModel(application: Application) : AndroidViewModel(application) {
    private val _currentStation = MutableLiveData<RadioStation?>()
    val currentStation: LiveData<RadioStation?> = _currentStation

    private val _isPlaying = MutableLiveData<Boolean>(false)
    val isPlaying: LiveData<Boolean> = _isPlaying

    private val _isBuffering = MutableLiveData<Boolean>(false)
    val isBuffering: LiveData<Boolean> = _isBuffering

    private val _recordingState = MutableLiveData(RecordingState())
    val recordingState: LiveData<RecordingState> = _recordingState

    // Cover art update event for real-time updates across all UI components
    private val _coverArtUpdate = MutableLiveData<CoverArtUpdate?>()
    val coverArtUpdate: LiveData<CoverArtUpdate?> = _coverArtUpdate

    private var syncJob: Job? = null

    // Here and not in a screen, which may not exist when a recording ends by itself.
    private val recordingReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val state = _recordingState.value ?: return
            _recordingState.value = state.afterEnd(
                endedId = intent?.getLongExtra(RadioService.EXTRA_RECORDING_ID, 0L) ?: return,
                runningId = intent.getLongExtra(RadioService.EXTRA_RUNNING_RECORDING_ID, 0L),
                runningSince = intent.getLongExtra(RadioService.EXTRA_RUNNING_RECORDING_SINCE, 0L)
            )
        }
    }

    init {
        val filter = IntentFilter().apply {
            addAction(RadioService.BROADCAST_RECORDING_ERROR)
            addAction(RadioService.BROADCAST_RECORDING_COMPLETE)
        }
        LocalBroadcastManager.getInstance(application).registerReceiver(recordingReceiver, filter)
    }

    override fun onCleared() {
        LocalBroadcastManager.getInstance(getApplication()).unregisterReceiver(recordingReceiver)
    }

    fun setCurrentStation(station: RadioStation?) {
        syncJob?.cancel()
        val previousStation = _currentStation.value
        _currentStation.value = station

        // Persist the current station to SharedPreferences
        // This ensures the UI can restore the station when MainActivity is recreated
        PreferencesHelper.saveCurrentStation(getApplication(), station)

        // Stop recording if station is cleared
        if (station == null && _recordingState.value?.isRecording == true) {
            stopRecording()
            return
        }

        // Check if we should stop recording when switching to a different station
        if (_recordingState.value?.isRecording == true && station != null && previousStation != null) {
            // Check if this is actually a different station (by URL since browse stations may have id=0)
            val isDifferentStation = if (station.id != 0L && previousStation.id != 0L) {
                station.id != previousStation.id
            } else {
                station.streamUrl != previousStation.streamUrl
            }

            if (isDifferentStation) {
                val app = getApplication<Application>()
                val recordAcrossStations = PreferencesHelper.isRecordAcrossStationsEnabled(app)
                val recordAllStations = PreferencesHelper.isRecordAllStationsEnabled(app)

                if (recordAllStations) {
                    // Switch the recording to the new stream (continue same file)
                    switchRecordingToStation(station)
                } else if (!recordAcrossStations) {
                    // Stop and save recording when switching stations
                    stopRecording()
                }
                // If recordAcrossStations is true but recordAllStations is false,
                // recording continues on the original stream (no action needed)
            }
        }
    }

    /**
     * Switch the recording to a new station's stream (for "Record All Stations" feature).
     * The recording continues in the same file with content from the new stream.
     */
    private fun switchRecordingToStation(station: RadioStation) {
        val app = getApplication<Application>()
        app.startService(PlayIntentFactory.switchRecording(app, station))
    }

    fun setPlaying(playing: Boolean) {
        _isPlaying.value = playing
    }

    fun setBuffering(buffering: Boolean) {
        _isBuffering.value = buffering
    }

    fun getCurrentStation(): RadioStation? = _currentStation.value

    /**
     * Sync the current station from a library id. Used when playback changes from
     * outside the app (e.g. skip on the lockscreen/notification) so the in-app UI
     * follows along.
     */
    fun syncCurrentStationById(stationId: Long) {
        loadStation(stationId) { setCurrentStation(it) }
    }

    /**
     * The last station, after the app was started. An encrypted library keeps it, so this
     * does nothing before the login and has to be called again after it.
     */
    fun restoreStation() {
        if (_currentStation.value != null) return
        val app = getApplication<Application>()
        PreferencesHelper.getCurrentStation(app)?.let {
            setCurrentStation(it)
            libraryChanged()
        } ?: syncCurrentStationById(PreferencesHelper.getCurrentStationId(app))
    }

    /** The library was locked and nothing plays. [restoreStation] brings it back after the login. */
    fun forgetStation() {
        syncJob?.cancel()
        PreferencesHelper.forgetHiddenStation()
        _currentStation.value = null
        _coverArtUpdate.value = null
    }

    /**
     * The app was opened while the service was already running, which may have gone on
     * to another station or a recording meanwhile. Only the screen is brought up to
     * date: unlike [setCurrentStation], this must not end or switch the recording.
     */
    fun syncWithService(stationId: Long, recording: RecordingSession?) {
        recording?.let {
            _recordingState.value = (_recordingState.value ?: RecordingState()).whileRunning(it.id, it.startedAtMillis)
        }
        loadStation(stationId) {
            _currentStation.value = it
            PreferencesHelper.saveCurrentStation(getApplication(), it)
        }
    }

    private fun loadStation(stationId: Long, onLoaded: (RadioStation) -> Unit) {
        if (stationId <= 0L) return
        syncJob?.cancel()
        if (_currentStation.value?.id == stationId) return
        syncJob = viewModelScope.launch {
            fromLibrary(stationId)?.let(onLoaded)
        }
    }

    private suspend fun fromLibrary(stationId: Long, streamUrl: String = "", uuid: String? = null): RadioStation? = withContext(Dispatchers.IO) {
        try {
            RadioRepository(getApplication()).findStation(stationId, streamUrl, uuid)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // An encrypted library is locked until the user has logged in.
            null
        }
    }

    /** The current station may have changed there, by an import or while this screen was closed. */
    fun libraryChanged() {
        val current = _currentStation.value ?: return
        viewModelScope.launch {
            val saved = fromLibrary(current.id, current.streamUrl, current.radioBrowserUuid) ?: return@launch
            val shown = _currentStation.value?.takeIf { it.id == current.id && (it.id > 0L || it.streamUrl == current.streamUrl) } ?: return@launch
            // Playing and sorting change these two, and nobody shows them here.
            if (shown.copy(lastPlayedAt = saved.lastPlayedAt, displayOrder = saved.displayOrder) != saved) onStationEdited(saved)
        }
    }

    /**
     * The user edited a library station. Without this, resuming it from the mini
     * player or Now Playing would still use its old address and proxy, and a
     * stream that is already running would keep the old route under the new label.
     * [formerUrl]: its address before that.
     */
    fun onStationEdited(station: RadioStation, formerUrl: String? = null) {
        if (station.id == 0L) return
        val app = getApplication<Application>()
        // Always: the service may be recording a station that is not the current one.
        try {
            app.startService(PlayIntentFactory.stationEdited(app, station, formerUrl))
        } catch (e: IllegalStateException) {
            // The app was left just now. [libraryChanged] finds the current station when it is back.
            return
        }
        val current = _currentStation.value ?: return
        // It can play without an id although it is in the library.
        if (current.id != station.id && (current.id > 0L || current.streamUrl != station.streamUrl && current.streamUrl != formerUrl)) return
        _currentStation.value = station
        PreferencesHelper.saveCurrentStation(app, station)
    }

    /**
     * What the service says that it plays. A station without an id can come from Android Auto, and
     * [syncCurrentStationById] cannot find it. The others are left to that, because it also decides
     * what a recording does then.
     */
    fun follow(station: RadioStation) {
        val current = _currentStation.value
        if (current == null || station.id <= 0L && current.streamUrl != station.streamUrl) _currentStation.value = station
    }

    /**
     * [station] came from a directory and is in the library now. If it is the current one, it plays on as before.
     * [former]: its id before it was deleted.
     */
    fun onStationSaved(station: RadioStation, former: Long = 0) {
        try {
            // Or the service would not know that a later edit of it is about what plays.
            getApplication<Application>().run { startService(PlayIntentFactory.stationSaved(this, station, former)) }
        } catch (e: IllegalStateException) {
            // The app was left just now. This comes again when it is back.
            return
        }
        val current = _currentStation.value ?: return
        if (current.streamUrl != station.streamUrl || current.id > 0L && current.id != former) return
        _currentStation.value = station
        PreferencesHelper.saveCurrentStation(getApplication(), station)
    }

    /**
     * The user started Tor to hear this station, by its address. It plays as soon as Tor runs, also
     * when the screen was turned meanwhile or InviZible lay over it. See [com.opensource.i2pradio.ui.state.torWish].
     */
    var waitingForTor by mutableStateOf<String?>(null)
        private set
    var torWasStarting = false
    var torStart: LateStart? = null
        private set

    fun waitForTor(streamUrl: String?) {
        torStart = streamUrl?.let { LateStart(getApplication()) }
        waitingForTor = streamUrl
        torWasStarting = false
    }

    /** The user has logged in, and the screen is only made anew. Gone with the app, unlike the saved state. */
    var staysUnlocked = false

    // What had ended before this screen was opened is no news.
    private var toldRecording = RadioStates.get(application).playback.value.lastRecording?.id

    /** True once for every recording that ended, also when the screen is made again. */
    fun isNewRecordingEnd(id: Long): Boolean = (id != toldRecording).also { toldRecording = id }

    /**
     * Update only the like state of the current station without triggering full UI refresh.
     * This prevents animations from firing when the user toggles like state.
     */
    fun updateCurrentStationLikeState(isLiked: Boolean) {
        _currentStation.value?.let { station ->
            // Create a copy with updated like state
            val updatedStation = station.copy(isLiked = isLiked)
            _currentStation.value = updatedStation
            // Persist the updated station
            PreferencesHelper.saveCurrentStation(getApplication(), updatedStation)
        }
    }

    /**
     * Update the cover art for the current station and notify all observers.
     * This triggers real-time updates across miniplayer, now playing, and station list.
     */
    fun updateCoverArt(coverArtUri: String?, stationId: Long = -1L) {
        // Update the current station's cover art if it matches
        _currentStation.value?.let { station ->
            if (stationId == -1L || station.id == stationId) {
                val updatedStation = station.copy(coverArtUri = coverArtUri)
                _currentStation.value = updatedStation
                // Persist the updated station
                PreferencesHelper.saveCurrentStation(getApplication(), updatedStation)
            }
        }
        // Trigger cover art update event for all observers
        _coverArtUpdate.value = CoverArtUpdate(coverArtUri, stationId)
    }

    /**
     * Clear the cover art update event after it has been handled.
     */
    fun clearCoverArtUpdate() {
        _coverArtUpdate.value = null
    }

    /**
     * Start recording the current station.
     * Communicates with RadioService to handle the actual file I/O.
     * @return true if recording started, false if no station is playing
     */
    fun startRecording(): Boolean {
        val station = _currentStation.value ?: return false

        val id = RecordingSession.newId()
        _recordingState.value = RecordingState(
            isRecording = true,
            startTimeMillis = System.currentTimeMillis(),
            recordingId = id
        )

        // Send recording intent to service
        val intent = Intent(getApplication(), RadioService::class.java).apply {
            action = RadioService.ACTION_START_RECORDING
            putExtra(PlayIntentFactory.STATION_NAME, station.name)
            putExtra(RadioService.EXTRA_RECORDING_ID, id)
        }
        getApplication<Application>().startService(intent)

        return true
    }

    /**
     * Stop the current recording.
     * Communicates with RadioService to finalize the file.
     */
    fun stopRecording() {
        if (_recordingState.value?.isRecording != true) return

        _recordingState.value = RecordingState()

        // Send stop recording intent to service
        val intent = Intent(getApplication(), RadioService::class.java).apply {
            action = RadioService.ACTION_STOP_RECORDING
        }
        getApplication<Application>().startService(intent)
    }

    /**
     * Get the recording elapsed time in milliseconds.
     * Returns 0 if not recording.
     */
    fun getRecordingElapsedTime(): Long {
        val state = _recordingState.value ?: return 0L
        return if (state.isRecording) {
            System.currentTimeMillis() - state.startTimeMillis
        } else {
            0L
        }
    }
}