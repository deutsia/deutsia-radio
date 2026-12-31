package com.opensource.i2pradio.ui.shell

import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.content.Intent
import android.os.Build
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.opensource.i2pradio.AuthenticationActivity
import com.opensource.i2pradio.MainActivity
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.settings.PasswordField
import com.opensource.i2pradio.utils.BiometricAuthManager
import com.opensource.i2pradio.utils.FingerKey
import com.opensource.i2pradio.utils.LibraryLock
import com.opensource.i2pradio.utils.OwnLibrary
import com.opensource.i2pradio.utils.PhoneFingers
import com.opensource.i2pradio.utils.Sensor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * The real app, the real Keystore and the question of the phone, with the sensor of an emulator. See [Sensor] for what it needs:
 * without that these tests are skipped, and prove nothing. An emulator recognizes a finger by its number and never by mistake, so
 * they say nothing about how good a real sensor is, nor about faces.
 */
class FingerTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val test = InstrumentationRegistry.getInstrumentation()
    private val context = test.targetContext
    private val current = PreferencesHelper.getCurrentStation(context)
    private val biometric = PreferencesHelper.isBiometricEnabled(context)
    private val showsIntro = PreferencesHelper.showsIntro(context)
    private val own = OwnLibrary(context)
    private val sensor = Sensor()
    private var isReady = false

    @Before
    fun setUp() {
        sensor.isNeeded()
        own.begin()
        isReady = true
        own.restart()
        // Until the introduction is over, nothing is offered
        PreferencesHelper.setShowsIntro(context, false)
        own.add(*NAMES.toTypedArray())
        own.setPassword(PASSWORD)
        own.setEncrypted(PASSWORD, true)
        sensor.lockPhone()
        // Of a run that was cut off
        if (BiometricAuthManager.isBiometricAvailable(context)) sensor.forget()
        sensor.enrol(1)
        assertTrue(BiometricAuthManager.isBiometricAvailable(context))
    }

    @After
    fun tearDown() {
        if (!isReady) return
        try {
            finishAll()
            Thread.sleep(3_000)
            own.end()
            PreferencesHelper.setShowsIntro(context, showsIntro)
            PreferencesHelper.saveCurrentStation(context, current)
            PreferencesHelper.setBiometricEnabled(context, biometric)
        } finally {
            try {
                if (BiometricAuthManager.isBiometricAvailable(context)) sensor.forget()
            } finally {
                sensor.unlockPhone()
            }
        }
    }

    private fun finishAll() {
        test.runOnMainSync { Stage.entries.flatMap(ActivityLifecycleMonitorRegistry.getInstance()::getActivitiesInStage).forEach(Activity::finish) }
        test.waitForIdleSync()
    }

    private fun text(id: Int) = context.getString(id)
    private fun wait(what: String, done: () -> Boolean) = try { rule.waitUntil(30_000) { done() } } catch (e: Throwable) { throw AssertionError("$what never came. On the screen: ${sensor.texts()}", e) }
    private fun shown(matcher: SemanticsMatcher) = rule.onAllNodes(matcher).fetchSemanticsNodes(false).isNotEmpty()
    private fun says(id: Int) = wait(text(id)) { shown(hasText(text(id))) }

    private fun resumed(): Activity? {
        var found: Activity? = null
        test.runOnMainSync { found = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).firstOrNull() }
        return found
    }

    private fun open() = context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    private fun home() {
        test.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
        wait("The lock") { resumed() == null && RadioDatabase.isLocked(context) }
        Thread.sleep(1_000)
    }

    /** A library that was opened by the test itself is closed first. */
    private fun begin() {
        LibraryLock.lock(context)
        open()
        wait("The login") { resumed() is AuthenticationActivity }
    }

    private fun isIn() {
        wait("The app after the login") { resumed() is MainActivity && !RadioDatabase.isLocked(context) }
        Thread.sleep(1_500)
        assertTrue("Something is asked again", resumed() is MainActivity)
        assertEquals(NAMES, own.names())
    }

    private fun staysOut() {
        Thread.sleep(1_500)
        assertTrue(resumed() is AuthenticationActivity)
        assertTrue(RadioDatabase.isLocked(context))
    }

    private fun click(tag: String) = rule.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick)

    /** By the user, who sees the field with the focus as soon as nothing lies over it. */
    private fun typePassword(password: String = PASSWORD) {
        wait("The focus") { shown(hasTestTag("password") and isFocused()) }
        rule.onNodeWithTag("password").performTextReplacement(password)
        click("unlock")
    }

    private fun isAsked() = wait("The question at the login") { sensor.isShown(text(R.string.auth_biometric_negative)) }
    private fun isNotAsked() = assertFalse(sensor.isShown(text(R.string.auth_biometric_negative)))
    private fun hasBar() = shown(hasText(text(R.string.lock_fingerprint)) and hasClickAction())

    private fun page(id: Int) = wait("The page " + text(id)) { shown(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading) and hasText(text(id))) }
    private fun openPrivacy() {
        val app = resumed() as MainActivity
        test.runOnMainSync(app::openPrivacy)
        page(R.string.set_privacy)
    }

    private fun answer(password: String) {
        rule.onNodeWithTag(PasswordField.CURRENT.name).performScrollTo().performTextReplacement(password)
        rule.onNodeWithTag("answer").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun isAskedToConfirm() = wait("The question of the page") { sensor.isShown(text(R.string.fin_confirm)) }

    /** From an open app. It ends on the page about privacy. */
    private fun turnOn(finger: Int = 1) {
        openPrivacy()
        rule.onNodeWithTag("finger").performScrollTo().assertIsOff()
        click("finger")
        page(R.string.prv_finger)
        answer(PASSWORD)
        isAskedToConfirm()
        assertFalse(LibraryLock.hasFinger.value)
        sensor.touch(finger)
        page(R.string.set_privacy)
        rule.onNodeWithTag("finger").performScrollTo().assertIsOn()
        assertTrue(LibraryLock.hasFinger.value)
    }

    private fun turnedOn() {
        begin()
        typePassword()
        isIn()
        turnOn()
        home()
    }

    @Test
    fun fromThePasswordToTheFingerAndBack() {
        // The setting of a library without encryption does not count
        PreferencesHelper.setBiometricEnabled(context, true)
        begin()
        staysOut()
        isNotAsked()
        assertFalse(hasBar())
        typePassword()
        isIn()
        openPrivacy()
        rule.onNodeWithTag("finger").performScrollTo().assertIsOff()
        click("finger")
        page(R.string.prv_finger)
        answer("nicht dieses")
        wait("The mistake") {
            rule.onNodeWithTag(PasswordField.CURRENT.name).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Error) == text(R.string.lock_wrong)
        }
        assertFalse(sensor.isShown(text(R.string.fin_confirm)))

        // Neither a strange finger nor "Cancel" turns it on
        answer(PASSWORD)
        isAskedToConfirm()
        sensor.touch(9)
        assertFalse(LibraryLock.hasFinger.value)
        sensor.press(text(R.string.button_cancel))
        wait("The page without the question") { !sensor.isShown(text(R.string.fin_confirm)) }
        page(R.string.prv_finger)
        assertFalse(LibraryLock.hasFinger.value)
        wait("The end of its key") { PhoneFingers.aliases().isEmpty() }

        answer(PASSWORD)
        isAskedToConfirm()
        sensor.touch(1)
        page(R.string.set_privacy)
        rule.onNodeWithTag("finger").performScrollTo().assertIsOn()
        assertEquals(1, PhoneFingers.aliases().size)
        home()

        open()
        isAsked()
        sensor.touch(9)
        staysOut()
        isAsked()
        sensor.touch(1)
        isIn()
        home()

        // The password always works too
        open()
        isAsked()
        sensor.press(text(R.string.auth_biometric_negative))
        typePassword()
        isIn()
        home()

        // Left with the question open, and asked for again
        open()
        isAsked()
        test.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
        wait("The end of the question") { !sensor.isShown(text(R.string.auth_biometric_negative)) }
        sensor.touch(1)
        assertTrue(RadioDatabase.isLocked(context))
        open()
        wait("The login") { resumed() is AuthenticationActivity }
        if (!sensor.isShown(text(R.string.auth_biometric_negative))) {
            wait("The bar") { hasBar() }
            rule.onNode(hasText(text(R.string.lock_fingerprint)) and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        }
        isAsked()
        sensor.touch(1)
        isIn()

        openPrivacy()
        rule.onNodeWithTag("finger").performScrollTo()
        click("finger")
        wait("The end of the key") { PhoneFingers.aliases().isEmpty() && !LibraryLock.hasFinger.value }
        rule.onNodeWithTag("finger").assertIsOff()
        assertFalse("Nor does it come back without encryption", PreferencesHelper.isBiometricEnabled(context))
        home()
        open()
        wait("The login") { resumed() is AuthenticationActivity }
        staysOut()
        isNotAsked()
        assertFalse(hasBar())
        typePassword()
        isIn()
    }

    /** Whoever knows the lock of the phone can add a finger there. It must not open the library, and neither may the old one. */
    @Test
    fun aNewFingerOnThePhoneEndsIt() {
        sensor.mustTellNewFingers()
        turnedOn()
        sensor.enrol(2)
        for (i in 1..2) {
            open()
            says(R.string.fin_changed)
            isNotAsked()
            assertFalse(hasBar())
            sensor.touch(2)
            sensor.touch(1)
            staysOut()
            assertTrue("Until the password was entered", LibraryLock.asksFinger(context))
            if (i == 1) {
                test.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
                finishAll()
                // Android closes a question of an app while the launcher still comes to the front
                wait("The launcher") { test.uiAutomation.rootInActiveWindow?.packageName.let { it != null && it != context.packageName } }
                Thread.sleep(1_000)
            }
        }
        typePassword()
        isIn()
        wait("The end of the slot") { !LibraryLock.hasFinger.value }
        // Only the user turns it on again, with the password. Then the new finger works too, as the page says.
        turnOn(2)
        home()
        open()
        isAsked()
        sensor.touch(1)
        isIn()
    }

    @Test
    fun withoutFingersOnThePhoneThePasswordIsLeft() {
        sensor.enrol(2)
        turnedOn()
        // Android keeps the key as long as one of them is left
        sensor.forget(1)
        open()
        isAsked()
        sensor.touch(2)
        isIn()
        home()

        sensor.forget()
        assertFalse(BiometricAuthManager.isBiometricAvailable(context))
        // API 30 keeps the key until another finger comes. No finger can use it meanwhile.
        val isGone = LibraryLock.fingerKey(context) is FingerKey.Gone
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) assertTrue(isGone)
        open()
        says(if (isGone) R.string.fin_changed else R.string.lock_encrypted)
        isNotAsked()
        assertFalse(hasBar())
        sensor.touch(2)
        staysOut()
        finishAll()

        if (!sensor.tellsNewFingers) return
        // The same finger again is another one for the Keystore
        sensor.enrol(2)
        assertTrue(LibraryLock.fingerKey(context) is FingerKey.Gone)
        open()
        says(R.string.fin_changed)
        sensor.touch(2)
        staysOut()
        typePassword()
        isIn()
        wait("The end of the slot") { !LibraryLock.hasFinger.value }
        finishAll()
        LibraryLock.lock(context)

        sensor.forget()
        open()
        wait("The login") { resumed() is AuthenticationActivity }
        assertFalse(shown(hasText(text(R.string.fin_changed))))
        typePassword()
        isIn()
        openPrivacy()
        assertFalse("Nothing to turn on", shown(hasTestTag("finger")))
    }

    @Test
    fun withoutALockOnThePhoneThePasswordIsLeft() {
        sensor.mustSetLock()
        turnedOn()
        sensor.unlockPhone()
        try {
            open()
            says(R.string.fin_changed)
            isNotAsked()
            assertFalse(hasBar())
            sensor.touch(1)
            staysOut()
            typePassword()
            isIn()
            wait("The end of the slot") { !LibraryLock.hasFinger.value }
        } finally {
            sensor.lockPhone()
        }
    }

    @Test
    fun tooManyFingersLeaveThePassword() {
        turnedOn()
        open()
        isAsked()
        for (i in 1..5) if (sensor.isShown(text(R.string.auth_biometric_negative))) sensor.touch(9)
        wait("The refusal") { error() == text(R.string.fin_locked_out) }
        sensor.touch(1)
        staysOut()
        // Asking again does not help either
        rule.onNode(hasText(text(R.string.lock_fingerprint)) and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        Thread.sleep(1_000)
        // Android 14 now answers that the phone knows no finger. That is wrong, so the app gives no reason then.
        stillLocked(text(R.string.auth_biometric_negative)) { error() == text(R.string.fin_locked_out) || error() == text(R.string.fin_failed) }
        staysOut()
        assertTrue("It is not the fault of the key", LibraryLock.fingerKey(context) is FingerKey.Ready)
        typePassword()
        isIn()
        assertTrue("The next time it works again", LibraryLock.hasFinger.value)
        // It can't be turned on now either, and what is there stays
        openPrivacy()
        rule.onNodeWithTag("finger").performScrollTo()
        click("finger")
        wait("The end of the key") { !LibraryLock.hasFinger.value }
        click("finger")
        page(R.string.prv_finger)
        answer(PASSWORD)
        stillLocked(text(R.string.fin_confirm)) { shown(hasText(text(R.string.fin_too_many))) || shown(hasText(text(R.string.fin_not_on))) }
        assertFalse(LibraryLock.hasFinger.value)
        wait("The end of the new key") { PhoneFingers.aliases().isEmpty() }

        // Half a minute later the phone asks again. The right finger also ends the count of the wrong ones for the next test.
        Thread.sleep(35_000)
        answer(PASSWORD)
        isAskedToConfirm()
        sensor.touch(1)
        page(R.string.set_privacy)
        assertTrue(LibraryLock.hasFinger.value)
    }

    /** The sensor may ask again by now: some wait only for some seconds. Then the wrong finger locks it once more. */
    private fun stillLocked(question: String, isRefused: () -> Boolean) {
        wait("An answer") { isRefused() || sensor.isShown(question) }
        for (i in 1..5) if (!isRefused() && sensor.isShown(question)) sensor.touch(9)
        wait("The refusal", isRefused)
    }

    private fun error() = rule.onAllNodes(hasTestTag("password")).fetchSemanticsNodes(false).singleOrNull()?.config?.getOrNull(SemanticsProperties.Error)

    /** The finger can be turned on right after an update from 1.8.1. Only the password ends the old lock, so it comes first once more. */
    @Test
    fun afterAnUpdateThePasswordComesOnceMore() {
        own.end()
        own.begin()
        own.makeOld(10, NAMES)
        own.encryptOld(PASSWORD)
        own.oldSettings(true, PASSWORD)
        own.restart()
        turnedOn()
        own.restart()
        open()
        says(R.string.fin_password_first)
        staysOut()
        isNotAsked()
        assertFalse(hasBar())
        typePassword()
        isIn()
        home()
        open()
        isAsked()
        sensor.touch(1)
        isIn()
    }

    /** It goes with the old key, and the app offers it again, once. */
    @Test
    fun aNewPasswordEndsItAndOffersItAgain() {
        turnedOn()
        own.logIn(PASSWORD)
        own.changePassword(PASSWORD, NEXT)
        assertEquals(emptyList<String>(), PhoneFingers.aliases())
        own.restart()
        begin()
        staysOut()
        isNotAsked()
        typePassword(NEXT)
        wait("The offer") { sensor.isShown(text(R.string.fin_offer)) }
        home()
        open()
        wait("The login") { resumed() is AuthenticationActivity }
        typePassword(NEXT)
        wait("The offer again: it had no answer") { sensor.isShown(text(R.string.fin_offer)) }
        sensor.press(text(R.string.fin_button))
        page(R.string.prv_finger)
        answer(PASSWORD)
        wait("The mistake") {
            rule.onNodeWithTag(PasswordField.CURRENT.name).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Error) == text(R.string.lock_wrong)
        }
        answer(NEXT)
        isAskedToConfirm()
        sensor.touch(1)
        page(R.string.set_privacy)
        home()
        open()
        isAsked()
        sensor.touch(1)
        isIn()
        assertFalse(sensor.isShown(text(R.string.fin_offer)))
    }

    /** The app is left, or the screen goes dark, while the page asks for the finger. */
    @Test
    fun leavingThePageLeavesNoKey() {
        begin()
        typePassword()
        isIn()
        openPrivacy()
        click("finger")
        page(R.string.prv_finger)
        answer(PASSWORD)
        isAskedToConfirm()
        assertEquals(1, PhoneFingers.aliases().size)
        home()
        sensor.touch(1)
        wait("The end of the key") { PhoneFingers.aliases().isEmpty() }
        assertFalse(LibraryLock.hasFinger.value)
        open()
        wait("The login") { resumed() is AuthenticationActivity }
        staysOut()
        isNotAsked()
        typePassword()
        isIn()
    }

    private companion object {
        const val PASSWORD = "nur ein Test"
        const val NEXT = "noch ein Test"
        val NAMES = listOf("A one", "B two", "C three")
    }
}
