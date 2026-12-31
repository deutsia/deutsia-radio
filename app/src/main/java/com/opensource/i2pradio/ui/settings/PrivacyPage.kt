package com.opensource.i2pradio.ui.settings

import android.content.Context
import android.util.Log
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.PlayHistory
import com.opensource.i2pradio.ui.LocaleHelper
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.parts.ListLine
import com.opensource.i2pradio.ui.parts.Note
import com.opensource.i2pradio.ui.parts.SectionTitle
import com.opensource.i2pradio.ui.parts.SwitchLine
import com.opensource.i2pradio.ui.showToast
import com.opensource.i2pradio.ui.theme.radioString
import com.opensource.i2pradio.util.FirstLogos
import com.opensource.i2pradio.util.SecureImageLoader
import com.opensource.i2pradio.util.appScope
import com.opensource.i2pradio.utils.BiometricAuthManager
import com.opensource.i2pradio.utils.LibraryLock
import kotlinx.coroutines.launch

@Composable
internal fun PrivacyPage(model: SettingsModel, privacy: PrivacyModel, shell: SettingsShell) {
    val context = LocalContext.current
    // Where the parts begin
    val parts = remember { mutableStateMapOf<PrivacyPart, Int>() }
    fun part(which: PrivacyPart) = Modifier.onPlaced { parts[which] = it.positionInParent().y.toInt() }.padding(start = 6.dp, top = 18.dp, bottom = 2.dp)
    val wanted = model.wanted
    val to = parts[wanted]
    LaunchedEffect(wanted, to) {
        if (to == null) return@LaunchedEffect
        model.scrollOf(SettingsPage.PRIVACY).scrollTo(to)
        model.wanted = null
    }
    SettingsFrame(R.string.set_privacy, model, SettingsPage.PRIVACY) {
        Lock(model, privacy, context)
        SectionTitle(radioString(R.string.prv_contact), part(PrivacyPart.CONTACTS))
        Contacts(context, shell)
        SectionTitle(radioString(R.string.prv_stays), part(PrivacyPart.HISTORY))
        val encrypted = stored(LibraryLock::isEncrypted)
        SwitchLine(radioString(R.string.prv_history), stored(PreferencesHelper::keepsHistory), { keepHistory(context, it) }, detail = radioString(R.string.prv_history_detail))
        // The names of an encrypted library are always hidden there, see LockScreenNames.
        SwitchLine(
            radioString(R.string.set_hide_names), encrypted || stored(PreferencesHelper::hidesNamesOnLockScreen),
            { PreferencesHelper.setHidesNamesOnLockScreen(context, it) }, detail = radioString(R.string.set_hide_names_detail), enabled = !encrypted
        )
    }
}

