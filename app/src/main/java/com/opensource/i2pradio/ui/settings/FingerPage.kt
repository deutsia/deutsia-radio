package com.opensource.i2pradio.ui.settings

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.withResumed
import com.opensource.i2pradio.R
import com.opensource.i2pradio.ui.parts.Note
import com.opensource.i2pradio.ui.theme.RadioText
import com.opensource.i2pradio.ui.theme.radioString
import com.opensource.i2pradio.utils.BiometricAuthManager

/** Let a finger or a face open the encrypted library. The password comes first, then the question of the phone. */
@Composable
internal fun FingerPage(model: SettingsModel, privacy: PrivacyModel) {
    Page(R.string.prv_finger, model, SettingsPage.FINGER) {
        RadioText(radioString(R.string.fin_text), Modifier.padding(horizontal = 6.dp))
        RadioText(radioString(R.string.fin_everyone), Modifier.padding(horizontal = 6.dp))
        Note(radioString(R.string.fin_force), lead = radioString(R.string.fin_force_lead), warning = true)
        Fields(privacy, mapOf(PasswordField.CURRENT to R.string.auth_password_hint), privacy::makeFinger)
        Answer(privacy, R.string.fin_button, privacy::makeFinger)
    }
    val new = privacy.newFinger ?: return
    val activity = LocalActivity.current as FragmentActivity
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // If the screen is made anew meanwhile, the question stays, and answers the new one.
    LaunchedEffect(new) {
        lifecycle.withResumed {
            BiometricAuthManager.askForKey(
                activity, R.string.prv_finger, R.string.fin_confirm, R.string.button_cancel, new.cipher,
                onSuccess = { privacy.confirmFinger(it, model.leaves(SettingsPage.FINGER)) },
                onRefused = { tooMany -> privacy.dropFinger(if (tooMany) R.string.fin_too_many else R.string.fin_not_on) },
                onClosed = { privacy.dropFinger() }
            )
        }
    }
}
