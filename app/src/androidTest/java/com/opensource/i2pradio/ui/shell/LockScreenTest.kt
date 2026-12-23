package com.opensource.i2pradio.ui.shell

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.Locales
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.then
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.test.platform.app.InstrumentationRegistry
import com.opensource.i2pradio.R
import com.opensource.i2pradio.ui.theme.Look
import com.opensource.i2pradio.ui.theme.RadioTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class LockScreenTest {
    @get:Rule
    val rule = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private fun text(id: Int) = context.getString(id)
    private var ui by mutableStateOf(LockUi(text = R.string.lock_encrypted))
    private var password by mutableStateOf("")
    private var unlocked = 0
    private var fingers = 0

    private fun show(size: DpSize = DpSize(360.dp, 800.dp), scale: Float = 1f) = rule.setContent {
        DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(size) then DeviceConfigurationOverride.FontScale(scale)) {
            RadioTheme(Look()) { LockScreen(ui, password, { password = it }, { unlocked++ }, { fingers++ }) }
        }
    }

    @Test
    fun theBarTheDialAndTheKeyboardUnlock() {
        show()
        rule.onNodeWithTag("password").performTextInput("invented")
        assertEquals("invented", password)
        rule.onNodeWithTag("unlock").performClick()
        rule.onNode(hasContentDescription(text(R.string.auth_unlock_button))).performClick()
        rule.onNodeWithTag("password").performImeAction()
        rule.runOnIdle { assertEquals(3, unlocked) }
    }

    @Test
    fun aWrongPasswordStaysAndTheFieldSaysSo() {
        password = "invented"
        ui = ui.copy(error = text(R.string.lock_wrong))
        show()
        rule.onNodeWithText(text(R.string.lock_wrong)).assertIsDisplayed()
        // TalkBack reads this line of its own accord, wherever the user is.
        rule.onNode(hasContentDescription(text(R.string.lock_wrong), substring = true))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion))
        rule.onNodeWithTag("password").assert(SemanticsMatcher.expectValue(SemanticsProperties.Error, text(R.string.lock_wrong)))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
        rule.onNodeWithText(text(R.string.lock_show)).performClick()
        rule.onNodeWithText(text(R.string.lock_hide)).assertIsDisplayed()
        assertEquals("invented", password)
    }

    @Test
    fun theFingerIsOnlyOfferedWhereItWorks() {
        show()
        rule.onNodeWithText(text(R.string.lock_fingerprint)).assertDoesNotExist()
        ui = ui.copy(fingerprint = true)
        rule.onNodeWithText(text(R.string.lock_fingerprint)).performClick()
        rule.runOnIdle { assertEquals(1, fingers) }
    }

    @Test
    fun theFieldHasTheFocusOnceTheQuestionForTheFingerIsClosed() {
        ui = ui.copy(fingerprint = true, asksFinger = true)
        show()
        rule.onNodeWithTag("password").assertIsNotFocused()
        ui = ui.copy(asksFinger = false)
        rule.onNodeWithTag("password").assertIsFocused()
    }

    /** With every bar and an error, on a phone of a common size. */
    @Test
    fun theWholeRadioIsOnTheScreenInEveryLanguage() {
        var language by mutableStateOf("en")
        ui = ui.copy(fingerprint = true, error = text(R.string.lock_wrong))
        rule.setContent {
            DeviceConfigurationOverride(
                DeviceConfigurationOverride.ForcedSize(DpSize(360.dp, 728.dp)) then DeviceConfigurationOverride.Locales(LocaleList(language))
            ) { RadioTheme(Look()) { LockScreen(ui, "invented", {}, {}, {}) } }
        }
        val dial = SemanticsMatcher("the dial") { it.config.getOrNull(SemanticsProperties.ContentDescription) != null && it.config.getOrNull(SemanticsProperties.Role) == Role.Button }
        for (next in "en ar de es fa fr hi it ja ko my pt ru tr uk vi zh".split(' ')) {
            language = next
            val bounds = rule.onNode(dial).getUnclippedBoundsInRoot()
            assertTrue("$next: $bounds", bounds.bottom <= 728.dp && bounds.height >= 140.dp)
        }
    }

    @Test
    fun whileItChecksItSaysSoAndNothingCanBeAskedTwice() {
        ui = ui.copy(busy = true)
        show()
        rule.onNodeWithText(text(R.string.lock_checking)).assertIsDisplayed()
        rule.onNodeWithTag("unlock").assertIsNotEnabled()
        rule.onNode(hasContentDescription(text(R.string.auth_unlock_button))).assertIsNotEnabled()
    }

    /** With 200% text, and on what a keyboard leaves of a small phone. */
    @Test
    fun everythingCanBeReached() {
        ui = ui.copy(fingerprint = true, error = text(R.string.lock_wrong))
        show(DpSize(320.dp, 300.dp), scale = 2f)
        for (word in listOf(R.string.lock_title, R.string.lock_show, R.string.lock_fingerprint)) {
            rule.onNodeWithText(text(word)).performScrollTo().assertIsDisplayed()
        }
        rule.onNodeWithTag("unlock").performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick()
        rule.onNode(hasContentDescription(text(R.string.auth_unlock_button))).performScrollTo().performClick()
        rule.runOnIdle { assertEquals(2, unlocked) }
    }
}
