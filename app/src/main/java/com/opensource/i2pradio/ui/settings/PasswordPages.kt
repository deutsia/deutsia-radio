package com.opensource.i2pradio.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.opensource.i2pradio.R
import com.opensource.i2pradio.recording.SealedRecordings
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.library.RedButton
import com.opensource.i2pradio.ui.library.counted
import com.opensource.i2pradio.ui.parts.Note
import com.opensource.i2pradio.ui.parts.PasswordInput
import com.opensource.i2pradio.ui.parts.PrimaryButton
import com.opensource.i2pradio.ui.parts.RadioSheet
import com.opensource.i2pradio.ui.parts.SecondaryButton
import com.opensource.i2pradio.ui.parts.ShowPasswords
import com.opensource.i2pradio.ui.theme.RadioText
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.ui.theme.RadioType
import com.opensource.i2pradio.ui.theme.radioString
import com.opensource.i2pradio.utils.LibraryLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The first password of the app. */
@Composable
internal fun SetPasswordPage(model: SettingsModel, privacy: PrivacyModel) {
    val set = { privacy.setPassword(onDone = model.leaves(SettingsPage.SET_PASSWORD)) }
    Page(R.string.auth_dialog_title, model, SettingsPage.SET_PASSWORD) {
        RadioText(radioString(R.string.pwd_set_text), Modifier.padding(horizontal = 6.dp))
        Fields(privacy, NEW_ONE, set)
        Note(radioString(R.string.pwd_set_warning), lead = radioString(R.string.prv_no_reset), warning = true)
        Answer(privacy, R.string.pwd_set_button, set)
    }
    if (privacy.asksToForget) RadioSheet(radioString(R.string.lock_forget_old_title), privacy::keepOld) {
        RadioText(radioString(R.string.lock_forget_old_message), Modifier.padding(bottom = 18.dp))
        PrimaryButton(radioString(R.string.auth_dialog_set), {
            privacy.setPassword(forgetsOld = true, model.leaves(SettingsPage.SET_PASSWORD))
        }, Modifier.fillMaxWidth().padding(bottom = 10.dp))
        SecondaryButton(radioString(R.string.button_cancel), privacy::keepOld, Modifier.fillMaxWidth())
    }
}

/** The app has a password from before, and asks for it from now on. */
@Composable
internal fun TurnOnLockPage(model: SettingsModel, privacy: PrivacyModel) {
    val turnOn = { privacy.lockAgain(model.leaves(SettingsPage.TURN_ON_LOCK)) }
    Page(R.string.settings_app_lock, model, SettingsPage.TURN_ON_LOCK) {
        RadioText(radioString(R.string.enc_same), Modifier.padding(horizontal = 6.dp))
        Fields(privacy, mapOf(PasswordField.CURRENT to R.string.auth_password_hint), turnOn)
        Answer(privacy, R.string.pwd_set_button, turnOn)
    }
}

@Composable
internal fun ChangePasswordPage(model: SettingsModel, privacy: PrivacyModel) {
    val encrypted = stored(LibraryLock::isEncrypted)
    val hasCode = stored(LibraryLock::recoveryMade) != null
    val hasFinger by LibraryLock.hasFinger.collectAsStateWithLifecycle()
    val change = { privacy.changePassword(model.leaves(SettingsPage.CHANGE_PASSWORD)) }
    if (privacy.code != null) return CodePage(model, privacy, SettingsPage.CHANGE_PASSWORD)
    Page(R.string.settings_change_password, model, SettingsPage.CHANGE_PASSWORD) {
        LostCode(privacy)
        if (encrypted) RadioText(radioString(R.string.chg_text), Modifier.padding(horizontal = 6.dp))
        if (hasCode) RadioText(radioString(R.string.rcv_change_ends), Modifier.padding(horizontal = 6.dp))
        if (hasFinger) RadioText(radioString(R.string.fin_change_ends), Modifier.padding(horizontal = 6.dp))
        Fields(privacy, mapOf(PasswordField.CURRENT to R.string.auth_dialog_current_password) + NEW_ONE, change)
        if (encrypted) CodeSwitch(privacy, hasCode)
        if (hasCode && !privacy.makesCode) Note(
            radioString(R.string.rcv_change_none), Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }, warning = true
        )
        Answer(privacy, if (encrypted) R.string.chg_button else R.string.settings_change_password, change)
    }
}

