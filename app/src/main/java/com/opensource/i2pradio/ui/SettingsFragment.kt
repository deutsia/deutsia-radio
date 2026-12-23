package com.opensource.i2pradio.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.OvershootInterpolator
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnPreDraw
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText
import com.opensource.i2pradio.MainActivity
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.ui.connection.ConnectionModel
import com.opensource.i2pradio.ui.connection.ConnectionPage
import com.opensource.i2pradio.ui.connection.ConnectionPages
import com.opensource.i2pradio.ui.library.LibraryModel
import com.opensource.i2pradio.ui.schedule.ScheduleModel
import com.opensource.i2pradio.ui.settings.SettingsModel
import com.opensource.i2pradio.ui.settings.SettingsPage
import com.opensource.i2pradio.ui.settings.SettingsPages
import com.opensource.i2pradio.ui.settings.SettingsTitle
import com.opensource.i2pradio.ui.shell.Place
import com.opensource.i2pradio.ui.state.RadioStates
import com.opensource.i2pradio.ui.theme.Look
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.util.appScope
import com.opensource.i2pradio.utils.BiometricAuthManager
import com.opensource.i2pradio.utils.DatabaseEncryptionManager
import com.opensource.i2pradio.utils.PasswordHashUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The place of the settings: their list and pages, see [SettingsPages], and over them the pages
 * about the connection. The page about privacy and the lock is still made of views, here.
 */
class SettingsFragment : Fragment(), Place {

    private val pages: SettingsModel by activityViewModels()
    private val connections: ConnectionModel by activityViewModels()
    private val schedules: ScheduleModel by activityViewModels()
    private val library: LibraryModel by activityViewModels()

    private val isPrivacy get() = connections.page == null && pages.page == SettingsPage.PRIVACY
    override val scrolledBy get() = connections.scroll?.value ?: if (isPrivacy) settingsScrollView?.scrollY ?: 0 else pages.scroll.value
    override val canGoBack get() = connections.page != null || pages.page != null
    override val hidesDock get() = connections.page != null || pages.page?.hidesDock == true
    override fun goBack() = connections.goBack() || pages.goBack()
    override fun scrollToTop() {
        if (isPrivacy) settingsScrollView?.smoothScrollTo(0, 0)
        else viewLifecycleOwner.lifecycleScope.launch { (connections.scroll ?: pages.scroll).scrollTo(0) }
    }

