package com.opensource.i2pradio.ui.settings

import android.app.Application
import android.content.Context
import android.util.Log
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.opensource.i2pradio.R
import com.opensource.i2pradio.ui.LocaleHelper
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.restartApp
import com.opensource.i2pradio.ui.showToast
import com.opensource.i2pradio.util.appScope
import com.opensource.i2pradio.utils.LibraryLock
import com.opensource.i2pradio.utils.OpenCopies
import com.opensource.i2pradio.utils.Recovery
import com.opensource.i2pradio.utils.Refusal
import com.opensource.i2pradio.utils.RefusedException
import java.io.File
import javax.crypto.Cipher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** From top to bottom. */
internal enum class PasswordField { CURRENT, NEW, AGAIN }

/** What the app is doing with the password. */
internal enum class Work { CHECKING, ENCRYPTING, DECRYPTING, CHANGING }

/** The app has no password yet, and one that lets nobody else in can be this short. */
internal const val MIN_LENGTH = 4

/**
 * The pages that ask for a password. What was typed stays when it was refused and when the screen is turned, and is gone when the
 * page or the app is left. It is never saved. What has begun is completed, whether anybody waits for it or not.
 */
internal class PrivacyModel(private val app: Application) : AndroidViewModel(app) {
    private val typed = mutableStateMapOf<PasswordField, String>()
    val errors = mutableStateMapOf<PasswordField, Int>()

    /** What went wrong and has no field. A text of the app. */
    var failure by mutableStateOf<Int?>(null)
        private set

    /** Counts up with every mistake, so that its field gets the focus. */
    var tries by mutableIntStateOf(0)
        private set
    var work by mutableStateOf<Work?>(null)
        private set

    /** The first password is being set and used at once. Until that is done, the page still shows the fields for it. */
    var isFirst by mutableStateOf(false)
        private set

    /** The password of the app is right for a lock, but too short for an encrypted library. */
    var isTooShort by mutableStateOf(false)
        private set

    /** The settings of an old lock can't be read. The user decides whether they still count. */
    var asksToForget by mutableStateOf(false)
        private set

    /** Copies of the library that encryption does not cover. Null until they were looked for. */
    var copies by mutableStateOf<List<File>?>(null)
        private set

    /** There are recordings that nothing opens. A copy may have their key. */
    var losesRecordings by mutableStateOf(false)
        private set

    /** A recovery code to be written down. It works only after [confirmCode], and is not shown a second time. */
    var code by mutableStateOf<String?>(null)
        private set

    /** What is done with [code] once it is confirmed. */
    private var useCode: (() -> Unit)? = null

    /** The user saw a code that never counted, and may have written it down. */
    var isCodeLost by mutableStateOf(false)
        private set

    /** Whether a new password comes with a recovery code. Null until the user says so: then there is one if there was one. */
    private var wantsCode by mutableStateOf<Boolean?>(null)
    val makesCode get() = wantsCode ?: (LibraryLock.recoveryMade(app) != null)

    /** Counts up whenever what was typed or shown goes away. A code that is made only after that is not shown. */
    private var left = 0

    /** The password was right, and the page asks for the finger. Nothing has changed yet. */
    var newFinger by mutableStateOf<LibraryLock.NewFinger?>(null)
        private set

    private var page: SettingsPage? = null
    private var isGone = false

    /** Begins the app anew. Another one for the tests, which would end with it. */
    var restart: (Context) -> Unit = ::restartApp

    fun text(field: PasswordField) = typed[field].orEmpty()

    fun type(field: PasswordField, text: String) {
        if (work != null) return
        typed[field] = text
        isCodeLost = false
        errors -= field
        failure = null
    }

    /** The settings show [page] now. */
    fun shows(page: SettingsPage?) {
        if (page == this.page) return
        this.page = page
        copies = null
        wantsCode = null
        isCodeLost = false
        forget()
        if (page == SettingsPage.ENCRYPT) lookForCopies()
    }

    /** Whoever comes next must not find a password. What went wrong is still said, if it comes later. */
    fun forget() {
        hideCode()
        typed.clear()
        errors.clear()
        failure = null
        isTooShort = false
        asksToForget = false
    }

    override fun onCleared() {
        isGone = true
        forget()
    }

    // ===== Copies without encryption =====

    private fun lookForCopies() {
        if (!OpenCopies.mayExist(app)) {
            copies = emptyList()
            return
        }
        viewModelScope.launch {
            val found = withContext(Dispatchers.IO) { OpenCopies.find(app) }
            losesRecordings = found.isNotEmpty() && withContext(Dispatchers.IO) { OpenCopies.takeKeys(app, found) } > 0
            copies = found
        }
    }

