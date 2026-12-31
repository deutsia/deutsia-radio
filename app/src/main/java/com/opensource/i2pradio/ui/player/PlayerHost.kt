package com.opensource.i2pradio.ui.player

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.PersistableBundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import com.opensource.i2pradio.MainActivity
import com.opensource.i2pradio.PlayIntentFactory
import com.opensource.i2pradio.R
import com.opensource.i2pradio.RadioService
import com.opensource.i2pradio.audio.EqualizerManager
import com.opensource.i2pradio.auto.AndroidAutoProxyHttp
import com.opensource.i2pradio.data.RadioRepository
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.data.StationSource
import com.opensource.i2pradio.playback.TrackPictures
import com.opensource.i2pradio.recording.RecordingStorage
import com.opensource.i2pradio.recording.ScheduleState
import com.opensource.i2pradio.tor.TorManager.TorState
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.RadioViewModel
import com.opensource.i2pradio.ui.alarm.AlarmModel
import com.opensource.i2pradio.ui.library.LibraryChoice
import com.opensource.i2pradio.ui.parts.LocalLogoRoute
import com.opensource.i2pradio.ui.parts.LogoColors
import com.opensource.i2pradio.ui.parts.SecondaryButton
import com.opensource.i2pradio.ui.parts.SectionTitle
import com.opensource.i2pradio.ui.parts.SongArt
import com.opensource.i2pradio.ui.parts.StationArt
import com.opensource.i2pradio.ui.parts.aboutStation
import com.opensource.i2pradio.ui.schedule.ScheduleLine
import com.opensource.i2pradio.ui.schedule.ScheduleModel
import com.opensource.i2pradio.ui.schedule.ScheduleShell
import com.opensource.i2pradio.ui.schedule.WeekChart
import com.opensource.i2pradio.ui.state.Phase
import com.opensource.i2pradio.ui.state.PlaybackUiState
import com.opensource.i2pradio.ui.state.RadioStates
import com.opensource.i2pradio.ui.state.RecordLook
import com.opensource.i2pradio.ui.state.RouteUiState
import com.opensource.i2pradio.ui.state.Say
import com.opensource.i2pradio.ui.state.StripAction
import com.opensource.i2pradio.ui.state.TorWish
import com.opensource.i2pradio.ui.state.lengthText
import com.opensource.i2pradio.ui.state.playerUi
import com.opensource.i2pradio.ui.state.torWish
import com.opensource.i2pradio.ui.state.waitsForTor
import com.opensource.i2pradio.ui.theme.StationColor
import com.opensource.i2pradio.ui.theme.radioString
import com.opensource.i2pradio.util.queueAround
import com.opensource.i2pradio.utils.LibraryLock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class PlayerSheet { SLEEP, SOUND, RECORD }

/** What the player needs from the screen that it lies on. */
interface PlayerShell : ScheduleShell {
    val schedules: ScheduleModel
    val alarms: AlarmModel
    /** The list of alarms. */
    fun openAlarms()
    val radio: RadioService?
    fun closePlayer()
    /** The user plays or stops something, so nothing else may start by itself any more. */
    fun chosen()
    fun openRoute()
    fun act(action: StripAction)
    fun edit(station: RadioStation)
    fun find()
    fun dismissRadio()
    fun pickRecordingFolder()
    fun usualRecordingFolder()
    /** Records if the user allows it. */
    fun askForStorage()
}

/** Joins the player to the radio, the library and the settings. The screen itself is [PlayerScreen]. */
class PlayerHost(private val activity: AppCompatActivity, private val viewModel: RadioViewModel, private val shell: PlayerShell) {
    private val states = RadioStates.get(activity)

    var sheet by mutableStateOf<PlayerSheet?>(null)

    /** What the dial turns through. The current station is always in it. */
    private var queue by mutableStateOf(emptyList<RadioStation>())

    private var changes by mutableIntStateOf(0)

