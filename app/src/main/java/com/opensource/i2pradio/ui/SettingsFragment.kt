package com.opensource.i2pradio.ui

import com.opensource.i2pradio.ui.shell.Place
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.OvershootInterpolator
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatDelegate
import androidx.documentfile.provider.DocumentFile
import androidx.fragment.app.Fragment
import android.widget.LinearLayout
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText
import com.opensource.i2pradio.MainActivity
import com.opensource.i2pradio.R
import com.opensource.i2pradio.RadioService
import com.opensource.i2pradio.auto.AndroidAutoComponentManager
import com.opensource.i2pradio.data.Network
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.ui.player.PlayerSheet
import com.opensource.i2pradio.util.SleepTimerUtils
import com.opensource.i2pradio.util.StationImportExport
import com.opensource.i2pradio.util.appScope
import com.opensource.i2pradio.utils.BiometricAuthManager
import com.opensource.i2pradio.utils.DatabaseEncryptionManager
import com.opensource.i2pradio.utils.PasswordHashUtil
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.opensource.i2pradio.ui.connection.ConnectionCard
import com.opensource.i2pradio.ui.connection.ConnectionModel
import com.opensource.i2pradio.ui.connection.ConnectionPage
import com.opensource.i2pradio.ui.connection.ConnectionPages
import com.opensource.i2pradio.ui.state.RadioStates
import com.opensource.i2pradio.ui.theme.Look
import com.opensource.i2pradio.ui.theme.RadioTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SettingsFragment : Fragment(), Place {

    private val connections: ConnectionModel by activityViewModels()

    // The pages about the connection lie over the old list.
    override val scroller get() = settingsScrollView
    override val scrolledBy get() = connections.scroll?.value ?: settingsScrollView?.scrollY ?: 0
    override val canGoBack get() = connections.page != null
    override val hidesDock get() = connections.page != null
    override fun goBack() = connections.goBack()

    private fun showConnections(view: View) {
        val screen = requireActivity() as MainActivity
        val look = Look.stored(screen)
        val states = RadioStates.get(screen)
        view.findViewById<ComposeView>(R.id.connectionCard).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                RadioTheme(look) {
                    val route by states.route.collectAsStateWithLifecycle()
                    ConnectionCard(route.rule, connections::openRules)
                }
            }
        }
        val pages = view.findViewById<ComposeView>(R.id.connectionPages)
        pages.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        pages.setContent {
            RadioTheme(look) {
                val route by states.route.collectAsStateWithLifecycle()
                val playback by states.playback.collectAsStateWithLifecycle()
                LaunchedEffect(Unit) { snapshotFlow { scrolledBy to connections.page }.collect { screen.placeChanged() } }
                ConnectionPages(connections, route, playback.phase.active, screen::doAboutTor, screen::openRoute)
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            snapshotFlow { connections.page }.collect { page ->
                // What is covered can neither be touched nor read aloud.
                settingsScrollView?.visibility = if (page == null) View.VISIBLE else View.INVISIBLE
                pages.visibility = if (page == null) View.GONE else View.VISIBLE
                if (page != ConnectionPage.PROXY) WindowCompat.getInsetsController(screen.window, pages).hide(WindowInsetsCompat.Type.ime())
            }
        }
    }

    // Recording directory UI elements
    private var recordingDirectoryPath: TextView? = null
    private var recordingDirectoryButton: MaterialButton? = null
    private var recordAcrossStationsSwitch: MaterialSwitch? = null
    private var recordAllStationsContainer: View? = null
    private var recordAllStationsSwitch: MaterialSwitch? = null

    // Import/Export UI elements
    private var importStationsButton: MaterialButton? = null
    private var importI2pStationsButton: MaterialButton? = null
    private var importTorStationsButton: MaterialButton? = null
    private var exportStationsButton: MaterialButton? = null
    private var i2pStationsDescription: TextView? = null
    private var torStationsDescription: TextView? = null
    private var isResettingEncryptionSwitch = false

    // Authentication UI elements
    private var appLockSwitch: MaterialSwitch? = null
    private var setPasswordButton: MaterialButton? = null
    private var biometricContainer: View? = null
    private var biometricSwitch: MaterialSwitch? = null
    private var requireAuthContainer: View? = null
    private var requireAuthSwitch: MaterialSwitch? = null
    private var databaseEncryptionSwitch: MaterialSwitch? = null

    // Network & API UI elements
    private var disableRadioBrowserApiSwitch: MaterialSwitch? = null
    private var disableRadioRegistryApiSwitch: MaterialSwitch? = null
    private var disableCoverArtSwitch: MaterialSwitch? = null
    private var offlineModeNote: TextView? = null

    // Integrations UI elements
    private var androidAutoSwitch: MaterialSwitch? = null
    private var androidAutoBlockedNote: TextView? = null
    private var aaProxyStationsDivider: View? = null
    private var aaProxyStationsRow: View? = null
    private var aaAllowProxyStationsSwitch: MaterialSwitch? = null
    private var integrationsCard: View? = null
    private var settingsScrollView: android.widget.ScrollView? = null

    // Directory picker launcher
    private val directoryPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        uri?.let { selectedUri ->
            // Take persistable permission so we can access this directory after app restarts
            val takeFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            requireContext().contentResolver.takePersistableUriPermission(selectedUri, takeFlags)

            // Save the URI
            PreferencesHelper.setRecordingDirectoryUri(requireContext(), selectedUri.toString())
            updateRecordingDirectoryDisplay()
            if (!PreferencesHelper.isToastMessagesDisabled(requireContext())) {
                Toast.makeText(requireContext(), getString(R.string.recording_directory_updated), Toast.LENGTH_SHORT).show()
            }
        }
    }

    // Service binding for equalizer
    private var radioService: RadioService? = null
    private var serviceBound = false

    // Cached reference so the broadcast receiver can refresh the button
    private var sleepTimerButtonRef: MaterialButton? = null

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as RadioService.RadioBinder
            radioService = binder.getService()
            serviceBound = true
            // Reflect any active timer in the UI immediately
            sleepTimerButtonRef?.let { updateSleepTimerButtonText(it) }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            radioService = null
            serviceBound = false
        }
    }

    private val sleepTimerStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == RadioService.BROADCAST_SLEEP_TIMER_STATE_CHANGED) {
                sleepTimerButtonRef?.let { updateSleepTimerButtonText(it) }
            }
        }
    }

    // General-purpose handler for UI operations
    private val uiHandler = Handler(Looper.getMainLooper())

    // A rule can close Android Auto, and leaving it opens Android Auto again.
    private val preferenceChangeListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key in FORCE_PROXY_KEYS) setupAndroidAutoControls()
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        val view = inflater.inflate(R.layout.fragment_settings, container, false)

        val themeButton = view.findViewById<MaterialButton>(R.id.themeButton)
        val colorSchemeButton = view.findViewById<MaterialButton>(R.id.colorSchemeButton)
        val languageButton = view.findViewById<MaterialButton>(R.id.languageButton)
        val githubButton = view.findViewById<MaterialButton>(R.id.githubButton)
        val materialYouSwitch = view.findViewById<MaterialSwitch>(R.id.materialYouSwitch)
        val materialYouContainer = view.findViewById<View>(R.id.materialYouContainer)

        // Show Material You option only on Android 12+
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            materialYouContainer?.visibility = View.VISIBLE
            materialYouSwitch?.isChecked = PreferencesHelper.isMaterialYouEnabled(requireContext())
            // Material You overrides the custom color scheme, so the scheme
            // picker is dimmed and unclickable while it's on.
            updateColorSchemeButtonEnabled(colorSchemeButton, materialYouSwitch?.isChecked == true)
            materialYouSwitch?.setOnCheckedChangeListener { switch, isChecked ->
                // Animate the switch with a smooth bounce effect
                switch.animate()
                    .scaleX(1.1f)
                    .scaleY(1.1f)
                    .setDuration(100)
                    .setInterpolator(OvershootInterpolator(2f))
                    .withEndAction {
                        switch.animate()
                            .scaleX(1f)
                            .scaleY(1f)
                            .setDuration(150)
                            .setInterpolator(OvershootInterpolator(1.5f))
                            .start()
                    }
                    .start()

                PreferencesHelper.setMaterialYouEnabled(requireContext(), isChecked)
                updateColorSchemeButtonEnabled(colorSchemeButton, isChecked)
                // Delay recreate to allow the animation to complete
                uiHandler.postDelayed({
                    activity?.recreate()
                }, 300)
            }
        } else {
            materialYouContainer?.visibility = View.GONE
        }

        // Disable Toast Messages switch
        val disableToastsSwitch = view.findViewById<MaterialSwitch>(R.id.disableToastsSwitch)
        disableToastsSwitch?.isChecked = PreferencesHelper.isToastMessagesDisabled(requireContext())
        disableToastsSwitch?.setOnCheckedChangeListener { switch, isChecked ->
            switch.animate()
                .scaleX(1.1f)
                .scaleY(1.1f)
                .setDuration(100)
                .setInterpolator(OvershootInterpolator(2f))
                .withEndAction {
                    switch.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(150)
                        .setInterpolator(OvershootInterpolator(1.5f))
                        .start()
                }
                .start()
            PreferencesHelper.setToastMessagesDisabled(requireContext(), isChecked)
        }

        // Update theme button text
        updateThemeButtonText(themeButton)

        // Theme selector
        themeButton.setOnClickListener {
            showThemeDialog(themeButton)
        }

        // Update color scheme button text
        updateColorSchemeButtonText(colorSchemeButton)

        // Color scheme selector
        colorSchemeButton.setOnClickListener {
            showColorSchemeDialog(colorSchemeButton)
        }

        // Update language button text
        updateLanguageButtonText(languageButton)

        // Language selector
        languageButton.setOnClickListener {
            showLanguageDialog(languageButton)
        }

        // GitHub button
        githubButton.setOnClickListener {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/deutsia/i2pradio"))
            startActivity(intent)
        }

        // Copy Monero address button
        val copyMoneroButton = view.findViewById<MaterialButton>(R.id.copyMoneroButton)
        copyMoneroButton.setOnClickListener {
            val clipboard = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = ClipData.newPlainText("Monero Address", "83GGx86c6ZePiz8tEcGYtGJYmnjuP8W9cfLx6s98WAu8YkenjLr4zFC4RxcCk3hwFUiv59wS8KRPzNUUUqTrrYXCJAk4nrN")
            clipboard.setPrimaryClip(clip)

            // Show a toast to confirm
            if (!PreferencesHelper.isToastMessagesDisabled(requireContext())) {
                Toast.makeText(requireContext(), getString(R.string.toast_address_copied), Toast.LENGTH_SHORT).show()
            }
        }

        // Sleep timer button
        val sleepTimerButton = view.findViewById<MaterialButton>(R.id.sleepTimerButton)
        sleepTimerButtonRef = sleepTimerButton
        updateSleepTimerButtonText(sleepTimerButton)
        sleepTimerButton.setOnClickListener {
            showSleepTimerDialog(sleepTimerButton)
        }

        // Auto-reconnect button
        val autoReconnectButton = view.findViewById<MaterialButton>(R.id.autoReconnectButton)
        updateAutoReconnectButtonText(autoReconnectButton)
        autoReconnectButton.setOnClickListener {
            showAutoReconnectDialog(autoReconnectButton)
        }

        // Equalizer button - opens built-in equalizer
        val equalizerButton = view.findViewById<MaterialButton>(R.id.equalizerButton)
        equalizerButton.setOnClickListener {
            (activity as? MainActivity)?.openSheet(PlayerSheet.SOUND)
        }

        // Recording directory
        recordingDirectoryPath = view.findViewById(R.id.recordingDirectoryPath)
        recordingDirectoryButton = view.findViewById(R.id.recordingDirectoryButton)
        updateRecordingDirectoryDisplay()
        recordingDirectoryButton?.setOnClickListener {
            showRecordingDirectoryDialog()
        }

        // Record across stations setting
        recordAcrossStationsSwitch = view.findViewById(R.id.recordAcrossStationsSwitch)
        recordAllStationsContainer = view.findViewById(R.id.recordAllStationsContainer)
        recordAllStationsSwitch = view.findViewById(R.id.recordAllStationsSwitch)

        // Initialize state
        val recordAcrossEnabled = PreferencesHelper.isRecordAcrossStationsEnabled(requireContext())
        val recordAllEnabled = PreferencesHelper.isRecordAllStationsEnabled(requireContext())
        recordAcrossStationsSwitch?.isChecked = recordAcrossEnabled
        recordAllStationsSwitch?.isChecked = recordAllEnabled
        recordAllStationsContainer?.visibility = if (recordAcrossEnabled) View.VISIBLE else View.GONE

        recordAcrossStationsSwitch?.setOnCheckedChangeListener { switch, isChecked ->
            // Animate the switch
            switch.animate()
                .scaleX(1.1f)
                .scaleY(1.1f)
                .setDuration(100)
                .setInterpolator(OvershootInterpolator(2f))
                .withEndAction {
                    switch.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(150)
                        .setInterpolator(OvershootInterpolator(1.5f))
                        .start()
                }
                .start()

            PreferencesHelper.setRecordAcrossStations(requireContext(), isChecked)

            // Show/hide the "Record All Stations" sub-option
            recordAllStationsContainer?.visibility = if (isChecked) View.VISIBLE else View.GONE

            // If disabling record across stations, also disable record all stations
            if (!isChecked && recordAllStationsSwitch?.isChecked == true) {
                recordAllStationsSwitch?.isChecked = false
                PreferencesHelper.setRecordAllStations(requireContext(), false)
            }
        }

        recordAllStationsSwitch?.setOnCheckedChangeListener { switch, isChecked ->
            // Animate the switch
            switch.animate()
                .scaleX(1.1f)
                .scaleY(1.1f)
                .setDuration(100)
                .setInterpolator(OvershootInterpolator(2f))
                .withEndAction {
                    switch.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(150)
                        .setInterpolator(OvershootInterpolator(1.5f))
                        .start()
                }
                .start()

            PreferencesHelper.setRecordAllStations(requireContext(), isChecked)
        }

        // Import/Export stations
        importStationsButton = view.findViewById(R.id.importStationsButton)
        importI2pStationsButton = view.findViewById(R.id.importI2pStationsButton)
        importTorStationsButton = view.findViewById(R.id.importTorStationsButton)
        exportStationsButton = view.findViewById(R.id.exportStationsButton)
        i2pStationsDescription = view.findViewById(R.id.i2pStationsDescription)
        torStationsDescription = view.findViewById(R.id.torStationsDescription)

        // Update station counts dynamically
        updateStationCounts()

        importStationsButton?.setOnClickListener {
            (activity as? MainActivity)?.importFile()
        }
        importI2pStationsButton?.setOnClickListener {
            (activity as? MainActivity)?.importNetwork(Network.I2P)
        }
        importTorStationsButton?.setOnClickListener {
            (activity as? MainActivity)?.importNetwork(Network.TOR)
        }
        exportStationsButton?.setOnClickListener {
            showExportDialog()
        }

        // Authentication UI elements
        appLockSwitch = view.findViewById(R.id.appLockSwitch)
        setPasswordButton = view.findViewById(R.id.setPasswordButton)
        biometricContainer = view.findViewById(R.id.biometricContainer)
        biometricSwitch = view.findViewById(R.id.biometricSwitch)
        requireAuthContainer = view.findViewById(R.id.requireAuthContainer)
        requireAuthSwitch = view.findViewById(R.id.requireAuthSwitch)
        databaseEncryptionSwitch = view.findViewById(R.id.databaseEncryptionSwitch)

        // Network & API UI elements
        disableRadioBrowserApiSwitch = view.findViewById(R.id.disableRadioBrowserApiSwitch)
        disableRadioRegistryApiSwitch = view.findViewById(R.id.disableRadioRegistryApiSwitch)
        disableCoverArtSwitch = view.findViewById(R.id.disableCoverArtSwitch)
        offlineModeNote = view.findViewById(R.id.offlineModeNote)

        // Integrations UI elements
        androidAutoSwitch = view.findViewById(R.id.androidAutoSwitch)
        androidAutoBlockedNote = view.findViewById(R.id.androidAutoBlockedNote)
        androidAutoBlockedNote?.text = getString(R.string.conn_closes_auto, getString(R.string.route_own))
        aaProxyStationsDivider = view.findViewById(R.id.aaProxyStationsDivider)
        aaProxyStationsRow = view.findViewById(R.id.aaProxyStationsRow)
        aaAllowProxyStationsSwitch = view.findViewById(R.id.aaAllowProxyStationsSwitch)
        integrationsCard = view.findViewById(R.id.integrationsCard)
        settingsScrollView = view.findViewById(R.id.settingsScrollView)

        // Setup authentication controls
        setupAuthenticationControls()
        setupDatabaseEncryptionControls()

        // Setup Network & API controls
        setupNetworkApiControls()

        // Setup Integrations (Android Auto opt-in)
        setupAndroidAutoControls()

        // If we got here from the AA first-connect notification, scroll the
        // integrations card into view so the user lands on the right place.
        scrollToRequestedSection()

        showConnections(view)

        // Bind to RadioService to get audio session ID
        val serviceIntent = Intent(requireContext(), RadioService::class.java)
        requireContext().bindService(serviceIntent, serviceConnection, android.content.Context.BIND_AUTO_CREATE)

        return view
    }

    private fun updateAutoReconnectButtonText(button: MaterialButton) {
        val context = requireContext()
        button.text = if (PreferencesHelper.isAutoReconnectEnabled(context)) {
            getString(R.string.settings_auto_reconnect_on, PreferencesHelper.getReconnectDurationMinutes(context))
        } else {
            getString(R.string.settings_auto_reconnect_off)
        }
    }

    private fun showAutoReconnectDialog(button: MaterialButton) {
        val context = requireContext()
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val enabled = PreferencesHelper.isAutoReconnectEnabled(context)
        val durationMin = PreferencesHelper.getReconnectDurationMinutes(context).coerceIn(1, 30)
        val intervalSec = PreferencesHelper.getReconnectIntervalSeconds(context).coerceIn(5, 60)

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), dp(8))
        }

        val enableSwitch = MaterialSwitch(context).apply {
            text = getString(R.string.settings_auto_reconnect)
            isChecked = enabled
        }
        container.addView(enableSwitch)

        val durationLabel = TextView(context).apply {
            text = getString(R.string.settings_reconnect_duration)
            setPadding(0, dp(16), 0, 0)
        }
        container.addView(durationLabel)
        val durationPicker = android.widget.NumberPicker(context).apply {
            minValue = 1
            maxValue = 30
            value = durationMin
            wrapSelectorWheel = false
        }
        container.addView(durationPicker)

        val intervalLabel = TextView(context).apply {
            text = getString(R.string.settings_reconnect_interval)
            setPadding(0, dp(16), 0, 0)
        }
        container.addView(intervalLabel)
        val intervalPicker = android.widget.NumberPicker(context).apply {
            minValue = 5
            maxValue = 60
            value = intervalSec
            wrapSelectorWheel = false
        }
        container.addView(intervalPicker)

        fun setPickersEnabled(on: Boolean) {
            durationLabel.isEnabled = on
            durationPicker.isEnabled = on
            intervalLabel.isEnabled = on
            intervalPicker.isEnabled = on
        }
        setPickersEnabled(enabled)
        enableSwitch.setOnCheckedChangeListener { _, isChecked -> setPickersEnabled(isChecked) }

        MaterialAlertDialogBuilder(context)
            .setTitle(getString(R.string.settings_auto_reconnect))
            .setView(container)
            .setPositiveButton(getString(R.string.button_save)) { _, _ ->
                durationPicker.clearFocus()
                intervalPicker.clearFocus()
                PreferencesHelper.setAutoReconnectEnabled(context, enableSwitch.isChecked)
                PreferencesHelper.setReconnectDurationMinutes(context, durationPicker.value)
                PreferencesHelper.setReconnectIntervalSeconds(context, intervalPicker.value)
                updateAutoReconnectButtonText(button)
            }
            .setNegativeButton(getString(R.string.button_cancel), null)
            .show()
    }

    private fun updateSleepTimerButtonText(button: MaterialButton) {
        val remainingMs = radioService?.getSleepTimerRemainingMillis() ?: 0L
        button.text = if (remainingMs > 0L) {
            getString(R.string.settings_sleep_timer_remaining, SleepTimerUtils.formatCountdown(remainingMs))
        } else {
            getString(R.string.button_off)
        }
    }

    private fun showSleepTimerDialog(button: MaterialButton) {
        val dialogView = LayoutInflater.from(requireContext())
            .inflate(R.layout.dialog_sleep_timer, null)

        val sleepTimerSwitch = dialogView.findViewById<MaterialSwitch>(R.id.sleepTimerSwitch)
        val durationText = dialogView.findViewById<TextView>(R.id.sleepTimerDurationText)
        val hoursPicker = dialogView.findViewById<android.widget.NumberPicker>(R.id.sleepTimerHoursPicker)
        val minutesPicker = dialogView.findViewById<android.widget.NumberPicker>(R.id.sleepTimerMinutesPicker)

        // Preset buttons - Row 1: Minutes
        val preset10min = dialogView.findViewById<MaterialButton>(R.id.preset10min)
        val preset15min = dialogView.findViewById<MaterialButton>(R.id.preset15min)
        val preset30min = dialogView.findViewById<MaterialButton>(R.id.preset30min)
        val preset45min = dialogView.findViewById<MaterialButton>(R.id.preset45min)
        // Row 2: Hours
        val preset1hour = dialogView.findViewById<MaterialButton>(R.id.preset1hour)
        val preset2hours = dialogView.findViewById<MaterialButton>(R.id.preset2hours)
        val preset3hours = dialogView.findViewById<MaterialButton>(R.id.preset3hours)
        val preset4hours = dialogView.findViewById<MaterialButton>(R.id.preset4hours)

        // Source of truth for "active" is the running service. The pref only
        // remembers the last selected duration as a sensible default.
        val activeRemainingMs = radioService?.getSleepTimerRemainingMillis() ?: 0L
        val isActive = activeRemainingMs > 0L
        val initialMinutes = if (isActive) {
            // Round up so users don't see "0 min" when 30s remain
            ((activeRemainingMs + 59_999L) / 60_000L).toInt()
                .coerceIn(SleepTimerUtils.MIN_DURATION_MINUTES, SleepTimerUtils.MAX_DURATION_MINUTES)
        } else {
            val saved = PreferencesHelper.getSleepTimerMinutes(requireContext())
            if (saved > 0) SleepTimerUtils.coerceDuration(saved) else 30
        }

        // Configure pickers
        hoursPicker.minValue = 0
        hoursPicker.maxValue = SleepTimerUtils.MAX_DURATION_MINUTES / 60  // 12
        minutesPicker.minValue = 0
        minutesPicker.maxValue = 59
        minutesPicker.setFormatter { value -> String.format("%02d", value) }

        // Cap the minutes picker when hours == 12 so the total never exceeds
        // MAX_DURATION_MINUTES (720 = 12h00m).
        fun applyMinuteCap() {
            val cap = if (hoursPicker.value >= SleepTimerUtils.MAX_DURATION_MINUTES / 60) 0 else 59
            if (minutesPicker.maxValue != cap) {
                if (minutesPicker.value > cap) minutesPicker.value = cap
                minutesPicker.maxValue = cap
            }
        }

        // Apply initial values
        hoursPicker.value = initialMinutes / 60
        minutesPicker.value = initialMinutes % 60
        applyMinuteCap()

        fun currentMinutes(): Int {
            return hoursPicker.value * 60 + minutesPicker.value
        }

        fun refreshDurationText() {
            val mins = currentMinutes()
            val enabled = sleepTimerSwitch.isChecked && mins > 0
            durationText.text = if (enabled) {
                SleepTimerUtils.formatDuration(mins)
            } else {
                getString(R.string.button_off)
            }
            durationText.alpha = if (enabled) 1f else 0.5f
        }

        fun setPickersEnabled(enabled: Boolean) {
            hoursPicker.isEnabled = enabled
            minutesPicker.isEnabled = enabled
            hoursPicker.alpha = if (enabled) 1f else 0.5f
            minutesPicker.alpha = if (enabled) 1f else 0.5f
        }

        // Initialize UI state
        sleepTimerSwitch.isChecked = isActive
        setPickersEnabled(isActive)
        refreshDurationText()

        val pickerChange = android.widget.NumberPicker.OnValueChangeListener { _, _, _ ->
            applyMinuteCap()
            // Auto-enable the switch when the user picks a non-zero duration
            if (currentMinutes() > 0 && !sleepTimerSwitch.isChecked) {
                sleepTimerSwitch.isChecked = true
            }
            refreshDurationText()
        }
        hoursPicker.setOnValueChangedListener(pickerChange)
        minutesPicker.setOnValueChangedListener(pickerChange)

        sleepTimerSwitch.setOnCheckedChangeListener { _, isChecked ->
            setPickersEnabled(isChecked)
            // If turning on but the pickers read 0, default to 30 minutes
            if (isChecked && currentMinutes() == 0) {
                hoursPicker.value = 0
                minutesPicker.value = 30
            }
            refreshDurationText()
        }

        fun setPresetValue(minutes: Int) {
            val coerced = SleepTimerUtils.coerceDuration(minutes)
            hoursPicker.value = coerced / 60
            applyMinuteCap()
            minutesPicker.value = coerced % 60
            sleepTimerSwitch.isChecked = true
            setPickersEnabled(true)
            refreshDurationText()
        }

        preset10min.setOnClickListener { setPresetValue(10) }
        preset15min.setOnClickListener { setPresetValue(15) }
        preset30min.setOnClickListener { setPresetValue(30) }
        preset45min.setOnClickListener { setPresetValue(45) }
        preset1hour.setOnClickListener { setPresetValue(60) }
        preset2hours.setOnClickListener { setPresetValue(120) }
        preset3hours.setOnClickListener { setPresetValue(180) }
        preset4hours.setOnClickListener { setPresetValue(240) }

        MaterialAlertDialogBuilder(requireContext())
            .setTitle(getString(R.string.settings_sleep_timer))
            .setView(dialogView)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val minutes = if (sleepTimerSwitch.isChecked) currentMinutes() else 0
                // The pref now only remembers the last selected duration as a
                // default for the dialog. The service is the source of truth
                // for whether a timer is active.
                PreferencesHelper.setSleepTimerMinutes(requireContext(), minutes)

                val intent = Intent(requireContext(), RadioService::class.java).apply {
                    action = if (minutes > 0) {
                        RadioService.ACTION_SET_SLEEP_TIMER
                    } else {
                        RadioService.ACTION_CANCEL_SLEEP_TIMER
                    }
                    putExtra(RadioService.EXTRA_SLEEP_TIMER_MINUTES, minutes)
                }
                requireContext().startService(intent)

                // Button text will be refreshed when the service broadcasts the
                // state change, but update it now so it feels instant.
                updateSleepTimerButtonText(button)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    override fun onResume() {
        super.onResume()
        requireContext().getSharedPreferences("DeutsiaRadioPrefs", Context.MODE_PRIVATE)
            .registerOnSharedPreferenceChangeListener(preferenceChangeListener)

        // Listen for sleep timer state changes so the button reflects timer
        // activation, cancellation, and firing without polling.
        val sleepTimerFilter = IntentFilter(RadioService.BROADCAST_SLEEP_TIMER_STATE_CHANGED)
        androidx.localbroadcastmanager.content.LocalBroadcastManager.getInstance(requireContext())
            .registerReceiver(sleepTimerStateReceiver, sleepTimerFilter)

        // Refresh on resume in case the timer fired or was cancelled while paused
        sleepTimerButtonRef?.let { updateSleepTimerButtonText(it) }
    }

    override fun onPause() {
        super.onPause()
        // Unregister preference change listener
        requireContext().getSharedPreferences("DeutsiaRadioPrefs", Context.MODE_PRIVATE)
            .unregisterOnSharedPreferenceChangeListener(preferenceChangeListener)

        // Unregister sleep timer state receiver
        androidx.localbroadcastmanager.content.LocalBroadcastManager.getInstance(requireContext())
            .unregisterReceiver(sleepTimerStateReceiver)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        // Clean up general UI handler
        uiHandler.removeCallbacksAndMessages(null)

        sleepTimerButtonRef = null

        if (serviceBound) {
            requireContext().unbindService(serviceConnection)
            serviceBound = false
        }
    }

    private fun updateRecordingDirectoryDisplay() {
        val savedUri = PreferencesHelper.getRecordingDirectoryUri(requireContext())
        if (savedUri != null) {
            try {
                val uri = Uri.parse(savedUri)
                val docFile = DocumentFile.fromTreeUri(requireContext(), uri)
                val displayName = docFile?.name ?: getString(R.string.folder_custom)
                recordingDirectoryPath?.text = displayName
                recordingDirectoryButton?.text = getString(R.string.button_change)
            } catch (e: Exception) {
                recordingDirectoryPath?.text = getString(R.string.settings_recording_directory_default_label)
                recordingDirectoryButton?.text = getString(R.string.button_change)
            }
        } else {
            recordingDirectoryPath?.text = getString(R.string.settings_recording_directory_default_label)
            recordingDirectoryButton?.text = getString(R.string.button_change)
        }
    }

    private fun showRecordingDirectoryDialog() {
        val options = mutableListOf(
            getString(R.string.settings_recording_directory_default),
            getString(R.string.settings_recording_directory_choose)
        )
        val savedUri = PreferencesHelper.getRecordingDirectoryUri(requireContext())
        if (savedUri != null) {
            options.add(1, getString(R.string.settings_recording_directory_clear))
        }

        MaterialAlertDialogBuilder(requireContext())
            .setTitle(getString(R.string.settings_recording_directory))
            .setItems(options.toTypedArray()) { dialog, which ->
                when {
                    which == 0 -> {
                        // Default
                        PreferencesHelper.setRecordingDirectoryUri(requireContext(), null)
                        updateRecordingDirectoryDisplay()
                        if (!PreferencesHelper.isToastMessagesDisabled(requireContext())) {
                            Toast.makeText(requireContext(), getString(R.string.toast_using_default_directory), Toast.LENGTH_SHORT).show()
                        }
                    }
                    savedUri != null && which == 1 -> {
                        // Clear custom folder
                        PreferencesHelper.setRecordingDirectoryUri(requireContext(), null)
                        updateRecordingDirectoryDisplay()
                        if (!PreferencesHelper.isToastMessagesDisabled(requireContext())) {
                            Toast.makeText(requireContext(), getString(R.string.toast_using_default_directory), Toast.LENGTH_SHORT).show()
                        }
                    }
                    else -> {
                        // Choose custom folder
                        directoryPickerLauncher.launch(null)
                    }
                }
                dialog.dismiss()
            }
            .show()
    }

    private fun updateThemeButtonText(button: MaterialButton) {
        val currentMode = AppCompatDelegate.getDefaultNightMode()
        button.text = when (currentMode) {
            AppCompatDelegate.MODE_NIGHT_NO -> getString(R.string.settings_theme_light)
            AppCompatDelegate.MODE_NIGHT_YES -> getString(R.string.settings_theme_dark)
            else -> getString(R.string.settings_theme_system_default)
        }
    }

    private fun showThemeDialog(themeButton: MaterialButton) {
        val themes = arrayOf(
            getString(R.string.settings_theme_system_default),
            getString(R.string.settings_theme_light),
            getString(R.string.settings_theme_dark)
        )
        val currentMode = AppCompatDelegate.getDefaultNightMode()
        val selectedIndex = when (currentMode) {
            AppCompatDelegate.MODE_NIGHT_NO -> 1
            AppCompatDelegate.MODE_NIGHT_YES -> 2
            else -> 0
        }

        MaterialAlertDialogBuilder(requireContext())
            .setTitle(getString(R.string.settings_theme))
            .setSingleChoiceItems(themes, selectedIndex) { dialog, which ->
                val newMode = when (which) {
                    0 -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
                    1 -> AppCompatDelegate.MODE_NIGHT_NO
                    2 -> AppCompatDelegate.MODE_NIGHT_YES
                    else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
                }
                AppCompatDelegate.setDefaultNightMode(newMode)
                PreferencesHelper.saveThemeMode(requireContext(), newMode)
                updateThemeButtonText(themeButton)
                dialog.dismiss()
            }
            .show()
    }

    private fun updateColorSchemeButtonEnabled(button: MaterialButton, materialYouEnabled: Boolean) {
        button.isEnabled = !materialYouEnabled
    }

    private fun updateColorSchemeButtonText(button: MaterialButton) {
        val currentScheme = PreferencesHelper.getColorScheme(requireContext())
        button.text = when (currentScheme) {
            "classic" -> getString(R.string.settings_color_classic)
            "blue" -> getString(R.string.settings_color_blue)
            "peach" -> getString(R.string.settings_color_peach)
            "green" -> getString(R.string.settings_color_green)
            "purple" -> getString(R.string.settings_color_purple)
            "orange" -> getString(R.string.settings_color_orange)
            else -> getString(R.string.settings_color_purple) // new default
        }
    }

    private fun showColorSchemeDialog(colorSchemeButton: MaterialButton) {
        val schemes = arrayOf(
            getString(R.string.settings_color_purple),
            getString(R.string.settings_color_classic),
            getString(R.string.settings_color_blue),
            getString(R.string.settings_color_peach),
            getString(R.string.settings_color_green),
            getString(R.string.settings_color_orange)
        )
        val schemeValues = arrayOf("purple", "classic", "blue", "peach", "green", "orange")
        var currentScheme = PreferencesHelper.getColorScheme(requireContext())
        // Migrate the legacy "default" pref value to the new default scheme.
        if (currentScheme == "default") {
            currentScheme = "purple"
        }
        val selectedIndex = schemeValues.indexOf(currentScheme).coerceAtLeast(0)

        MaterialAlertDialogBuilder(requireContext())
            .setTitle(getString(R.string.settings_color_scheme))
            .setSingleChoiceItems(schemes, selectedIndex) { dialog, which ->
                val newScheme = schemeValues[which]
                PreferencesHelper.setColorScheme(requireContext(), newScheme)
                updateColorSchemeButtonText(colorSchemeButton)
                // Recreate activity to apply new color scheme
                uiHandler.postDelayed({
                    activity?.recreate()
                }, 300)
                dialog.dismiss()
            }
            .show()
    }

    private fun updateLanguageButtonText(button: MaterialButton) {
        val currentLanguage = PreferencesHelper.getAppLanguage(requireContext())
        button.text = when (currentLanguage) {
            "ar" -> getString(R.string.language_arabic)
            "de" -> getString(R.string.language_german)
            "es" -> getString(R.string.language_spanish)
            "fa" -> getString(R.string.language_farsi)
            "fr" -> getString(R.string.language_french)
            "hi" -> getString(R.string.language_hindi)
            "it" -> getString(R.string.language_italian)
            "ja" -> getString(R.string.language_japanese)
            "ko" -> getString(R.string.language_korean)
            "my" -> getString(R.string.language_burmese)
            "pt" -> getString(R.string.language_portuguese)
            "ru" -> getString(R.string.language_russian)
            "tr" -> getString(R.string.language_turkish)
            "uk" -> getString(R.string.language_ukrainian)
            "vi" -> getString(R.string.language_vietnamese)
            "zh" -> getString(R.string.language_chinese)
            else -> getString(R.string.language_system_default)
        }
    }

    private fun showLanguageDialog(languageButton: MaterialButton) {
        val languages = arrayOf(
            getString(R.string.language_system_default),
            getString(R.string.language_arabic),
            getString(R.string.language_german),
            getString(R.string.language_english),
            getString(R.string.language_spanish),
            getString(R.string.language_farsi),
            getString(R.string.language_french),
            getString(R.string.language_hindi),
            getString(R.string.language_italian),
            getString(R.string.language_japanese),
            getString(R.string.language_korean),
            getString(R.string.language_burmese),
            getString(R.string.language_portuguese),
            getString(R.string.language_russian),
            getString(R.string.language_turkish),
            getString(R.string.language_ukrainian),
            getString(R.string.language_vietnamese),
            getString(R.string.language_chinese)
        )
        val languageCodes = arrayOf(
            "system", "ar", "de", "en", "es", "fa", "fr", "hi", "it", "ja", "ko", "my", "pt", "ru", "tr", "uk", "vi", "zh"
        )
        val currentLanguage = PreferencesHelper.getAppLanguage(requireContext())
        val selectedIndex = languageCodes.indexOf(currentLanguage).coerceAtLeast(0)

        MaterialAlertDialogBuilder(requireContext())
            .setTitle(getString(R.string.language_choose))
            .setSingleChoiceItems(languages, selectedIndex) { dialog, which ->
                val newLanguage = languageCodes[which]
                PreferencesHelper.setAppLanguage(requireContext(), newLanguage)
                updateLanguageButtonText(languageButton)

                // Apply the new language
                LocaleHelper.setLocale(requireContext(), newLanguage)

                // Recreate activity to apply new language
                uiHandler.postDelayed({
                    activity?.recreate()
                }, 300)
                dialog.dismiss()
            }
            .show()
    }

    // ==================== Import/Export Functions ====================

    private fun updateStationCounts() {
        // Use static descriptions without fetching counts
        i2pStationsDescription?.text = getString(R.string.settings_add_i2p_stations_description_generic)
        torStationsDescription?.text = getString(R.string.settings_add_tor_stations_description_generic)
    }

    private fun showExportDialog() {
        val formats = StationImportExport.FileFormat.values()
        val formatNames = formats.map { it.displayName }.toTypedArray()

        MaterialAlertDialogBuilder(requireContext())
            .setTitle(getString(R.string.dialog_export_stations_title))
            .setItems(formatNames) { _, which ->
                (activity as? MainActivity)?.pickExportFile(formats[which])
            }
            .setNegativeButton(getString(R.string.button_cancel), null)
            .show()
    }

    /**
     * Setup authentication controls (app lock, biometric, password)
     */
    private fun setupAuthenticationControls() {
        // Initialize app lock state
        val isAppLockEnabled = PreferencesHelper.isAppLockEnabled(requireContext())
        appLockSwitch?.isChecked = isAppLockEnabled
        updateAuthenticationUIVisibility()

        // App Lock Switch
        appLockSwitch?.setOnCheckedChangeListener { switch, isChecked ->
            // Animate the switch
            switch.animate()
                .scaleX(1.1f)
                .scaleY(1.1f)
                .setDuration(100)
                .setInterpolator(OvershootInterpolator(2f))
                .withEndAction {
                    switch.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(150)
                        .setInterpolator(OvershootInterpolator(1.5f))
                        .start()
                }
                .start()

            if (isChecked) {
                // Enabling app lock - check if password is set
                if (!BiometricAuthManager.hasPassword(requireContext())) {
                    // No password set, show password setup dialog
                    showSetPasswordDialog()
                } else {
                    // Password already exists, just enable
                    PreferencesHelper.setAppLockEnabled(requireContext(), true)
                    updateAuthenticationUIVisibility()
                }
            } else {
                // Disabling app lock
                PreferencesHelper.setAppLockEnabled(requireContext(), false)
                updateAuthenticationUIVisibility()
            }
        }

        // Set Password Button
        setPasswordButton?.setOnClickListener {
            if (BiometricAuthManager.hasPassword(requireContext())) {
                showChangePasswordDialog()
            } else {
                showSetPasswordDialog()
            }
        }

        // Biometric Switch
        biometricSwitch?.isChecked = PreferencesHelper.isBiometricEnabled(requireContext())
        biometricSwitch?.setOnCheckedChangeListener { switch, isChecked ->
            // Animate the switch
            switch.animate()
                .scaleX(1.1f)
                .scaleY(1.1f)
                .setDuration(100)
                .setInterpolator(OvershootInterpolator(2f))
                .withEndAction {
                    switch.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(150)
                        .setInterpolator(OvershootInterpolator(1.5f))
                        .start()
                }
                .start()

            PreferencesHelper.setBiometricEnabled(requireContext(), isChecked)
        }

        // Require Auth on Launch Switch
        requireAuthSwitch?.isChecked = PreferencesHelper.isRequireAuthOnLaunch(requireContext())
        requireAuthSwitch?.setOnCheckedChangeListener { switch, isChecked ->
            // Animate the switch
            switch.animate()
                .scaleX(1.1f)
                .scaleY(1.1f)
                .setDuration(100)
                .setInterpolator(OvershootInterpolator(2f))
                .withEndAction {
                    switch.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(150)
                        .setInterpolator(OvershootInterpolator(1.5f))
                        .start()
                }
                .start()

            PreferencesHelper.setRequireAuthOnLaunch(requireContext(), isChecked)
        }
    }

    /**
     * Update visibility of authentication UI elements based on app lock state
     */
    private fun updateAuthenticationUIVisibility() {
        val isAppLockEnabled = PreferencesHelper.isAppLockEnabled(requireContext())
        val hasPassword = BiometricAuthManager.hasPassword(requireContext())
        val isBiometricAvailable = BiometricAuthManager.isBiometricAvailable(requireContext())

        if (isAppLockEnabled && hasPassword) {
            setPasswordButton?.visibility = View.VISIBLE
            setPasswordButton?.text = getString(R.string.settings_change_password)
            requireAuthContainer?.visibility = View.VISIBLE

            // Show biometric option only if hardware is available
            if (isBiometricAvailable) {
                biometricContainer?.visibility = View.VISIBLE
            } else {
                biometricContainer?.visibility = View.GONE
            }
        } else {
            setPasswordButton?.visibility = View.GONE
            biometricContainer?.visibility = View.GONE
            requireAuthContainer?.visibility = View.GONE
        }
    }

    /**
     * Show dialog to set password for the first time
     */
    private fun showSetPasswordDialog() {
        val dialogView = layoutInflater.inflate(R.layout.dialog_password, null)
        val container = dialogView.findViewById<View>(R.id.passwordContainer)

        // Create password input fields
        val passwordLayout = com.google.android.material.textfield.TextInputLayout(requireContext()).apply {
            hint = getString(R.string.auth_dialog_new_password)
            endIconMode = com.google.android.material.textfield.TextInputLayout.END_ICON_PASSWORD_TOGGLE
        }
        val passwordInput = TextInputEditText(requireContext()).apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        passwordLayout.addView(passwordInput)

        val confirmLayout = com.google.android.material.textfield.TextInputLayout(requireContext()).apply {
            hint = getString(R.string.auth_dialog_confirm_password)
            endIconMode = com.google.android.material.textfield.TextInputLayout.END_ICON_PASSWORD_TOGGLE
        }
        val confirmInput = TextInputEditText(requireContext()).apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        confirmLayout.addView(confirmInput)

        // Add to container
        (container as? android.view.ViewGroup)?.apply {
            removeAllViews()
            addView(passwordLayout)
            addView(confirmLayout)
        }

        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.auth_dialog_title)
            .setView(dialogView)
            .setPositiveButton(R.string.auth_dialog_set) { _, _ ->
                val password = passwordInput.text.toString()
                val confirm = confirmInput.text.toString()

                when {
                    password.length < 4 -> {
                        if (!PreferencesHelper.isToastMessagesDisabled(requireContext())) {
                            Toast.makeText(requireContext(), R.string.auth_error_password_too_short, Toast.LENGTH_SHORT).show()
                        }
                        appLockSwitch?.isChecked = false
                    }
                    password != confirm -> {
                        if (!PreferencesHelper.isToastMessagesDisabled(requireContext())) {
                            Toast.makeText(requireContext(), R.string.auth_error_passwords_dont_match, Toast.LENGTH_SHORT).show()
                        }
                        appLockSwitch?.isChecked = false
                    }
                    else -> setPassword(password)
                }
            }
            .setNegativeButton(android.R.string.cancel) { _, _ ->
                appLockSwitch?.isChecked = false
            }
            .setOnCancelListener {
                appLockSwitch?.isChecked = false
            }
            .create()

        dialog.show()
    }

    /** Shown while a password is hashed, which takes seconds on old phones. */
    private fun showProgress(messageId: Int): AlertDialog =
        MaterialAlertDialogBuilder(requireContext()).setMessage(messageId).setCancelable(false).show()

    /** A progress dialog is gone already if its screen is. */
    private fun AlertDialog.close() {
        if (isAdded) dismiss()
    }

    private fun setPassword(password: String) {
        val app = requireContext().applicationContext
        val texts = resources
        val progress = showProgress(R.string.auth_please_wait)
        appScope.launch(Dispatchers.Main) {
            val stored = withContext(Dispatchers.Default) {
                try {
                    BiometricAuthManager.setPassword(app, password)
                } catch (e: Exception) {
                    android.util.Log.e("SettingsFragment", "Failed to store the password", e)
                    false
                }
            }
            // Only now: nobody could open a lock without a password.
            if (stored) PreferencesHelper.setAppLockEnabled(app, true)
            progress.close()
            if (isAdded) {
                if (!stored) appLockSwitch?.isChecked = false
                updateAuthenticationUIVisibility()
                updateDatabaseEncryptionSwitchState()
            }
            showToast(app, texts.getString(if (stored) R.string.auth_password_set else R.string.auth_error_password_not_saved))
        }
    }

    /**
     * Show dialog to change existing password
     */
    private fun showChangePasswordDialog() {
        val dialogView = layoutInflater.inflate(R.layout.dialog_password, null)
        val container = dialogView.findViewById<View>(R.id.passwordContainer)

        // Create password input fields
        val currentLayout = com.google.android.material.textfield.TextInputLayout(requireContext()).apply {
            hint = getString(R.string.auth_dialog_current_password)
            endIconMode = com.google.android.material.textfield.TextInputLayout.END_ICON_PASSWORD_TOGGLE
        }
        val currentInput = TextInputEditText(requireContext()).apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        currentLayout.addView(currentInput)

        val newLayout = com.google.android.material.textfield.TextInputLayout(requireContext()).apply {
            hint = getString(R.string.auth_dialog_new_password)
            endIconMode = com.google.android.material.textfield.TextInputLayout.END_ICON_PASSWORD_TOGGLE
        }
        val newInput = TextInputEditText(requireContext()).apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        newLayout.addView(newInput)

        val confirmLayout = com.google.android.material.textfield.TextInputLayout(requireContext()).apply {
            hint = getString(R.string.auth_dialog_confirm_password)
            endIconMode = com.google.android.material.textfield.TextInputLayout.END_ICON_PASSWORD_TOGGLE
        }
        val confirmInput = TextInputEditText(requireContext()).apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        confirmLayout.addView(confirmInput)

        // Add to container
        (container as? android.view.ViewGroup)?.apply {
            removeAllViews()
            addView(currentLayout)
            addView(newLayout)
            addView(confirmLayout)
        }

        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.auth_dialog_change_title)
            .setMessage(R.string.auth_dialog_change_message)
            .setView(dialogView)
            .setPositiveButton(R.string.auth_dialog_change) { _, _ ->
                val currentPassword = currentInput.text.toString()
                val newPassword = newInput.text.toString()
                val confirm = confirmInput.text.toString()

                when {
                    newPassword.length < 4 -> {
                        if (!PreferencesHelper.isToastMessagesDisabled(requireContext())) {
                            Toast.makeText(requireContext(), R.string.auth_error_password_too_short, Toast.LENGTH_SHORT).show()
                        }
                    }
                    newPassword != confirm -> {
                        if (!PreferencesHelper.isToastMessagesDisabled(requireContext())) {
                            Toast.makeText(requireContext(), R.string.auth_error_passwords_dont_match, Toast.LENGTH_SHORT).show()
                        }
                    }
                    else -> changePassword(currentPassword, newPassword)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()

        dialog.show()
    }

    private fun changePassword(currentPassword: String, newPassword: String) {
        val app = requireContext().applicationContext
        val texts = resources
        val isEncrypted = DatabaseEncryptionManager.isDatabaseEncryptionEnabled(app)
        val progress = showProgress(if (isEncrypted) R.string.auth_rekeying_database else R.string.auth_please_wait)
        appScope.launch(Dispatchers.Main) {
            val error = withContext(Dispatchers.Default) {
                try {
                    if (!BiometricAuthManager.verifyPassword(app, currentPassword)) {
                        R.string.auth_error_current_password_wrong
                    } else {
                        val hash = PasswordHashUtil.hashPassword(newPassword)
                        if (isEncrypted) {
                            // Stores the hash too: the password and the key must change together
                            DatabaseEncryptionManager.convertDatabase(
                                app, RadioDatabase.NAME, currentPassword, newPassword, hash
                            ) { restartApp(app, texts.getString(R.string.auth_password_changed)) }
                            null
                        } else if (BiometricAuthManager.storePasswordHash(app, hash)) {
                            null
                        } else {
                            R.string.auth_error_password_not_saved
                        }
                    }
                } catch (e: Exception) {
                    android.util.Log.e("SettingsFragment", "Failed to change the password", e)
                    R.string.auth_error_password_not_saved
                }
            }
            progress.close()
            showToast(app, texts.getString(error ?: R.string.auth_password_changed))
        }
    }

    /**
     * Setup database encryption controls
     */
    private fun setupDatabaseEncryptionControls() {
        val isEncryptionEnabled = com.opensource.i2pradio.utils.DatabaseEncryptionManager.isDatabaseEncryptionEnabled(requireContext())
        databaseEncryptionSwitch?.isChecked = isEncryptionEnabled

        // Update switch enabled state based on whether password is set
        updateDatabaseEncryptionSwitchState()

        databaseEncryptionSwitch?.setOnCheckedChangeListener { switch, isChecked ->
            // Otherwise a cancelled prompt would open the opposite one
            if (isResettingEncryptionSwitch) return@setOnCheckedChangeListener

            // Prevent toggling during processing
            switch.isEnabled = false

            if (isChecked) {
                // Check if app password is set before allowing encryption
                if (!com.opensource.i2pradio.utils.BiometricAuthManager.hasPassword(requireContext())) {
                    // Show dialog explaining password requirement
                    MaterialAlertDialogBuilder(requireContext())
                        .setTitle(R.string.settings_database_encryption_password_required_title)
                        .setMessage(R.string.settings_database_encryption_password_required_message)
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            // Reset switch and re-enable
                            resetEncryptionSwitch(switch as MaterialSwitch, false)
                        }
                        .setOnCancelListener {
                            // Reset switch and re-enable
                            resetEncryptionSwitch(switch as MaterialSwitch, false)
                        }
                        .show()
                    return@setOnCheckedChangeListener
                }

                // Show password prompt for enabling encryption
                showPasswordPromptForEncryption(switch as MaterialSwitch)
            } else {
                // Show password prompt for disabling encryption
                showPasswordPromptForDecryption(switch as MaterialSwitch)
            }
        }
    }

    /**
     * Update database encryption switch enabled state based on password availability
     */
    private fun updateDatabaseEncryptionSwitchState() {
        val hasPassword = com.opensource.i2pradio.utils.BiometricAuthManager.hasPassword(requireContext())
        val isEncryptionEnabled = com.opensource.i2pradio.utils.DatabaseEncryptionManager.isDatabaseEncryptionEnabled(requireContext())

        // Enable switch only if password is set OR encryption is already enabled
        // (allow disabling even if password was removed)
        databaseEncryptionSwitch?.isEnabled = hasPassword || isEncryptionEnabled
    }

    /**
     * Setup Network & API controls for privacy settings.
     * Allows disabling RadioBrowser API, Radio Registry API, and cover art loading.
     */
    private fun setupNetworkApiControls() {
        // Initialize switch states from preferences
        disableRadioBrowserApiSwitch?.isChecked = PreferencesHelper.isRadioBrowserApiDisabled(requireContext())
        disableRadioRegistryApiSwitch?.isChecked = PreferencesHelper.isRadioRegistryApiDisabled(requireContext())
        disableCoverArtSwitch?.isChecked = PreferencesHelper.isCoverArtDisabled(requireContext())

        // Update offline mode note visibility
        updateOfflineModeNoteVisibility()

        // RadioBrowser API switch
        disableRadioBrowserApiSwitch?.setOnCheckedChangeListener { switch, isChecked ->
            // Animate the switch
            switch.animate()
                .scaleX(1.1f)
                .scaleY(1.1f)
                .setDuration(100)
                .setInterpolator(OvershootInterpolator(2f))
                .withEndAction {
                    switch.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(150)
                        .setInterpolator(OvershootInterpolator(1.5f))
                        .start()
                }
                .start()

            PreferencesHelper.setRadioBrowserApiDisabled(requireContext(), isChecked)
            updateOfflineModeNoteVisibility()
        }

        // Radio Registry API switch
        disableRadioRegistryApiSwitch?.setOnCheckedChangeListener { switch, isChecked ->
            // Animate the switch
            switch.animate()
                .scaleX(1.1f)
                .scaleY(1.1f)
                .setDuration(100)
                .setInterpolator(OvershootInterpolator(2f))
                .withEndAction {
                    switch.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(150)
                        .setInterpolator(OvershootInterpolator(1.5f))
                        .start()
                }
                .start()

            PreferencesHelper.setRadioRegistryApiDisabled(requireContext(), isChecked)
            updateOfflineModeNoteVisibility()
        }

        // Cover Art switch
        disableCoverArtSwitch?.setOnCheckedChangeListener { switch, isChecked ->
            // Animate the switch
            switch.animate()
                .scaleX(1.1f)
                .scaleY(1.1f)
                .setDuration(100)
                .setInterpolator(OvershootInterpolator(2f))
                .withEndAction {
                    switch.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(150)
                        .setInterpolator(OvershootInterpolator(1.5f))
                        .start()
                }
                .start()

            PreferencesHelper.setCoverArtDisabled(requireContext(), isChecked)
            // Invalidate image loader cache when setting changes
            com.opensource.i2pradio.util.SecureImageLoader.invalidateCache()

            // When cover art is disabled, clear the entire cache to remove external images
            if (isChecked) {
                com.opensource.i2pradio.util.SecureImageLoader.clearRemoteImageCache(requireContext())
            }

            // Recreate activity to refresh all views with updated cover art setting
            // Use a short delay to let the animation complete
            view?.postDelayed({
                activity?.recreate()
            }, 300)
        }
    }

    /**
     * Update the visibility of the offline mode note based on API settings.
     * Shows when both RadioBrowser and Radio Registry APIs are disabled.
     */
    private fun updateOfflineModeNoteVisibility() {
        val isOfflineMode = PreferencesHelper.isOfflineMode(requireContext())
        offlineModeNote?.visibility = if (isOfflineMode) View.VISIBLE else View.GONE
    }

    /**
     * Setup the Android Auto opt-in switch.
     *
     * Disabled by default. When the user turns it on, we show a plain-language
     * warning dialog explaining that enabling this exposes non-proxied
     * station metadata to Google's Android Auto app, and only flip the
     * component state if they confirm. Turning it off is immediate and needs
     * no confirmation.
     *
     * If any force-proxy setting is active, the switch is disabled entirely
     * and a note explains why — force-proxy modes aren't wired into the AA
     * path, so we refuse to let it run while the user wants all traffic
     * tunneled.
     */
    private fun setupAndroidAutoControls() {
        val switch = androidAutoSwitch ?: return

        val blockedByForceProxy =
            PreferencesHelper.isAndroidAutoBlockedByForceProxy(requireContext())

        // Detach existing listener before mutating state so we don't fire
        // the user-interaction handler while reflecting preferences.
        switch.setOnCheckedChangeListener(null)

        if (blockedByForceProxy) {
            // Hard-blocked: show unchecked, greyed out, with an explanation.
            switch.isEnabled = false
            switch.isChecked = false
            androidAutoBlockedNote?.visibility = View.VISIBLE
            // Sub-toggle for proxy stations is meaningless when AA itself
            // is blocked — hide it.
            setProxyStationsRowVisible(false)
            // Leave the stored preference alone — if the user turns off
            // force-proxy later, AA comes back in whatever state they set it.
            return
        }

        switch.isEnabled = true
        androidAutoBlockedNote?.visibility = View.GONE
        val aaOn = PreferencesHelper.isAndroidAutoEnabled(requireContext())
        switch.isChecked = aaOn
        // The proxy-stations sub-toggle only makes sense when AA itself is on.
        setProxyStationsRowVisible(aaOn)
        if (aaOn) setupAaProxyStationsControl()

        switch.setOnCheckedChangeListener { sw, isChecked ->
            // Play the same tactile animation used by other switches.
            sw.animate()
                .scaleX(1.1f)
                .scaleY(1.1f)
                .setDuration(100)
                .setInterpolator(OvershootInterpolator(2f))
                .withEndAction {
                    sw.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(150)
                        .setInterpolator(OvershootInterpolator(1.5f))
                        .start()
                }
                .start()

            if (isChecked) {
                // Require explicit confirmation before exposing anything to AA.
                showAndroidAutoEnableConfirmation()
            } else {
                AndroidAutoComponentManager.setAndroidAutoEnabled(requireContext(), false)
                setProxyStationsRowVisible(false)
            }
        }
    }

    /**
     * Show or hide the "Show proxy stations in Android Auto" row + its
     * separating divider as one unit.
     */
    private fun setProxyStationsRowVisible(visible: Boolean) {
        val v = if (visible) View.VISIBLE else View.GONE
        aaProxyStationsDivider?.visibility = v
        aaProxyStationsRow?.visibility = v
    }

    /**
     * Bind the per-station proxy opt-in switch to the stored preference.
     * Turning it ON shows the metadata-leak warning dialog; turning it OFF
     * is immediate (privacy-restoring action, no confirmation needed).
     */
    private fun setupAaProxyStationsControl() {
        val sw = aaAllowProxyStationsSwitch ?: return
        sw.setOnCheckedChangeListener(null)
        sw.isChecked = PreferencesHelper.isAndroidAutoProxyStationsAllowed(requireContext())
        sw.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked) {
                showAaProxyStationsWarning()
            } else {
                PreferencesHelper.setAndroidAutoProxyStationsAllowed(requireContext(), false)
            }
        }
    }

    private fun showAaProxyStationsWarning() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.aa_allow_proxy_warning_title)
            .setMessage(R.string.aa_allow_proxy_warning_message)
            .setPositiveButton(R.string.aa_allow_proxy_warning_enable) { _, _ ->
                PreferencesHelper.setAndroidAutoProxyStationsAllowed(requireContext(), true)
            }
            .setNegativeButton(R.string.aa_allow_proxy_warning_cancel) { dialog, _ ->
                dialog.cancel()
            }
            .setOnCancelListener {
                // Revert the switch without re-firing the listener.
                aaAllowProxyStationsSwitch?.let { sw ->
                    sw.setOnCheckedChangeListener(null)
                    sw.isChecked = false
                    setupAaProxyStationsControl()
                }
            }
            .show()
    }

    private fun showAndroidAutoEnableConfirmation() {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.android_auto_warning_title)
            .setMessage(getString(R.string.android_auto_warning_message, getString(R.string.route_own)))
            .setPositiveButton(R.string.android_auto_warning_enable) { _, _ ->
                AndroidAutoComponentManager.setAndroidAutoEnabled(requireContext(), true)
                // Reveal the proxy-stations sub-toggle now that AA is on.
                setProxyStationsRowVisible(true)
                setupAaProxyStationsControl()
            }
            .setNegativeButton(R.string.android_auto_warning_cancel) { dialog, _ ->
                dialog.cancel()
            }
            .setOnCancelListener {
                // User backed out — revert the switch without re-triggering our listener.
                revertAndroidAutoSwitch(checked = false)
            }
            .show()
    }

    private fun revertAndroidAutoSwitch(checked: Boolean) {
        val sw = androidAutoSwitch ?: return
        sw.setOnCheckedChangeListener(null)
        sw.isChecked = checked
        setupAndroidAutoControls()
    }

    /**
     * If the activity's intent names a settings section — from the AA
     * first-connect notification posted by
     * [com.opensource.i2pradio.auto.DeutsiaMediaLibraryService], or from
     * [MainActivity] — open its page or scroll it into view, and consume the extra so we don't
     * scroll again on the next config change or fragment recreation.
     */
    fun scrollToRequestedSection() {
        val activity = activity ?: return
        val intent = activity.intent ?: return
        val section = intent.getStringExtra(MainActivity.EXTRA_SETTINGS_SECTION) ?: return
        // Only once, not again after a rotation.
        intent.removeExtra(MainActivity.EXTRA_SETTINGS_SECTION)
        when (section) {
            MainActivity.SETTINGS_SECTION_TOR -> connections.openRules()
            MainActivity.SETTINGS_SECTION_PROXY -> connections.openProxy()
            else -> connections.leave()
        }
        val card = when (section) {
            MainActivity.SETTINGS_SECTION_ANDROID_AUTO -> integrationsCard
            MainActivity.SETTINGS_SECTION_PRIVACY -> disableRadioBrowserApiSwitch?.parent as? View
            else -> null
        } ?: return
        val scrollView = settingsScrollView ?: return
        // Defer until after layout so card.top is meaningful.
        scrollView.post {
            val place = android.graphics.Rect()
            scrollView.offsetDescendantRectToMyCoords(card, place)
            scrollView.smoothScrollTo(0, place.top)
        }
    }

    /**
     * Restart the app to apply database encryption changes. Called off the main thread, which may
     * be waiting for the database.
     */
    private fun restartApp(app: Context, message: String) {
        if (!PreferencesHelper.isToastMessagesDisabled(app)) {
            Handler(Looper.getMainLooper()).post { Toast.makeText(app, message, Toast.LENGTH_SHORT).show() }
        }
        val intent = app.packageManager.getLaunchIntentForPackage(app.packageName)
        intent?.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)
        intent?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        intent?.let { app.startActivity(it) }
        android.os.Process.killProcess(android.os.Process.myPid())
    }

    /**
     * Show password prompt for enabling database encryption
     */
    private fun showPasswordPromptForEncryption(switch: MaterialSwitch) {
        val dialogView = layoutInflater.inflate(R.layout.dialog_password, null)
        val container = dialogView.findViewById<View>(R.id.passwordContainer)

        // Create password input field
        val passwordLayout = com.google.android.material.textfield.TextInputLayout(requireContext()).apply {
            hint = getString(R.string.auth_password_hint)
            endIconMode = com.google.android.material.textfield.TextInputLayout.END_ICON_PASSWORD_TOGGLE
        }
        val passwordInput = com.google.android.material.textfield.TextInputEditText(requireContext()).apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        passwordLayout.addView(passwordInput)

        // Add to container
        (container as? android.view.ViewGroup)?.apply {
            removeAllViews()
            addView(passwordLayout)
        }

        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.auth_enter_password_to_encrypt)
            .setMessage(R.string.auth_password_for_encryption)
            .setView(dialogView)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val password = passwordInput.text.toString()

                setDatabaseEncrypted(true, password, switch)
            }
            .setNegativeButton(android.R.string.cancel) { _, _ ->
                resetEncryptionSwitch(switch, false)
            }
            .setOnCancelListener {
                resetEncryptionSwitch(switch, false)
            }
            .create()

        dialog.show()
    }

    private fun setDatabaseEncrypted(encrypt: Boolean, password: String, switch: MaterialSwitch) {
        val app = requireContext().applicationContext
        val texts = resources
        val progress = showProgress(if (encrypt) R.string.auth_encrypting_database else R.string.auth_decrypting_database)
        appScope.launch(Dispatchers.Main) {
            val error = withContext(Dispatchers.Default) {
                try {
                    if (BiometricAuthManager.verifyPassword(app, password)) {
                        DatabaseEncryptionManager.convertDatabase(
                            app,
                            RadioDatabase.NAME,
                            oldPassword = password.takeUnless { encrypt },
                            newPassword = password.takeIf { encrypt }
                        ) {
                            restartApp(app, texts.getString(
                                if (encrypt) R.string.settings_database_encryption_enabled
                                else R.string.settings_database_encryption_disabled
                            ))
                        }
                        null
                    } else {
                        texts.getString(R.string.auth_error_wrong_password)
                    }
                } catch (e: Exception) {
                    android.util.Log.e("SettingsFragment", "Failed to change the database encryption", e)
                    "${texts.getString(R.string.settings_database_encryption_error)}: ${e.message}"
                }
            }
            progress.close()
            if (error != null) {
                showToast(app, error, Toast.LENGTH_LONG)
                resetEncryptionSwitch(switch, !encrypt)
            }
        }
    }

    private fun resetEncryptionSwitch(switch: MaterialSwitch, isChecked: Boolean) {
        isResettingEncryptionSwitch = true
        switch.isChecked = isChecked
        isResettingEncryptionSwitch = false
        switch.isEnabled = true
    }

    /**
     * Show password prompt for disabling database encryption
     */
    private fun showPasswordPromptForDecryption(switch: MaterialSwitch) {
        val dialogView = layoutInflater.inflate(R.layout.dialog_password, null)
        val container = dialogView.findViewById<View>(R.id.passwordContainer)

        // Create password input field
        val passwordLayout = com.google.android.material.textfield.TextInputLayout(requireContext()).apply {
            hint = getString(R.string.auth_password_hint)
            endIconMode = com.google.android.material.textfield.TextInputLayout.END_ICON_PASSWORD_TOGGLE
        }
        val passwordInput = com.google.android.material.textfield.TextInputEditText(requireContext()).apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        passwordLayout.addView(passwordInput)

        // Add to container
        (container as? android.view.ViewGroup)?.apply {
            removeAllViews()
            addView(passwordLayout)
        }

        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.auth_enter_password_to_decrypt)
            .setMessage(R.string.auth_password_for_decryption)
            .setView(dialogView)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val password = passwordInput.text.toString()

                setDatabaseEncrypted(false, password, switch)
            }
            .setNegativeButton(android.R.string.cancel) { _, _ ->
                resetEncryptionSwitch(switch, true)
            }
            .setOnCancelListener {
                resetEncryptionSwitch(switch, true)
            }
            .create()

        dialog.show()
    }

    companion object {
        /**
         * Preference keys whose changes should trigger a re-evaluation of
         * the Android Auto component state. Must match the key constants in
         * [PreferencesHelper] — kept inline here so we can check them from
         * an [SharedPreferences.OnSharedPreferenceChangeListener].
         */
        private val FORCE_PROXY_KEYS = setOf(
            "force_tor_all",
            "force_tor_except_i2p",
            "force_custom_proxy",
            "force_custom_proxy_except_tor_i2p"
        )
    }
}