@Composable
internal fun EncryptPage(model: SettingsModel, privacy: PrivacyModel) {
    // The first password can be stored while this page is still open. Its fields stay until everything is done.
    val hasPassword = stored(LibraryLock::hasPassword) && !privacy.isFirst
    val encrypt = { privacy.encrypt(model.leaves(SettingsPage.ENCRYPT)) }
    if (privacy.code != null) return CodePage(model, privacy, SettingsPage.ENCRYPT)
    Page(R.string.prv_encrypt, model, SettingsPage.ENCRYPT) {
        LostCode(privacy)
        val copies = privacy.copies ?: return@Page
        // What the encryption will not cover is decided first.
        if (copies.isNotEmpty()) {
            Note(radioString(R.string.library_open_copy_message), lead = radioString(R.string.library_open_copy_title) + ".", warning = true)
            if (privacy.losesRecordings) Note(radioString(R.string.library_open_copy_recordings), warning = true)
            RedButton(radioString(R.string.library_open_copy_delete), null, privacy::deleteCopies)
            SecondaryButton(radioString(R.string.library_open_copy_keep), privacy::keepCopies, Modifier.fillMaxWidth())
            return@Page
        }
        RadioText(radioString(if (privacy.makesCode) R.string.enc_text_code else R.string.enc_text), Modifier.padding(horizontal = 6.dp))
        if (privacy.makesCode) RadioText(radioString(R.string.rcv_logins), Modifier.padding(horizontal = 6.dp))
        if (hasPassword) {
            RadioText(radioString(R.string.enc_same), Modifier.padding(horizontal = 6.dp))
            Fields(privacy, mapOf(PasswordField.CURRENT to R.string.auth_password_hint), encrypt.takeIf { !privacy.isTooShort })
            if (privacy.isTooShort) RadioText(
                radioString(R.string.encrypt_new_password), Modifier.padding(horizontal = 6.dp).semantics { liveRegion = LiveRegionMode.Polite }
            )
        }
        if (!hasPassword || privacy.isTooShort) Fields(privacy, NEW_ONE, encrypt)
        CodeSwitch(privacy, false)
        if (privacy.makesCode) Note(radioString(R.string.enc_warning_code), lead = radioString(R.string.rcv_only_way), warning = true)
        else Note(radioString(R.string.enc_warning), lead = radioString(R.string.prv_no_reset), warning = true)
        Answer(privacy, R.string.enc_button, encrypt)
        SecondaryButton(
            radioString(R.string.enc_export), { model.open(SettingsPage.EXPORT, from = SettingsPage.ENCRYPT) }, Modifier.fillMaxWidth(), enabled = privacy.work == null
        )
        Outside()
    }
}

@Composable
internal fun DecryptPage(model: SettingsModel, privacy: PrivacyModel) {
    val decrypt = { privacy.decrypt(model.leaves(SettingsPage.DECRYPT)) }
    // What the switch of the app lock will say again
    val asks = stored { PreferencesHelper.isAppLockEnabled(it) && PreferencesHelper.isRequireAuthOnLaunch(it) }
    Page(R.string.dec_title, model, SettingsPage.DECRYPT) {
        RadioText(radioString(R.string.dec_text), Modifier.padding(horizontal = 6.dp))
        val context = LocalContext.current
        val recordings by produceState(0) { value = withContext(Dispatchers.IO) { SealedRecordings.list(context).recordings.size } }
        if (recordings > 0) RadioText(counted(R.plurals.dec_recordings, recordings), Modifier.padding(horizontal = 6.dp))
        RadioText(radioString(if (asks) R.string.dec_asks else R.string.dec_opens), Modifier.padding(horizontal = 6.dp))
        Fields(privacy, mapOf(PasswordField.CURRENT to R.string.auth_password_hint), decrypt)
        Answer(privacy, R.string.dec_button, decrypt)
    }
}

private val NEW_ONE = mapOf(PasswordField.NEW to R.string.auth_dialog_new_password, PasswordField.AGAIN to R.string.auth_dialog_confirm_password)

/** Back to the page about privacy, if [page] was not left meanwhile. */
internal fun SettingsModel.leaves(page: SettingsPage): () -> Unit = { if (this.page == page) open(SettingsPage.PRIVACY) }

@Composable
internal fun Page(
    title: Int, model: SettingsModel, page: SettingsPage, onBack: () -> Unit = { model.goBack() }, content: @Composable ColumnScope.() -> Unit
) = SettingsFrame(title, model, page, onBack) {
    val context = LocalContext.current
    // It can have happened in the background.
    LaunchedEffect(Unit) { if (!page.isOf(context)) model.open(page.above) }
    Column(Modifier.fillMaxWidth().padding(top = 6.dp), Arrangement.spacedBy(12.dp), content = content)
}

/** For a hint. It is allowed all the same. */
internal fun isEasyToGuess(password: CharSequence) = password.isNotEmpty() && (password.length < 12 || password.all(Char::isDigit))

/** @param onDone null if other fields follow */
@Composable
internal fun Fields(privacy: PrivacyModel, labels: Map<PasswordField, Int>, onDone: (() -> Unit)?) = Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
    val focus = remember { labels.keys.associateWith { FocusRequester() } }
    LaunchedEffect(privacy.tries) {
        if (privacy.tries == 0) return@LaunchedEffect
        val next = privacy.errors.keys.minOrNull() ?: PasswordField.NEW.takeIf { privacy.isTooShort }
        focus[next]?.let { runCatching { it.requestFocus() } }
    }
    // Not kept when the screen is turned: somebody else may look at it then.
    var seen by remember { mutableStateOf(false) }
    labels.forEach { (field, label) ->
        PasswordInput(
            radioString(label), privacy.text(field), { privacy.type(field, it) }, seen, Modifier, privacy.errors[field]?.let { radioString(it) },
            Modifier.focusRequester(focus.getValue(field)).testTag(field.name), onDone.takeIf { field == labels.keys.last() }
        )
        if (field == PasswordField.NEW && isEasyToGuess(privacy.text(field))) RadioText(
            radioString(R.string.password_short_hint), Modifier.padding(horizontal = 16.dp), RadioType.meta, RadioTheme.colors.ink2
        )
    }
    if (labels.keys.any { privacy.text(it).isNotEmpty() }) ShowPasswords(seen) { seen = it }
}

/** What has no field stands above the button that did it. */
@Composable
internal fun Answer(privacy: PrivacyModel, button: Int, onClick: () -> Unit) {
    val focus = LocalFocusManager.current
    privacy.failure?.let { Note(radioString(it), Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Assertive }, warning = true) }
    PrimaryButton(radioString(if (privacy.work == null) button else R.string.auth_please_wait), {
        focus.clearFocus()
        onClick()
    }, Modifier.fillMaxWidth().testTag("answer"), enabled = privacy.work == null)
}
