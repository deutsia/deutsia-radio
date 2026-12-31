package com.opensource.i2pradio

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.contentcapture.ContentCaptureManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updateLayoutParams
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import androidx.viewpager2.adapter.FragmentStateAdapter
import androidx.viewpager2.widget.ViewPager2
import com.opensource.i2pradio.data.Network
import com.opensource.i2pradio.data.PlayHistory
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.data.RadioRepository
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.recording.ScheduleAccess
import com.opensource.i2pradio.recording.ScheduleItem
import com.opensource.i2pradio.recording.ScheduleNeed
import com.opensource.i2pradio.tor.TorManager
import com.opensource.i2pradio.tor.TorService
import com.opensource.i2pradio.ui.LibraryNotices
import com.opensource.i2pradio.ui.LocaleHelper
import com.opensource.i2pradio.ui.PasswordQuestion
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.RadioViewModel
import com.opensource.i2pradio.ui.SettingsFragment
import com.opensource.i2pradio.ui.alarm.AlarmForm
import com.opensource.i2pradio.ui.alarm.AlarmList
import com.opensource.i2pradio.ui.alarm.AlarmModel
import com.opensource.i2pradio.ui.alarm.AlarmPage
import com.opensource.i2pradio.ui.alarm.AlarmQuestions
import com.opensource.i2pradio.ui.browse.BrowseFragment
import com.opensource.i2pradio.ui.browse.BrowseShell
import com.opensource.i2pradio.ui.browse.BrowseViewModel
import com.opensource.i2pradio.ui.connection.ConnectionModel
import com.opensource.i2pradio.ui.connection.Connections
import com.opensource.i2pradio.ui.exportStations
import com.opensource.i2pradio.ui.library.EditorModel
import com.opensource.i2pradio.ui.library.EditorPage
import com.opensource.i2pradio.ui.library.ImportModel
import com.opensource.i2pradio.ui.library.ImportSheets
import com.opensource.i2pradio.ui.library.LibraryFragment
import com.opensource.i2pradio.ui.library.LibraryModel
import com.opensource.i2pradio.ui.library.LibrarySheet
import com.opensource.i2pradio.ui.library.Onward
import com.opensource.i2pradio.ui.library.Opening
import com.opensource.i2pradio.ui.parts.LocalLogoRoute
import com.opensource.i2pradio.ui.parts.RouteStripBar
import com.opensource.i2pradio.ui.player.LocalPlayerMotion
import com.opensource.i2pradio.ui.player.PlayerHost
import com.opensource.i2pradio.ui.player.PlayerMotion
import com.opensource.i2pradio.ui.player.PlayerSheet
import com.opensource.i2pradio.ui.player.PlayerShell
import com.opensource.i2pradio.ui.schedule.ScheduleForm
import com.opensource.i2pradio.ui.schedule.ScheduleModel
import com.opensource.i2pradio.ui.schedule.SchedulePage
import com.opensource.i2pradio.ui.schedule.ScheduleSheets
import com.opensource.i2pradio.ui.schedule.dayAt
import com.opensource.i2pradio.ui.settings.PrivacyModel
import com.opensource.i2pradio.ui.settings.SettingsModel
import com.opensource.i2pradio.ui.settings.SettingsShell
import com.opensource.i2pradio.ui.settings.stored
import com.opensource.i2pradio.ui.shell.Dock
import com.opensource.i2pradio.ui.shell.Intro
import com.opensource.i2pradio.ui.shell.MiniActions
import com.opensource.i2pradio.ui.shell.MiniPlayerBar
import com.opensource.i2pradio.ui.shell.Place
import com.opensource.i2pradio.ui.shell.PlacesColumn
import com.opensource.i2pradio.ui.shell.Rail
import com.opensource.i2pradio.ui.shell.RouteSheetView
import com.opensource.i2pradio.ui.shell.ShellFrame
import com.opensource.i2pradio.ui.shell.Tab
import com.opensource.i2pradio.ui.showToast
import com.opensource.i2pradio.ui.state.MiniButton
import com.opensource.i2pradio.ui.state.PlaybackError
import com.opensource.i2pradio.ui.state.RadioStates
import com.opensource.i2pradio.ui.state.SheetAction
import com.opensource.i2pradio.ui.state.StripAction
import com.opensource.i2pradio.ui.state.needsTor
import com.opensource.i2pradio.ui.state.say
import com.opensource.i2pradio.ui.state.text
import com.opensource.i2pradio.ui.state.waitsForTor
import com.opensource.i2pradio.ui.theme.Look
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.ui.theme.applyLook
import com.opensource.i2pradio.ui.theme.colorSystemBars
import com.opensource.i2pradio.util.PlaylistResolver
import com.opensource.i2pradio.util.StationImportExport.FileFormat
import com.opensource.i2pradio.utils.HiddenSettings
import com.opensource.i2pradio.utils.LibraryLock
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class MainActivity : AppCompatActivity(), PlayerShell, BrowseShell, SettingsShell {
    private lateinit var viewPager: ViewPager2
    private lateinit var places: View
    private lateinit var shell: View
    private lateinit var strip: ComposeView
    private lateinit var player: ComposeView
    /** One station or one scheduled recording, to be added or changed. It takes the room of the places. */
    private lateinit var page: ComposeView
    private lateinit var dock: ComposeView
    private lateinit var rail: ComposeView
    private lateinit var frame: ShellFrame
    private lateinit var repository: RadioRepository
    private val viewModel: RadioViewModel by viewModels()
    private val library: LibraryModel by viewModels()
    private val browse: BrowseViewModel by viewModels()
    private val editor: EditorModel by viewModels()
    private val imports: ImportModel by viewModels()
    override val schedules: ScheduleModel by viewModels()
    override val alarms: AlarmModel by viewModels()
    private val settings: SettingsModel by viewModels()
    private val privacy: PrivacyModel by viewModels()
    private val connections: ConnectionModel by viewModels()
    private var repositoriesInitialized = false  // Track if repositories have been initialized

    private var radioService by mutableStateOf<RadioService?>(null)
    private var isServiceBound = false
    private var isAuthenticated = false  // Track authentication state
        set(value) {
            field = value
            if (value) wasLetIn = true
        }
    /** Since this screen was made. The introduction reads it, and stays when the app is left for a moment. */
    private var wasLetIn by mutableStateOf(false)
    private var isLibraryLocked = false  // Whether the library was locked when this screen was created

    // What the shell shows. The strip, the dock and the back button read it.
    private var tab by mutableStateOf(Tab.LIBRARY)
    private var playerOpen by mutableStateOf(false)
    private var stripFolded by mutableStateOf(false)
    private var routeSheetOpen by mutableStateOf(false)
    /** It opened for the question whether Tor may stop. */
    private var routeSheetAsks by mutableStateOf(false)
    /** The player is only there while it is seen. In a pane it always is. */
    private var playerComposed by mutableStateOf(false)
    private val motion = PlayerMotion()
    /** Counts what the finger left in the middle, so that the player goes on from there. */
    private var motionRuns by mutableIntStateOf(0)
    private lateinit var host: PlayerHost
    private var keyboardOpen by mutableStateOf(false)
    private val stripFold = 48f

    /** The open player has come to rest, and nothing behind it is seen. */
    private var playerCovers = false

    /** An encrypted library is being opened, and no place is there yet. */
    private var opening by mutableStateOf(false)
    /** See [RadioDatabase.openings]. */
    private var shownOpening = 0

    /** The page for a station, for a scheduled recording or for alarms is open. */
    private val editing get() = editor.form != null || schedules.form != null || alarms.isOpen

    /** Sheets close themselves. Then the player, the page of a station, what is open in a place, and the library before the app is left. */
    private val back = object : OnBackPressedCallback(false) {
        /** The player follows the finger, unless back would only take its question away. */
        private var pulls = false

        override fun handleOnBackStarted(backEvent: BackEventCompat) {
            pulls = playerOpen && !host.asks
            if (pulls) startLeavingPlayer()
        }

        override fun handleOnBackProgressed(backEvent: BackEventCompat) {
            if (pulls) lifecycleScope.launch { motion.open.snapTo(1 - 0.45f * backEvent.progress) }
        }

        override fun handleOnBackCancelled() {
            if (pulls) motionRuns++
            pulls = false
        }

        override fun handleOnBackPressed() {
            pulls = false
            // The question of the dial, also in the pane. It goes before anything is closed.
            if (host.goBack()) return
            if (playerOpen) closePlayer()
            else if (editing) leaveEditor()
            else if (place()?.goBack() != true) showTab(Tab.LIBRARY)
        }
    }

    // Broadcast receiver for playback state, cover art and like state
    private val playbackStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                RadioService.BROADCAST_PLAYBACK_STATE_CHANGED -> {
                    val isBuffering = intent.getBooleanExtra(RadioService.EXTRA_IS_BUFFERING, false)
                    val isPlaying = intent.getBooleanExtra(RadioService.EXTRA_IS_PLAYING, false)
                    viewModel.setBuffering(isBuffering)
                    viewModel.setPlaying(isPlaying)
                }
                RadioService.BROADCAST_COVER_ART_CHANGED -> {
                    val coverArtUri = intent.getStringExtra(RadioService.EXTRA_COVER_ART_URI)
                    val stationId = intent.getLongExtra(RadioService.EXTRA_STATION_ID, -1L)
                    viewModel.updateCoverArt(coverArtUri, stationId)
                }
                RadioService.BROADCAST_CURRENT_STATION_CHANGED -> {
                    // Playback moved to another station from outside the app
                    // (e.g. skip on the lockscreen/notification); follow it.
                    val stationId = intent.getLongExtra(RadioService.EXTRA_STATION_ID, -1L)
                    viewModel.syncCurrentStationById(stationId)
                }
                BROADCAST_LIKE_STATE_CHANGED -> {
                    val isLiked = intent.getBooleanExtra(EXTRA_IS_LIKED, false)
                    val stationId = intent.getLongExtra(EXTRA_STATION_ID, -1L)
                    val radioBrowserUuid = intent.getStringExtra(EXTRA_RADIO_BROWSER_UUID)

                    // Update the current station's like state if it matches
                    viewModel.getCurrentStation()?.let { currentStation ->
                        val isCurrentStation = if (!radioBrowserUuid.isNullOrEmpty()) {
                            currentStation.radioBrowserUuid == radioBrowserUuid
                        } else {
                            currentStation.id == stationId
                        }

                        if (isCurrentStation) {
                            viewModel.updateCurrentStationLikeState(isLiked)
                        }
                    }
                }
                RadioService.BROADCAST_STREAM_ERROR -> {
                    if (context != null) {
                        val errorType = intent.getStringExtra(RadioService.EXTRA_STREAM_ERROR_TYPE)
                        val error = PlaybackError.of(errorType)
                        val errorMessage = error.say(intent.getStringExtra(RadioService.EXTRA_UNSUPPORTED_CODEC_NAME))
                            .let { getString(it.id, *it.args.toTypedArray()) }
                        // Errors are shown whatever the setting for short messages is.
                        // Use debounce to prevent spam (same error won't show again for 30 seconds)
                        if (shouldShowErrorToast(errorType)) {
                            Toast.makeText(context, errorMessage, Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
        }
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as RadioService.RadioBinder
            radioService = binder.getService()
            isServiceBound = true

            // After reconnecting, update ViewModel with current playback state
            // This ensures UI is synchronized after activity recreation (e.g., Material You toggle)
            radioService?.let { service ->
                viewModel.setPlaying(service.isPlaying())
                viewModel.setBuffering(service.isBuffering())

                // Restore the last-played station so the Now Playing view
                // shows it again after a fresh launch, even if the service
                // isn't currently playing. The mini player surfaces a play
                // button in that state so the user can resume.
                viewModel.restoreStation()
                viewModel.syncWithService(service.getActiveStationId(), service.getRunningRecording())
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            radioService = null
            isServiceBound = false
        }
    }
    /** The fragment of the chosen place, null until it exists. */
    private fun place(): Place? =
        supportFragmentManager.fragments.firstOrNull {
            it.isAdded && when (tab) {
                Tab.LIBRARY -> it is LibraryFragment
                Tab.BROWSE -> it is BrowseFragment
                Tab.SETTINGS -> it is SettingsFragment
            }
        } as? Place

    /** Touching the place that is already shown takes it to its top. */
    private fun showTab(to: Tab, section: String? = null) {
        if (to == tab && !playerOpen && !editing) place()?.scrollToTop()
        leaveEditor(Onward.Place(to, section))
    }

    private fun go(onward: Onward) {
        // A page hides the mini player, so it has to be open before the player looks for its way there.
        if (onward is Onward.Edit) editor.open(resources, onward.station, onward.fromPlayer)
        if (onward is Onward.Schedule) schedules.open(onward.form, onward.fromPlayer)
        if (onward is Onward.Alarms) alarms.open(onward.fromPlayer)
        showLayers()
        closePlayer()
        when (onward) {
            is Onward.Place -> {
                tab = onward.tab
                // A link can come before the login. The place is created after it.
                if (!RadioDatabase.isLocked(this)) viewPager.setCurrentItem(tab.ordinal, false)
                // If the place does not exist yet it reads the extra when it is created.
                onward.section?.let { intent.putExtra(EXTRA_SETTINGS_SECTION, it) }
                if (tab == Tab.SETTINGS) (place() as? SettingsFragment)?.openRequestedSection()
            }
            is Onward.Edit, is Onward.Schedule, is Onward.Alarms -> Unit
        }
        shellChanged()
    }

    override fun openPlayer() = openPlayer(animate = true)

    private fun openPlayer(animate: Boolean) {
        // In a pane it is there already.
        if (playerOpen || frame.pane != null) return
        playerOpen = true
        motion.begin(animate && miniShown())
        playerComposed = true
        currentFocus?.clearFocus()
        player.visibility = View.VISIBLE
        if (!animate) {
            lifecycleScope.launch { motion.open.snapTo(1f) }
            showBehindPlayer(false)
        }
        shellChanged()
    }

    override fun closePlayer() = closePlayer(toMini = true)

    private fun closePlayer(toMini: Boolean) {
        if (!playerOpen) return
        playerOpen = false
        host.closed()
        startLeavingPlayer(toMini)
        shellChanged()
    }

    /** What is behind the player can be seen again, and the player finds its way back to the mini player. */
    private fun startLeavingPlayer(toMini: Boolean = true) {
        showBehindPlayer(true)
        motion.begin(toMini && miniShown())
    }

    private fun miniShown() = (if (frame.low) strip else dock).isShown

    /** Moves the player to where it belongs. What is behind it is only there while it is seen. */
    @Composable
    private fun PlayerMoves() = LaunchedEffect(playerOpen, motionRuns) {
        motion.open.animateTo(if (playerOpen) 1f else 0f, PlayerMotion.SPRING)
        if (playerOpen) return@LaunchedEffect showBehindPlayer(false)
        player.visibility = View.GONE
        // A closed player does nothing.
        playerComposed = false
    }

    private fun showBehindPlayer(shown: Boolean) {
        playerCovers = !shown
        showLayers()
    }

    /** What is covered can neither be touched nor read aloud. */
    private fun showLayers() {
        strip.visibility = if (playerCovers) View.INVISIBLE else View.VISIBLE
        rail.visibility = if (!frame.rail) View.GONE else if (playerCovers) View.INVISIBLE else View.VISIBLE
        places.visibility = if (playerCovers || editing) View.INVISIBLE else View.VISIBLE
        page.visibility = if (!editing) View.GONE else if (playerCovers) View.INVISIBLE else View.VISIBLE
    }

    /** The sheets of the player also open from the mini player and the settings. */
    override fun openSheet(sheet: PlayerSheet) {
        host.sheet = sheet
    }

    override val radio get() = radioService
    override fun chosen() = browse.endSurprise()
    override fun openRoute() = showRouteSheet()
    override fun find() = showTab(Tab.BROWSE)
    /** Not with a launcher, see [pickExportFile]. */
    override fun pickRecordingFolder() = pick(ActivityResultContracts.OpenDocumentTree().createIntent(this, null), REQUEST_CODE_FOLDER)

    @Composable
    fun recordingFolderName() = host.recordingFolder()

    override fun usualRecordingFolder() {
        PreferencesHelper.setRecordingDirectoryUri(this, null)
        host.folderChanged()
        // On old phones only the usual folder needs a permission, so schedules can stop being ready.
        schedules.resumed()
    }

    private fun useRecordingFolder(uri: Uri) {
        contentResolver.takePersistableUriPermission(
            uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        )
        PreferencesHelper.setRecordingDirectoryUri(this, uri.toString())
        host.folderChanged()
    }

    override fun play(station: RadioStation) {
        host.play(station)
        library.played(station, host::libraryChanged)
    }

    override fun like(station: RadioStation) = host.like(station)

    override fun openLibrary() = showTab(Tab.LIBRARY)
    override fun openConnections() = openSettings(SETTINGS_SECTION_TOR)
    override fun openPrivacy() = openSettings(SETTINGS_SECTION_PRIVACY)
    fun openRecovery() = openSettings(SETTINGS_SECTION_RECOVERY)
    fun openFinger() = openSettings(SETTINGS_SECTION_FINGER)
    fun openEncryption() = openSettings(SETTINGS_SECTION_ENCRYPTION)
    override fun openHistory() = openSettings(SETTINGS_SECTION_HISTORY)

    override fun find(words: String) {
        showTab(Tab.BROWSE)
        if (words.isNotEmpty()) lifecycleScope.launch {
            // The place can be new, and is there after the next layout.
            withTimeoutOrNull(2_000) { while (place() == null) delay(20) }
            if (tab == Tab.BROWSE) place()?.find(words)
        }
    }

    override fun importNetwork(network: Network) = imports.download(network, resources)

    /** Not with a launcher, see [pickExportFile]. */
    override fun importFile() = pick(ActivityResultContracts.OpenDocument().createIntent(this, IMPORT_TYPES), REQUEST_CODE_IMPORT)
    private fun pickCover() = pick(ActivityResultContracts.GetContent().createIntent(this, "image/*"), REQUEST_CODE_COVER)

    @Suppress("DEPRECATION")
    private fun pick(intent: Intent, code: Int) = try {
        startActivityForResult(intent, code)
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(this, R.string.lib_no_picker, Toast.LENGTH_LONG).show()
    }

    override fun addStation() = leaveEditor(Onward.Edit(null, fromPlayer = false))

    /** [station] can be the copy that the player keeps, so the library is asked for what it has now. */
    override fun edit(station: RadioStation) {
        val fromPlayer = playerOpen
        lifecycleScope.launch {
            val now = withContext(Dispatchers.IO) { runCatching { RadioRepository(this@MainActivity).getStationById(station.id) }.getOrNull() }
            if (now == null) return@launch stationIsGone()
            closeRouteSheet()
            // Its page may already be open, with changes.
            if (editor.form?.id == now.id) closePlayer() else leaveEditor(Onward.Edit(now, fromPlayer))
        }
    }

    override fun schedule(station: RadioStation?) =
        leaveEditor(Onward.Schedule(ScheduleForm.new(System.currentTimeMillis(), station), playerOpen))

    override fun openAlarms() = leaveEditor(Onward.Alarms(playerOpen))

    private fun newAlarm() {
        // The player keeps a station that was deleted.
        val station = RadioStates.get(this).playback.value.station?.takeIf { plays -> library.page?.stations?.any { it.id == plays.id } == true }
        alarms.edit(AlarmForm.new(station))
    }

    override fun edit(schedule: ScheduleItem) {
        // Its page may already be open, with changes.
        if (schedules.form?.id == schedule.schedule.id) return closePlayer()
        leaveEditor(Onward.Schedule(ScheduleForm.of(schedule.schedule, schedule.stationName, dayAt(System.currentTimeMillis())), playerOpen))
    }

    /** Asked for with a question of the system where it has one, else on a screen of the phone. */
    override fun allow(need: ScheduleNeed) {
        val permission = need.permission
        val canAsk = permission != null && (need != ScheduleNeed.NOTIFICATIONS || Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
        // It can also be granted, and only one kind of notification is switched off.
        if (!canAsk || ContextCompat.checkSelfPermission(this, permission!!) == PackageManager.PERMISSION_GRANTED) return openAccess(need)
        asked = need
        askedAt = SystemClock.elapsedRealtime()
        couldAskAgain = shouldShowRequestPermissionRationale(permission)
        scheduleAccess.launch(permission)
    }

    private var asked: ScheduleNeed? = null
    private var askedAt = 0L
    private var couldAskAgain = false
    private val scheduleAccess = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val need = asked ?: return@registerForActivityResult
        asked = null
        schedules.resumed()
        alarms.resumed()
        val permission = need.permission!!
        noteRefusal(permission, granted)
        if (granted || couldAskAgain || shouldShowRequestPermissionRationale(permission)) return@registerForActivityResult
        // Refused for good: Android does not ask any more, and only its settings help. It says the same about a question
        // that was only closed, and that one comes again. But then nothing was refused before, and it was seen for a while.
        if (PreferencesHelper.wasRefused(this, permission) || SystemClock.elapsedRealtime() - askedAt < NOBODY_ANSWERS_MS) openAccess(need)
    }

    /** Android tells of a refusal only until the second one. */
    private fun noteRefusal(permission: String, granted: Boolean) {
        if (granted || shouldShowRequestPermissionRationale(permission)) PreferencesHelper.setRefused(this, permission, !granted)
    }

    private fun openAccess(need: ScheduleNeed) = try {
        startActivity(ScheduleAccess.settings(this, need))
    } catch (_: ActivityNotFoundException) {
        startActivity(ScheduleAccess.settings(this, ScheduleNeed.BACKGROUND))
    }

    private fun stationIsGone() = Toast.makeText(this, R.string.edit_gone, Toast.LENGTH_LONG).show()

    /** Goes [onward], or back to where the user came from. What was typed is only thrown away after a question. */
    private fun leaveEditor(onward: Onward? = null) {
        // Only one of the pages is open.
        val closes = when {
            alarms.isOpen -> alarms.askToClose(onward)
            schedules.form != null -> schedules.askToClose(onward)
            else -> editor.askToClose(onward)
        }
        if (closes) editorClosed() else closePlayer()
    }

    private fun editorClosed() {
        // Also without a focus: a screen that was turned has lost it, and would go on without its dock.
        WindowCompat.getInsetsController(window, window.decorView).hide(WindowInsetsCompat.Type.ime())
        showLayers()
        shellChanged()
        val onward = editor.onward ?: schedules.onward ?: alarms.onward
        val toPlayer = editor.fromPlayer || schedules.fromPlayer || alarms.fromPlayer
        editor.onward = null
        editor.fromPlayer = false
        schedules.onward = null
        schedules.fromPlayer = false
        alarms.onward = null
        alarms.fromPlayer = false
        if (onward != null) go(onward) else if (toPlayer) openPlayer()
    }

    /** The page for one alarm is done. Under it can be the list. */
    private fun alarmLeft() {
        alarms.leave()
        if (!alarms.isOpen) editorClosed()
    }

    private fun saveEditor() {
        var isNew = editor.form?.isNew == true
        var formerUrl = editor.form?.wasAddress
        editor.save(resources, ::stationIsGone) {
            if (!isNew) viewModel.onStationEdited(it, formerUrl)
            // A filter or its place in the list can hide it.
            else lifecycleScope.launch { showToast(applicationContext, getString(R.string.station_saved, it.name)) }
            // Its picture or its password can follow.
            isNew = false
            formerUrl = null
            host.libraryChanged()
        }
        if (editor.form == null) editorClosed()
    }

    private var exportFormat: FileFormat? = null
    private var exportTo: Uri? = null

    /**
     * Asks where to save the stations. That leaves the app, which locks an encrypted library, and
     * the answer comes before the next login. A launcher of the settings, or any launcher, would not
     * even get it if this screen is made anew meanwhile, because a locked one restores nothing.
     */
    override fun pickExportFile(format: FileFormat) {
        exportFormat = format
        pick(
            ActivityResultContracts.CreateDocument("*/*").createIntent(this, "i2pradio_stations.${format.extension}"),
            REQUEST_CODE_EXPORT
        )
    }

    /** The file is chosen. A locked library is written to it after the login. */
    private fun exportIfOpen() {
        if (RadioDatabase.isLocked(this)) return
        val uri = exportTo ?: return
        val format = exportFormat ?: return
        exportTo = null
        exportFormat = null
        exportStations(this, uri, format)
    }

    override fun askForStorage() = storageAccess.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)

    // Only on Android 9 and older, see RecordingStorage.lacksPermission
    private val storageAccess = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        noteRefusal(Manifest.permission.WRITE_EXTERNAL_STORAGE, granted)
        if (granted) {
            viewModel.startRecording()
        } else {
            Toast.makeText(this, R.string.recording_storage_permission_denied, Toast.LENGTH_LONG).show()
        }
    }

    private fun shellChanged() {
        val place = if (!editing) place() else null
        back.isEnabled = host.asks || playerOpen || editing || tab != Tab.LIBRARY || place?.canGoBack == true
        dock.visibility = if (place?.hidesDock == true) View.GONE else View.VISIBLE
        val shows = place?.isSecret == true
        // It was covered by another place or page. Whoever comes back to it must not find a password.
        if (showsPassword && !shows && !isChangingConfigurations) privacy.forget()
        showsPassword = shows
        keepPictures()
        foldStrip()
    }

    /** Something was opened or closed in a place, or it was scrolled. */
    fun placeChanged() = shellChanged()

    /** The second line of the strip folds away while the list under it is scrolled. */
    private fun foldStrip() {
        val offset = if (playerOpen || editing) 0 else place()?.scrolledBy ?: 0
        // Two limits, because folding makes the list higher and could undo itself.
        if (offset <= 0) stripFolded = false
        else if (offset > stripFold * resources.displayMetrics.density) stripFolded = true
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        dropForeignExtras(intent)
        // Update the activity's intent so SettingsFragment (which reads
        // requireActivity().intent for its scroll-to hint) sees the new
        // extras instead of the original launch intent.
        setIntent(intent)
        handleDeepLinkIntent(intent)
    }

    /** Every app can open this screen. Before Android 13, something that only that app knows ends this one when it is read. */
    private fun dropForeignExtras(intent: Intent) = try {
        intent.hasExtra(EXTRA_SCROLL_TO_TAB)
        Unit
    } catch (e: RuntimeException) {
        intent.replaceExtras(Bundle())
        Unit
    }

    /**
     * Honor the [EXTRA_SCROLL_TO_TAB] / [EXTRA_SETTINGS_SECTION] extras
     * that the AA first-connect notification (and potentially other deep
     * links) attach to the launch intent.
     *
     * The settings section hint is left on the intent for SettingsFragment
     * to pick up in its onViewCreated; we don't try to consume it here
     * because the fragment may not exist yet.
     */
    private fun handleDeepLinkIntent(intent: Intent?) {
        if (intent == null) return
        if (!intent.hasExtra(EXTRA_SCROLL_TO_TAB)) return
        val number = intent.getIntExtra(EXTRA_SCROLL_TO_TAB, -1)
        // Only once: turning the screen must not go there again.
        intent.removeExtra(EXTRA_SCROLL_TO_TAB)
        closeRouteSheet()
        host.sheet = null
        if (number == TAB_NOW_PLAYING) return openPlayer()
        val to = Tab.entries.firstOrNull { it.number == number } ?: return
        val section = intent.getStringExtra(EXTRA_SETTINGS_SECTION)
        // Put back when the place is really shown: a page with changes asks first.
        intent.removeExtra(EXTRA_SETTINGS_SECTION)
        showTab(to, section)
    }

    private val notices by lazy { LibraryNotices(this) }

    /** Once the user is in, the library is open and the introduction is over, whichever comes last. */
    private fun showNotices() {
        if (isAuthenticated && repositoriesInitialized && !PreferencesHelper.showsIntro(this)) notices.show()
    }

    /**
     * Initialize repositories and load preset stations
     * This is called either immediately in onCreate() if no encryption,
     * or after authentication in onResume() if database encryption is enabled
     *
     * When database encryption is enabled, repository initialization involves:
     * - SQLCipher native library loading
     * - Opening the encrypted database and bringing it to the version of this app
     * These operations are CPU-intensive and must run off the main thread to avoid ANR.
     */
    private fun initializeRepositories() {
        if (repositoriesInitialized) {
            return  // Already initialized
        }

        val isDbEncryptionEnabled = LibraryLock.isEncrypted(this)

        if (isDbEncryptionEnabled) {
            opening = true
            // With database encryption, initialization can be slow
            // Run on IO thread to avoid ANR
            lifecycleScope.launch(Dispatchers.IO) {
                try {
                    RadioDatabase.getDatabase(this@MainActivity)
                    repository = RadioRepository(this@MainActivity)
                } catch (e: IllegalStateException) {
                    // The user left the app at once, which locked the library. The next login tries again.
                    android.util.Log.w("MainActivity", "Library not opened: it is locked")
                    return@launch
                }
                repositoriesInitialized = true
                firstThings()
                withContext(Dispatchers.Main) {
                    showPlaces()
                    viewModel.restoreStation()
                    // The player may have asked while the library was locked.
                    host.libraryChanged()
                    showNotices()
                }
            }
        } else {
            // Without encryption, initialization is fast enough for main thread
            if (!RadioDatabase.opens(this)) return
            repository = RadioRepository(this)
            repositoriesInitialized = true
            // It could not be opened when this screen was created
            if (::viewPager.isInitialized && viewPager.adapter == null) showPlaces()

            lifecycleScope.launch(Dispatchers.IO) {
                firstThings()
                withContext(Dispatchers.Main) {
                    host.libraryChanged()
                    showNotices()
                }
            }
        }
    }

    /** What the library needs whenever it was opened. */
    private suspend fun firstThings() {
        repository.initializePresetStations(this)
        PlayHistory.tidy(applicationContext)
    }

    override fun attachBaseContext(newBase: Context) {
        // Apply saved language preference before activity is created
        super.attachBaseContext(LocaleHelper.applyLanguage(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        I2PRadioApplication.startUp(this)
        // Apply saved theme BEFORE super.onCreate
        val savedTheme = PreferencesHelper.getThemeMode(this)
        AppCompatDelegate.setDefaultNightMode(savedTheme)

        // The places need the library. Restoring them now would open it before the user has logged in,
        // e.g. after a rotation. They are created anew once this screen is shown after the login.
        // setupShell() still takes the chosen place, the player and the sheets from the saved state.
        // If it can't be opened, this screen stays as before a login too, and that one says why.
        isLibraryLocked = RadioDatabase.isLocked(this) || !RadioDatabase.opens(this)
        super.onCreate(if (isLibraryLocked) null else savedInstanceState)
        applyLook()
        setContentView(R.layout.activity_main)
        hideFromPhone()

        // Turning the phone, another theme or another language makes this screen anew, see onPause.
        isAuthenticated = viewModel.staysUnlocked && !isLibraryLocked
        viewModel.staysUnlocked = false

        // Check if database encryption is enabled
        val isDbEncryptionEnabled = LibraryLock.isEncrypted(this)

        // If database encryption is NOT enabled, initialize repositories immediately
        // If it IS enabled, we'll initialize after authentication in onResume()
        if (!isLibraryLocked && (!isDbEncryptionEnabled || isAuthenticated)) {
            initializeRepositories()
        }

        setupShell(savedInstanceState)

        // Handle launch-time deep links (e.g. tap on the Android Auto
        // first-connect notification posted by DeutsiaMediaLibraryService).
        dropForeignExtras(intent)
        // From the list of recent apps the same intent comes again.
        val isOld = intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        if (savedInstanceState == null && !isOld) handleDeepLinkIntent(intent)
        else if (intent.hasExtra(EXTRA_SCROLL_TO_TAB)) {
            // Or the settings would open its page later. One that still waits for the login comes without this number, and stays.
            intent.removeExtra(EXTRA_SCROLL_TO_TAB)
            intent.removeExtra(EXTRA_SETTINGS_SECTION)
        }

        Intent(this, RadioService::class.java).also { intent ->
            bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
        }

        // Only initialize TorManager if user has enabled Orbot integration in settings
        if (PreferencesHelper.isEmbeddedTorEnabled(this)) {
            TorManager.initialize(this)
        }

        // Register broadcast receiver for playback state, cover art changes, and stream errors
        val filter = IntentFilter().apply {
            addAction(RadioService.BROADCAST_PLAYBACK_STATE_CHANGED)
            addAction(RadioService.BROADCAST_COVER_ART_CHANGED)
            addAction(RadioService.BROADCAST_CURRENT_STATION_CHANGED)
            addAction(RadioService.BROADCAST_STREAM_ERROR)
            addAction(BROADCAST_LIKE_STATE_CHANGED)
        }
        LocalBroadcastManager.getInstance(this).registerReceiver(playbackStateReceiver, filter)
    }

    override fun onRestoreInstanceState(savedInstanceState: Bundle) {
        // The places in there were not restored, see onCreate
        if (!isLibraryLocked) super.onRestoreInstanceState(savedInstanceState)
    }

    private fun setupShell(state: Bundle?) {
        viewPager = findViewById(R.id.viewPager)
        places = findViewById(R.id.places)
        player = findViewById(R.id.player)
        strip = findViewById(R.id.routeStrip)
        page = findViewById(R.id.page)
        dock = findViewById(R.id.dock)
        shell = findViewById(R.id.shell)
        rail = findViewById(R.id.rail)
        frame = ShellFrame.of(resources.configuration)
        // Read so that it stays in the app: see the file of this number.
        resources.getInteger(R.integer.shell_division)
        frame.pane?.let { pane ->
            val width = (pane.value * resources.displayMetrics.density).roundToInt()
            findViewById<View>(R.id.besidePane).updateLayoutParams<ViewGroup.MarginLayoutParams> { marginEnd = width }
            findViewById<PlacesColumn>(R.id.placesColumn).leastWidth = (ShellFrame.LEAST_PLACE.value * resources.displayMetrics.density).roundToInt()
            player.layoutParams = FrameLayout.LayoutParams(width, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.END)
            player.visibility = View.VISIBLE
            playerComposed = true
        }
        host = PlayerHost(this, viewModel, this)
        val look = Look.stored(this)
        val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val ground = look.colors(this, dark).page.toArgb()

        shell.setBackgroundColor(ground)
        findViewById<View>(R.id.dockFade).background =
            GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(ColorUtils.setAlphaComponent(ground, 0), ground))
        colorSystemBars(ground)

        // No swiping between places: lists and sliders in them move sideways themselves.
        viewPager.isUserInputEnabled = false
        viewPager.viewTreeObserver.addOnScrollChangedListener { foldStrip() }
        // At the outermost view, which keeps the insets to itself.
        ViewCompat.setOnApplyWindowInsetsListener(window.decorView) { decor, insets ->
            keyboardOpen = insets.isVisible(WindowInsetsCompat.Type.ime())
            ViewCompat.onApplyWindowInsets(decor, insets)
        }

        onBackPressedDispatcher.addCallback(this, back)
        tab = Tab.entries.getOrElse(state?.getInt(STATE_TAB) ?: 0) { Tab.LIBRARY }
        routeSheetOpen = state?.getBoolean(STATE_ROUTE_SHEET) == true
        routeSheetAsks = state?.getBoolean(STATE_ROUTE_SHEET_ASKS) == true
        host.sheet = state?.getString(STATE_SHEET)?.let(PlayerSheet::valueOf)
        editor.restore(state?.getStringArrayList(STATE_EDITOR), state?.getBoolean(STATE_EDITOR_PLAYER) == true, state?.getBoolean(STATE_EDITOR_PASSWORD) == true)
        schedules.restore(state?.getStringArrayList(STATE_SCHEDULE), state?.getBoolean(STATE_SCHEDULE_PLAYER) == true)
        alarms.restore(state?.getStringArrayList(STATE_ALARMS), state?.getBoolean(STATE_ALARMS_PLAYER) == true)
        settings.restore(state?.getString(STATE_SETTINGS), this)
        exportFormat = state?.getString(STATE_EXPORT_FORMAT)?.let(FileFormat::valueOf)
        exportTo = state?.getString(STATE_EXPORT_TO)?.let(Uri::parse)
        showLayers()
        if (!isLibraryLocked) showPlaces()
        if (state?.getBoolean(STATE_PLAYER) == true) openPlayer(animate = false)
        shellChanged()
        lifecycleScope.launch { host.asking.collect { shellChanged() } }
        // Also when the library is encrypted while this screen is seen
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.RESUMED) { HiddenSettings.changes.collect { hideFromPhone() } } }
        // The pane stays while the list beside it changes. The first one is for what changed while nobody looked.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { merge(library.view, RadioDatabase.changes).collect {
                // A change of its encryption was refused, and it was closed for that
                if (repositoriesInitialized && !opening && viewPager.adapter != null && shownOpening != RadioDatabase.openings) showPlaces()
                host.libraryChanged()
            } }
        }
        // Not over the login: whoever is not in has nothing to answer.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) { if (isAuthenticated) PasswordQuestion.askIn(this@MainActivity) }
        }
        // Saving can outlive the screen that began it.
        lifecycleScope.launch {
            schedules.isSaved.collect {
                if (!it) return@collect
                schedules.savedSeen()
                editorClosed()
            }
        }

        lifecycleScope.launch {
            alarms.isSaved.collect {
                if (!it) return@collect
                alarms.savedSeen()
                alarmLeft()
            }
        }

        val states = RadioStates.get(this)
        player.setContent {
            if (playerComposed) RadioTheme(look) {
                if (frame.pane != null) PaneHeight { host.Content(pane = true) }
                else {
                    PlayerMoves()
                    CompositionLocalProvider(LocalPlayerMotion provides motion) { host.Content() }
                }
            }
        }
        val mini = MiniActions({ openPlayer() }, { press(it, states.playback.value.station) }, ::dismissRadio, { openSheet(PlayerSheet.SLEEP) })
        strip.setContent {
            RadioTheme(look) {
                val route by states.route.collectAsStateWithLifecycle()
                val playback by states.playback.collectAsStateWithLifecycle()
                val browsing = tab == Tab.BROWSE && !playerOpen && browse.asksDirectories
                // A low screen has no line to spare for the mini player.
                val shared = frame.low && playback.station != null
                // Nor for the strip while the keyboard takes most of it.
                val told = route.needsStrip
                if ((told || shared) && (!frame.low || !keyboardOpen)) Row(Modifier.padding(start = 12.dp, end = 12.dp, top = 2.dp, bottom = 6.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                    if (told) RouteStripBar(
                        if (frame.pane != null) route.stripBesidePlayer(browsing) else route.strip(browsing), { showRouteSheet() }, { if (it == StripAction.START_TOR) startTorForStation() else act(it) },
                        Modifier.weight(1f), folded = stripFolded
                    )
                    if (shared) CompositionLocalProvider(LocalLogoRoute provides route.inputs, LocalPlayerMotion provides motion) {
                        MiniPlayerBar(playback, route, mini, Modifier.weight(1f))
                    }
                }
                if (routeSheetOpen) RouteSheetView(
                    route, playback.phase.active,
                    onAction = ::act, onStopTor = { alsoPlayback ->
                        if (alsoPlayback) tellRadio(RadioService.ACTION_STOP)
                        stopTor()
                    },
                    onChange = { openSettings(SETTINGS_SECTION_TOR) }, onDismiss = ::closeRouteSheet,
                    asksFirst = routeSheetAsks
                )
                if (wasLetIn && stored(PreferencesHelper::showsIntro)) Intro {
                    PreferencesHelper.setShowsIntro(this@MainActivity, false)
                    if (it != null) openSettings(it)
                    showNotices()
                }
                host.Sheets()
                ImportSheets(imports)
                ScheduleSheets(schedules, this@MainActivity)
                AlarmQuestions(alarms, ::allow)
            }
        }
        findViewById<ComposeView>(R.id.opening).setContent {
            // The other places need no library to be seen, and before they exist the ground is plain.
            if (opening && tab == Tab.LIBRARY) RadioTheme(look) { Opening() }
        }
        page.setContent {
            if (editing) RadioTheme(look) {
                val route by states.route.collectAsStateWithLifecycle()
                CompositionLocalProvider(LocalLogoRoute provides route.inputs) {
                    if (alarms.form != null) AlarmPage(alarms, route, library.page?.stations, { leaveEditor() }, ::allow, ::alarmLeft)
                    else if (alarms.listOpen) AlarmList(alarms, route, ::newAlarm, { leaveEditor() }, ::allow)
                    else if (schedules.form != null) SchedulePage(
                        schedules, route, library.page?.stations, this@MainActivity, { leaveEditor() }, schedules::save, ::editorClosed
                    )
                    else EditorPage(
                        editor, library.page?.genres.orEmpty(), route.inputs.torIntegrationEnabled, { leaveEditor() }, ::saveEditor, ::pickCover, ::editorClosed
                    )
                }
            }
        }
        dock.setContent {
            RadioTheme(look) {
                val route by states.route.collectAsStateWithLifecycle()
                val playback by states.playback.collectAsStateWithLifecycle()
                // A logo that had to wait for Tor or the proxy is asked for again when the route changes.
                if (!keyboardOpen) CompositionLocalProvider(LocalLogoRoute provides route.inputs, LocalPlayerMotion provides motion) {
                    Dock(playback, route, tab, mini, ::showTab, showsMini = frame.pane == null && !frame.low, showsPlaces = !frame.rail)
                }
            }
        }
        if (frame.rail) rail.setContent {
            RadioTheme(look) { Rail(tab, ::showTab, if (library.canAdd) ::addToLibrary else null, frame.low) }
        }
    }

    /** The keyboard covers the foot of the radio instead of pushing it together. */
    @Composable
    private fun PaneHeight(content: @Composable () -> Unit) = BoxWithConstraints(Modifier.fillMaxSize()) {
        var whole by remember { mutableStateOf(maxOf(maxHeight, frame.height)) }
        if (!keyboardOpen) whole = maxHeight
        Box(Modifier.wrapContentHeight(Alignment.Top, unbounded = true).height(maxOf(whole, maxHeight))) { content() }
    }

    /** From the rail, which is there in every place. */
    private fun addToLibrary() {
        if (tab != Tab.LIBRARY || editing) leaveEditor(Onward.Place(Tab.LIBRARY))
        // A page with changes asks first, and then it is not wanted any more.
        if (tab == Tab.LIBRARY && !editing) library.sheet = LibrarySheet.Add
    }

    /**
     * The places open the library when they are created, so not before the login. That a screen
     * which asks for the password is not drawn is no protection: recreate() keeps the old window,
     * which lays out the new screen at once.
     */
    private fun showPlaces() {
        // Left again before the library was open. The next login shows them.
        if (RadioDatabase.isLocked(this)) return
        if (viewPager.adapter == null) viewPager.adapter = Places(this)
        opening = false
        shownOpening = RadioDatabase.openings
        editor.libraryOpened()
        // Every place shows something of it.
        library.opened()
        schedules.libraryOpened()
        alarms.libraryOpened()
        browse.libraryOpened()
        connections.libraryOpened()
        viewPager.setCurrentItem(tab.ordinal, false)
        exportIfOpen()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        // The system keeps it outside the app, and a form or a list can name a station. Then only the place is kept.
        if (!isChangingConfigurations && LibraryLock.isEncrypted(this)) outState.clear() else saveForms(outState)
        outState.putInt(STATE_TAB, tab.ordinal)
        outState.putBoolean(STATE_PLAYER, playerOpen)
        outState.putBoolean(STATE_ROUTE_SHEET, routeSheetOpen)
        outState.putBoolean(STATE_ROUTE_SHEET_ASKS, routeSheetAsks)
        outState.putString(STATE_SHEET, host.sheet?.name)
        outState.putString(STATE_SETTINGS, settings.page?.name)
        outState.putString(STATE_EXPORT_FORMAT, exportFormat?.name)
        outState.putString(STATE_EXPORT_TO, exportTo?.toString())
    }

    private fun saveForms(outState: Bundle) {
        outState.putStringArrayList(STATE_EDITOR, editor.form?.saved())
        outState.putBoolean(STATE_EDITOR_PLAYER, editor.fromPlayer)
        outState.putBoolean(STATE_EDITOR_PASSWORD, editor.isPasswordTyped)
        outState.putStringArrayList(STATE_SCHEDULE, schedules.form?.saved())
        outState.putBoolean(STATE_SCHEDULE_PLAYER, schedules.fromPlayer)
        outState.putStringArrayList(STATE_ALARMS, alarms.state())
        outState.putBoolean(STATE_ALARMS_PLAYER, alarms.fromPlayer)
    }

    /** Show a section of the settings. */
    private fun openSettings(section: String) {
        intent.putExtra(EXTRA_SETTINGS_SECTION, section).putExtra(EXTRA_SCROLL_TO_TAB, TAB_SETTINGS)
        handleDeepLinkIntent(intent)
    }

    override fun act(action: StripAction) = when (action) {
        StripAction.START_TOR -> startTor()
        StripAction.INSTALL_INVIZIBLE -> act(SheetAction.GET_INVIZIBLE)
        StripAction.SET_UP_PROXY -> act(SheetAction.SET_UP_PROXY)
        StripAction.EDIT_STATION -> editStation()
        // The player does these itself.
        StripAction.TRY_AGAIN, StripAction.NEXT_STATION -> Unit
    }

    private fun act(action: SheetAction) {
        when (action) {
            SheetAction.START_TOR, SheetAction.TRY_AGAIN -> startTor()
            SheetAction.CANCEL, SheetAction.STOP_TOR -> stopTor()
            SheetAction.GET_INVIZIBLE -> TorManager.openInviZibleInstallPage(this)
            SheetAction.OPEN_INVIZIBLE -> TorManager.openInviZibleApp(this)
            SheetAction.SET_UP_PROXY -> openSettings(SETTINGS_SECTION_PROXY)
            SheetAction.EDIT_STATION -> editStation()
        }
    }

    /** From the page that shows how the app connects. Under a Tor rule stopping is asked first, as in the sheet. */
    fun doAboutTor(action: SheetAction) {
        if (action != SheetAction.STOP_TOR || !RadioStates.get(this).route.value.needsTor) return act(action)
        showRouteSheet(asks = true)
    }

    private fun showRouteSheet(asks: Boolean = false) {
        routeSheetAsks = asks
        routeSheetOpen = true
    }

    private fun closeRouteSheet() {
        routeSheetOpen = false
        routeSheetAsks = false
    }

    private fun startTor() {
        Connections.chooseTor(this, on = true)
        // A stream found nobody at the port, which TorManager has not noticed yet.
        if (TorManager.isConnected()) TorManager.stop()
        // The user just touched it, so InviZible may show itself.
        TorService.start(this, openInviZible = true)
    }

    /** The station that was refused without Tor plays then, as from the player. */
    private fun startTorForStation() {
        startTor()
        val states = RadioStates.get(this)
        val station = states.playback.value.station ?: return
        if (states.route.value.waitsForTor()) viewModel.waitForTor(station.streamUrl)
    }

    /**
     * Starting Tor opens InviZible, and coming back from there is a resume too. Asking then would
     * find nobody at the port yet and call it stopped, a few seconds after it was started.
     */
    private fun torJustStarted() = TorManager.state == TorManager.TorState.STARTING &&
        System.currentTimeMillis() - TorManager.startingSince < TorManager.START_LIMIT

    private fun stopTor() {
        Connections.chooseTor(this, on = false)
        TorService.stop(this)
    }

    private fun editStation() {
        val station = RadioStates.get(this).playback.value.station ?: return
        closeRouteSheet()
        // Only a saved station can be edited. For another the player says what is wrong.
        if (station.id <= 0) return openPlayer()
        edit(station)
    }

    private fun tellRadio(action: String) {
        startService(Intent(this, RadioService::class.java).setAction(action))
    }

    private fun press(button: MiniButton, station: RadioStation?) {
        chosen()
        when (button) {
            MiniButton.STOP -> tellRadio(RadioService.ACTION_STOP)
            MiniButton.PLAY -> if (station != null) {
                ContextCompat.startForegroundService(this, PlayIntentFactory.play(this, station))
            }
            MiniButton.START_TOR -> startTorForStation()
        }
    }

    /** Stop, and take the station out of the mini player. */
    override fun dismissRadio() {
        chosen()
        // The mini player goes too.
        closePlayer(toMini = false)
        tellRadio(RadioService.ACTION_STOP)
        viewModel.setCurrentStation(null)
        viewModel.setPlaying(false)
    }

    override fun onResume() {
        super.onResume()

        hideFromPhone()

        // A library that can't be opened is explained there too
        val shouldAuthenticate = RadioDatabase.trouble != null || !isAuthenticated && asksForLogin()

        if (shouldAuthenticate) {
            // The screen may have been turned before the login of its predecessor came up. One is enough.
            finishActivity(REQUEST_CODE_AUTHENTICATION)
            val intent = Intent(this, AuthenticationActivity::class.java)
            startActivityForResult(intent, REQUEST_CODE_AUTHENTICATION)
        } else if (!isAuthenticated) {
            // Mark as authenticated if no auth required (first launch or auth on launch disabled)
            isAuthenticated = true
            // Initialize repositories if not already done (for non-encrypted case)
            initializeRepositories()
            showNotices()
        }

        schedules.resumed()
        alarms.resumed()

        // Refresh Tor status when app comes to foreground (only if InviZible Pro integration is enabled)
        if (PreferencesHelper.isEmbeddedTorEnabled(this)) {
            // InviZible may have been installed while this app was in the background.
            if (TorManager.state == TorManager.TorState.INVIZIBLE_NOT_INSTALLED && TorManager.isInviZibleInstalled(this)) {
                TorManager.initialize(this)
            } else if (!torJustStarted()) TorManager.requestTorStatus(this)
        }
    }

    /** Whether whoever comes back to the app has to log in. An encrypted library always asks. */
    private fun asksForLogin() = LibraryLock.isEncrypted(this) ||
        LibraryLock.hasPassword(this) && PreferencesHelper.isAppLockEnabled(this) && PreferencesHelper.isRequireAuthOnLaunch(this)

    /** The list of apps in use would show the stations to somebody who can't log in. */
    private fun hideFromRecents() {
        val hides = asksForLogin()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            setRecentsScreenshotEnabled(!hides)
        } else {
            // Without a password only while the app is left, so that the user can still take pictures of it
            hidesStations = hides
            keepPictures()
        }
    }

    /** While the library is encrypted, Android and the services of the phone get nothing of what this screen shows. */
    private fun hideFromPhone() {
        val isEncrypted = LibraryLock.isEncrypted(this)
        hidesStations = isEncrypted && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
        keepPictures()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) window.decorView.importantForAutofill =
            if (isEncrypted) View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS else View.IMPORTANT_FOR_AUTOFILL_AUTO
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) window.decorView.importantForContentCapture =
            if (isEncrypted) View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS else View.IMPORTANT_FOR_CONTENT_CAPTURE_AUTO
        if (isEncrypted || hidesFromCapture) captureContent(!isEncrypted)
        hidesFromCapture = isEncrypted
    }

    /** Compose does not look at the marks above, and sends its texts by itself. */
    @OptIn(ExperimentalComposeUiApi::class)
    private fun captureContent(on: Boolean) {
        androidx.compose.ui.contentcapture.ContentCaptureManager.isEnabled = on
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) getSystemService(ContentCaptureManager::class.java)?.isContentCaptureEnabled = on
    }

    /** Android turns the capture on again whenever the window changes and may be seen in pictures. */
    override fun onWindowAttributesChanged(params: WindowManager.LayoutParams?) {
        super.onWindowAttributesChanged(params)
        if (hidesFromCapture) captureContent(false)
    }

    private var hidesFromCapture = false

    private var hidesStations = false
    private var showsPassword = false

    /** Whether Android may take pictures of this screen. */
    private fun keepPictures() {
        val secure = WindowManager.LayoutParams.FLAG_SECURE
        val hides = hidesStations || showsPassword
        if (hides != (window.attributes.flags and secure != 0)) window.setFlags(if (hides) secure else 0, secure)
    }

    override fun onPause() {
        super.onPause()
        hideFromRecents()
        // The app is not left when this screen is only made anew. Asking for the password then would
        // never end on a phone that lies on its side: the login is upright, so the screen behind
        // it is turned, and made anew, right after every login.
        viewModel.staysUnlocked = isChangingConfigurations && isAuthenticated
        if (isChangingConfigurations) return

        privacy.hideCode()
        // Reset authentication state when app goes to background
        isAuthenticated = false

        notices.dismiss()
        // An encrypted library is closed, and only the password opens it again
        LibraryLock.lock(this)
        if (LibraryLock.isEncrypted(this)) {
            // Reset repositories flag so they get re-initialized after authentication on resume
            repositoriesInitialized = false
            forgetLibrary()
        }
    }

    /** The screens keep what they have read, and it could be found in the memory for as long as the app is not ended. */
    private fun forgetLibrary() {
        library.libraryLocked()
        browse.libraryLocked()
        schedules.libraryLocked()
        alarms.libraryLocked()
        editor.libraryLocked()
        connections.libraryLocked()
        host.libraryLocked()
        // A station that waits for Tor plays as soon as the user is back
        if (viewModel.waitingForTor == null && radioService?.forgetStopped() == true) {
            viewModel.forgetStation()
            PlaylistResolver.forgetAll()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        // A login that ends in another way, such as by a link to this screen, has not let anybody in.
        // And one that was locked again since asks again.
        if (requestCode == REQUEST_CODE_AUTHENTICATION && resultCode == RESULT_OK && !RadioDatabase.isLocked(this)) {
            isAuthenticated = true

            // Initialize repositories now that user is authenticated
            // This is especially important for database encryption case
            initializeRepositories()
            showNotices()
        }
        if (requestCode == REQUEST_CODE_EXPORT) {
            exportTo = data?.data?.takeIf { resultCode == RESULT_OK }
            if (exportTo == null) exportFormat = null
            exportIfOpen()
        }
        val picked = data?.data?.takeIf { resultCode == RESULT_OK } ?: return
        when (requestCode) {
            REQUEST_CODE_IMPORT -> imports.read(picked, resources)
            REQUEST_CODE_COVER -> editor.useImage(picked)
            REQUEST_CODE_FOLDER -> useRecordingFolder(picked)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        // Unregister playback state receiver
        LocalBroadcastManager.getInstance(this).unregisterReceiver(playbackStateReceiver)

        if (isServiceBound) {
            unbindService(serviceConnection)
            isServiceBound = false
        }
    }

    companion object {
        // Request code for authentication
        private const val REQUEST_CODE_AUTHENTICATION = 1001
        private const val REQUEST_CODE_EXPORT = 1002
        private const val REQUEST_CODE_IMPORT = 1003
        private const val REQUEST_CODE_COVER = 1004
        private const val REQUEST_CODE_FOLDER = 1005

        /** Many file managers know no type for playlists, so everything can be chosen. */
        private val IMPORT_TYPES = arrayOf(
            "text/csv", "text/comma-separated-values", "application/json", "audio/x-mpegurl", "audio/mpegurl", "audio/x-scpls", "*/*"
        )

        // Broadcast action for like state changes
        const val BROADCAST_LIKE_STATE_CHANGED = "com.opensource.i2pradio.LIKE_STATE_CHANGED"
        const val EXTRA_STATION_ID = "station_id"
        const val EXTRA_RADIO_BROWSER_UUID = "radio_browser_uuid"
        const val EXTRA_IS_LIKED = "is_liked"

        // The places that a link can name, see Tab. 2 opens the player.
        const val TAB_LIBRARY = 0
        const val TAB_BROWSE = 1
        const val TAB_NOW_PLAYING = 2
        const val TAB_SETTINGS = 3

        /**
         * Intent extra: integer tab index (0..3) to switch to on launch.
         * Used by deep links (e.g. the Android Auto first-connect
         * notification posted by [com.opensource.i2pradio.auto.DeutsiaMediaLibraryService]).
         */
        const val EXTRA_SCROLL_TO_TAB = "scroll_to_tab"

        /**
         * Intent extra: optional Settings section to scroll to after
         * switching tabs, one of the SETTINGS_SECTION constants. Read by [com.opensource.i2pradio.ui.SettingsFragment]
         * via the activity intent.
         */
        const val EXTRA_SETTINGS_SECTION = "settings_section"
        const val SETTINGS_SECTION_ANDROID_AUTO = "android_auto"
        const val SETTINGS_SECTION_TOR = "tor"
        const val SETTINGS_SECTION_PROXY = "proxy"
        const val SETTINGS_SECTION_RECORDINGS = "recordings"
        const val SETTINGS_SECTION_APPEARANCE = "appearance"
        /** On the page about privacy: what the app may contact. */
        const val SETTINGS_SECTION_PRIVACY = "privacy"
        const val SETTINGS_SECTION_RECOVERY = "recovery"
        const val SETTINGS_SECTION_FINGER = "finger"
        const val SETTINGS_SECTION_ENCRYPTION = "encryption"
        /** There too: what it remembers. */
        const val SETTINGS_SECTION_HISTORY = "history"

        /** Without a question Android answers a permission request faster than anybody could. */
        private const val NOBODY_ANSWERS_MS = 500L

        private const val STATE_TAB = "shell_tab"
        private const val STATE_PLAYER = "shell_player"
        private const val STATE_ROUTE_SHEET = "shell_route_sheet"
        private const val STATE_ROUTE_SHEET_ASKS = "shell_route_sheet_asks"
        private const val STATE_SHEET = "shell_sheet"
        private const val STATE_EDITOR = "editor"
        private const val STATE_EDITOR_PLAYER = "editor_player"
        private const val STATE_EDITOR_PASSWORD = "editor_password"
        private const val STATE_SCHEDULE = "schedule"
        private const val STATE_SCHEDULE_PLAYER = "schedule_player"
        private const val STATE_ALARMS = "alarms"
        private const val STATE_ALARMS_PLAYER = "alarms_player"
        private const val STATE_SETTINGS = "settings_page"
        private const val STATE_EXPORT_FORMAT = "export_format"
        private const val STATE_EXPORT_TO = "export_to"

        // Stream error toast debounce to prevent spam
        private const val ERROR_TOAST_COOLDOWN_MS = 30_000L // 30 seconds
        private val lastErrorToastTimes = mutableMapOf<String, Long>()

        /**
         * Check if enough time has passed since the last toast for this error type.
         * Returns true if we should show the toast, false if it should be suppressed.
         */
        @Synchronized
        fun shouldShowErrorToast(errorType: String?): Boolean {
            if (errorType == null) return true
            val now = System.currentTimeMillis()
            val lastTime = lastErrorToastTimes[errorType] ?: 0L
            return if (now - lastTime >= ERROR_TOAST_COOLDOWN_MS) {
                lastErrorToastTimes[errorType] = now
                true
            } else {
                false
            }
        }
    }

    private class Places(activity: AppCompatActivity) : FragmentStateAdapter(activity) {
        override fun getItemCount() = Tab.entries.size

        // The numbers from before, when Now Playing was one of the pages. Its saved state is dropped.
        override fun getItemId(position: Int) = Tab.entries[position].number.toLong()
        override fun containsItem(itemId: Long) = Tab.entries.any { it.number.toLong() == itemId }

        override fun createFragment(position: Int): Fragment = when (Tab.entries[position]) {
            Tab.LIBRARY -> LibraryFragment()
            Tab.BROWSE -> BrowseFragment()
            Tab.SETTINGS -> SettingsFragment()
        }
    }
}
