package com.opensource.i2pradio

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.TextView
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.opensource.i2pradio.data.LibraryTrouble
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.ui.Choice
import com.opensource.i2pradio.ui.LocaleHelper
import com.opensource.i2pradio.ui.LoginModel
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.showChoices
import com.opensource.i2pradio.utils.BiometricAuthManager
import com.opensource.i2pradio.utils.LibraryLock
import com.opensource.i2pradio.utils.Refusal
import com.opensource.i2pradio.utils.RefusedException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Activity that displays the authentication screen to unlock the app.
 * Supports both password and biometric authentication.
 * If the library can't be opened, it says why instead, and lets the user try again.
 */
class AuthenticationActivity : AppCompatActivity() {

    private lateinit var passwordInputLayout: TextInputLayout
    private lateinit var passwordInput: TextInputEditText
    private lateinit var errorText: TextView
    private lateinit var title: TextView
    private lateinit var explanation: TextView
    private lateinit var unlockButton: MaterialButton
    private lateinit var biometricButton: MaterialButton
    private lateinit var newLibraryButton: MaterialButton
    private lateinit var removeLockButton: MaterialButton
    private lateinit var progressBar: LinearProgressIndicator
    private var question: AlertDialog? = null

    /** What is slow goes on in there while this screen is made anew. */
    private val model: LoginModel by viewModels()

