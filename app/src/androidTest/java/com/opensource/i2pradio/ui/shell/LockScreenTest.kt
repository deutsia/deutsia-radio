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
    private var news = 0
    private var removed = 0
    private var recovered = 0

    private fun show(size: DpSize = DpSize(360.dp, 800.dp), scale: Float = 1f) = rule.setContent {
        DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(size) then DeviceConfigurationOverride.FontScale(scale)) {
            RadioTheme(Look()) { LockScreen(ui, password, { password = it }, { unlocked++ }, { fingers++ }, { news++ }, { removed++ }, { recovered++ }) }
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
        fun fits(what: String) {
            for (next in "en ar de es fa fr hi id it ja ko my pt ru tr uk vi zh".split(' ')) {
                language = next
                val bounds = rule.onNode(dial).getUnclippedBoundsInRoot()
                assertTrue("$what, $next: $bounds", bounds.bottom <= 728.dp && bounds.height >= 140.dp)
            }
        }
        fits("with every bar")
        // Why there is no question for the finger takes more lines, but then there is no bar for it either
        for (why in listOf(R.string.fin_changed, R.string.fin_password_first)) {
            ui = ui.copy(text = why, fingerprint = false)
            fits(context.resources.getResourceEntryName(why))
        }
    }

    /** Forgotten, or lost by the phone: the name of the way out fits to what is wrong. */
    @Test
    fun theRecoveryCodeIsOnlyOfferedIfThereIsOne() {
        show()
        rule.onNodeWithTag("recovery").assertDoesNotExist()
        ui = ui.copy(offersRecovery = true, error = text(R.string.lock_wrong))
        // Without scrolling
        rule.onNodeWithText(text(R.string.rcv_forgot)).assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick()
        ui = ui.copy(offersNewLibrary = true)
        rule.onNodeWithText(text(R.string.rcv_use)).performScrollTo().performClick()
        ui = LockUi(R.string.library_trouble_title, R.string.library_trouble_lock_lost, asksPassword = false, offersRecovery = true)
        rule.onNodeWithText(text(R.string.rcv_use)).performScrollTo().performClick()
        rule.runOnIdle { assertEquals(3, recovered) }
        ui = ui.copy(busy = true)
        rule.onNodeWithTag("recovery").assertIsNotEnabled()
    }

    /** With 200% text on what a keyboard leaves of a small phone, also in Arabic. */
    @Test
    fun theSheetForTheCodeSaysEveryMistakeAtItsField() {
        val code = TypedCode()
        val password = NewPassword()
        var busy by mutableStateOf(false)
        var failure by mutableStateOf<Int?>(null)
        var language by mutableStateOf("en")
        var done = 0
        rule.setContent {
            DeviceConfigurationOverride(
                DeviceConfigurationOverride.FontScale(2f) then DeviceConfigurationOverride.Locales(LocaleList(language))
            ) { RadioTheme(Look()) { RecoverySheet(code, password, busy, failure, {}, { done++ }) } }
        }
        fun error(tag: String) = rule.onNodeWithTag(tag).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Error)
        fun yes() = rule.onNodeWithTag("yes").performScrollTo().performClick()
        yes()
        assertEquals(context.getString(R.string.rcv_length, "0"), error("CODE"))
        assertEquals(text(R.string.auth_error_password_too_short_encrypted), error("NEW"))
        rule.onNodeWithTag("CODE").assertIsFocused().performTextInput("o123 4567-89ab cdef ghjk mnpq r")
        assertEquals("0123456789ABCDEFGHJKMNPQR", code.text)
        yes()
        assertEquals(context.getString(R.string.rcv_length, "25"), error("CODE"))
        rule.onNodeWithTag("CODE").performTextInput("s")
        assertEquals(null, error("CODE"))
        rule.onNodeWithTag("CODE").assert(SemanticsMatcher("in groups") { "0123 4567" in it.config[SemanticsProperties.EditableText].text })
        rule.onNodeWithTag("NEW").performScrollTo().performTextInput("invented")
        rule.onNodeWithTag("AGAIN").performScrollTo().performTextInput("inventet")
        yes()
        rule.onNodeWithTag("AGAIN").assertIsFocused()
        assertEquals(text(R.string.auth_error_passwords_dont_match), error("AGAIN"))
        rule.runOnIdle { password.again = "invented" }
        yes()
        rule.runOnIdle { assertEquals(1, done) }
        busy = true
        rule.onNodeWithTag("yes").performScrollTo().assertIsNotEnabled()
        rule.onNodeWithTag("CODE").performTextInput("7")
        assertEquals("Nothing changes meanwhile", 26, code.text.length)
        busy = false
        failure = R.string.library_trouble_key_store
        rule.onNodeWithText(text(R.string.library_trouble_key_store)).performScrollTo().assertIsDisplayed()
        rule.runOnIdle { code.refuse(R.string.rcv_wrong) }
        rule.onNodeWithTag("CODE").assertIsFocused()
        for (next in listOf("ar", "de", "my")) {
            language = next
            for (tag in listOf("CODE", "NEW", "AGAIN", "yes", "no")) rule.onNodeWithTag(tag).performScrollTo().assertIsDisplayed()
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

    /** When no password helps: what is wrong, and every way out, also with 200% text on a small phone. */
    @Test
    fun aLibraryThatCannotBeOpenedSaysWhyAndOffersTheWaysOut() {
        ui = LockUi(R.string.library_trouble_title, R.string.library_trouble_lock_lost, asksPassword = false, action = R.string.sheet_try_again)
        show(DpSize(320.dp, 300.dp), scale = 2f)
        rule.onNodeWithTag("password").assertDoesNotExist()
        rule.onNodeWithText(text(R.string.lock_show)).assertDoesNotExist()
        rule.onNodeWithText(text(R.string.library_new)).assertDoesNotExist()
        rule.onNodeWithText(text(R.string.lock_remove)).assertDoesNotExist()
        ui = ui.copy(offersNewLibrary = true, offersNoLock = true)
        rule.onNodeWithText(text(R.string.library_trouble_lock_lost)).performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("unlock").performScrollTo().performClick()
        rule.onNodeWithText(text(R.string.lock_remove)).performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        rule.onNodeWithText(text(R.string.library_new)).performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        rule.runOnIdle { assertEquals(listOf(1, 1, 1), listOf(unlocked, removed, news)) }
        ui = ui.copy(busy = true)
        rule.onNodeWithText(text(R.string.library_new)).assertIsNotEnabled()
        rule.onNodeWithText(text(R.string.lock_remove)).assertIsNotEnabled()
    }
}
