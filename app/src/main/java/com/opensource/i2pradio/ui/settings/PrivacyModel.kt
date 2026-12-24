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
import com.opensource.i2pradio.utils.Refusal
import com.opensource.i2pradio.utils.RefusedException
import java.io.File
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

    private var page: SettingsPage? = null
    private var isGone = false

    /** Begins the app anew. Another one for the tests, which would end with it. */
    var restart: (Context) -> Unit = ::restartApp

    fun text(field: PasswordField) = typed[field].orEmpty()

    fun type(field: PasswordField, text: String) {
        if (work != null) return
        typed[field] = text
        errors -= field
        failure = null
    }

    /** The settings show [page] now. */
    fun shows(page: SettingsPage?) {
        if (page == this.page) return
        this.page = page
        copies = null
        forget()
        if (page == SettingsPage.ENCRYPT) lookForCopies()
    }

    /** Whoever comes next must not find a password. What went wrong is still said, if it comes later. */
    fun forget() {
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
        viewModelScope.launch { copies = withContext(Dispatchers.IO) { OpenCopies.find(app) } }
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

    fun changePassword(onDone: () -> Unit) {
        if (work != null) return
        val isEncrypted = LibraryLock.isEncrypted(app)
        val isNew = isNewPassword(if (isEncrypted) LibraryLock.MIN_LENGTH_ENCRYPTED else MIN_LENGTH)
        if (!hasCurrent() || !isNew) return
        run(Work.CHECKING, listOf(PasswordField.CURRENT, PasswordField.NEW), R.string.auth_error_password_not_saved, {
            showToast(app, texts().getString(R.string.auth_password_changed))
            onDone()
        }) { (current, new) -> LibraryLock.changePassword(app, current, new, { converts(Work.CHANGING) }) { restart(app) } }
    }

    /** With the password of the app, and a longer one if that is too short, or with the first one. */
    fun encrypt(onDone: () -> Unit) {
        if (work != null) return
        val min = LibraryLock.MIN_LENGTH_ENCRYPTED
        if (!LibraryLock.hasPassword(app)) {
            if (!isNewPassword(min)) return
            isFirst = true
            return run(Work.CHECKING, listOf(PasswordField.NEW), Refusal.FAILED.text, onDone) { (password) ->
                lock(password)
                LibraryLock.afterStep("locked")
                try {
                    LibraryLock.setEncrypted(app, password, true, onProven = { converts(Work.ENCRYPTING) }) { restart(app) }
                } catch (e: Exception) {
                    Log.e("PrivacyModel", "Not encrypted", e)
                    throw OnlyLocked()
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
        run(Work.CHECKING, listOfNotNull(PasswordField.CURRENT, PasswordField.NEW.takeIf { isTooShort }), Refusal.FAILED.text, onDone) { passwords ->
            LibraryLock.setEncrypted(app, passwords[0], true, passwords.getOrNull(1), { converts(Work.ENCRYPTING) }) { restart(app) }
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
     */
    private fun run(first: Work, fields: List<PasswordField>, @StringRes failed: Int, onDone: suspend () -> Unit, what: (List<CharArray>) -> Unit) {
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
                    Log.e("PrivacyModel", "The lock can't be changed", e)
                    why = Refusal.FAILED
                } finally {
                    passwords.forEach { it.fill('\u0000') }
                }
            }
            work = null
            isFirst = false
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
        Refusal.FAILED -> fail(failed)
        Refusal.KEY_STORE, Refusal.NO_MEMORY -> fail(why.text)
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
}

/** Both settings of older versions: the second one only said whether the first one had an effect. */
internal fun turnOnLock(context: Context) {
    PreferencesHelper.setRequireAuthOnLaunch(context, true)
    PreferencesHelper.setAppLockEnabled(context, true)
}