    /** Whoever can open the phone may take the lock of the app away, if its data is lost. */
    private val phoneUnlocked = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == RESULT_OK) removeLock()
    }

    /** And whoever puts a library aside that nobody can open, or gets past the lock with that. */
    private val phoneUnlockedForNew = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == RESULT_OK) model.startNew(null)
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.applyLanguage(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Neither the password nor the list of apps in use should end up in a picture
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContentView(R.layout.activity_authentication)

        // Initialize views
        passwordInputLayout = findViewById(R.id.passwordInputLayout)
        passwordInput = findViewById(R.id.passwordInput)
        // Android would keep the password outside of the app
        passwordInput.isSaveEnabled = false
        errorText = findViewById(R.id.errorText)
        unlockButton = findViewById(R.id.unlockButton)
        biometricButton = findViewById(R.id.biometricButton)

        title = findViewById(R.id.title)
        explanation = findViewById(R.id.explanation)

        // Handle enter key on password input
        passwordInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                attemptPasswordUnlock()
                true
            } else {
                false
            }
        }

        progressBar = findViewById(R.id.progressBar)
        newLibraryButton = findViewById(R.id.newLibraryButton)
        newLibraryButton.setOnClickListener { askForNewLibrary() }
        removeLockButton = findViewById(R.id.removeLockButton)
        removeLockButton.setOnClickListener { askToRemoveLock() }

        // The slow part may have begun on the screen before this one
        RadioDatabase.trouble?.let(::showTrouble) ?: showLogin()
        model.busy.observe(this, ::setBusy)
        // Only comes while this screen is seen. If the app was left meanwhile, LibraryLock has closed what the password opened.
        model.answer.observe(this) { if (it != null) take(it) }
    }

    override fun onStart() {
        super.onStart()
        // The app was left with the question open, which has locked it. The password comes first again.
        val asked = (model.answer.value as? LoginModel.Answer.NotEncrypted)?.unlocked
        if (asked != null && !LibraryLock.isWaiting(asked)) {
            model.taken()
            question?.dismiss()
            askAgain()
        }
    }

    /** Whoever comes next must not find a password, neither here nor in a dialog. */
    override fun onStop() {
        super.onStop()
        if (isChangingConfigurations) return
        passwordInput.text?.clear()
        // This one has no field. What becomes of it is decided when the screen comes back.
        if (model.answer.value !is LoginModel.Answer.NotEncrypted) question?.dismiss()
    }

    /** The app was left during the login. */
    private fun askAgain() {
        passwordInput.text?.clear()
        errorText.visibility = View.GONE
        // A new library may have none
        if (LibraryLock.hasPassword(this)) showLogin() else openAgain()
    }

    override fun onDestroy() {
        question?.dismiss()
        super.onDestroy()
    }

    private fun showTrouble(trouble: LibraryTrouble) {
        title.setText(R.string.library_trouble_title)
        explanation.setText(trouble.text)
        passwordInputLayout.visibility = View.GONE
        biometricButton.visibility = View.GONE
        errorText.visibility = View.GONE
        unlockButton.setText(R.string.sheet_try_again)
        unlockButton.setOnClickListener { openAgain() }
        // The other reasons can go away by themselves
        newLibraryButton.visibility = if (trouble == LibraryTrouble.OTHER) View.GONE else View.VISIBLE
        removeLockButton.visibility = if (LibraryLock.canRemoveLock(this)) View.VISIBLE else View.GONE
    }

    /** An encrypted library needs its password again. Another one is opened now. */
    private fun openAgain() {
        if (model.busy.value == true) return
        setBusy(true)
        lifecycleScope.launch {
            val app = applicationContext
            val needsLogin = withContext(Dispatchers.IO) {
                RadioDatabase.forgetTrouble()
                if (LibraryLock.trouble != null) LibraryLock.start(app)
                val isEncrypted = LibraryLock.isEncrypted(app)
                if (!isEncrypted) RadioDatabase.opens(app)
                isEncrypted || LibraryLock.hasPassword(app) && PreferencesHelper.isAppLockEnabled(app) && PreferencesHelper.isRequireAuthOnLaunch(app)
            }
            setBusy(false)
            goOn(needsLogin)
        }
    }

    private fun goOn(needsLogin: Boolean) {
        val trouble = RadioDatabase.trouble
        when {
            trouble != null -> showTrouble(trouble)
            needsLogin -> showLogin()
            else -> unlockSuccess()
        }
    }

    private fun setBusy(busy: Boolean) {
        listOf(unlockButton, biometricButton, newLibraryButton, removeLockButton).forEach { it.isEnabled = !busy }
        progressBar.visibility = if (busy) View.VISIBLE else View.GONE
    }

    private fun showLogin() {
        title.setText(R.string.auth_unlock_app)
        explanation.setText(R.string.auth_enter_password)
        passwordInputLayout.visibility = View.VISIBLE
        unlockButton.setText(R.string.auth_unlock_button)
        unlockButton.setOnClickListener { attemptPasswordUnlock() }
        newLibraryButton.visibility = View.GONE
        removeLockButton.visibility = View.GONE

        // Setup biometric button
        val isBiometricEnabled = PreferencesHelper.isBiometricEnabled(this)
        val isBiometricAvailable = BiometricAuthManager.isBiometricAvailable(this)
        val isDbEncryptionEnabled = LibraryLock.isEncrypted(this)

        // Disable biometric auth if database encryption is enabled (only the password opens the key)
        if (isBiometricEnabled && isBiometricAvailable && !isDbEncryptionEnabled) {
            biometricButton.visibility = View.VISIBLE
            biometricButton.setOnClickListener {
                showBiometricPrompt()
            }

            // Auto-show biometric prompt on launch
            showBiometricPrompt()
        } else {
            biometricButton.visibility = View.GONE
        }

        // Focus on password input
        passwordInput.requestFocus()
    }

    private fun attemptPasswordUnlock() {
        // Prevent multiple simultaneous verification attempts
        if (model.busy.value == true) return
        val password = passwordOf(passwordInput)
        if (password.isEmpty()) {
            showError(getString(R.string.auth_error_wrong_password))
            return
        }
        errorText.visibility = View.GONE
        model.unlock(password)
    }

    /** Not as a String, which stays in memory. Whoever takes it wipes it. */
    private fun passwordOf(input: TextInputEditText): CharArray {
        val text = input.text ?: return CharArray(0)
        return CharArray(text.length) { text[it] }
    }

    private fun take(answer: LoginModel.Answer) {
        when (answer) {
            is LoginModel.Answer.Right -> {
                model.taken()
                // In one step: from here on leaving the app locks it again
                when {
                    !LibraryLock.publish(this, answer.unlocked) -> askAgain()
                    // The library is a new one, but the lock is still there
                    answer.unlocked.asksForPassword -> openAgain()
                    else -> unlockSuccess()
                }
            }
            is LoginModel.Answer.NotEncrypted -> if (LibraryLock.isWaiting(answer.unlocked)) askToEncrypt(answer) else {
                model.taken()
                askAgain()
            }
            is LoginModel.Answer.Refused -> {
                model.taken()
                showError(getString(answer.why.text))
                when (answer.why) {
                    Refusal.WRONG_PASSWORD -> passwordInput.text?.clear()
                    // 1.8.1 ended itself before it had stored the key of a new password. Nothing opens the library then.
                    Refusal.EARLIER_PASSWORD -> {
                        passwordInput.text?.clear()
                        newLibraryButton.visibility = View.VISIBLE
                    }
                    // The key can be lost for good, for example after a restored backup. A plain library is as good as before.
                    Refusal.KEY_STORE -> {
                        val canRemove = LibraryLock.canRemoveLock(this)
                        removeLockButton.visibility = if (canRemove) View.VISIBLE else View.GONE
                        newLibraryButton.visibility = if (canRemove) View.GONE else View.VISIBLE
                    }
                    // The password may be right, so it stays
                    else -> Unit
                }
            }
            is LoginModel.Answer.Trouble -> {
                model.taken()
                showTrouble(answer.trouble)
            }
        }
    }

    // ===== Questions =====

    /** The answer is taken when the user has decided, so that the question comes again on a screen that is made anew. */
    private fun askToEncrypt(answer: LoginModel.Answer.NotEncrypted) {
        ask(
            R.string.library_plain_title, getString(R.string.library_plain_message), R.string.library_plain_encrypt, R.string.library_plain_keep,
            isCancelable = false, onNo = { model.taken(); model.keepPlain(answer.unlocked) }
        ) {
            it.dismiss()
            model.taken()
            model.encryptAgain(answer.unlocked)
        }
    }

    private fun askForNewLibrary() {
        val needsPassword = LibraryLock.needsPasswordForNew(this)
        val hasLock = !needsPassword && PreferencesHelper.isAppLockEnabled(this) && LibraryLock.hasPassword(this)
        val password = passwordField(R.string.auth_dialog_new_password)
        val again = passwordField(R.string.auth_dialog_confirm_password)
        val message = listOfNotNull(
            R.string.library_new_message,
            R.string.library_new_password.takeIf { needsPassword },
            R.string.library_new_lock_removed.takeIf { hasLock && !LibraryLock.keepsPassword(this) }
        ).joinToString("\n\n", transform = ::getString)
        val fields = if (needsPassword) listOf(password, again) else emptyList()
        ask(R.string.library_new_title, message, R.string.library_new, android.R.string.cancel, fields) { dialog ->
            if (!needsPassword) {
                dialog.dismiss()
                if (hasLock) confirmWithPhone(R.string.library_new_title, phoneUnlockedForNew) { model.startNew(null) } else model.startNew(null)
                return@ask
            }
            val chosen = passwordOf(password.editText as TextInputEditText)
            val repeated = passwordOf(again.editText as TextInputEditText)
            password.error = getString(R.string.auth_error_password_too_short_encrypted).takeIf { chosen.size < LibraryLock.MIN_LENGTH_ENCRYPTED }
            again.error = getString(R.string.auth_error_passwords_dont_match).takeIf { password.error == null && !chosen.contentEquals(repeated) }
            repeated.fill('\u0000')
            if (password.error == null && again.error == null) {
                dialog.dismiss()
                model.startNew(chosen)
            } else {
                chosen.fill('\u0000')
            }
        }
    }

    /** @param onYes closes the dialog itself */
    private fun ask(
        @StringRes title: Int, message: String, @StringRes yes: Int, @StringRes no: Int, fields: List<View> = emptyList(),
        isCancelable: Boolean = true, onNo: () -> Unit = {}, onYes: (AlertDialog) -> Unit
    ) {
        question?.dismiss()
        val choices = listOf(Choice(yes, onYes), Choice(no) { it.dismiss(); onNo() })
        question = showChoices(this, title, message, choices, fields, isCancelable, isSecret = true)
    }

    private fun passwordField(@StringRes hint: Int) = TextInputLayout(this).apply {
        this.hint = getString(hint)
        endIconMode = TextInputLayout.END_ICON_PASSWORD_TOGGLE
        addView(TextInputEditText(context).apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            // Android shows passwords, and with them the hint, in a monospaced font
            typeface = android.graphics.Typeface.DEFAULT
        })
    }

    private fun askToRemoveLock() = ask(
        R.string.lock_remove_title, getString(R.string.lock_remove_message), R.string.lock_remove, android.R.string.cancel
    ) {
        it.dismiss()
        confirmWithPhone(R.string.lock_remove_title, phoneUnlocked, ::removeLock)
    }

    /** Asks for the lock of the phone. [without] if it has none. */
    private fun confirmWithPhone(@StringRes title: Int, unlocked: ActivityResultLauncher<Intent>, without: () -> Unit) {
        val keyguard = getSystemService(KEYGUARD_SERVICE) as KeyguardManager
        @Suppress("DEPRECATION")
        val request = keyguard.createConfirmDeviceCredentialIntent(getString(title), null)
        if (request != null) unlocked.launch(request) else without()
    }

    private fun removeLock() {
        // It may have become readable meanwhile
        if (LibraryLock.canRemoveLock(this)) try {
            LibraryLock.removeLock(this)
        } catch (e: RefusedException) {
            showError(getString(e.why.text))
            return
        }
        openAgain()
    }

    /**
     * Show biometric authentication prompt
     */
    private fun showBiometricPrompt() {
        BiometricAuthManager.showBiometricPrompt(
            activity = this,
            title = getString(R.string.auth_biometric_title),
            subtitle = getString(R.string.auth_biometric_subtitle),
            negativeButtonText = getString(R.string.auth_biometric_negative),
            onSuccess = {
                unlockSuccess()
            },
            onError = { errorMessage ->
                // Don't show error for user cancellation
                if (!errorMessage.contains("Cancel", ignoreCase = true)) {
                    showError(errorMessage)
                }
            },
            onFailed = {
                showError(getString(R.string.auth_error_wrong_password))
            }
        )
    }

    /**
     * Show error message
     */
    private fun showError(message: String) {
        errorText.text = message
        errorText.visibility = View.VISIBLE

        // Shake animation for password input
        passwordInputLayout.animate()
            .translationX(-10f)
            .setDuration(50)
            .withEndAction {
                passwordInputLayout.animate()
                    .translationX(10f)
                    .setDuration(50)
                    .withEndAction {
                        passwordInputLayout.animate()
                            .translationX(-10f)
                            .setDuration(50)
                            .withEndAction {
                                passwordInputLayout.animate()
                                    .translationX(0f)
                                    .setDuration(50)
                                    .start()
                            }
                            .start()
                    }
                    .start()
            }
            .start()
    }

    /**
     * Called when authentication is successful
     */
    private fun unlockSuccess() {
        // Clear any error messages
        errorText.visibility = View.GONE

        // Finish this activity and return to the app
        setResult(RESULT_OK)
        finish()
    }

    /**
     * Prevent back button from bypassing authentication
     */
    override fun onBackPressed() {
        // Move task to back instead of finishing
        // This will minimize the app without closing it
        moveTaskToBack(true)
    }
}