    private fun showPages(view: View) {
        val screen = requireActivity() as MainActivity
        val look = Look.stored(screen)
        val states = RadioStates.get(screen)
        fun show(id: Int, content: @Composable () -> Unit) = view.findViewById<ComposeView>(id).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent { RadioTheme(look, content = content) }
        }
        val settings = show(R.id.settingsPages) {
            val route by states.route.collectAsStateWithLifecycle()
            val playback by states.playback.collectAsStateWithLifecycle()
            LaunchedEffect(Unit) { snapshotFlow { Triple(scrolledBy, canGoBack, hidesDock) }.collect { screen.placeChanged() } }
            SettingsPages(
                pages, schedules, screen, route, library.page?.stations, playback.sleepEndsAt, screen.recordingFolderName(), connections::openRules
            )
        }
        show(R.id.privacyTitle) { SettingsTitle(R.string.set_privacy) { pages.goBack() } }
        val connection = show(R.id.connectionPages) {
            val route by states.route.collectAsStateWithLifecycle()
            val playback by states.playback.collectAsStateWithLifecycle()
            ConnectionPages(connections, route, playback.phase.active, screen::doAboutTor, screen::openRoute)
        }
        val privacy = view.findViewById<View>(R.id.privacyPage)
        viewLifecycleOwner.lifecycleScope.launch {
            snapshotFlow { connections.page to pages.page }.collect { (page, _) ->
                // What is covered can neither be touched nor read aloud.
                settings.visibility = if (page == null && !isPrivacy) View.VISIBLE else View.INVISIBLE
                privacy.visibility = if (isPrivacy) View.VISIBLE else View.GONE
                connection.visibility = if (page == null) View.GONE else View.VISIBLE
                if (isPrivacy) scrollToNetwork()
                if (page != ConnectionPage.PROXY) WindowCompat.getInsetsController(screen.window, connection).hide(WindowInsetsCompat.Type.ime())
            }
        }
    }

    private var showsNetwork = false

    /** Its place is only known once the page was laid out. */
    private fun scrollToNetwork() {
        if (!showsNetwork) return
        showsNetwork = false
        settingsScrollView?.run {
            doOnPreDraw { scrollTo(0, networkCard?.top ?: 0) }
            invalidate()
        }
    }

    private var isResettingEncryptionSwitch = false

    // Authentication UI elements
    private var appLockSwitch: MaterialSwitch? = null
    private var setPasswordButton: MaterialButton? = null
    private var biometricContainer: View? = null
    private var biometricSwitch: MaterialSwitch? = null
    private var requireAuthContainer: View? = null
    private var requireAuthSwitch: MaterialSwitch? = null
    private var databaseEncryptionSwitch: MaterialSwitch? = null
    private var hideNamesSwitch: MaterialSwitch? = null

    // Network & API UI elements
    private var disableRadioBrowserApiSwitch: MaterialSwitch? = null
    private var disableRadioRegistryApiSwitch: MaterialSwitch? = null
    private var disableCoverArtSwitch: MaterialSwitch? = null
    private var songPicturesSwitch: MaterialSwitch? = null
    private var offlineModeNote: TextView? = null

    private var networkCard: View? = null
    private var settingsScrollView: ScrollView? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val view = inflater.inflate(R.layout.fragment_settings, container, false)

        appLockSwitch = view.findViewById(R.id.appLockSwitch)
        setPasswordButton = view.findViewById(R.id.setPasswordButton)
        biometricContainer = view.findViewById(R.id.biometricContainer)
        biometricSwitch = view.findViewById(R.id.biometricSwitch)
        requireAuthContainer = view.findViewById(R.id.requireAuthContainer)
        requireAuthSwitch = view.findViewById(R.id.requireAuthSwitch)
        databaseEncryptionSwitch = view.findViewById(R.id.databaseEncryptionSwitch)
        hideNamesSwitch = view.findViewById(R.id.hideNamesSwitch)

        disableRadioBrowserApiSwitch = view.findViewById(R.id.disableRadioBrowserApiSwitch)
        disableRadioRegistryApiSwitch = view.findViewById(R.id.disableRadioRegistryApiSwitch)
        disableCoverArtSwitch = view.findViewById(R.id.disableCoverArtSwitch)
        songPicturesSwitch = view.findViewById(R.id.songPicturesSwitch)
        offlineModeNote = view.findViewById(R.id.offlineModeNote)

        networkCard = view.findViewById(R.id.networkCard)
        settingsScrollView = view.findViewById(R.id.settingsScrollView)

        setupAuthenticationControls()
        setupDatabaseEncryptionControls()
        setupNetworkApiControls()

        openRequestedSection()
        showPages(view)
        return view
    }

    /**
     * If the activity's intent names a settings section, from the notification of the first
     * connection of Android Auto or from [MainActivity], open its page. The extra is taken, so
     * that this does not happen again when the screen is turned.
     */
    fun openRequestedSection() {
        val intent = activity?.intent ?: return
        val section = intent.getStringExtra(MainActivity.EXTRA_SETTINGS_SECTION) ?: return
        intent.removeExtra(MainActivity.EXTRA_SETTINGS_SECTION)
        when (section) {
            MainActivity.SETTINGS_SECTION_TOR -> connections.openRules()
            MainActivity.SETTINGS_SECTION_PROXY -> connections.openProxy()
            else -> connections.leave()
        }
        when (section) {
            MainActivity.SETTINGS_SECTION_ANDROID_AUTO -> pages.open(SettingsPage.ANDROID_AUTO)
            MainActivity.SETTINGS_SECTION_PRIVACY -> {
                pages.open(SettingsPage.PRIVACY)
                // To what the app may contact.
                showsNetwork = true
                if (settingsScrollView?.isShown == true) scrollToNetwork()
            }
        }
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
                        Toast.makeText(requireContext(), R.string.auth_error_password_too_short, Toast.LENGTH_SHORT).show()
                        appLockSwitch?.isChecked = false
                    }
                    password != confirm -> {
                        Toast.makeText(requireContext(), R.string.auth_error_passwords_dont_match, Toast.LENGTH_SHORT).show()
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
            showToast(app, texts.getString(if (stored) R.string.auth_password_set else R.string.auth_error_password_not_saved), isFailure = !stored)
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
                        Toast.makeText(requireContext(), R.string.auth_error_password_too_short, Toast.LENGTH_SHORT).show()
                    }
                    newPassword != confirm -> {
                        Toast.makeText(requireContext(), R.string.auth_error_passwords_dont_match, Toast.LENGTH_SHORT).show()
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
            showToast(app, texts.getString(error ?: R.string.auth_password_changed), isFailure = error != null)
        }
    }

    /**
     * Setup database encryption controls
     */
    private fun setupDatabaseEncryptionControls() {
        val isEncryptionEnabled = com.opensource.i2pradio.utils.DatabaseEncryptionManager.isDatabaseEncryptionEnabled(requireContext())
        databaseEncryptionSwitch?.isChecked = isEncryptionEnabled

        // The names of an encrypted library are always hidden there, see LockScreenNames.
        hideNamesSwitch?.isChecked = isEncryptionEnabled || PreferencesHelper.hidesNamesOnLockScreen(requireContext())
        hideNamesSwitch?.isEnabled = !isEncryptionEnabled
        hideNamesSwitch?.setOnCheckedChangeListener { _, hides -> PreferencesHelper.setHidesNamesOnLockScreen(requireContext(), hides) }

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
        songPicturesSwitch?.isChecked = PreferencesHelper.isStreamArtworkEnabled(requireContext())
        songPicturesSwitch?.isEnabled = !PreferencesHelper.isCoverArtDisabled(requireContext())
        songPicturesSwitch?.setOnCheckedChangeListener { _, isChecked -> PreferencesHelper.setStreamArtworkEnabled(requireContext(), isChecked) }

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
            // Has no effect without any pictures. The choice is kept.
            songPicturesSwitch?.isEnabled = !isChecked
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
            // Scheduled recordings are stored outside the library too, which is not said anywhere else before.
            .setMessage(listOfNotNull(
                getString(R.string.auth_password_for_encryption),
                getString(R.string.schedule_encrypted_library_note).takeIf { schedules.items.value.orEmpty().any { it.schedule.isEnabled } }
            ).joinToString("\n\n"))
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
                showToast(app, error, Toast.LENGTH_LONG, isFailure = true)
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
}
