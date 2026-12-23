package com.opensource.i2pradio

import android.content.Context
import android.os.Bundle
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.lifecycleScope
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.ui.LocaleHelper
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.shell.LockScreen
import com.opensource.i2pradio.ui.shell.LockUi
import com.opensource.i2pradio.ui.theme.Look
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.ui.theme.applyLook
import com.opensource.i2pradio.ui.theme.colorSystemBars
import com.opensource.i2pradio.utils.BiometricAuthManager
import com.opensource.i2pradio.utils.DatabaseEncryptionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The lock of the app: it asks for the password, or for a finger. What it looks like is in [LockScreen]. */
class AuthenticationActivity : AppCompatActivity() {
    private var ui by mutableStateOf(LockUi(text = R.string.auth_enter_password))

    /** Never saved: it must not outlive the screen. */
    private var password by mutableStateOf("")

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.applyLanguage(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyLook()
        // It leaves the app instead of the lock.
        onBackPressedDispatcher.addCallback(this) { moveTaskToBack(true) }
        val isEncrypted = DatabaseEncryptionManager.isDatabaseEncryptionEnabled(this)
        ui = LockUi(
            text = if (isEncrypted) R.string.lock_encrypted else R.string.auth_enter_password,
            // The key of an encrypted library is made from the password, so a finger cannot open it.
            fingerprint = !isEncrypted && PreferencesHelper.isBiometricEnabled(this) && BiometricAuthManager.isBiometricAvailable(this)
        )
        val look = Look.stored(this)
        setContent {
            RadioTheme(look) {
                val page = RadioTheme.colors.page.toArgb()
                LaunchedEffect(page) { colorSystemBars(page) }
                LockScreen(
                    ui, password,
                    onPassword = {
                        password = it
                        ui = ui.copy(error = null)
                    },
                    onUnlock = ::unlock, onFingerprint = ::askForFinger
                )
            }
        }
        if (ui.fingerprint) askForFinger()
    }

    private fun unlock() {
        if (ui.busy) return
        val typed = password
        if (typed.isEmpty()) return refuse()
        ui = ui.copy(busy = true, error = null)
        lifecycleScope.launch {
            // 600,000 rounds of PBKDF2 take a while.
            val isRight = withContext(Dispatchers.Default) {
                BiometricAuthManager.verifyPassword(this@AuthenticationActivity, typed) && run {
                    openEncryptedDatabase(typed)
                    true
                }
            }
            ui = ui.copy(busy = false)
            // A wrong one stays, because it is often only one letter.
            if (isRight) unlocked() else refuse()
        }
    }

    private fun refuse() {
        ui = ui.copy(error = getString(R.string.lock_wrong))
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

    private fun askForFinger() {
        ui = ui.copy(asksFinger = true, error = null)
        BiometricAuthManager.showBiometricPrompt(
            activity = this,
            title = getString(R.string.auth_biometric_title),
            subtitle = getString(R.string.auth_biometric_subtitle),
            negativeButtonText = getString(R.string.auth_biometric_negative),
            onSuccess = ::unlocked,
            onError = { ui = ui.copy(asksFinger = false, error = it) },
            onClosed = { ui = ui.copy(asksFinger = false) },
            // The question itself says that the finger was not recognized.
            onFailed = {}
        )
    }

    private fun unlocked() {
        password = ""
        setResult(RESULT_OK)
        finish()
    }
}