    /** The question belongs to the station that plays, and goes with it. */
    private var pending by mutableStateOf<Pair<RadioStation?, RadioStation>?>(null)
    private var hint by mutableStateOf(!PreferencesHelper.wasDialTurned(activity))

    init {
        activity.lifecycleScope.launch {
            activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { playWhenTorRuns() }
                launch { states.playback.collect(::tellHowARecordingEnded) }
            }
        }
    }

    private val repository get() = RadioRepository(activity)

    fun play(station: RadioStation) {
        shell.chosen()
        viewModel.waitForTor(null)
        pending = null
        viewModel.setCurrentStation(station)
        ContextCompat.startForegroundService(activity, PlayIntentFactory.play(activity, station))
    }

    private fun stop() {
        shell.chosen()
        viewModel.waitForTor(null)
        tell(RadioService.ACTION_STOP)
    }

    private fun tell(action: String, extras: Intent.() -> Unit = {}) {
        activity.startService(Intent(activity, RadioService::class.java).setAction(action).apply(extras))
    }

    /** Also for a tap on the strip of the player. */
    private fun fix(action: StripAction, station: RadioStation?) = when (action) {
        StripAction.TRY_AGAIN -> station?.let(::play) ?: Unit
        StripAction.NEXT_STATION -> skip(1)
        StripAction.START_TOR -> {
            shell.act(action)
            if (station != null && states.route.value.waitsForTor()) viewModel.waitForTor(station.streamUrl)
            Unit
        }
        else -> shell.act(action)
    }

    /** Exactly the station that the button names. */
    private fun skip(by: Int) {
        val current = queue.indexOfFirst { it.isSameAs(states.playback.value.station) }
        if (queue.size > 1) play(queue[(current + by).mod(queue.size)])
    }

    private suspend fun playWhenTorRuns() {
        combine(states.playback, states.route) { playback, route -> playback to route }.collect { (playback, route) ->
            val wanted = viewModel.waitingForTor ?: return@collect
            if (route.tor == TorState.STARTING) viewModel.torWasStarting = true
            when (torWish(wanted, viewModel.torWasStarting, playback, route)) {
                TorWish.WAITS -> Unit
                TorWish.PLAYS ->
                    if (viewModel.torStart?.run { otherMusicBegan() || headphonesGone() } == true) viewModel.waitForTor(null)
                    else playback.station?.let(::play)
                TorWish.ENDS -> viewModel.waitForTor(null)
            }
        }
    }

    /** Every recording tells once how it ended, also when nobody was looking then. */
    private fun tellHowARecordingEnded(playback: PlaybackUiState) {
        val end = playback.lastRecording ?: return
        if (!viewModel.isNewRecordingEnd(end.id)) return
        val length = lengthText(end.lengthMillis)
        val error = end.error
        // Only the good news can be switched off.
        if (error == null && PreferencesHelper.isToastMessagesDisabled(activity)) return
        val text = when {
            end.files.isEmpty() && error != null -> activity.getString(
                R.string.recording_failed, activity.getString(error.messageId, *listOfNotNull(error.detail).toTypedArray())
            )
            end.files.isEmpty() -> return
            error != null -> activity.getString(R.string.player_record_cut_short, end.stationName, length)
            else -> activity.getString(R.string.player_record_saved, end.stationName, length)
        }
        Toast.makeText(activity, text, Toast.LENGTH_LONG).show()
    }

    private fun question() = pending?.takeIf { (from, _) -> from.isSameAs(states.playback.value.station) }?.second

    val asks get() = question() != null

    /** Tells when a question comes and when it goes, also with the station it belongs to. */
    val asking: Flow<Boolean> = combine(snapshotFlow { pending }, states.playback) { _, _ -> asks }.distinctUntilChanged()

    /** Back takes the question away before it closes the player. */
    fun goBack(): Boolean = (question() != null).also { pending = null }

    /** A question is not asked again when the player opens the next time. */
    fun closed() {
        pending = null
    }

    /** It can be read now, has other stations, or shows them in another way. */
    fun libraryChanged() {
        changes++
        viewModel.libraryChanged()
    }

    fun libraryLocked() {
        queue = emptyList()
        pending = null
    }

    private fun turned() {
        if (!hint) return
        hint = false
        PreferencesHelper.setDialTurned(activity)
    }

    private fun release(chosen: Int, playing: RadioStation?, route: RouteUiState) {
        turned()
        val to = queue.getOrNull(chosen) ?: return
        val from = playing?.let { route.wayOf(it, current = true) } ?: return play(to)
        when (releaseOf(to.isSameAs(playing), from, route.wayOf(to))) {
            DialRelease.KEEP -> pending = null
            DialRelease.PLAY -> play(to)
            DialRelease.ASK -> pending = playing to to
        }
    }

    /** Taking the heart away never takes the station away. */
    fun like(station: RadioStation) {
        activity.lifecycleScope.launch {
            var isNew = false
            val done = withContext(Dispatchers.IO) {
                unlessLocked {
                    // The opposite of what the user saw, whatever is stored.
                    if (station.id > 0) repository.setLiked(station.id, !station.isLiked)
                    // One that was deleted while it plays is saved again.
                    station.id.takeIf { it > 0 }?.let { repository.getStationById(it) } ?: run {
                        isNew = true
                        save(station)
                        saved(station)
                    }
                }
            } ?: return@launch
            if (!isNew) {
                LocalBroadcastManager.getInstance(activity).sendBroadcast(
                    Intent(MainActivity.BROADCAST_LIKE_STATE_CHANGED).putExtra(MainActivity.EXTRA_IS_LIKED, done.isLiked)
                        .putExtra(MainActivity.EXTRA_STATION_ID, done.id)
                        .putExtra(MainActivity.EXTRA_RADIO_BROWSER_UUID, done.radioBrowserUuid)
                )
                say(if (done.isLiked) R.string.station_added_to_favorites else R.string.station_removed_from_favorites, done.name)
            } else {
                // Not only when the player is open: a later edit has to reach what plays.
                viewModel.onStationSaved(done, former = station.id)
                say(R.string.station_saved, done.name)
            }
            changes++
        }
    }

    private suspend fun save(station: RadioStation) {
        val all = repository.getAllStationsSync()
        if (all.any { it.isSavedCopyOf(station) }) return
        repository.insertStation(
            station.copy(
                id = station.id.coerceAtLeast(0), source = StationSource.USER.name, addedTimestamp = System.currentTimeMillis(), isLiked = false,
                // The library has it with another address, perhaps one that the user has corrected. Both stay.
                radioBrowserUuid = station.radioBrowserUuid.takeIf { uuid -> all.none { it.radioBrowserUuid == uuid } }
            )
        )
    }

    /** A deleted station can have a copy with another proxy. Taking that one would move what plays, perhaps out of Tor. */
    private fun RadioStation.isSavedCopyOf(station: RadioStation) = streamUrl == station.streamUrl && (station.id <= 0 ||
        AndroidAutoProxyHttp.settingsOf(activity, this).connectsLike(AndroidAutoProxyHttp.settingsOf(activity, station)))

    /** The station of the library with the address of this one, which came from a directory or was deleted. */
    private suspend fun saved(station: RadioStation): RadioStation? =
        repository.getAllStationsSync().filter { it.isSavedCopyOf(station) }
            .let { same -> same.firstOrNull { it.radioBrowserUuid == station.radioBrowserUuid } ?: same.firstOrNull() }

    private suspend fun <T> unlessLocked(read: suspend () -> T): T? = try {
        read()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // An encrypted library is locked until the user has logged in.
        null
    }

    private fun say(text: Int, vararg args: Any) {
        if (!PreferencesHelper.isToastMessagesDisabled(activity)) Toast.makeText(activity, activity.getString(text, *args), Toast.LENGTH_SHORT).show()
    }

    private fun copy(song: String) {
        val isEncrypted = LibraryLock.isEncrypted(activity)
        val clip = ClipData.newPlainText(if (isEncrypted) activity.getString(R.string.app_name) else song, song)
        // Android 13 has a name for it: it is not shown on the screen then, nor sent to other devices. Some keyboards know it on older phones.
        if (isEncrypted) clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        activity.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        // Newer phones show by themselves what was copied.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) say(R.string.toast_metadata_copied)
    }

    private fun record(look: RecordLook) {
        when (look) {
            RecordLook.NOT_NOW -> Unit
            RecordLook.READY -> startRecording()
            RecordLook.RUNNING, RecordLook.WAITING -> stopRecording()
        }
    }

    private fun startRecording() {
        if (viewModel.getCurrentStation() != null && RecordingStorage.lacksPermission(activity)) shell.askForStorage()
        else viewModel.startRecording()
    }

    private fun stopRecording() {
        if (viewModel.recordingState.value?.isRecording == true) viewModel.stopRecording() else tell(RadioService.ACTION_STOP_RECORDING)
    }

    @Composable
    fun Content(pane: Boolean = false) {
        val playback by states.playback.collectAsStateWithLifecycle()
        val route by states.route.collectAsStateWithLifecycle()
        val alarms by shell.alarms.items.collectAsStateWithLifecycle()
        val station = playback.station
        LaunchedEffect(station, changes) {
            station?.let(viewModel::follow)
            val view = LibraryChoice.get(activity)
            val (list, own) = withContext(Dispatchers.IO) {
                unlessLocked { repository.getQueueStations(view) to station?.takeIf { it.id <= 0 }?.let { saved(it) } }
            } ?: (emptyList<RadioStation>() to null)
            // From now on it is the saved one, with its heart and its neighbours.
            if (own != null) return@LaunchedEffect withContext(Dispatchers.Main.immediate) { viewModel.onStationSaved(own) }
            queue = queueAround(list, queue, station) { it.id }
            // What was asked about can have left the list beside the radio.
            if (pending?.let { (_, asked) -> queue.none { it.isSameAs(asked) } } == true) pending = null
        }
        // Until the list is read, or while it is locked, the station stands alone.
        val shown = remember(queue, station) {
            when {
                station == null -> queue
                queue.any { it.isSameAs(station) } -> queue.map { if (it.isSameAs(station)) station else it }
                else -> listOf(station)
            }
        }
        val index = shown.indexOfFirst { it.isSameAs(station) }.coerceAtLeast(0)
        val question = pending?.takeIf { (from, _) -> from.isSameAs(station) }?.second
        val waitingForTor = viewModel.waitingForTor
        val ui = remember(playback, route, waitingForTor, shown.size) {
            playerUi(playback, route, startsWithTor = station != null && waitingForTor == station.streamUrl, hasNext = shown.size > 1)
        }
        val view = PlayerView(
            ui = ui,
            queue = remember(shown, route) { shown.map { DialStation(it.name, route.wayOf(it)) } },
            index = index,
            pending = question?.let { asked -> shown.indexOfFirst { it.isSameAs(asked) }.takeIf { it >= 0 } },
            // Its genre can have been renamed while it plays.
            about = station?.let { playing -> aboutStation(queue.firstOrNull { it.isSameAs(playing) } ?: playing) }.orEmpty(),
            color = remember(station, playback.phase) { station?.let(LogoColors::of) ?: StationColor.entries.first() },
            liking = when {
                station == null -> Liking.NOTHING
                station.id <= 0 -> Liking.ADD
                else -> if (station.isLiked) Liking.YES else Liking.NO
            },
            recording = playback.recording,
            sleepEndsAt = playback.sleepEndsAt,
            wakesAt = alarms.orEmpty().filter { it.station != null && it.station.id == station?.id }.mapNotNull { it.next }.minOrNull(),
            hint = hint
        ) { size ->
            if (station != null) {
                val picture by TrackPictures.current.collectAsStateWithLifecycle()
                // For a moment the screen may already show another station than the one it belongs to.
                SongArt(picture?.takeIf { it.stationUrl == station.streamUrl }?.bitmap, size) { StationArt(station, size) }
            }
        }
        val actions = PlayerActions(
            close = shell::closePlayer,
            centre = {
                when {
                    question != null -> play(question)
                    ui.stops -> stop()
                    station == null -> Unit
                    // It would only be refused again.
                    route.waitsForTor() && route.tor == TorState.STARTING -> viewModel.waitForTor(station.streamUrl)
                    else -> play(station)
                }
            },
            fix = { fix(it, station) },
            release = { release(it, station, route) },
            skip = ::skip,
            drop = { pending = null },
            find = shell::find,
            like = { if (station != null) like(station) },
            route = shell::openRoute,
            record = { record(ui.record) },
            recordOptions = { sheet = PlayerSheet.RECORD },
            sleep = { sheet = PlayerSheet.SLEEP },
            alarms = shell::openAlarms,
            sound = { sheet = PlayerSheet.SOUND },
            copySong = { ui.song?.let(::copy) },
            menu = buildList {
                ui.song?.let { add(MenuItem(Say(R.string.player_copy_song)) { copy(it) }) }
                add(MenuItem(Say(R.string.player_record_options)) { sheet = PlayerSheet.RECORD })
                if (station != null && station.id > 0) add(MenuItem(Say(R.string.sheet_edit_station)) { shell.edit(station) })
                if (station != null) add(MenuItem(Say(R.string.mini_close), shell::dismissRadio))
            }
        )
        CompositionLocalProvider(LocalLogoRoute provides route.inputs) {
            // The window leaves out the bars of the system, but the sizes go by the whole screen.
            val outside = LocalView.current
            val bars = remember(outside, LocalConfiguration.current) {
                ViewCompat.getRootWindowInsets(outside)?.getInsets(WindowInsetsCompat.Type.systemBars()) ?: Insets.NONE
            }
            with(LocalDensity.current) { PlayerScreen(view, actions, outsideTop = bars.top.toDp(), outsideBottom = bars.bottom.toDp(), pane = pane) }
        }
    }

    /** They also open from the mini player and the settings, so they are not part of the player. */
    @Composable
    fun Sheets() {
        val playback by states.playback.collectAsStateWithLifecycle()
        val close = { sheet = null }
        when (sheet) {
            null -> Unit
            PlayerSheet.SLEEP -> {
                // A timer that ends takes its sheet with it. Without one the sheet can start one.
                val running = playback.sleepEndsAt != null
                val was = remember { mutableStateOf(running) }
                LaunchedEffect(running) {
                    if (was.value && !running) sheet = null
                    was.value = running
                }
                if (running || !was.value) SleepSheet(
                    playback.sleepEndsAt, remember { PreferencesHelper.getSleepTimerMinutes(activity) }, ::startTimer, ::moreTime, ::cancelTimer, close
                )
            }
            PlayerSheet.SOUND -> {
                val radio = shell.radio?.takeIf { playback.phase.active || playback.phase == Phase.PAUSED }
                val session = radio?.getAudioSessionId() ?: 0
                // Asked once for every sound: a phone without an equalizer needs a while to say so.
                // Without a station it holds on to a silent session of its own, and the next one gets what was chosen.
                val silent = remember { lazy { EqualizerManager(activity.applicationContext) } }
                DisposableEffect(Unit) { onDispose { if (silent.isInitialized()) silent.value.release() } }
                val equalizer = remember(radio, session) {
                    if (session > 0) radio?.getEqualizerManager()?.takeIf { it.initialize(session) }
                    else silent.value.takeIf { it.initialize(activity.getSystemService(AudioManager::class.java).generateAudioSessionId()) }
                }
                SoundSheet(
                    playback.volume, playback.muted, equalizer,
                    { shell.radio?.setPlayerVolume(it) }, { shell.radio?.setMuted(it) }, close
                )
            }
            PlayerSheet.RECORD -> {
                var keep by remember {
                    mutableStateOf(PreferencesHelper.isRecordAcrossStationsEnabled(activity) || PreferencesHelper.isRecordAllStationsEnabled(activity))
                }
                var all by remember { mutableStateOf(PreferencesHelper.isRecordAllStationsEnabled(activity)) }
                val look = playerUi(playback, states.route.value).record
                RecordSheet(
                    playback.recording?.stationName ?: playback.station?.name, look, keep, all, recordingFolder(), LibraryLock.isEncrypted(activity),
                    RecordActions(
                        start = { startRecording(); close() },
                        stop = { stopRecording(); close() },
                        keep = {
                            keep = it
                            PreferencesHelper.setRecordAcrossStations(activity, it)
                            if (!it) {
                                all = false
                                PreferencesHelper.setRecordAllStations(activity, false)
                            }
                        },
                        oneFile = {
                            all = it
                            PreferencesHelper.setRecordAllStations(activity, it)
                        },
                        pickFolder = shell::pickRecordingFolder,
                        usualFolder = shell::usualRecordingFolder
                    ), close
                ) {
                    Schedules(close) {
                        close()
                        // Only what is in the library can be recorded without the radio.
                        shell.schedule(playback.station?.takeIf { it.id > 0 })
                    }
                }
            }
        }
    }

    @Composable
    private fun Schedules(onClose: () -> Unit, onNew: () -> Unit) {
        val items by shell.schedules.items.collectAsStateWithLifecycle()
        val coming = items.orEmpty().filter { it.state != ScheduleState.OFF && it.state != ScheduleState.FINISHED }
        if (coming.isNotEmpty()) {
            SectionTitle(radioString(R.string.sch_week), Modifier.padding(start = 6.dp, top = 12.dp, bottom = 8.dp))
            WeekChart(coming, Modifier.padding(bottom = 8.dp))
            coming.forEach { item ->
                ScheduleLine(item, shell.schedules, shell) {
                    onClose()
                    shell.edit(item)
                }
            }
        }
        SecondaryButton(radioString(R.string.sch_new), onNew, Modifier.fillMaxWidth().padding(top = 10.dp))
    }

    /** Where recordings are saved. Null for the usual place. */
    @Composable
    fun recordingFolder(): String? {
        val folder by produceState<String?>(null, changes) {
            val uri = PreferencesHelper.getRecordingDirectoryUri(activity)
            value = uri?.let { withContext(Dispatchers.IO) { folderName(it) } }
        }
        return folder
    }

    fun folderChanged() {
        changes++
    }

    private fun folderName(uri: String): String =
        runCatching { DocumentFile.fromTreeUri(activity, Uri.parse(uri))?.name }.getOrNull() ?: activity.getString(R.string.folder_custom)

    private fun startTimer(minutes: Int) {
        tell(RadioService.ACTION_SET_SLEEP_TIMER) { putExtra(RadioService.EXTRA_SLEEP_TIMER_MINUTES, minutes) }
        sheet = null
    }

    private fun moreTime() = tell(RadioService.ACTION_SET_SLEEP_TIMER) {
        putExtra(RadioService.EXTRA_SLEEP_TIMER_MINUTES, 15)
        putExtra(RadioService.EXTRA_SLEEP_TIMER_LONGER, true)
    }

    private fun cancelTimer() {
        sheet = null
        tell(RadioService.ACTION_CANCEL_SLEEP_TIMER)
        say(R.string.sleep_timer_cancelled)
    }
}

/** A saved station keeps its id when it is edited. One from a directory has none. */
private fun RadioStation?.isSameAs(other: RadioStation?) = when {
    this == null || other == null -> this == null && other == null
    id > 0 && other.id > 0 -> id == other.id
    else -> streamUrl == other.streamUrl
}
