package com.opensource.i2pradio.ui

import android.view.View
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.opensource.i2pradio.MainActivity
import com.opensource.i2pradio.R
import com.opensource.i2pradio.utils.OldSettings
import com.opensource.i2pradio.utils.PasswordEncryptionUtil
import com.opensource.i2pradio.utils.forget
import com.opensource.i2pradio.utils.withoutRoomForSettings
import com.opensource.i2pradio.utils.withoutStoredPasswords
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The password of the proxy is kept in memory, so a change must not leave the old one there. And it is never lost. */
class ProxyLoginTest {
    private val test = InstrumentationRegistry.getInstrumentation()
    private val context = test.targetContext
    private val before = PreferencesHelper.getCustomProxyPassword(context)
    private val port = PreferencesHelper.getCustomProxyPort(context)

    @After
    fun tearDown() {
        plain().edit().remove(PLAIN).commit()
        PreferencesHelper.setCustomProxyPassword(context, before)
        PreferencesHelper.setCustomProxyPort(context, port)
    }

    private fun plain() = context.getSharedPreferences("DeutsiaRadioPrefs", 0)
    private fun raw() = context.getSharedPreferences(OldSettings.PROXY, 0)
    private fun restart() = forget(PasswordEncryptionUtil, "cachedPrefs" to null, "customProxyPassword" to null)

    /** The file with the passwords can't be read while [block] runs. */
    private fun unreadable(block: () -> Unit) {
        val entries = raw().all
        fun write(all: Map<String, *>) {
            raw().edit().clear().apply { all.forEach { (key, value) -> putString(key, value as String) } }.commit()
            restart()
        }
        write(mapOf("a damaged file" to "has no keysets"))
        try { block() } finally { write(entries) }
    }

    @Test
    fun aNewPasswordCountsAtOnce() {
        for (password in listOf("one", "two", "")) {
            assertTrue(PreferencesHelper.setCustomProxyPassword(context, password))
            repeat(2) { assertEquals(password, PreferencesHelper.getCustomProxyPassword(context)) }
        }
    }

    @Test
    fun oneThatCannotBeReadIsNotAnEmptyOne() {
        PreferencesHelper.setCustomProxyPassword(context, "secret")
        unreadable {
            assertNull(PreferencesHelper.getCustomProxyPasswordOrNull(context))
            assertEquals("", PreferencesHelper.getCustomProxyPassword(context))
        }
        assertEquals("secret", PreferencesHelper.getCustomProxyPasswordOrNull(context))
    }

    /** Older versions kept it as plain text. That is the only one until the other is on the disk. */
    @Test
    fun theOldOneStaysUntilTheNewOneIsStored() {
        PreferencesHelper.setCustomProxyPassword(context, "")
        assertTrue(plain().edit().putString(PLAIN, "from an old version").commit())
        withoutRoomForSettings(context) {
            assertFalse(PreferencesHelper.setCustomProxyPassword(context, "from an old version"))
            assertEquals("from an old version", PreferencesHelper.getCustomProxyPassword(context))
        }
        assertEquals("from an old version", plain().getString(PLAIN, null))
        assertEquals("from an old version", PreferencesHelper.getCustomProxyPassword(context))
        assertNull(plain().getString(PLAIN, null))
        assertEquals("from an old version", PreferencesHelper.getCustomProxyPassword(context))
    }

    /** Nobody could read the password of the station after the next start. */
    @Test
    fun nothingIsEncryptedWithAKeyThatIsNotStored() {
        withoutStoredPasswords(context) {
            // The file is there, the key is not
            assertTrue(PasswordEncryptionUtil.saveCustomProxyPassword(context, "one"))
            withoutRoomForSettings(context) {
                repeat(2) {
                    assertThrows(OldSettings.UnreadableException::class.java) { PasswordEncryptionUtil.encryptPassword(context, "secret") }
                }
            }
            val encrypted = PasswordEncryptionUtil.encryptPassword(context, "secret")
            restart()
            assertEquals("secret", PasswordEncryptionUtil.decryptPassword(context, encrypted))
        }
    }

    private fun dialog(screen: ActivityScenario<MainActivity>, block: () -> Unit) {
        screen.onActivity { it.findViewById<View>(R.id.configureProxyButton).performClick() }
        block()
        onView(withText(R.string.button_save)).inRoot(isDialog()).perform(click())
    }

    /** The Keystore is back when the user saves another port. */
    @Test
    fun savingThePageOfTheProxyKeepsAPasswordThatItCouldNotShow() {
        test.uiAutomation.executeShellCommand("pm grant ${context.packageName} android.permission.POST_NOTIFICATIONS").close()
        val host = PreferencesHelper.getCustomProxyHost(context)
        PreferencesHelper.setCustomProxyHost(context, "")
        PreferencesHelper.setCustomProxyPassword(context, "secret")
        try {
            ActivityScenario.launch(MainActivity::class.java).use { screen ->
                screen.onActivity { it.openConnections() }
                test.waitForIdleSync()
                fun port(port: String) = onView(withId(R.id.proxyPortInput)).inRoot(isDialog()).perform(scrollTo(), replaceText(port))
                unreadable {
                    screen.onActivity { it.findViewById<View>(R.id.configureProxyButton).performClick() }
                    onView(withText(R.string.proxy_password_unreadable)).inRoot(isDialog()).perform(scrollTo()).check(matches(isDisplayed()))
                }
                port("8118")
                onView(withText(R.string.button_save)).inRoot(isDialog()).perform(click())
                assertEquals(8118, PreferencesHelper.getCustomProxyPort(context))
                assertEquals("secret", PreferencesHelper.getCustomProxyPassword(context))

                // A readable one that is taken away is gone.
                dialog(screen) {
                    onView(withId(R.id.proxyPasswordInput)).inRoot(isDialog()).perform(scrollTo()).check(matches(withText("secret"))).perform(replaceText(""))
                }
                assertEquals("", PreferencesHelper.getCustomProxyPassword(context))
            }
        } finally {
            PreferencesHelper.setCustomProxyHost(context, host)
        }
    }

    private companion object {
        const val PLAIN = "custom_proxy_password"
    }
}
