package com.opensource.i2pradio.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.opensource.i2pradio.R
import com.opensource.i2pradio.ui.parts.Note
import com.opensource.i2pradio.ui.parts.PrimaryButton
import com.opensource.i2pradio.ui.parts.SecondaryButton
import com.opensource.i2pradio.ui.parts.SwitchLine
import com.opensource.i2pradio.ui.browse.appLocale
import com.opensource.i2pradio.ui.theme.RadioShapes
import com.opensource.i2pradio.ui.theme.RadioText
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.ui.theme.RadioType
import com.opensource.i2pradio.ui.theme.numbers
import com.opensource.i2pradio.ui.theme.radioString
import com.opensource.i2pradio.utils.LibraryLock
import java.text.DateFormat
import java.util.Date

/** A day in the language of the app. */
@Composable
internal fun dateOf(millis: Long): String {
    val locale = appLocale()
    return remember(millis, locale) { DateFormat.getDateInstance(DateFormat.LONG, locale).format(Date(millis)) }
}

/** The recovery code of the encrypted library: make it, replace it, remove it. */
@Composable
internal fun RecoveryPage(model: SettingsModel, privacy: PrivacyModel) {
    if (privacy.code != null) return CodePage(model, privacy, SettingsPage.RECOVERY)
    val made = stored(LibraryLock::recoveryMade)
    val make = { privacy.makeCode(model.leaves(SettingsPage.RECOVERY)) }
    Page(R.string.rcv_title, model, SettingsPage.RECOVERY) {
        LostCode(privacy)
        RadioText(radioString(R.string.rcv_text), Modifier.padding(horizontal = 6.dp))
        RadioText(radioString(R.string.rcv_logins), Modifier.padding(horizontal = 6.dp))
        Note(radioString(R.string.rcv_danger))
        if (made != null) RadioText(
            radioString(R.string.rcv_made, dateOf(made)) + ". " + radioString(R.string.rcv_replaces), Modifier.padding(horizontal = 6.dp)
        )
        Fields(privacy, mapOf(PasswordField.CURRENT to R.string.auth_password_hint), make)
        Answer(privacy, if (made == null) R.string.rcv_make else R.string.rcv_replace, make)
        if (made != null) {
            SecondaryButton(
                radioString(R.string.rcv_remove), { privacy.removeCode(model.leaves(SettingsPage.RECOVERY)) }, Modifier.fillMaxWidth().testTag("remove"),
                enabled = privacy.work == null
            )
            RadioText(radioString(R.string.rcv_remove_text), Modifier.padding(horizontal = 6.dp), RadioType.meta, RadioTheme.colors.ink2)
        }
    }
}

/** Offered with every new password of an encrypted library. @param replaces there is a code, which goes with the old password: the page says so */
@Composable
internal fun CodeSwitch(privacy: PrivacyModel, replaces: Boolean) = SwitchLine(
    radioString(if (replaces) R.string.rcv_replace else R.string.rcv_make), privacy.makesCode, privacy::wantCode, Modifier.testTag("code"),
    radioString(R.string.rcv_switch_detail), enabled = privacy.work == null
)

@Composable
internal fun LostCode(privacy: PrivacyModel) {
    if (privacy.isCodeLost) Note(radioString(R.string.rcv_lost), Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Assertive }, warning = true)
}

/** The code, this one time. Nothing has happened yet, and nothing will if the user goes back or leaves the app. */
@Composable
internal fun CodePage(model: SettingsModel, privacy: PrivacyModel, page: SettingsPage) {
    BackHandler(onBack = privacy::hideCode)
    // The form before it can be scrolled down.
    LaunchedEffect(Unit) { model.scrollOf(page).scrollTo(0) }
    Page(R.string.rcv_code_title, model, page, privacy::hideCode) {
        Code(privacy.code.orEmpty())
        RadioText(radioString(R.string.rcv_code_text), Modifier.padding(horizontal = 6.dp))
        if (page != SettingsPage.RECOVERY) RadioText(radioString(R.string.rcv_then), Modifier.padding(horizontal = 6.dp))
        Note(radioString(R.string.rcv_code_keep), warning = true)
        PrimaryButton(radioString(R.string.rcv_code_done), privacy::confirmCode, Modifier.fillMaxWidth().testTag("confirm"))
        SecondaryButton(radioString(R.string.button_cancel), privacy::hideCode, Modifier.fillMaxWidth())
    }
}

/** In groups of four, which are never broken. Read aloud one by one, and written from left to right in every language. */
@Composable
private fun Code(code: String) = CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
    FlowRow(
        Modifier.fillMaxWidth().background(RadioTheme.colors.panel, RadioShapes.field).padding(horizontal = 18.dp, vertical = 18.dp).testTag("the code")
            .clearAndSetSemantics { contentDescription = code.toList().joinToString(" ") },
        Arrangement.spacedBy(20.dp), Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically
    ) {
        code.chunked(4).forEach { RadioText(it, style = RadioType.heading.numbers, color = RadioTheme.colors.ink, maxLines = 1) }
    }
}