    fun keepCopies() {
        copies?.let { OpenCopies.keep(app, it) }
        copies = emptyList()
    }

    /** Asks again if one is still there. */
    fun deleteCopies() {
        val found = copies.orEmpty()
        copies = null
        viewModelScope.launch {
            withContext(Dispatchers.IO) { OpenCopies.delete(app, found) }
            lookForCopies()
        }
    }

    // ===== The recovery code =====

    fun wantCode(wants: Boolean) {
        if (work == null) wantsCode = wants
    }

    /** The app is not in front any more, or the user has thought better of it. */
    fun hideCode() {
        left++
        dropFinger()
        if (code == null) return
        code = null
        useCode = null
        isCodeLost = true
    }

    private fun showCode(code: String, use: () -> Unit) {
        isCodeLost = false
        this.code = code
        useCode = use
    }

    fun confirmCode() {
        val use = useCode ?: return
        code = null
        useCode = null
        use()
    }

    /** A code for a password that is right, or new. The user sees it before anything is changed, because the app begins anew afterwards. */
    private fun withCode(current: PasswordField?, use: (String?) -> Unit) {
        if (!makesCode) return use(null)
        val new = Recovery.newCode()
        if (current == null) return showCode(new) { use(new) }
        val began = left
        run(Work.CHECKING, listOf(current), Refusal.FAILED.text, { if (began == left) showCode(new) { use(new) } }) { (password) -> LibraryLock.verify(app, password) }
    }

    /** A code for the library as it is. One that is there works until the new one is confirmed. */
    fun makeCode(onDone: () -> Unit) {
        if (work != null || !hasCurrent()) return
        val began = left
        lateinit var made: LibraryLock.NewCode
        run(Work.CHECKING, listOf(PasswordField.CURRENT), Refusal.FAILED.text, {
            if (began == left) showCode(made.text) {
                run(Work.CHECKING, emptyList(), Refusal.FAILED.text, {
                    showToast(app, texts().getString(R.string.rcv_saved))
                    onDone()
                }, true) { LibraryLock.confirmCode(app, made) }
            }
        }) { (password) -> made = LibraryLock.newCode(app, password) }
    }

    fun removeCode(onDone: () -> Unit) {
        if (work != null || !hasCurrent()) return
        run(Work.CHECKING, listOf(PasswordField.CURRENT), Refusal.FAILED.text, {
            showToast(app, texts().getString(R.string.rcv_removed))
            onDone()
        }) { (password) -> LibraryLock.removeCode(app, password) }
    }

    // ===== A finger =====

    /** The password first, then the finger. It can only be turned on by somebody who knows the one and has the other. */
    fun makeFinger() {
        if (work != null || newFinger != null || !hasCurrent()) return
        val began = left
        lateinit var made: LibraryLock.NewFinger
        run(Work.CHECKING, listOf(PasswordField.CURRENT), R.string.fin_not_on, {
            newFinger = made
            if (began != left) dropFinger()
        }) { (password) -> made = LibraryLock.newFinger(app, password) }
    }

    /** @param cipher as the question gives it back */
    fun confirmFinger(cipher: Cipher, onDone: () -> Unit) {
        val new = newFinger ?: return
        newFinger = null
        run(Work.CHECKING, emptyList(), R.string.fin_not_on, {
            showToast(app, texts().getString(R.string.fin_on))
            onDone()
        }) { LibraryLock.confirmFinger(app, new, cipher) }
    }

    /** @param why what to say, or null if the user has closed the question */
    fun dropFinger(@StringRes why: Int? = null) {
        val new = newFinger ?: return
        newFinger = null
        appScope.launch(Dispatchers.IO) { LibraryLock.discardFinger(new) }
        if (why != null) fail(why)
    }

    /** Needs no password: afterwards only that opens the library. */
    fun removeFinger() {
        // Whoever turns it off here does not expect it back when the encryption ends
        PreferencesHelper.setBiometricEnabled(app, false)
        run(Work.CHECKING, emptyList(), R.string.fin_not_off, {}) { LibraryLock.removeFinger(app) }
    }

    // ===== Passwords =====

