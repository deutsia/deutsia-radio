package com.opensource.i2pradio.ui

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.data.RadioStationPasswordHelper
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
import java.security.KeyStore

private fun forgetProxyPassword() = forget(PasswordEncryptionUtil, "cachedPrefs" to null, "customProxyPassword" to null)

/** The file with the passwords can't be read while [block] runs. */
internal fun withoutReadableProxyPassword(context: Context, block: () -> Unit) {
    val raw = context.getSharedPreferences(OldSettings.PROXY, 0)
    val entries = raw.all
    fun write(all: Map<String, *>) {
        raw.edit().clear().apply { all.forEach { (key, value) -> putString(key, value as String) } }.commit()
        forgetProxyPassword()
    }
    write(mapOf("a damaged file" to "has no keysets"))
    try {
        block()
    } finally {
        ownPasswordFile(context)?.let {
            context.deleteSharedPreferences(it)
            KeyStore.getInstance("AndroidKeyStore").run { load(null); deleteEntry(it) }
        }
        context.getSharedPreferences("DeutsiaRadioPrefs", 0).edit().remove(OWN_FILE).commit()
        write(entries)
    }
}

private const val OWN_FILE = "proxy_passwords_file"

/** The file that has replaced one that can't be read. */
internal fun ownPasswordFile(context: Context): String? = context.getSharedPreferences("DeutsiaRadioPrefs", 0).getString(OWN_FILE, null)

/** The password of the proxy is kept in memory, so a change must not leave the old one there. And it is never lost. */
class ProxyLoginTest {
    private val test = InstrumentationRegistry.getInstrumentation()
    private val context = test.targetContext
    private val before = PreferencesHelper.getCustomProxyPassword(context)

    @After
    fun tearDown() {
        plain().edit().remove(PLAIN).commit()
        PreferencesHelper.setCustomProxyPassword(context, before)
    }

    private fun plain() = context.getSharedPreferences("DeutsiaRadioPrefs", 0)
    private fun restart() = forgetProxyPassword()
    private fun unreadable(block: () -> Unit) = withoutReadableProxyPassword(context, block)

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

    /** Only the user can decide it, and what was there is not deleted. */
    @Test
    fun oneThatCanNeverBeReadCanBeLeftBehind() {
        val station = RadioStation(name = "Behind a proxy", streamUrl = "http://a.example", proxyPassword = PasswordEncryptionUtil.encryptPassword(context, "of a station"))
        assertEquals("of a station", RadioStationPasswordHelper.getPasswordOrNull(context, station))
        assertEquals(PasswordEncryptionUtil.Look.READABLE, PasswordEncryptionUtil.lookAgain(context))
        unreadable {
            val old = context.getSharedPreferences(OldSettings.PROXY, 0).all
            assertFalse(PreferencesHelper.setCustomProxyPassword(context, "new"))
            assertEquals(PasswordEncryptionUtil.Look.UNREADABLE, PasswordEncryptionUtil.lookAgain(context))
            assertNull("Nothing is replaced without a question", ownPasswordFile(context))
            assertFalse("It can come back", RadioStationPasswordHelper.isPasswordLost(context, station))

            assertTrue(PasswordEncryptionUtil.replaceUnreadable(context))
            assertTrue(PreferencesHelper.setCustomProxyPassword(context, "new"))
            val encrypted = PasswordEncryptionUtil.encryptPassword(context, "new too")
            repeat(2) {
                assertEquals("new", PreferencesHelper.getCustomProxyPasswordOrNull(context))
                assertEquals("new too", PasswordEncryptionUtil.decryptPassword(context, encrypted))
                // Not what is stored of it, which would go to the proxy
                assertNull(RadioStationPasswordHelper.getPasswordOrNull(context, station))
                assertTrue(RadioStationPasswordHelper.isPasswordLost(context, station))
                assertEquals("typed", RadioStationPasswordHelper.getPasswordOrNull(context, station.copy(proxyPassword = "typed")))
                restart()
            }
            assertEquals("The old one is kept", old, context.getSharedPreferences(OldSettings.PROXY, 0).all)
            val own = ownPasswordFile(context)
            assertTrue(PasswordEncryptionUtil.replaceUnreadable(context))
            assertEquals("One that can be read is never replaced", own, ownPasswordFile(context))
        }
        assertEquals("of a station", RadioStationPasswordHelper.getPasswordOrNull(context, station))
    }

    /** As after a tool has restored only the library: there is no key, and then one that is new. */
    @Test
    fun oneOfAnotherPhoneIsNeverSent() {
        val station = RadioStation(name = "Behind a proxy", streamUrl = "http://a.example", proxyPassword = PasswordEncryptionUtil.encryptPassword(context, "of a station"))
        withoutStoredPasswords(context) {
            fun isLost() {
                assertNull(RadioStationPasswordHelper.getPasswordOrNull(context, station))
                assertEquals("", RadioStationPasswordHelper.getDecryptedPassword(context, station))
                assertTrue(RadioStationPasswordHelper.isPasswordLost(context, station))
                assertEquals("typed", RadioStationPasswordHelper.getPasswordOrNull(context, station.copy(proxyPassword = "typed")))
            }
            isLost()
            val new = RadioStationPasswordHelper.withNewPassword(context, station, "new")
            assertNull("It needs no file of its own", ownPasswordFile(context))
            assertEquals("new", RadioStationPasswordHelper.getPasswordOrNull(context, new))
            isLost()
        }
        assertEquals("of a station", RadioStationPasswordHelper.getPasswordOrNull(context, station))
    }

    /** With full storage the old ones go on counting. */
    @Test
    fun oneThatCannotBeReplacedStays() = unreadable {
        withoutRoomForSettings(context) { assertFalse(PasswordEncryptionUtil.replaceUnreadable(context)) }
        assertNull(ownPasswordFile(context))
        restart()
        assertNull(PreferencesHelper.getCustomProxyPasswordOrNull(context))
        assertTrue(PasswordEncryptionUtil.replaceUnreadable(context))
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

    private companion object {
        const val PLAIN = "custom_proxy_password"
    }
}
