package com.opensource.i2pradio

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.lifecycleScope
import com.opensource.i2pradio.data.LibraryTrouble
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.ui.Choice
import com.opensource.i2pradio.ui.LocaleHelper
import com.opensource.i2pradio.ui.LoginModel
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.passwordField
import com.opensource.i2pradio.ui.passwordOf
import com.opensource.i2pradio.ui.shell.LockScreen
import com.opensource.i2pradio.ui.shell.LockUi
import com.opensource.i2pradio.ui.showChoices
import com.opensource.i2pradio.ui.theme.Look
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.ui.theme.applyLook
import com.opensource.i2pradio.ui.theme.colorSystemBars
import com.opensource.i2pradio.utils.BiometricAuthManager
import com.opensource.i2pradio.utils.LibraryLock
import com.opensource.i2pradio.utils.Refusal
import com.opensource.i2pradio.utils.RefusedException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The lock of the app: it asks for the password, or for a finger. If the library can't be opened, it says why
 * instead, and lets the user try again. What it looks like is in [LockScreen].
 */
class AuthenticationActivity : AppCompatActivity() {
    private var ui by mutableStateOf(LockUi(text = R.string.auth_enter_password))

    /** Never saved: it must not outlive the screen, nor wait for whoever opens the app next. */
    private var password by mutableStateOf("")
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
        applyLook()
        // It leaves the app instead of the lock.
        onBackPressedDispatcher.addCallback(this) { moveTaskToBack(true) }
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
                    onUnlock = { if (ui.asksPassword) unlock() else openAgain() }, onFingerprint = ::askForFinger,
                    onNewLibrary = ::askForNewLibrary, onRemoveLock = ::askToRemoveLock
                )
            }
        }

        // The slow part may have begun on the screen before this one
        RadioDatabase.trouble?.let(::showTrouble) ?: showLogin()
        model.busy.observe(this) { ui = ui.copy(busy = it) }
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
        password = ""
        // This one has no field. What becomes of it is decided when the screen comes back.
        if (model.answer.value !is LoginModel.Answer.NotEncrypted) question?.dismiss()
    }

    override fun onDestroy() {
        question?.dismiss()
        super.onDestroy()
    }

    private fun showLogin() {
        val isEncrypted = LibraryLock.isEncrypted(this)
        ui = LockUi(
            text = if (isEncrypted) R.string.lock_encrypted else R.string.auth_enter_password,
            // Only the password opens the key of an encrypted library.
            fingerprint = !isEncrypted && PreferencesHelper.isBiometricEnabled(this) && BiometricAuthManager.isBiometricAvailable(this),
            busy = model.busy.value == true
        )
        if (ui.fingerprint) askForFinger()
    }

    private fun showTrouble(trouble: LibraryTrouble) {
        ui = LockUi(
            title = R.string.library_trouble_title, text = trouble.text, asksPassword = false, action = R.string.sheet_try_again,
            busy = model.busy.value == true, checking = R.string.auth_please_wait,
            // The other reasons can go away by themselves
            offersNewLibrary = trouble != LibraryTrouble.OTHER, offersNoLock = LibraryLock.canRemoveLock(this)
        )
    }

    /** The app was left during the login. */
    private fun askAgain() {
        password = ""
        // A new library may have none
        if (LibraryLock.hasPassword(this)) showLogin() else openAgain()
    }

    /** An encrypted library needs its password again. Another one is opened now. */
    private fun openAgain() {
        if (model.busy.value == true || ui.busy) return
        ui = ui.copy(busy = true, error = null)
        lifecycleScope.launch {
            val app = applicationContext
            val needsLogin = withContext(Dispatchers.IO) {
                RadioDatabase.forgetTrouble()
                if (LibraryLock.trouble != null) LibraryLock.start(app)
                val isEncrypted = LibraryLock.isEncrypted(app)
                if (!isEncrypted) RadioDatabase.opens(app)
                isEncrypted || LibraryLock.hasPassword(app) && PreferencesHelper.isAppLockEnabled(app) && PreferencesHelper.isRequireAuthOnLaunch(app)
            }
            ui = ui.copy(busy = false)
            val trouble = RadioDatabase.trouble
            when {
                trouble != null -> showTrouble(trouble)
                needsLogin -> showLogin()
                else -> unlocked()
            }
        }
    }

    private fun unlock() {
        if (model.busy.value == true || ui.busy) return
        if (password.isEmpty()) return refuse(R.string.lock_wrong)
        ui = ui.copy(error = null)
        // The model wipes it.
        model.unlock(password.toCharArray())
    }

    private fun refuse(@StringRes why: Int) {
        ui = ui.copy(error = getString(why))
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
                    else -> unlocked()
                }
            }
            is LoginModel.Answer.NotEncrypted -> if (LibraryLock.isWaiting(answer.unlocked)) askToEncrypt(answer) else {
                model.taken()
                askAgain()
            }
            is LoginModel.Answer.Refused -> {
                model.taken()
                // What was typed stays, because it is often only one letter.
                refuse(if (answer.why == Refusal.WRONG_PASSWORD) R.string.lock_wrong else answer.why.text)
                when (answer.why) {
                    // 1.8.1 ended itself before it had stored the key of a new password. Nothing opens the library then.
                    Refusal.EARLIER_PASSWORD -> ui = ui.copy(offersNewLibrary = true)
                    // The key can be lost for good, for example after a restored backup. A plain library is as good as before.
                    Refusal.KEY_STORE -> LibraryLock.canRemoveLock(this).let { ui = ui.copy(offersNoLock = it, offersNewLibrary = !it) }
                    else -> Unit
                }
            }
            is LoginModel.Answer.Trouble -> {
                model.taken()
                showTrouble(answer.trouble)
            }
        }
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
        val chosenField = passwordField(this, R.string.auth_dialog_new_password)
        val again = passwordField(this, R.string.auth_dialog_confirm_password)
        val message = listOfNotNull(
            R.string.library_new_message,
            R.string.library_new_password.takeIf { needsPassword },
            R.string.library_new_lock_removed.takeIf { hasLock && !LibraryLock.keepsPassword(this) }
        ).joinToString("\n\n", transform = ::getString)
        val fields = if (needsPassword) listOf(chosenField, again) else emptyList()
        ask(R.string.library_new_title, message, R.string.library_new, android.R.string.cancel, fields) { dialog ->
            if (!needsPassword) {
                dialog.dismiss()
                if (hasLock) confirmWithPhone(R.string.library_new_title, phoneUnlockedForNew) { model.startNew(null) } else model.startNew(null)
                return@ask
            }
            val chosen = passwordOf(chosenField.editText)
            val repeated = passwordOf(again.editText)
            chosenField.error = getString(R.string.auth_error_password_too_short_encrypted).takeIf { chosen.size < LibraryLock.MIN_LENGTH_ENCRYPTED }
            again.error = getString(R.string.auth_error_passwords_dont_match).takeIf { chosenField.error == null && !chosen.contentEquals(repeated) }
            repeated.fill('\u0000')
            if (chosenField.error == null && again.error == null) {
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
            return refuse(e.why.text)
        }
        openAgain()
    }
}
