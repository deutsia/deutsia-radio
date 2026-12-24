package com.opensource.i2pradio.ui

import android.content.Context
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
import com.google.android.material.textfield.TextInputLayout
import com.opensource.i2pradio.MainActivity
import com.opensource.i2pradio.R
import com.opensource.i2pradio.recording.ScheduleRepository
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
import com.opensource.i2pradio.utils.LibraryLock
import com.opensource.i2pradio.utils.OpenCopies
import com.opensource.i2pradio.utils.Refusal
import com.opensource.i2pradio.utils.RefusedException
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
                if (!LibraryLock.hasPassword(requireContext())) {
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
            if (LibraryLock.hasPassword(requireContext())) {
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
        val hasPassword = LibraryLock.hasPassword(requireContext())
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

    /** The fields of the open questions. */
    private val passwordFields = mutableSetOf<TextInputLayout>()

    /** Closes the second of two questions, and shows the first one again. */
    private var backToFirstQuestion: (() -> Unit)? = null

    /** Whoever comes next must not find a password. */
    override fun onStop() {
        super.onStop()
        if (requireActivity().isChangingConfigurations) return
        passwordFields.forEach { it.editText?.text?.clear() }
        backToFirstQuestion?.invoke()
    }

    /**
     * @param onAnswer gets what was typed, and wipes it when it is not needed any more. It sets an error on a field, or closes the dialog.
     * @param onCancel also has to undo what the question was for
     */
    private fun askForPasswords(
        title: Int, message: String, yes: Int, hints: List<Int>, onCancel: () -> Unit = {}, onAnswer: (AlertDialog, List<TextInputLayout>, List<CharArray>) -> Unit
    ): AlertDialog {
        val fields = hints.map { passwordField(requireContext(), it) }
        passwordFields += fields
        return showChoices(requireContext(), title, message, listOf(
            Choice(yes) { dialog ->
                fields.forEach { it.error = null }
                onAnswer(dialog, fields, fields.map { passwordOf(it.editText) })
            },
            Choice(android.R.string.cancel) { it.cancel() }
        ), fields, isSecret = true).apply {
            setOnCancelListener { onCancel() }
            setOnDismissListener {
                passwordFields -= fields.toSet()
                fields.forEach { it.editText?.text?.clear() }
            }
        }
    }

    /** Whether the last two of [typed] are a new password. If not, its field says why. */
    private fun isNewPassword(fields: List<TextInputLayout>, typed: List<CharArray>, forEncrypted: Boolean): Boolean {
        val (field, again) = fields.takeLast(2)
        val (password, repeated) = typed.takeLast(2)
        when {
            password.size < (if (forEncrypted) LibraryLock.MIN_LENGTH_ENCRYPTED else 4) ->
                field.error = getString(if (forEncrypted) R.string.auth_error_password_too_short_encrypted else R.string.auth_error_password_too_short)
            !password.contentEquals(repeated) -> again.error = getString(R.string.auth_error_passwords_dont_match)
            else -> return true
        }
        return false
    }

    private val newPasswordHints = listOf(R.string.auth_dialog_new_password, R.string.auth_dialog_confirm_password)

    /**
     * Show dialog to set password for the first time
     */
    private fun showSetPasswordDialog(): AlertDialog = askForPasswords(
        R.string.auth_dialog_title, "", R.string.auth_dialog_set, newPasswordHints, onCancel = { appLockSwitch?.isChecked = false }
    ) { dialog, fields, typed ->
        if (isNewPassword(fields, typed, forEncrypted = false)) setPassword(Question(dialog, fields[0]), fields, typed) else typed.wipe()
    }

    /** An open question. It stays there, with all that was typed, until the password in [field] was accepted. */
    private inner class Question(val dialog: AlertDialog, private val field: TextInputLayout) {
        private val app = requireContext().applicationContext
        private val texts = resources

        /** If the question is gone, the user is told all the same, whatever the setting for toasts is. */
        fun refuse(text: Int) {
            if (isAdded && dialog.isShowing) {
                field.error = texts.getString(text)
                field.requestFocus()
            } else Toast.makeText(app, texts.getString(text), Toast.LENGTH_LONG).show()
        }
    }

    /** Shown while a password is hashed, which takes seconds on old phones. */
    private fun showProgress(messageId: Int): AlertDialog =
        MaterialAlertDialogBuilder(requireContext()).setMessage(messageId).setCancelable(false).show()

    /** A dialog is gone already if its screen is. */
    private fun AlertDialog.close() {
        if (isAdded) dismiss()
    }

    /** Null if it worked. Afterwards nothing is left of the [passwords]. */
    private fun refusalOf(passwords: List<CharArray>, work: () -> Unit): Refusal? = try {
        work()
        null
    } catch (e: RefusedException) {
        e.why
    } catch (e: Exception) {
        android.util.Log.e("SettingsFragment", "The lock can't be changed", e)
        Refusal.FAILED
    } finally {
        passwords.wipe()
    }

    private fun textOf(refusal: Refusal): Int = when (refusal) {
        Refusal.FAILED -> R.string.auth_error_password_not_saved
        else -> refusal.text
    }

    /** @param forgetsOld see [LibraryLock.setPassword] */
    private fun setPassword(question: Question, fields: List<TextInputLayout>, typed: List<CharArray>, forgetsOld: Boolean = false) {
        val app = requireContext().applicationContext
        val texts = resources
        val progress = showProgress(R.string.auth_please_wait)
        appScope.launch(Dispatchers.Main) {
            val refusal = withContext(Dispatchers.Default) { refusalOf(typed) { LibraryLock.setPassword(app, typed[0], forgetsOld) } }
            progress.close()
            if (refusal == Refusal.KEY_STORE && isAdded && question.dialog.isShowing && LibraryLock.canForgetOld(app)) {
                return@launch askToForgetOld(question, fields)
            }
            if (refusal != null) return@launch question.refuse(textOf(refusal))
            // Only now: nobody could open a lock without a password.
            PreferencesHelper.setAppLockEnabled(app, true)
            question.dialog.close()
            if (isAdded) {
                updateAuthenticationUIVisibility()
                updateDatabaseEncryptionSwitchState()
            }
            showToast(app, texts.getString(R.string.auth_password_set))
        }
    }

    /** Otherwise a phone that has lost the key of the old lock could never have a new one. */
    private fun askToForgetOld(question: Question, fields: List<TextInputLayout>) {
        showChoices(requireContext(), R.string.lock_forget_old_title, getString(R.string.lock_forget_old_message), listOf(
            Choice(R.string.auth_dialog_set) {
                it.dismiss()
                // Empty if the app was left meanwhile
                val typed = fields.map { field -> passwordOf(field.editText) }
                if (isNewPassword(fields, typed, forEncrypted = false)) setPassword(question, fields, typed, forgetsOld = true) else typed.wipe()
            },
            Choice(android.R.string.cancel) { it.cancel() }
        )).setOnCancelListener { question.refuse(Refusal.KEY_STORE.text) }
    }

    /**
     * Show dialog to change existing password
     */
    private fun showChangePasswordDialog() = askForPasswords(
        R.string.auth_dialog_change_title, getString(R.string.auth_dialog_change_message), R.string.auth_dialog_change,
        listOf(R.string.auth_dialog_current_password) + newPasswordHints
    ) { dialog, fields, typed ->
        if (isNewPassword(fields, typed, forEncrypted = LibraryLock.isEncrypted(requireContext()))) {
            changePassword(Question(dialog, fields[0]), typed)
        } else typed.wipe()
    }

    /** @param typed the current one, and the new one twice */
    private fun changePassword(question: Question, typed: List<CharArray>) {
        val app = requireContext().applicationContext
        val texts = resources
        val isEncrypted = LibraryLock.isEncrypted(app)
        val progress = showProgress(if (isEncrypted) R.string.auth_rekeying_database else R.string.auth_please_wait)
        appScope.launch(Dispatchers.Main) {
            val error = withContext(Dispatchers.Default) {
                refusalOf(typed) {
                    LibraryLock.changePassword(app, typed[0], typed[1]) {
                        restartApp(app, texts.getString(R.string.auth_password_changed))
                    }
                }?.let { if (it == Refusal.WRONG_PASSWORD) R.string.auth_error_current_password_wrong else textOf(it) }
            }
            progress.close()
            if (error != null) return@launch question.refuse(error)
            question.dialog.close()
            showToast(app, texts.getString(R.string.auth_password_changed))
        }
    }

    /**
     * Setup database encryption controls
     */
    private fun setupDatabaseEncryptionControls() {
        val isEncryptionEnabled = LibraryLock.isEncrypted(requireContext())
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
                if (!LibraryLock.hasPassword(requireContext())) {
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

                prepareEncryption(switch as MaterialSwitch)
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
        val hasPassword = LibraryLock.hasPassword(requireContext())
        val isEncryptionEnabled = LibraryLock.isEncrypted(requireContext())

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
        restartApp(app)
    }

    /** First what the encryption will not cover, then the password. */
    private fun prepareEncryption(switch: MaterialSwitch) {
        val app = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            val copies = if (OpenCopies.mayExist(app)) withContext(Dispatchers.IO) { OpenCopies.find(app) } else emptyList()
            val hasSchedules = withContext(Dispatchers.IO) {
                // If nobody can tell, the note is right too
                try { ScheduleRepository.hasSchedules(app) } catch (e: IllegalStateException) { true }
            }
            if (copies.isEmpty()) {
                showPasswordPromptForEncryption(switch, hasSchedules)
                return@launch
            }
            showOpenCopies(requireContext(), onDelete = {
                viewLifecycleOwner.lifecycleScope.launch {
                    withContext(Dispatchers.IO) { OpenCopies.delete(app, copies) }
                    // Asks again if one is still there
                    prepareEncryption(switch)
                }
            }, onKeep = {
                OpenCopies.keep(app, copies)
                showPasswordPromptForEncryption(switch, hasSchedules)
            }, onCancel = { resetEncryptionSwitch(switch, false) })
        }
    }

    /**
     * Show password prompt for enabling database encryption
     */
    private fun showPasswordPromptForEncryption(switch: MaterialSwitch, hasSchedules: Boolean) = askForPasswords(
        R.string.auth_enter_password_to_encrypt,
        listOfNotNull(R.string.auth_password_for_encryption, R.string.encrypt_schedules_note.takeIf { hasSchedules }).joinToString("\n\n", transform = ::getString),
        android.R.string.ok, listOf(R.string.auth_password_hint), onCancel = { resetEncryptionSwitch(switch, false) }
    ) { dialog, fields, typed ->
        val question = Question(dialog, fields[0])
        if (typed[0].size < LibraryLock.MIN_LENGTH_ENCRYPTED) {
            typed.wipe()
            showNewPasswordForEncryption(fields[0], question)
        } else setDatabaseEncrypted(true, typed) { question.refuse(it.text) }
    }

    /**
     * The password of the app is too short for an encrypted library. It gets a new one in the same step.
     * @param before asked for the current one, and comes back if that was wrong or the app was left
     * @param current its field, which keeps what was typed
     */
    private fun showNewPasswordForEncryption(current: TextInputLayout, before: Question) {
        before.dialog.hide()
        lateinit var second: AlertDialog
        fun goBack() {
            backToFirstQuestion = null
            second.close()
            if (isAdded) before.dialog.show()
        }
        second = askForPasswords(
            R.string.auth_dialog_change_title, getString(R.string.encrypt_new_password), android.R.string.ok, newPasswordHints,
            onCancel = { backToFirstQuestion = null; before.dialog.cancel() }
        ) { dialog, fields, typed ->
            val question = Question(dialog, fields[0])
            if (isNewPassword(fields, typed, forEncrypted = true)) setDatabaseEncrypted(true, listOf(passwordOf(current.editText)) + typed) {
                if (it == Refusal.WRONG_PASSWORD) {
                    goBack()
                    before.refuse(it.text)
                } else question.refuse(it.text)
            } else typed.wipe()
        }
        backToFirstQuestion = ::goBack
    }

    /** @param typed the current password, and after it the new one if there is one */
    private fun setDatabaseEncrypted(encrypt: Boolean, typed: List<CharArray>, onRefused: (Refusal) -> Unit) {
        val app = requireContext().applicationContext
        val texts = resources
        val progress = showProgress(if (encrypt) R.string.auth_encrypting_database else R.string.auth_decrypting_database)
        appScope.launch(Dispatchers.Main) {
            val refusal = withContext(Dispatchers.Default) {
                refusalOf(typed) {
                    LibraryLock.setEncrypted(app, typed[0], encrypt, typed.getOrNull(1)) {
                        restartApp(app, texts.getString(
                            if (encrypt) R.string.settings_database_encryption_enabled
                            else R.string.settings_database_encryption_disabled
                        ))
                    }
                }
            }
            progress.close()
            refusal?.let(onRefused)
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
    private fun showPasswordPromptForDecryption(switch: MaterialSwitch) = askForPasswords(
        R.string.auth_enter_password_to_decrypt, getString(R.string.auth_password_for_decryption), android.R.string.ok, listOf(R.string.auth_password_hint),
        onCancel = { resetEncryptionSwitch(switch, true) }
    ) { dialog, fields, typed ->
        val question = Question(dialog, fields[0])
        setDatabaseEncrypted(false, typed) { question.refuse(it.text) }
    }
}
