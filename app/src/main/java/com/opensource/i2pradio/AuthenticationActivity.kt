package com.opensource.i2pradio

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withResumed
import com.opensource.i2pradio.alarm.AlarmStore
import com.opensource.i2pradio.data.LibraryTrouble
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.ui.LocaleHelper
import com.opensource.i2pradio.ui.LoginModel
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.shell.EncryptAgainSheet
import com.opensource.i2pradio.ui.shell.LockQuestion
import com.opensource.i2pradio.ui.shell.LockScreen
import com.opensource.i2pradio.ui.shell.LockUi
import com.opensource.i2pradio.ui.shell.NewLibrarySheet
import com.opensource.i2pradio.ui.shell.RecoverySheet
import com.opensource.i2pradio.ui.shell.RemoveLockSheet
import com.opensource.i2pradio.ui.theme.Look
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.ui.theme.applyLook
import com.opensource.i2pradio.ui.theme.colorSystemBars
import com.opensource.i2pradio.utils.BiometricAuthManager
import com.opensource.i2pradio.utils.FingerKey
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

    /** What is typed stays there, and what is slow goes on, while this screen is made anew. */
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
        I2PRadioApplication.startUp(this)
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
                    ui, model.password,
                    onPassword = {
                        model.password = it
                        ui = ui.copy(error = null)
                    },
                    onUnlock = { if (ui.asksPassword) unlock() else openAgain() }, onFingerprint = ::askForFinger,
                    onNewLibrary = { model.question = LockQuestion.NEW_LIBRARY }, onRemoveLock = { model.question = LockQuestion.REMOVE_LOCK },
                    onRecovery = { model.question = LockQuestion.RECOVERY }
                )
                Question()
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
            model.question = null
            askAgain()
        }
    }

    /** Whoever comes next must not find a password, neither here nor in a question. */
    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) model.forget()
    }

    private fun showLogin() {
        val isEncrypted = LibraryLock.isEncrypted(this)
        // Without encryption it is only a setting. With it, the finger needs a key of its own, which the user has made with the password.
        val asksFinger = if (isEncrypted) LibraryLock.asksFinger(this) else PreferencesHelper.isBiometricEnabled(this)
        ui = LockUi(
            text = when {
                !isEncrypted -> R.string.auth_enter_password
                LibraryLock.wantsPasswordFirst(this) -> R.string.fin_password_first
                else -> R.string.lock_encrypted
            },
            fingerprint = asksFinger && BiometricAuthManager.isBiometricAvailable(this),
            busy = model.busy.value == true, offersRecovery = LibraryLock.offersRecovery(this)
        )
        // The question would cover the button that stops the alarm. The finger can still be asked for by hand.
        if (AlarmStore.get(this).state.value.ringingAt(System.currentTimeMillis()) != null) return
        // Also without a finger on the phone any more: then it says why there is no question
        if (isEncrypted && asksFinger) askForKey() else if (ui.fingerprint) askForFinger()
    }

    private fun showTrouble(trouble: LibraryTrouble) {
        ui = LockUi(
            title = R.string.library_trouble_title, text = trouble.text, asksPassword = false, action = R.string.sheet_try_again,
            busy = model.busy.value == true, checking = R.string.auth_please_wait,
            // The other reasons can go away by themselves
            offersNewLibrary = trouble != LibraryTrouble.OTHER, offersNoLock = LibraryLock.canRemoveLock(this),
            offersRecovery = LibraryLock.offersRecovery(this)
        )
    }

    /** The app was left during the login. */
    private fun askAgain() {
        model.password = ""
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
        if (model.password.isEmpty()) return refuse(R.string.lock_wrong)
        ui = ui.copy(error = null)
        // The model wipes it.
        model.unlock(model.password.toCharArray())
    }

    private fun refuse(@StringRes why: Int) {
        ui = ui.copy(error = getString(why), asksFinger = false)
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
            is LoginModel.Answer.NotEncrypted -> if (LibraryLock.isWaiting(answer.unlocked)) model.question = LockQuestion.ENCRYPT_AGAIN else {
                model.taken()
                askAgain()
            }
            is LoginModel.Answer.Refused -> {
                model.taken()
                if (model.question == LockQuestion.RECOVERY) {
                    if (answer.why == Refusal.WRONG_CODE) model.code.refuse(answer.why.text) else model.failure = answer.why.text
                    return
                }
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
                if (model.question == LockQuestion.RECOVERY) model.closeQuestion()
                showTrouble(answer.trouble)
            }
        }
    }

    /** The finger for an encrypted library. The phone lets its key be used once then. */
    private fun askForKey() {
        if (ui.asksFinger || model.busy.value == true) return
        ui = ui.copy(asksFinger = true, error = null)
        lifecycleScope.launch {
            val key = withContext(Dispatchers.Default) { LibraryLock.fingerKey(applicationContext) }
            // Nothing can be asked over another app
            withResumed {
                val since = LibraryLock.moment
                when {
                    key is FingerKey.Gone -> ui = ui.copy(text = R.string.fin_changed, asksFinger = false, fingerprint = false)
                    // Without the bar there was no sensor from the start. If it can't be used only now, the question says why.
                    !ui.fingerprint -> ui = ui.copy(asksFinger = false)
                    key is FingerKey.Ready -> BiometricAuthManager.askForKey(
                        this@AuthenticationActivity, R.string.auth_biometric_title, R.string.prv_finger, R.string.auth_biometric_negative, key.cipher,
                        // The question stays "up" for this screen, so that no keyboard comes before the library is open
                        onSuccess = { model.unlock(it, since) },
                        onRefused = { tooMany -> refuse(if (tooMany) R.string.fin_locked_out else R.string.fin_failed) },
                        onClosed = { ui = ui.copy(asksFinger = false) }
                    )
                    else -> refuse(R.string.fin_failed)
                }
            }
        }
    }

    private fun askForFinger() {
        if (LibraryLock.isEncrypted(this)) return askForKey()
        ui = ui.copy(asksFinger = true, error = null)
        val since = LibraryLock.moment
        BiometricAuthManager.showBiometricPrompt(
            activity = this,
            title = getString(R.string.auth_biometric_title),
            subtitle = getString(R.string.auth_biometric_subtitle),
            negativeButtonText = getString(R.string.auth_biometric_negative),
            // An answer to a question of before the app was left counts for nothing
            onSuccess = { if (since == LibraryLock.moment) unlocked() else showLogin() },
            onError = { ui = ui.copy(asksFinger = false, error = it) },
            onClosed = { ui = ui.copy(asksFinger = false) },
            // The question itself says that the finger was not recognized.
            onFailed = {}
        )
    }

    private fun unlocked() {
        model.password = ""
        setResult(RESULT_OK)
        finish()
    }

    // ===== Questions =====

    @Composable
    private fun Question() = when (model.question) {
        null -> Unit
        LockQuestion.ENCRYPT_AGAIN -> EncryptAgainSheet({ decide(model::keepPlain) }, { decide(model::encryptAgain) })
        LockQuestion.REMOVE_LOCK -> RemoveLockSheet(::closeQuestion) {
            closeQuestion()
            confirmWithPhone(R.string.lock_remove_title, phoneUnlocked, ::removeLock)
        }
        LockQuestion.RECOVERY -> RecoverySheet(model.code, model.chosen, ui.busy, model.failure, ::closeQuestion, model::recover)
        LockQuestion.NEW_LIBRARY -> {
            val needsPassword = LibraryLock.needsPasswordForNew(this)
            val hasLock = !needsPassword && PreferencesHelper.isAppLockEnabled(this) && LibraryLock.hasPassword(this)
            NewLibrarySheet(model.chosen.takeIf { needsPassword }, hasLock && !LibraryLock.keepsPassword(this), ::closeQuestion) {
                val password = if (needsPassword) model.chosen.take() else null
                closeQuestion()
                if (hasLock) confirmWithPhone(R.string.library_new_title, phoneUnlockedForNew) { model.startNew(null) } else model.startNew(password)
            }
        }
    }

    private fun closeQuestion() = model.closeQuestion()

    /** The answer is only taken now, so that the question comes again on a screen that is made anew. */
    private fun decide(what: (LibraryLock.Unlocked) -> Unit) {
        model.question = null
        val asked = (model.answer.value as? LoginModel.Answer.NotEncrypted)?.unlocked ?: return
        model.taken()
        what(asked)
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