    fun setPassword(forgetsOld: Boolean = false, onDone: () -> Unit) {
        if (work != null) return
        asksToForget = false
        if (!isNewPassword(MIN_LENGTH)) return
        run(Work.CHECKING, listOf(PasswordField.NEW), R.string.auth_error_password_not_saved, {
            showToast(app, texts().getString(R.string.auth_password_set))
            onDone()
        }) { (password) -> lock(password, forgetsOld) }
    }

    fun keepOld() {
        asksToForget = false
        refuse(Refusal.KEY_STORE, 0)
    }

    /** The app asks from now on. Only then: nobody could open a lock without a password. */
    private fun lock(password: CharArray, forgetsOld: Boolean = false) {
        LibraryLock.setPassword(app, password, forgetsOld)
        turnOnLock(app)
    }

    /** With the password that is there already. Whoever has forgotten it would be locked out. */
    fun lockAgain(onDone: () -> Unit) {
        if (work == null && hasCurrent()) run(Work.CHECKING, listOf(PasswordField.CURRENT), Refusal.FAILED.text, onDone) { (password) ->
            LibraryLock.verify(app, password)
            turnOnLock(app)
        }
    }

    fun changePassword(onDone: () -> Unit) {
        if (work != null) return
        val isEncrypted = LibraryLock.isEncrypted(app)
        val isNew = isNewPassword(if (isEncrypted) LibraryLock.MIN_LENGTH_ENCRYPTED else MIN_LENGTH)
        if (!hasCurrent() || !isNew) return
        fun change(code: String?) = run(Work.CHECKING, listOf(PasswordField.CURRENT, PasswordField.NEW), R.string.auth_error_password_not_saved, {
            showToast(app, texts().getString(R.string.auth_password_changed))
            onDone()
        }, code != null) { (current, new) -> LibraryLock.changePassword(app, current, new, code, { converts(Work.CHANGING) }) { restart(app) } }
        if (isEncrypted) withCode(PasswordField.CURRENT, ::change) else change(null)
    }

    /** With the password of the app, and a longer one if that is too short, or with the first one. */
    fun encrypt(onDone: () -> Unit) {
        if (work != null) return
        val min = LibraryLock.MIN_LENGTH_ENCRYPTED
        if (!LibraryLock.hasPassword(app)) {
            if (!isNewPassword(min)) return
            return withCode(null) { code ->
                isFirst = true
                run(Work.CHECKING, listOf(PasswordField.NEW), Refusal.FAILED.text, onDone, code != null) { (password) ->
                    // Before anything is changed
                    LibraryLock.refuseWhileRecording()
                    asked {
                        lock(password)
                        LibraryLock.afterStep("locked")
                        try {
                            LibraryLock.setEncrypted(app, password, true, code = code, onProven = { converts(Work.ENCRYPTING) }) { restart(app) }
                        } catch (e: Exception) {
                            Log.e("PrivacyModel", "Not encrypted: ${e.javaClass.simpleName}")
                            throw OnlyLocked()
                        }
                    }
                }
            }
        }
        if (!hasCurrent()) return
        val isShort = text(PasswordField.CURRENT).length < min
        val hasNew = text(PasswordField.NEW).isNotEmpty() || text(PasswordField.AGAIN).isNotEmpty()
        if (isShort && !isTooShort) {
            isTooShort = true
            // To the new fields
            tries++
            return
        }
        isTooShort = isShort || hasNew
        if (isTooShort && !isNewPassword(min)) return
        withCode(PasswordField.CURRENT) { code ->
            run(Work.CHECKING, listOfNotNull(PasswordField.CURRENT, PasswordField.NEW.takeIf { isTooShort }), Refusal.FAILED.text, onDone, code != null) { passwords ->
                asked { LibraryLock.setEncrypted(app, passwords[0], true, passwords.getOrNull(1), code, { converts(Work.ENCRYPTING) }) { restart(app) } }
            }
        }
    }

    /** If the app ends in the middle, the next login says that the library is not encrypted. It would look as if it was. */
    private fun asked(encrypt: () -> Unit) {
        isEncrypting = true
        PreferencesHelper.setEncryptionAsked(app, true)
        try {
            encrypt()
        } finally {
            PreferencesHelper.setEncryptionAsked(app, false)
            isEncrypting = false
        }
    }

    fun decrypt(onDone: () -> Unit) {
        if (work == null && hasCurrent()) run(Work.CHECKING, listOf(PasswordField.CURRENT), Refusal.FAILED.text, onDone) { (password) ->
            LibraryLock.setEncrypted(app, password, false, onProven = { converts(Work.DECRYPTING) }) { restart(app) }
        }
    }

