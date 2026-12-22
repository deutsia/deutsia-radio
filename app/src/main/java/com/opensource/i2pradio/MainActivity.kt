package com.opensource.i2pradio

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.view.View
import android.widget.Toast
import android.widget.FrameLayout
import androidx.core.graphics.ColorUtils
import androidx.core.view.WindowCompat
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.viewpager2.adapter.FragmentStateAdapter
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.color.DynamicColors
import com.opensource.i2pradio.ui.SettingsFragment
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.tabs.TabLayout
import com.google.android.material.tabs.TabLayoutMediator
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.data.RadioRepository
import com.opensource.i2pradio.data.radiobrowser.RadioBrowserRepository
import com.opensource.i2pradio.tor.TorManager
import com.opensource.i2pradio.ui.MiniPlayerView
import com.opensource.i2pradio.ui.NowPlayingFragment
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.RadioViewModel
import com.opensource.i2pradio.ui.StationActionHelper
import com.opensource.i2pradio.ui.LibraryFragment
import com.opensource.i2pradio.ui.TorQuickControlBottomSheet
import com.opensource.i2pradio.ui.SleepTimerStatusView
import com.opensource.i2pradio.ui.TorStatusView
import com.opensource.i2pradio.ui.CustomProxyStatusView
import com.opensource.i2pradio.ui.LocaleHelper
import com.opensource.i2pradio.ui.browse.BrowseContainerFragment
import com.opensource.i2pradio.utils.BiometricAuthManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {
    private lateinit var viewPager: ViewPager2
    private lateinit var tabLayout: TabLayout
    private lateinit var toolbar: MaterialToolbar
    private lateinit var miniPlayerContainer: FrameLayout
    private lateinit var miniPlayerView: MiniPlayerView
    private lateinit var torStatusView: TorStatusView
    private lateinit var customProxyStatusView: CustomProxyStatusView
    private lateinit var sleepTimerStatusView: SleepTimerStatusView
    private lateinit var repository: RadioRepository
    private lateinit var radioBrowserRepository: RadioBrowserRepository
    private val viewModel: RadioViewModel by viewModels()
    private var repositoriesInitialized = false  // Track if repositories have been initialized

    private var radioService: RadioService? = null
    private var isServiceBound = false
    private var miniPlayerManuallyClosed = false
    private var lastStationId: Long? = null
    private var lastStationUrl: String? = null  // Use URL to detect station changes for unsaved stations
    private var isAuthenticated = false  // Track authentication state
    private var isLibraryLocked = false  // Whether the library was locked when this screen was created
    private var isFirstLaunch = true  // Track if this is the first launch

    // Tor state listener
    private val torStateListener: (TorManager.TorState) -> Unit = { state ->
        runOnUiThread {
            torStatusView.updateState(state)

            // Sync preference when Tor becomes connected
            // This ensures the Settings toggle reflects the actual connection state
            // and prevents confusion where the status shows "Connected" but the toggle is off
            if (state == TorManager.TorState.CONNECTED) {
                if (!PreferencesHelper.isEmbeddedTorEnabled(this@MainActivity)) {
                    PreferencesHelper.setEmbeddedTorEnabled(this@MainActivity, true)
                }
            }
        }
    }

    // Broadcast receiver for playback state, cover art, like state, and proxy mode changes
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
                    // Update ViewModel which will trigger MiniPlayer update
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
                            miniPlayerView.updateLikeState(isLiked)
                        }
                    }
                }
                BROADCAST_PROXY_MODE_CHANGED -> {
                    // Update proxy status view visibility
                    updateProxyStatusViewVisibility()
                }
                RadioService.BROADCAST_SLEEP_TIMER_STATE_CHANGED -> {
                    val remainingMs = intent.getLongExtra(RadioService.EXTRA_SLEEP_TIMER_REMAINING_MS, 0L)
                    if (::sleepTimerStatusView.isInitialized) {
                        sleepTimerStatusView.updateRemaining(remainingMs)
                    }
                }
                RadioService.BROADCAST_STREAM_ERROR -> {
                    if (context != null) {
                        val errorType = intent.getStringExtra(RadioService.EXTRA_STREAM_ERROR_TYPE)
                        val errorMessage = when (errorType) {
                            RadioService.ERROR_TYPE_TOR_NOT_CONNECTED -> getString(R.string.error_tor_not_connected)
                            RadioService.ERROR_TYPE_I2P_NOT_CONNECTED -> getString(R.string.error_i2p_not_connected)
                            RadioService.ERROR_TYPE_CUSTOM_PROXY_NOT_CONFIGURED -> getString(R.string.error_custom_proxy_not_configured)
                            RadioService.ERROR_TYPE_STATION_PROXY_INVALID -> getString(R.string.error_station_proxy_invalid)
                            RadioService.ERROR_TYPE_MAX_RETRIES -> getString(R.string.error_stream_max_retries)
                            RadioService.ERROR_TYPE_STREAM_FAILED -> getString(R.string.error_stream_failed)
                            RadioService.ERROR_TYPE_UNSUPPORTED_CODEC -> {
                                val codecName = intent.getStringExtra(RadioService.EXTRA_UNSUPPORTED_CODEC_NAME) ?: "This"
                                getString(R.string.error_unsupported_codec, codecName)
                            }
                            RadioService.ERROR_TYPE_PLAYLIST_UNREADABLE -> getString(R.string.error_playlist_unreadable)
                            RadioService.ERROR_TYPE_STATION_GEOBLOCKED -> getString(R.string.error_station_geoblocked)
                            RadioService.ERROR_TYPE_STATION_GONE -> getString(R.string.error_station_gone)
                            RadioService.ERROR_TYPE_STATION_AUTH_REQUIRED -> getString(R.string.error_station_auth_required)
                            else -> getString(R.string.error_stream_failed)
                        }
                        // Privacy/security errors always show, others respect toast setting
                        // Use debounce to prevent spam (same error won't show again for 30 seconds)
                        val isPrivacyError = errorType in listOf(
                            RadioService.ERROR_TYPE_TOR_NOT_CONNECTED,
                            RadioService.ERROR_TYPE_I2P_NOT_CONNECTED,
                            RadioService.ERROR_TYPE_CUSTOM_PROXY_NOT_CONFIGURED,
                            RadioService.ERROR_TYPE_STATION_PROXY_INVALID
                        )
                        val shouldShow = isPrivacyError || !PreferencesHelper.isToastMessagesDisabled(context)
                        if (shouldShow && shouldShowErrorToast(errorType)) {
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

                // Sync the toolbar countdown with whatever timer the service is
                // already running (e.g., after process recreation).
                if (::sleepTimerStatusView.isInitialized) {
                    sleepTimerStatusView.updateRemaining(service.getSleepTimerRemainingMillis())
                }

                // Restore the last-played station so the Now Playing view
                // shows it again after a fresh launch, even if the service
                // isn't currently playing. The mini player surfaces a play
                // button in that state so the user can resume.
                if (viewModel.getCurrentStation() == null) {
                    val savedStation = PreferencesHelper.getCurrentStation(this@MainActivity)
                    if (savedStation != null) {
                        viewModel.setCurrentStation(savedStation)
                    }
                }
                viewModel.syncWithService(service.getActiveStationId(), service.getRunningRecording())
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            radioService = null
            isServiceBound = false
        }
    }
    fun switchToLibraryTab() {
        viewPager.currentItem = 0
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Update the activity's intent so SettingsFragment (which reads
        // requireActivity().intent for its scroll-to hint) sees the new
        // extras instead of the original launch intent.
        setIntent(intent)
        handleDeepLinkIntent(intent)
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
        val tab = intent.getIntExtra(EXTRA_SCROLL_TO_TAB, -1)
        if (tab in 0..3) {
            viewPager.currentItem = tab
        }
    }

    /**
     * Initialize repositories and load preset stations
     * This is called either immediately in onCreate() if no encryption,
     * or after authentication in onResume() if database encryption is enabled
     *
     * When database encryption is enabled, repository initialization involves:
     * - SQLCipher native library loading
     * - Encrypted database opening with key derivation
     * These operations are CPU-intensive and must run off the main thread to avoid ANR.
     */
    private fun initializeRepositories() {
        if (repositoriesInitialized) {
            return  // Already initialized
        }

        val isDbEncryptionEnabled = com.opensource.i2pradio.utils.DatabaseEncryptionManager.isDatabaseEncryptionEnabled(this)

        if (isDbEncryptionEnabled) {
            // With database encryption, initialization is slow (SQLCipher + key derivation)
            // Run on IO thread to avoid ANR
            lifecycleScope.launch(Dispatchers.IO) {
                try {
                    repository = RadioRepository(this@MainActivity)
                    radioBrowserRepository = RadioBrowserRepository(this@MainActivity)
                } catch (e: IllegalStateException) {
                    // The user left the app at once, which locked the library. The next login tries again.
                    android.util.Log.w("MainActivity", "Library not opened: it is locked")
                    return@launch
                }
                repositoriesInitialized = true
                repository.initializePresetStations(this@MainActivity)
            }
        } else {
            // Without encryption, initialization is fast enough for main thread
            repository = RadioRepository(this)
            radioBrowserRepository = RadioBrowserRepository(this)
            repositoriesInitialized = true

            lifecycleScope.launch(Dispatchers.IO) {
                repository.initializePresetStations(this@MainActivity)
            }
        }
    }

    override fun attachBaseContext(newBase: Context) {
        // Apply saved language preference before activity is created
        super.attachBaseContext(LocaleHelper.applyLanguage(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Apply saved theme BEFORE super.onCreate
        val savedTheme = PreferencesHelper.getThemeMode(this)
        AppCompatDelegate.setDefaultNightMode(savedTheme)

        // Apply color scheme theme (only if Material You is disabled)
        // Material You takes precedence when enabled on Android 12+
        val isMaterialYouEnabled = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                PreferencesHelper.isMaterialYouEnabled(this)

        if (!isMaterialYouEnabled) {
            // Apply custom color scheme based on user preference
            val colorScheme = PreferencesHelper.getColorScheme(this)
            val themeResId = when (colorScheme) {
                "classic" -> R.style.Theme_I2PRadio // Greyscale
                "blue" -> R.style.Theme_I2PRadio_Blue
                "peach" -> R.style.Theme_I2PRadio_Peach
                "green" -> R.style.Theme_I2PRadio_Green
                "purple" -> R.style.Theme_I2PRadio_Purple
                "orange" -> R.style.Theme_I2PRadio_Orange
                else -> R.style.Theme_I2PRadio_Purple // new default
            }
            setTheme(themeResId)
        } else {
            // Apply Material You dynamic colors if enabled (Android 12+)
            DynamicColors.applyToActivityIfAvailable(this)
        }

        // The tabs need the library. Restoring them now would open it before the user has logged in,
        // e.g. after a rotation. They are created anew once this screen is shown after the login.
        isLibraryLocked = RadioDatabase.isLocked(this)
        super.onCreate(if (isLibraryLocked) null else savedInstanceState)
        setContentView(R.layout.activity_main)

        // Make status bar icon brightness follow the actual app surface
        // colour, not just the system night-mode flag. Some color schemes
        // produce a light-tinted surface even in dark mode (and vice-versa
        // for Material You), and the system default would otherwise leave
        // status-bar icons invisible against it.
        applyStatusBarAppearance()

        // Preserve authentication state if we're recreating for UI changes (theme/color/language)
        // This prevents requiring re-authentication when the user changes visual settings
        // An encrypted library is locked again by now, and only the password opens it.
        if (savedInstanceState != null && preserveAuthOnRecreate) {
            isAuthenticated = !isLibraryLocked
            isFirstLaunch = false  // Not a true first launch, just a UI recreation
            preserveAuthOnRecreate = false
        }

        // Check if database encryption is enabled
        val isDbEncryptionEnabled = com.opensource.i2pradio.utils.DatabaseEncryptionManager.isDatabaseEncryptionEnabled(this)

        // If database encryption is NOT enabled, initialize repositories immediately
        // If it IS enabled, we'll initialize after authentication in onResume()
        if (!isDbEncryptionEnabled) {
            initializeRepositories()
        }

        toolbar = findViewById(R.id.toolbar)
        setSupportActionBar(toolbar)

        viewPager = findViewById(R.id.viewPager)
        tabLayout = findViewById(R.id.tabLayout)
        miniPlayerContainer = findViewById(R.id.miniPlayerContainer)

        // Setup Tor status indicator in toolbar
        setupTorStatusView()
        setupSleepTimerStatusView()

        setupViewPager()
        setupMiniPlayer()

        // Handle launch-time deep links (e.g. tap on the Android Auto
        // first-connect notification posted by DeutsiaMediaLibraryService).
        handleDeepLinkIntent(intent)
        if (isLibraryLocked && savedInstanceState != null) {
            viewPager.setCurrentItem(savedInstanceState.getInt(STATE_TAB), false)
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
            addAction(RadioService.BROADCAST_SLEEP_TIMER_STATE_CHANGED)
            addAction(BROADCAST_LIKE_STATE_CHANGED)
            addAction(BROADCAST_PROXY_MODE_CHANGED)
        }
        LocalBroadcastManager.getInstance(this).registerReceiver(playbackStateReceiver, filter)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_TAB, viewPager.currentItem)
    }

    override fun onRestoreInstanceState(savedInstanceState: Bundle) {
        // The tabs in there were not restored, see onCreate
        if (!isLibraryLocked) super.onRestoreInstanceState(savedInstanceState)
    }

    /**
     * Resolve the toolbar/surface colour we draw behind the status bar and
     * flip the status bar icon brightness so the icons stay legible. Without
     * this, light-tinted themes in dark mode (or dark Material You schemes
     * over a forced-light app) leave the status bar icons washed out.
     */
    private fun applyStatusBarAppearance() {
        val surfaceColor = com.google.android.material.color.MaterialColors.getColor(
            this,
            com.google.android.material.R.attr.colorSurface,
            android.graphics.Color.BLACK
        )

        val isLightSurface = ColorUtils.calculateLuminance(surfaceColor) > 0.5
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        // isAppearanceLightStatusBars=true draws DARK icons (for use over a
        // light background); false draws light icons.
        controller.isAppearanceLightStatusBars = isLightSurface
    }

    private fun setupTorStatusView() {
        torStatusView = findViewById(R.id.torStatusView)
        customProxyStatusView = findViewById(R.id.customProxyStatusView)

        // Set compact mode for toolbar (icon + short text)
        torStatusView.setCompactMode(false)
        customProxyStatusView.setCompactMode(false)

        // Handle click to show quick control bottom sheet
        torStatusView.setOnStatusClickListener {
            showTorQuickControlBottomSheet()
        }

        // Handle click on custom proxy status to show settings
        customProxyStatusView.setOnStatusClickListener {
            // Check if Force Custom Proxy is enabled but proxy not configured
            val isForceCustomProxy = PreferencesHelper.isForceCustomProxy(this) ||
                                     PreferencesHelper.isForceCustomProxyExceptTorI2P(this)
            val proxyHost = PreferencesHelper.getCustomProxyHost(this)

            if (isForceCustomProxy && proxyHost.isEmpty()) {
                // Show snackbar explaining no leak occurred before navigating to settings
                com.google.android.material.snackbar.Snackbar.make(
                    findViewById(android.R.id.content),
                    R.string.custom_proxy_blocked_snackbar,
                    com.google.android.material.snackbar.Snackbar.LENGTH_LONG
                ).show()
            }

            // Navigate to settings tab (index 3)
            viewPager.currentItem = 3
        }

        // Listen for Tor state changes
        TorManager.addStateListener(torStateListener)

        // Update initial state and switch visibility based on Force Custom Proxy setting
        updateProxyStatusViewVisibility()
    }

    private fun setupSleepTimerStatusView() {
        sleepTimerStatusView = findViewById(R.id.sleepTimerStatusView)
        sleepTimerStatusView.setOnSleepTimerClickListener {
            // Tap cancels the running timer.
            val intent = Intent(this, RadioService::class.java).apply {
                action = RadioService.ACTION_CANCEL_SLEEP_TIMER
            }
            startService(intent)
            PreferencesHelper.setSleepTimerMinutes(this, 0)
            if (!PreferencesHelper.isToastMessagesDisabled(this)) {
                android.widget.Toast.makeText(
                    this,
                    getString(R.string.sleep_timer_cancelled),
                    android.widget.Toast.LENGTH_SHORT
                ).show()
            }
        }
        // Initial state — covers the case where the service was already
        // running before this Activity was created.
        radioService?.let {
            sleepTimerStatusView.updateRemaining(it.getSleepTimerRemainingMillis())
        }
    }

    /**
     * Update proxy status view visibility based on Force Custom Proxy and Tor Force Mode settings
     */
    private fun updateProxyStatusViewVisibility() {
        val isForceCustomProxy = PreferencesHelper.isForceCustomProxy(this)
        val isForceCustomProxyExceptTorI2P = PreferencesHelper.isForceCustomProxyExceptTorI2P(this)
        val isForceTorAll = PreferencesHelper.isForceTorAll(this)
        val isForceTorExceptI2P = PreferencesHelper.isForceTorExceptI2P(this)

        if (isForceCustomProxy || isForceCustomProxyExceptTorI2P) {
            // Show custom proxy status, hide Tor status
            torStatusView.visibility = View.GONE
            customProxyStatusView.visibility = View.VISIBLE

            // Update custom proxy state
            val proxyHost = PreferencesHelper.getCustomProxyHost(this)
            val protocol = PreferencesHelper.getCustomProxyProtocol(this)
            val port = PreferencesHelper.getCustomProxyPort(this)
            customProxyStatusView.updateStateFromConfig(true, proxyHost, protocol, port)
        } else {
            // Show Tor status (always visible when Tor is enabled, including force mode)
            // Hide custom proxy status
            torStatusView.visibility = View.VISIBLE
            customProxyStatusView.visibility = View.GONE

            // Update Tor state
            torStatusView.updateState(TorManager.state)
        }
    }

    /** Show the Tor section of the settings, where the Force Tor switches are. */
    fun openTorSettings() {
        intent.putExtra(EXTRA_SETTINGS_SECTION, SETTINGS_SECTION_TOR)
        viewPager.currentItem = TAB_SETTINGS
        // If the tab does not exist yet it reads the extra when it is created
        supportFragmentManager.fragments.filterIsInstance<com.opensource.i2pradio.ui.SettingsFragment>()
            .firstOrNull()?.scrollToRequestedSection()
    }

    private fun showTorQuickControlBottomSheet() {
        val bottomSheet = TorQuickControlBottomSheet.newInstance()
        bottomSheet.show(supportFragmentManager, TorQuickControlBottomSheet.TAG)
    }

    private fun setupMiniPlayer() {
        miniPlayerView = MiniPlayerView(this)
        miniPlayerContainer.addView(miniPlayerView)

        // Observe current station
        viewModel.currentStation.observe(this) { station ->
            if (station == null) {
                // Station cleared - hide mini player
                miniPlayerView.setStation(null)
                miniPlayerContainer.visibility = View.GONE
                viewModel.setMiniPlayerVisible(false)
                miniPlayerManuallyClosed = false
                lastStationId = null
                lastStationUrl = null
            } else {
                // Check if this is a new station (user clicked a new radio)
                // Use both ID and URL to detect changes - this handles unsaved browse stations
                // which all have id=0 but different URLs
                val isNewStation = if (station.id != 0L) {
                    lastStationId != station.id
                } else {
                    // For unsaved stations (id=0), compare by stream URL
                    lastStationUrl != station.streamUrl
                }

                if (isNewStation) {
                    // Reset the manually closed flag when a new station is selected
                    miniPlayerManuallyClosed = false
                    lastStationId = station.id
                    lastStationUrl = station.streamUrl

                    miniPlayerView.setStation(station)
                    // E.g. after a skip from the notification: it would cover Now Playing.
                    val isOnNowPlaying = viewPager.currentItem == TAB_NOW_PLAYING
                    if (isOnNowPlaying) miniPlayerView.hideForNowPlaying()
                    miniPlayerContainer.visibility = if (isOnNowPlaying) View.INVISIBLE else View.VISIBLE
                    viewModel.setMiniPlayerVisible(!isOnNowPlaying)
                } else {
                    // Same station, just update like state without animations
                    miniPlayerView.refreshStation(station)
                }
            }
        }

        // Observe playing state
        viewModel.isPlaying.observe(this) { isPlaying ->
            miniPlayerView.setPlayingState(isPlaying)
        }

        // Observe buffering state to show/hide loading indicator
        viewModel.isBuffering.observe(this) { isBuffering ->
            miniPlayerView.setBufferingState(isBuffering)
        }

        // Observe cover art updates for real-time updates
        viewModel.coverArtUpdate.observe(this) { update ->
            update?.let {
                miniPlayerView.updateCoverArt(it.coverArtUri)
            }
        }

        // Click mini-player to go to Now Playing tab
        miniPlayerView.setOnMiniPlayerClickListener {
            viewPager.currentItem = 2  // Switch to Now Playing tab (index 2 now)
        }

        // Play/pause toggle - update ViewModel to sync state and trigger animation
        miniPlayerView.setOnPlayPauseToggleListener { isPlaying ->
            viewModel.setPlaying(isPlaying)
        }

        // Close button stops playback and hides the mini player
        miniPlayerView.setOnCloseListener {
            miniPlayerManuallyClosed = true
            // Stop the radio service
            val stopIntent = Intent(this, RadioService::class.java).apply {
                action = RadioService.ACTION_STOP
            }
            startService(stopIntent)
            // Clear the station from ViewModel
            viewModel.setCurrentStation(null)
            viewModel.setPlaying(false)
            miniPlayerView.setStation(null)
            miniPlayerContainer.visibility = View.GONE
            viewModel.setMiniPlayerVisible(false)
        }

        // Like button toggles liked state in database
        miniPlayerView.setOnLikeToggleListener { station ->
            lifecycleScope.launch(Dispatchers.IO) {
                // Check if this is a global radio (has radioBrowserUuid)
                if (!station.radioBrowserUuid.isNullOrEmpty()) {
                    // For global radios, use StationActionHelper for consistent behavior
                    // This matches NowPlayingFragment and BrowseStationsFragment:
                    // - Liking saves the station as liked (with proxy settings preserved)
                    // - Unliking deletes the station entirely from the library
                    val result = StationActionHelper.toggleLikeForGlobalRadio(
                        radioBrowserRepository,
                        station
                    )

                    withContext(Dispatchers.Main) {
                        miniPlayerView.updateLikeState(result.isLiked)
                        viewModel.updateCurrentStationLikeState(result.isLiked)

                        // Broadcast and show toast using shared helper
                        StationActionHelper.broadcastLikeStateChange(this@MainActivity, result)
                        StationActionHelper.showLikeToast(this@MainActivity, station.name, result)
                    }
                } else {
                    // For non-global radios (user stations, bundled stations), use regular toggle
                    repository.toggleLike(station.id)
                    val updatedStation = repository.getStationById(station.id)
                    withContext(Dispatchers.Main) {
                        updatedStation?.let {
                            miniPlayerView.updateLikeState(it.isLiked)
                            viewModel.updateCurrentStationLikeState(it.isLiked)

                            // Broadcast like state change to all views
                            val broadcastIntent = Intent(BROADCAST_LIKE_STATE_CHANGED).apply {
                                putExtra(EXTRA_IS_LIKED, it.isLiked)
                                putExtra(EXTRA_STATION_ID, it.id)
                                putExtra(EXTRA_RADIO_BROWSER_UUID, station.radioBrowserUuid)
                            }
                            LocalBroadcastManager.getInstance(this@MainActivity).sendBroadcast(broadcastIntent)

                            // Show toast message for both like and unlike
                            if (!PreferencesHelper.isToastMessagesDisabled(this@MainActivity)) {
                                if (it.isLiked) {
                                    Toast.makeText(
                                        this@MainActivity,
                                        getString(R.string.station_saved, station.name),
                                        Toast.LENGTH_SHORT
                                    ).show()
                                } else {
                                    Toast.makeText(
                                        this@MainActivity,
                                        getString(R.string.station_removed, station.name),
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun setupViewPager() {
        val adapter = ViewPagerAdapter(this)
        viewPager.adapter = adapter

        // Enable horizontal swipe navigation between tabs
        // Note: BrowseStationsFragment handles nested scrolling to prevent conflicts
        // with horizontal carousels
        viewPager.isUserInputEnabled = true

        // Add smooth page transformation with fade and slight scale
        viewPager.setPageTransformer { page, position ->
            val absPosition = kotlin.math.abs(position)
            // Fade effect
            page.alpha = 1f - absPosition * 0.25f
            // Slight scale effect
            val scale = 1f - absPosition * 0.04f
            page.scaleX = scale
            page.scaleY = scale
        }

        TabLayoutMediator(tabLayout, viewPager) { tab, position ->
            tab.text = when (position) {
                0 -> getString(R.string.tab_radios)
                1 -> getString(R.string.tab_browse)
                2 -> getString(R.string.tab_now_playing)
                3 -> getString(R.string.tab_settings)
                else -> ""
            }
        }.attach()

        // Handle page changes to show/hide mini player
        viewPager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                super.onPageSelected(position)
                if (position == 2) {
                    // On Now Playing tab - keep mini player hidden
                    miniPlayerView.hideForNowPlaying()
                    miniPlayerContainer.visibility = View.INVISIBLE
                    viewModel.setMiniPlayerVisible(false)
                } else {
                    // On other tabs - show mini player if station is playing
                    if (viewModel.currentStation.value != null && !miniPlayerManuallyClosed) {
                        miniPlayerContainer.visibility = View.VISIBLE
                        miniPlayerView.showWithAnimation()
                        viewModel.setMiniPlayerVisible(true)
                    } else {
                        viewModel.setMiniPlayerVisible(false)
                    }
                }
            }
        })
    }

    override fun onResume() {
        super.onResume()

        // Check if authentication is required
        val isAppLockEnabled = PreferencesHelper.isAppLockEnabled(this)
        val requireAuthOnLaunch = PreferencesHelper.isRequireAuthOnLaunch(this)
        val hasPassword = BiometricAuthManager.hasPassword(this)
        val isDbEncryptionEnabled = com.opensource.i2pradio.utils.DatabaseEncryptionManager.isDatabaseEncryptionEnabled(this)

        // Show authentication if:
        // 1. Password is set AND
        // 2. Either:
        //    a) App lock is enabled AND require auth on launch is enabled AND not authenticated, OR
        //    b) Database encryption is enabled AND not authenticated
        // Note: Database encryption ALWAYS requires authentication on launch
        val shouldAuthenticate = hasPassword &&
            ((isAppLockEnabled && requireAuthOnLaunch && !isAuthenticated) ||
             (isDbEncryptionEnabled && !isAuthenticated))

        if (shouldAuthenticate) {
            // Launch authentication activity
            val intent = Intent(this, AuthenticationActivity::class.java)
            startActivityForResult(intent, REQUEST_CODE_AUTHENTICATION)
        } else if (!isAuthenticated) {
            // Mark as authenticated if no auth required (first launch or auth on launch disabled)
            isAuthenticated = true
            // Initialize repositories if not already done (for non-encrypted case)
            initializeRepositories()
        }

        // Mark first launch as complete
        isFirstLaunch = false

        // Refresh Tor status when app comes to foreground (only if InviZible Pro integration is enabled)
        if (PreferencesHelper.isEmbeddedTorEnabled(this)) {
            TorManager.requestTorStatus(this)
        }
    }

    override fun onPause() {
        super.onPause()
        // Reset authentication state when app goes to background
        isAuthenticated = false

        // Clear session password for database encryption
        com.opensource.i2pradio.data.RadioDatabase.clearSessionPassword()

        // Close database to ensure it's re-opened with fresh authentication next time
        if (com.opensource.i2pradio.utils.DatabaseEncryptionManager.isDatabaseEncryptionEnabled(this)) {
            com.opensource.i2pradio.data.RadioDatabase.closeDatabase()
            // Reset repositories flag so they get re-initialized after authentication on resume
            repositoriesInitialized = false
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_CODE_AUTHENTICATION) {
            // If authentication activity finished, mark as authenticated
            isAuthenticated = true

            // Initialize repositories now that user is authenticated
            // This is especially important for database encryption case
            initializeRepositories()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        // Remove Tor state listener
        TorManager.removeStateListener(torStateListener)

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

        private const val STATE_TAB = "selected_tab"

        // Broadcast action for like state changes
        const val BROADCAST_LIKE_STATE_CHANGED = "com.opensource.i2pradio.LIKE_STATE_CHANGED"
        const val EXTRA_STATION_ID = "station_id"
        const val EXTRA_RADIO_BROWSER_UUID = "radio_browser_uuid"
        const val EXTRA_IS_LIKED = "is_liked"

        // Broadcast action for saved/library state changes
        const val BROADCAST_SAVED_STATE_CHANGED = "com.opensource.i2pradio.SAVED_STATE_CHANGED"
        const val EXTRA_IS_SAVED = "is_saved"

        // Broadcast action for proxy mode changes
        const val BROADCAST_PROXY_MODE_CHANGED = "com.opensource.i2pradio.PROXY_MODE_CHANGED"

        // Tab indices for the main ViewPager.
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
         * switching tabs. Currently only [SETTINGS_SECTION_ANDROID_AUTO]
         * is recognized. Read by [com.opensource.i2pradio.ui.SettingsFragment]
         * via the activity intent.
         */
        const val EXTRA_SETTINGS_SECTION = "settings_section"
        const val SETTINGS_SECTION_ANDROID_AUTO = "android_auto"
        const val SETTINGS_SECTION_TOR = "tor"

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

        // Flag to preserve authentication state across activity recreation (for UI changes like themes)
        @Volatile
        private var preserveAuthOnRecreate = false

        /**
         * Call this before activity.recreate() to preserve authentication state.
         * This prevents requiring re-authentication when changing themes, colors, or languages.
         */
        @JvmStatic
        fun prepareForUiRecreate() {
            preserveAuthOnRecreate = true
        }
    }

    private inner class ViewPagerAdapter(activity: AppCompatActivity) :
        FragmentStateAdapter(activity) {

        override fun getItemCount(): Int = 4

        override fun createFragment(position: Int): Fragment {
            return when (position) {
                0 -> LibraryFragment()
                1 -> BrowseContainerFragment()
                2 -> NowPlayingFragment()
                3 -> SettingsFragment()
                else -> LibraryFragment()  // Fallback
            }
        }
    }
}