package com.opensource.i2pradio.ui.settings

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.Locales
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.then
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import androidx.test.platform.app.InstrumentationRegistry
import com.opensource.i2pradio.R
import com.opensource.i2pradio.recording.RecordingEngine
import com.opensource.i2pradio.ui.theme.Look
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.utils.LibraryLock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** The pages that ask for a password, in an app that has none: what fits, and what is said where. */
@OptIn(ExperimentalTestApi::class)
class PrivacyPagesTest {
    @get:Rule
    val rule = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val privacy = PrivacyModel(context.applicationContext as Application)
    private val model = SettingsModel()
    private var size by mutableStateOf(DpSize(360.dp, 800.dp))
    private var scale by mutableStateOf(1f)
    private var language by mutableStateOf("en")
    private fun text(id: Int) = context.getString(id)

    @Before
    fun hasNoPassword() = assertFalse("Something is left of another run", LibraryLock.hasPassword(context) || LibraryLock.isEncrypted(context))

    private fun show(page: SettingsPage) {
        model.open(page)
        privacy.shows(page)
        rule.setContent {
            DeviceConfigurationOverride(
                DeviceConfigurationOverride.ForcedSize(size) then DeviceConfigurationOverride.FontScale(scale) then
                    DeviceConfigurationOverride.Locales(LocaleList(language))
            ) {
                RadioTheme(Look()) {
                    key(language, scale, size) {
                        when (page) {
                            SettingsPage.ENCRYPT -> EncryptPage(model, privacy)
                            SettingsPage.FINGER -> FingerPage(model, privacy)
                            else -> SetPasswordPage(model, privacy)
                        }
                    }
                }
            }
        }
    }

    /** With 200% text on a small phone whose keyboard is open, in Arabic, and on a tablet. */
    @Test
    fun everythingCanBeReached() {
        show(SettingsPage.ENCRYPT)
        rule.waitUntil { privacy.copies != null }
        for ((shape, text, words) in listOf(
            Triple(DpSize(360.dp, 800.dp), 1f, "en"), Triple(DpSize(320.dp, 300.dp), 2f, "en"), Triple(DpSize(320.dp, 300.dp), 2f, "ar"),
            Triple(DpSize(320.dp, 300.dp), 2f, "de"), Triple(DpSize(320.dp, 300.dp), 2f, "my"), Triple(DpSize(1280.dp, 800.dp), 1f, "ar")
        )) {
            size = shape
            scale = text
            language = words
            rule.waitForIdle()
            for (field in listOf(PasswordField.NEW, PasswordField.AGAIN)) rule.onNodeWithTag(field.name).performScrollTo().assertIsDisplayed()
            val answer = rule.onNodeWithTag("answer").performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
            assertTrue("$shape $words", answer.getUnclippedBoundsInRoot().width <= minOf(shape.width, 600.dp))
        }
    }

    /** What a finger costs has to be read before the password is typed, however small the screen is. */
    @Test
    fun thePageOfTheFingerFitsEverywhere() {
        show(SettingsPage.FINGER)
        for ((shape, text, words) in listOf(
            Triple(DpSize(360.dp, 800.dp), 1f, "en"), Triple(DpSize(320.dp, 300.dp), 2f, "ar"), Triple(DpSize(320.dp, 300.dp), 2f, "de"),
            Triple(DpSize(320.dp, 300.dp), 2f, "my"), Triple(DpSize(1280.dp, 800.dp), 1f, "en")
        )) {
            size = shape
            scale = text
            language = words
            rule.waitForIdle()
            rule.onNodeWithTag("CURRENT").performScrollTo().assertIsDisplayed()
            val answer = rule.onNodeWithTag("answer").performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
            assertTrue("$shape $words", answer.getUnclippedBoundsInRoot().width <= minOf(shape.width, 600.dp))
        }
        for (id in listOf(R.string.fin_text, R.string.fin_everyone, R.string.fin_force)) rule.onNodeWithText(text(id), substring = true).performScrollTo().assertIsDisplayed()
        // Without a password nothing is asked, and nothing is turned on
        rule.onNodeWithTag("answer").performScrollTo().performClick()
        rule.onNodeWithTag("CURRENT").assertIsFocused()
        assertEquals(null, privacy.newFinger)
        assertFalse(LibraryLock.hasFinger.value)
    }