    private fun hasCurrent(): Boolean {
        errors -= PasswordField.CURRENT
        if (text(PasswordField.CURRENT).isNotEmpty()) return true
        errors[PasswordField.CURRENT] = R.string.auth_enter_password
        tries++
        return false
    }

    private fun isNewPassword(min: Int): Boolean {
        errors -= PasswordField.NEW
        errors -= PasswordField.AGAIN
        when {
            text(PasswordField.NEW).length < min -> errors[PasswordField.NEW] =
                if (min == MIN_LENGTH) R.string.auth_error_password_too_short else R.string.auth_error_password_too_short_encrypted
            text(PasswordField.NEW) != text(PasswordField.AGAIN) -> errors[PasswordField.AGAIN] = R.string.auth_error_passwords_dont_match
            else -> return true
        }
        tries++
        return false
    }

    /** The password was set, but the library is as it was. */
    private class OnlyLocked : Exception()

    private fun converts(what: Work) {
        appScope.launch(Dispatchers.Main) { work = what }
    }

    /**
     * Something slow, in the scope of the app. [what] gets what was typed in [fields], and nothing is left of that afterwards.
     * @param failed what to say if nobody knows why
     * @param hasCode the user has written a code down, which is worth nothing if this fails
     */
    private fun run(
        first: Work, fields: List<PasswordField>, @StringRes failed: Int, onDone: suspend () -> Unit, hasCode: Boolean = false, what: (List<CharArray>) -> Unit
    ) {
        if (work != null) return
        work = first
        failure = null
        val passwords = fields.map { text(it).toCharArray() }
        appScope.launch(Dispatchers.Main) {
            var why: Refusal? = null
            var isDone = false
            withContext(Dispatchers.Default) {
                try {
                    what(passwords)
                    isDone = true
                } catch (e: RefusedException) {
                    why = e.why
                } catch (e: OnlyLocked) {
                    why = null
                } catch (e: Exception) {
                    Log.e("PrivacyModel", "The lock can't be changed: ${e.javaClass.simpleName}")
                    why = Refusal.FAILED
                } finally {
                    passwords.forEach { it.fill('\u0000') }
                }
            }
            work = null
            isFirst = false
            if (!isDone && hasCode) isCodeLost = true
            when {
                isDone -> onDone()
                page == SettingsPage.SET_PASSWORD && why == Refusal.KEY_STORE && !isGone && text(PasswordField.NEW).isNotEmpty() && LibraryLock.canForgetOld(app) ->
                    asksToForget = true
                else -> why?.let { refuse(it, failed) } ?: run {
                    // The page goes on with the password that the app has now.
                    typed[PasswordField.CURRENT] = text(PasswordField.NEW)
                    typed -= PasswordField.NEW
                    typed -= PasswordField.AGAIN
                    fail(R.string.enc_only_locked)
                }
            }
        }
    }

    private fun refuse(why: Refusal, @StringRes failed: Int) = when (why) {
        Refusal.WRONG_PASSWORD -> mistake(PasswordField.CURRENT, R.string.lock_wrong)
        Refusal.EARLIER_PASSWORD -> mistake(PasswordField.CURRENT, why.text)
        Refusal.TOO_SHORT -> mistake(PasswordField.NEW, why.text)
        Refusal.FAILED, Refusal.WRONG_CODE, Refusal.FINGER -> fail(failed)
        Refusal.KEY_STORE, Refusal.NO_MEMORY, Refusal.RECORDING, Refusal.MOVING -> fail(why.text)
    }

    private fun mistake(field: PasswordField, @StringRes text: Int) {
        if (!isSeen()) return tell(text)
        errors[field] = text
        tries++
    }

    private fun fail(@StringRes text: Int) {
        if (isSeen()) failure = text else tell(text)
    }

    private fun isSeen() = !isGone && page?.isSecret == true

    /** The page is gone. The user is told all the same, whatever the setting for short messages is. */
    private fun tell(@StringRes text: Int) {
        appScope.launch { showToast(app, texts().getString(text), Toast.LENGTH_LONG, isFailure = true) }
    }

    /** In the language of the app. */
    private fun texts() = LocaleHelper.applyLanguage(app)

    companion object {
        /** In this process, and the user will hear how it ends. */
        @Volatile
        var isEncrypting = false
            private set
    }
}

/** Both settings of older versions: the second one only said whether the first one had an effect. */
internal fun turnOnLock(context: Context) {
    PreferencesHelper.setRequireAuthOnLaunch(context, true)
    PreferencesHelper.setAppLockEnabled(context, true)
}