@Composable
private fun Lock(model: SettingsModel, privacy: PrivacyModel, context: Context) {
    val lock = stored(::lockOf)
    val hasPassword = stored(LibraryLock::hasPassword)
    SwitchLine(
        radioString(R.string.settings_app_lock), lock.asks, {
            when {
                !it -> PreferencesHelper.setAppLockEnabled(context, false)
                hasPassword -> model.open(SettingsPage.TURN_ON_LOCK)
                else -> model.open(SettingsPage.SET_PASSWORD)
            }
        }, detail = radioString(if (lock.encrypted) R.string.prv_lock_always else R.string.prv_lock_detail), enabled = !lock.encrypted
    )
    // A finger can be added in the settings of the phone meanwhile
    val state by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val hasSensor = remember(state) { BiometricAuthManager.isBiometricAvailable(context) }
    val hasFinger by LibraryLock.hasFinger.collectAsStateWithLifecycle()
    // Without encryption a finger only opens the screen. That setting does not count here: this one needs the password, and can always be turned off.
    if (lock.encrypted) {
        if (hasSensor || hasFinger) SwitchLine(
            radioString(R.string.prv_finger), hasFinger, { if (it) model.open(SettingsPage.FINGER) else privacy.removeFinger() }, Modifier.testTag("finger"),
            radioString(R.string.fin_detail), enabled = privacy.work == null
        )
    } else if (lock.asks && hasSensor) SwitchLine(
        radioString(R.string.prv_finger), stored(PreferencesHelper::isBiometricEnabled), { PreferencesHelper.setBiometricEnabled(context, it) },
        detail = radioString(R.string.prv_finger_detail)
    )
    if (hasPassword) ListLine(radioString(R.string.settings_change_password), onClick = { model.open(SettingsPage.CHANGE_PASSWORD) })
    // Nothing changes before the page behind it was answered.
    SwitchLine(
        radioString(R.string.prv_encrypt), lock.encrypted, { model.open(if (it) SettingsPage.ENCRYPT else SettingsPage.DECRYPT) },
        detail = radioString(R.string.prv_restarts)
    )
    if (lock.encrypted) {
        val made = stored(LibraryLock::recoveryMade)
        ListLine(
            radioString(R.string.rcv_title), detail = if (made == null) radioString(R.string.rcv_none) else radioString(R.string.rcv_made, dateOf(made)),
            onClick = { model.open(SettingsPage.RECOVERY) }
        )
    }
    if (lock.encrypted) Outside(Modifier.padding(vertical = 8.dp))
}

/** What an encrypted library does not cover. */
@Composable
internal fun Outside(modifier: Modifier = Modifier) = Column(modifier, Arrangement.spacedBy(8.dp)) {
    Note(radioString(R.string.prv_outside), lead = radioString(R.string.prv_outside_lead))
    Note(radioString(R.string.encrypt_schedules_note))
    Note(radioString(R.string.alarm_library_note))
    Note(radioString(R.string.enc_limits))
}

@Composable
private fun Contacts(context: Context, shell: SettingsShell) {
    val web = !stored(PreferencesHelper::isRadioBrowserApiDisabled)
    val hidden = !stored(PreferencesHelper::isRadioRegistryApiDisabled)
    val logos = !stored(PreferencesHelper::isCoverArtDisabled)
    SwitchLine(radioString(R.string.prv_directory), web, { PreferencesHelper.setRadioBrowserApiDisabled(context, !it) }, detail = radioString(R.string.prv_directory_detail))
    SwitchLine(
        radioString(R.string.prv_hidden_directory), hidden, { PreferencesHelper.setRadioRegistryApiDisabled(context, !it) },
        detail = radioString(R.string.prv_hidden_directory_detail)
    )
    if (!web && !hidden) Note(radioString(R.string.find_off_detail), Modifier.padding(vertical = 8.dp))
    SwitchLine(radioString(R.string.prv_logos), logos, {
        PreferencesHelper.setCoverArtDisabled(context, !it)
        FirstLogos.chosen(context)
        SecureImageLoader.invalidateCache()
        if (!it) SecureImageLoader.clearRemoteImageCache(context)
        // What is already on the screen
        shell.recreate()
    }, detail = radioString(R.string.prv_logos_detail))
    // It has no effect without logos. The choice is kept.
    SwitchLine(
        radioString(R.string.set_song_pictures), stored(PreferencesHelper::isStreamArtworkEnabled), { PreferencesHelper.setStreamArtworkEnabled(context, it) },
        detail = radioString(if (logos) R.string.set_song_pictures_detail else R.string.prv_pictures_off), enabled = logos
    )
}

/** In the scope of the app: what should be deleted is, also if the page is left at once. */
private fun keepHistory(context: Context, keeps: Boolean) {
    val app = context.applicationContext
    appScope.launch {
        try {
            PlayHistory.setKept(app, keeps)
        } catch (e: Exception) {
            // It stays off, and the next time the library is opened tries again.
            Log.w("PrivacyPage", "The history is still there: ${e.javaClass.simpleName}")
            showToast(app, LocaleHelper.applyLanguage(app).getString(R.string.prv_history_failed), Toast.LENGTH_LONG, isFailure = true)
        }
    }
}