    @Test
    fun aMistakeIsSaidAtItsFieldWhichGetsTheFocus() {
        show(SettingsPage.SET_PASSWORD)
        fun error(field: PasswordField) = rule.onNodeWithTag(field.name).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Error)
        rule.onNodeWithTag("answer").performScrollTo().performClick()
        rule.onNodeWithTag("NEW").assertIsFocused()
        assertEquals(text(R.string.auth_error_password_too_short), error(PasswordField.NEW))
        rule.onNodeWithTag("NEW").performTextInput("invented")
        // It is gone as soon as something is done about it.
        assertEquals(null, error(PasswordField.NEW))
        rule.onNodeWithTag("AGAIN").performScrollTo().performTextInput("inventet")
        rule.onNodeWithTag("AGAIN").performImeAction()
        rule.onNodeWithTag("AGAIN").assertIsFocused()
        assertEquals(text(R.string.auth_error_passwords_dont_match), error(PasswordField.AGAIN))
        assertEquals(listOf("invented", "inventet"), listOf(PasswordField.NEW, PasswordField.AGAIN).map(privacy::text))
        // One button for all fields
        rule.onNode(hasText(text(R.string.edit_show_password)) and hasClickAction()).performScrollTo().performClick()
        for (field in listOf("NEW", "AGAIN")) assertTrue(field, rule.onNodeWithTag(field).fetchSemanticsNode().config[SemanticsProperties.EditableText].text.startsWith("invent"))
        rule.runOnIdle { model.goBack(); privacy.shows(model.page) }
        assertEquals("", privacy.text(PasswordField.NEW))
        assertFalse(LibraryLock.hasPassword(context))
    }

    /** With 200% text on a small phone the groups go to new lines, but none is broken. */
    @Test
    fun theWholeCodeIsShownOnceInEverySizeAndLanguage() {
        show(SettingsPage.ENCRYPT)
        rule.waitUntil { privacy.copies != null }
        fun has(id: Int) = rule.onNodeWithText(text(id), substring = true).performScrollTo().assertIsDisplayed()
        has(R.string.prv_no_reset)
        rule.onNodeWithTag("code").performScrollTo().performClick()
        // Then the page no longer says that nothing helps
        has(R.string.rcv_only_way)
        rule.onNode(hasText(text(R.string.prv_no_reset), substring = true)).assertDoesNotExist()
        val seen = mutableSetOf<String>()
        for ((shape, text, words) in listOf(
            Triple(DpSize(360.dp, 800.dp), 1f, "en"), Triple(DpSize(320.dp, 480.dp), 2f, "ar"), Triple(DpSize(320.dp, 480.dp), 2f, "my"), Triple(DpSize(1280.dp, 800.dp), 1f, "de")
        )) {
            size = shape
            scale = text
            language = words
            for (field in listOf("NEW", "AGAIN")) rule.onNodeWithTag(field).performScrollTo().performTextReplacement("invented")
            rule.onNodeWithTag("answer").performScrollTo().performClick()
            val code = rule.onNodeWithTag("the code").assertIsDisplayed()
            assertTrue(seen.add(code.fetchSemanticsNode().config[SemanticsProperties.ContentDescription].first()))
            assertTrue("$shape $words", code.getUnclippedBoundsInRoot().run { left >= 0.dp && right <= shape.width })
            rule.onNodeWithTag("confirm").performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
            rule.runOnIdle { privacy.hideCode() }
            rule.onNodeWithTag("the code").assertDoesNotExist()
            rule.runOnIdle { assertTrue(privacy.isCodeLost) }
        }
        assertFalse("Nothing has happened yet", LibraryLock.hasPassword(context))
    }

    /** Whoever lets the copies go has to know that something may be lost with them. */
    @Test
    fun theUserIsWarnedIfACopyMayHaveTheOnlyKey() {
        val copy = java.io.File(context.getDatabasePath(com.opensource.i2pradio.data.RadioDatabase.NAME).path + ".decrypted")
        val folder = com.opensource.i2pradio.utils.RecordingKeys.folder(context)
        assertFalse("Something is left of another run", copy.exists() || folder.exists())
        folder.mkdirs()
        try {
            copy.writeText("SQLite format 3\u0000")
            java.io.File(folder, "3".repeat(32)).writeBytes(ByteArray(com.opensource.i2pradio.utils.SealedFile.BLOCK) { 9 })
            show(SettingsPage.ENCRYPT)
            rule.waitUntil(10_000) { privacy.copies != null }
            rule.onNodeWithText(text(R.string.library_open_copy_recordings), substring = true).performScrollTo().assertIsDisplayed()
        } finally {
            copy.delete()
            folder.deleteRecursively()
        }
    }

    @Test
    fun exportFirstComesBackToTheEncryption() {
        show(SettingsPage.ENCRYPT)
        rule.waitUntil { privacy.copies != null }
        rule.onNode(hasText(text(R.string.enc_export)) and hasClickAction()).performScrollTo().performClick()
        rule.runOnIdle {
            assertEquals(SettingsPage.EXPORT, model.page)
            assertTrue(model.goBack())
            assertEquals(SettingsPage.ENCRYPT, model.page)
            assertTrue(model.goBack())
            assertEquals(SettingsPage.PRIVACY, model.page)
        }
    }

    @Test
    fun aPageThatHasNothingToDoIsNotRestored() {
        for ((name, page) in mapOf(
            "CHANGE_PASSWORD" to SettingsPage.PRIVACY, "DECRYPT" to SettingsPage.PRIVACY, "SET_PASSWORD" to SettingsPage.SET_PASSWORD,
            "ENCRYPT" to SettingsPage.ENCRYPT, "RECOVERY" to SettingsPage.PRIVACY, "FINGER" to SettingsPage.PRIVACY, "TURN_ON_LOCK" to SettingsPage.PRIVACY, "LICENCES" to SettingsPage.LICENCES, "of an older version" to null
        )) assertEquals(name, page, SettingsModel().apply { restore(name, context) }.page)
    }

    /** Nothing can be done there, so everything has to be seen or scrolled to. */
    @Test
    fun theProgressFitsEverywhere() {
        rule.setContent {
            DeviceConfigurationOverride(
                DeviceConfigurationOverride.ForcedSize(size) then DeviceConfigurationOverride.FontScale(scale) then
                    DeviceConfigurationOverride.Locales(LocaleList(language))
            ) { RadioTheme(Look()) { WorkingScreen(Work.ENCRYPTING, 38) } }
        }
        val inIt = hasAnyAncestor(hasTestTag("working"))
        for ((shape, text) in listOf(DpSize(360.dp, 800.dp) to 1f, DpSize(320.dp, 480.dp) to 2f, DpSize(800.dp, 360.dp) to 1f, DpSize(1280.dp, 800.dp) to 1f)) {
            size = shape
            scale = text
            rule.waitForIdle()
            rule.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading) and inIt).performScrollTo().assertIsDisplayed()
            for (id in listOf(R.string.enc_stay, R.string.enc_copying, R.string.enc_then, R.string.enc_keeps)) {
                rule.onNode(hasText(text(id), substring = true) and inIt).performScrollTo().assertIsDisplayed()
            }
        }
    }

    /** With the first password both are done at once. Neither may be, or the user has a lock that nobody told of. */
    @Test
    fun whileSomethingIsRecordedNoPasswordIsSet() {
        val running = RecordingEngine::class.java.getDeclaredField("running").apply { isAccessible = true }.get(null) as AtomicInteger
        show(SettingsPage.ENCRYPT)
        running.incrementAndGet()
        try {
            for (field in listOf(PasswordField.NEW, PasswordField.AGAIN)) rule.onNodeWithTag(field.name).performScrollTo().performTextInput("nur ein Test")
            rule.onNodeWithTag("answer").performScrollTo().performClick()
            rule.waitUntil(20_000) { privacy.failure == R.string.change_recording }
            assertFalse(LibraryLock.hasPassword(context))
        } finally {
            running.decrementAndGet()
        }
    }
}
