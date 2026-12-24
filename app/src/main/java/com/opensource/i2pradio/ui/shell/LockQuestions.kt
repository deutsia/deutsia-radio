package com.opensource.i2pradio.ui.shell

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.opensource.i2pradio.R
import com.opensource.i2pradio.ui.parts.CodeInput
import com.opensource.i2pradio.ui.parts.Note
import com.opensource.i2pradio.ui.parts.PasswordInput
import com.opensource.i2pradio.ui.parts.PrimaryButton
import com.opensource.i2pradio.ui.parts.RadioSheet
import com.opensource.i2pradio.ui.parts.SecondaryButton
import com.opensource.i2pradio.ui.parts.ShowPasswords
import com.opensource.i2pradio.ui.theme.RadioText
import com.opensource.i2pradio.ui.theme.foreign
import com.opensource.i2pradio.ui.theme.radioString
import com.opensource.i2pradio.utils.LibraryLock
import com.opensource.i2pradio.utils.Recovery

/** What the lock can ask. */
enum class LockQuestion { ENCRYPT_AGAIN, NEW_LIBRARY, REMOVE_LOCK, RECOVERY }

/** A password for a new encrypted library, typed twice. */
internal class NewPassword {
    var text by mutableStateOf("")
    var again by mutableStateOf("")
    var isShort by mutableStateOf(false)
        private set
    var differs by mutableStateOf(false)
        private set

    fun isGood(): Boolean {
        isShort = text.length < LibraryLock.MIN_LENGTH_ENCRYPTED
        differs = !isShort && text != again
        return !isShort && !differs
    }

    /** Whoever takes it wipes it. */
    fun take() = text.toCharArray()

    fun typing() {
        isShort = false
        differs = false
    }

    fun clear() {
        text = ""
        again = ""
        typing()
    }
}

/** The recovery code as it is typed at the login. */
internal class TypedCode {
    var text by mutableStateOf("")
        private set

    /** What is wrong with it. The second one stands in the text. */
    var error by mutableStateOf<Pair<Int, String>?>(null)
        private set

    fun type(text: String) {
        this.text = text
        error = null
    }

    fun isGood(): Boolean {
        val stranger = Recovery.strangerIn(text)
        error = when {
            stranger != null -> R.string.rcv_stranger to stranger
            text.length != Recovery.LENGTH -> R.string.rcv_length to text.length.toString()
            else -> null
        }
        return error == null
    }

    fun refuse(why: Int) {
        error = why to ""
    }

    fun clear() = type("")
}

@Composable
private fun Buttons(yes: Int, no: Int, onYes: () -> Unit, onNo: () -> Unit, enabled: Boolean = true) = Column(Modifier.padding(top = 18.dp), Arrangement.spacedBy(10.dp)) {
    PrimaryButton(radioString(yes), onYes, Modifier.fillMaxWidth().testTag("yes"), enabled = enabled)
    SecondaryButton(radioString(no), onNo, Modifier.fillMaxWidth().testTag("no"), enabled = enabled)
}

/** The library should be encrypted and is not. There is no third way, so it can't be closed. */
@Composable
internal fun EncryptAgainSheet(onKeep: () -> Unit, onEncrypt: () -> Unit) = RadioSheet(radioString(R.string.library_plain_title), {}, canDismiss = false) {
    RadioText(radioString(R.string.library_plain_message))
    Buttons(R.string.library_plain_encrypt, R.string.library_plain_keep, onEncrypt, onKeep)
}

/**
 * The code instead of the password, and a new password. Both on one sheet, so that nothing is open in between.
 * @param failure what went wrong and has no field
 */
@Composable
internal fun RecoverySheet(code: TypedCode, password: NewPassword, busy: Boolean, failure: Int?, onDismiss: () -> Unit, onYes: () -> Unit) =
    RadioSheet(radioString(R.string.rcv_use), onDismiss, canDismiss = !busy) {
        val focus = remember { List(3) { FocusRequester() } }
        val go = {
            // Both, so that every mistake is said at once
            val isCode = code.isGood()
            val isPassword = password.isGood()
            if (isCode && isPassword) onYes() else runCatching { focus[if (!isCode) 0 else if (password.isShort) 1 else 2].requestFocus() }
            Unit
        }
        LaunchedEffect(code.error) { if (code.error != null) runCatching { focus[0].requestFocus() } }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            RadioText(radioString(R.string.rcv_use_text))
            CodeInput(
                radioString(R.string.rcv_title), code.text, { if (!busy) code.type(it) }, code.error?.let { (text, what) -> radioString(text, foreign(what)) },
                Modifier.focusRequester(focus[0]).testTag("CODE")
            )
            Twice(password, focus[1], focus[2], go, busy)
            if (failure != null) Note(radioString(failure), Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Assertive }, warning = true)
        }
        Buttons(if (busy) R.string.auth_please_wait else R.string.rcv_open, R.string.button_cancel, go, onDismiss, !busy)
    }

/** The two fields for a new password. */
@Composable
private fun Twice(password: NewPassword, field: FocusRequester, again: FocusRequester, onDone: () -> Unit, busy: Boolean = false) {
    var seen by remember { mutableStateOf(false) }
    PasswordInput(
        radioString(R.string.auth_dialog_new_password), password.text, { if (!busy) { password.text = it; password.typing() } }, seen, Modifier,
        radioString(R.string.auth_error_password_too_short_encrypted).takeIf { password.isShort }, Modifier.focusRequester(field).testTag("NEW")
    )
    PasswordInput(
        radioString(R.string.auth_dialog_confirm_password), password.again, { if (!busy) { password.again = it; password.typing() } }, seen, Modifier,
        radioString(R.string.auth_error_passwords_dont_match).takeIf { password.differs }, Modifier.focusRequester(again).testTag("AGAIN"), onDone
    )
    if (password.text.isNotEmpty() || password.again.isNotEmpty()) ShowPasswords(seen) { seen = it }
}

@Composable
internal fun RemoveLockSheet(onDismiss: () -> Unit, onYes: () -> Unit) = RadioSheet(radioString(R.string.lock_remove_title), onDismiss) {
    RadioText(radioString(R.string.lock_remove_message))
    Buttons(R.string.lock_remove, R.string.button_cancel, onYes, onDismiss)
}

/**
 * @param password null if the new library is not encrypted
 * @param losesLock the lock of the app goes with the old library
 */
@Composable
internal fun NewLibrarySheet(password: NewPassword?, losesLock: Boolean, onDismiss: () -> Unit, onYes: () -> Unit) =
    RadioSheet(radioString(R.string.library_new_title), onDismiss) {
        val field = remember { FocusRequester() }
        val again = remember { FocusRequester() }
        val start = {
            if (password == null || password.isGood()) onYes() else {
                runCatching { (if (password.isShort) field else again).requestFocus() }
                Unit
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            RadioText(radioString(R.string.library_new_message))
            if (losesLock) RadioText(radioString(R.string.library_new_lock_removed))
            if (password != null) {
                RadioText(radioString(R.string.library_new_password))
                Twice(password, field, again, start)
            }
        }
        Buttons(R.string.library_new, R.string.button_cancel, start, onDismiss)
    }
