package com.opensource.i2pradio

import android.content.Context
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import com.google.android.material.progressindicator.LinearProgressIndicator
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.opensource.i2pradio.data.LibraryException
import com.opensource.i2pradio.data.LibraryTrouble
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.ui.LocaleHelper
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.utils.BiometricAuthManager
import com.opensource.i2pradio.utils.DatabaseEncryptionManager
import com.opensource.i2pradio.utils.OldSettings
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
    private var progressBar: LinearProgressIndicator? = null
    private var isVerifying = false  // Prevent multiple verification attempts

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.applyLanguage(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_authentication)

        // Initialize views
        passwordInputLayout = findViewById(R.id.passwordInputLayout)
        passwordInput = findViewById(R.id.passwordInput)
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

        // Initialize progress bar (optional - may not be in all layouts)
        progressBar = findViewById(R.id.progressBar)

        RadioDatabase.trouble?.let(::showTrouble) ?: showLogin()
    }

    private fun showTrouble(trouble: LibraryTrouble) {
        title.setText(R.string.library_trouble_title)
        explanation.setText(trouble.text)
        passwordInputLayout.visibility = View.GONE
        biometricButton.visibility = View.GONE
        errorText.visibility = View.GONE
        unlockButton.setText(R.string.sheet_try_again)
        unlockButton.setOnClickListener { openAgain() }
    }

    /** An encrypted library needs its password again. Another one is opened now. */
    private fun openAgain() {
        if (isVerifying) return
        setBusy(true)
        lifecycleScope.launch {
            val app = applicationContext
            val needsLogin = withContext(Dispatchers.IO) {
                val isEncrypted = DatabaseEncryptionManager.isDatabaseEncryptionEnabled(app)
                if (isEncrypted) RadioDatabase.forgetTrouble() else RadioDatabase.opens(app)
                BiometricAuthManager.hasPassword(app) &&
                    (isEncrypted || PreferencesHelper.isAppLockEnabled(app) && PreferencesHelper.isRequireAuthOnLaunch(app))
            }
            setBusy(false)
            val trouble = RadioDatabase.trouble
            when {
                trouble != null -> showTrouble(trouble)
                needsLogin -> showLogin()
                else -> unlockSuccess()
            }
        }
    }

    private fun setBusy(busy: Boolean) {
        isVerifying = busy
        unlockButton.isEnabled = !busy
        biometricButton.isEnabled = !busy
        progressBar?.visibility = if (busy) View.VISIBLE else View.GONE
    }

    private fun showLogin() {
        title.setText(R.string.auth_unlock_app)
        explanation.setText(R.string.auth_enter_password)
        passwordInputLayout.visibility = View.VISIBLE
        unlockButton.setText(R.string.auth_unlock_button)
        unlockButton.setOnClickListener { attemptPasswordUnlock() }

        // Setup biometric button
        val isBiometricEnabled = PreferencesHelper.isBiometricEnabled(this)
        val isBiometricAvailable = BiometricAuthManager.isBiometricAvailable(this)
        val isDbEncryptionEnabled = com.opensource.i2pradio.utils.DatabaseEncryptionManager.isDatabaseEncryptionEnabled(this)

        // Disable biometric auth if database encryption is enabled (requires password for key derivation)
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

    /**
     * Attempt to unlock with password
     * Runs password verification on background thread to avoid UI blocking
     * (PBKDF2 with 600k iterations is CPU-intensive)
     */
    private fun attemptPasswordUnlock() {
        // Prevent multiple simultaneous verification attempts
        if (isVerifying) return

        val password = passwordInput.text.toString()

        if (password.isEmpty()) {
            showError(getString(R.string.auth_error_wrong_password))
            return
        }

        // Show loading state
        setBusy(true)
        errorText.visibility = View.GONE

        // Run password verification on background thread
        // PBKDF2 with 600k iterations is CPU-intensive and would block UI
        lifecycleScope.launch {
            var trouble: LibraryTrouble? = null
            val isValid = withContext(Dispatchers.Default) {
                try {
                    DatabaseEncryptionManager.checkConversion(this@AuthenticationActivity, RadioDatabase.NAME)
                    BiometricAuthManager.verifyPassword(this@AuthenticationActivity, password) && run {
                        openEncryptedDatabase(password)
                        true
                    }
                } catch (e: OldSettings.UnreadableException) {
                    trouble = LibraryTrouble.KEY_STORE
                    false
                } catch (e: LibraryException) {
                    // The next try begins with the password
                    RadioDatabase.clearSessionPassword()
                    trouble = e.trouble
                    false
                }
            }

            // Back on main thread
            setBusy(false)

            val reason = trouble
            if (reason == LibraryTrouble.KEY_STORE) {
                // The password may be right, so it stays
                RadioDatabase.forgetTrouble()
                showError(getString(reason.text))
            } else if (reason != null) {
                showTrouble(reason)
            } else if (isValid) {
                unlockSuccess()
            } else {
                showError(getString(R.string.auth_error_wrong_password))
                passwordInput.text?.clear()
            }
        }
    }

    /**
     * Set the session password if the database is encrypted, and derive its key now.
     * Otherwise the first screen that needs the database would do so on the main thread.
     */
    private fun openEncryptedDatabase(password: String) {
        if (!DatabaseEncryptionManager.isDatabaseEncryptionEnabled(this)) return
        // SECURITY: Convert to CharArray for secure memory handling
        val passwordChars = password.toCharArray()
        RadioDatabase.setSessionPassword(passwordChars)
        // Zero out local CharArray copy (RadioDatabase made its own copy)
        passwordChars.fill(0.toChar())
        RadioDatabase.getDatabase(this)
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
