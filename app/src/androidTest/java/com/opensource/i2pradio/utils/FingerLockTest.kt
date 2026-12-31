package com.opensource.i2pradio.utils

import android.security.keystore.KeyPermanentlyInvalidatedException
import androidx.test.platform.app.InstrumentationRegistry
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.ui.PreferencesHelper
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.security.KeyStoreException

/** What a finger opens and when it stops, whatever happens in between. The sensor is only imitated here: see FingerTest for the one of the phone. */
class FingerLockTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val own = OwnLibrary(context)
    private val current = PreferencesHelper.getCurrentStation(context)
    private val before = listOf(PreferencesHelper.isAppLockEnabled(context), PreferencesHelper.isBiometricEnabled(context))
    private val fake = FakeFingers()

    @Before
    fun setUp() {
        own.begin()
        LibraryLock.fingers = fake
        own.restart()
        own.add(*ALL.toTypedArray())
        own.setPassword(OLD)
    }

    @After
    fun tearDown() {
        own.lock.setWritable(true)
        own.end()
        PreferencesHelper.setAppLockEnabled(context, before[0])
        PreferencesHelper.setBiometricEnabled(context, before[1])
        PreferencesHelper.saveCurrentStation(context, current)
    }

    private fun turnOn(password: String = OLD) = LibraryLock.newFinger(context, password.toCharArray()).let { LibraryLock.confirmFinger(context, it, it.cipher) }

    /** Of the slot that is on the disk. */
    private fun stored(): FingerSlot? = KeyFile.parse(own.keyFile.readBytes()).now.finger

    private fun cipher() = (LibraryLock.fingerKey(context) as FingerKey.Ready).cipher

    private fun logIn() {
        val unlocked = LibraryLock.unlock(context, cipher(), LibraryLock.moment)
        assertTrue(LibraryLock.publish(context, unlocked))
        runBlocking { LibraryLock.tidying?.join() }
    }

    private fun opensWithFinger() {
        own.restart()
        assertTrue(RadioDatabase.isLocked(context))
        logIn()
        assertEquals(ALL, own.names())
        LibraryLock.lock(context)
        own.close()
    }

    private fun refused(why: Refusal, work: () -> Unit) = assertEquals(why, assertThrows(RefusedException::class.java) { work() }.why)

    @Test
    fun aFingerOpensTheLibraryAndThePasswordStillDoes() {
        own.setEncrypted(OLD, true)
        assertFalse("It is off until somebody turns it on", LibraryLock.asksFinger(context))
        assertNull(LibraryLock.fingerKey(context))
        turnOn()
        assertTrue(LibraryLock.hasFinger.value)
        val runs = StretchCount.argon2.get()
        repeat(2) { opensWithFinger() }
        assertEquals("Nothing is stretched", runs, StretchCount.argon2.get())
        own.opensWith(OLD, true, ALL)
        opensWithFinger()
        val text = String(own.keyFile.readBytes())
        assertTrue(text.contains("\"biometric\""))
        assertEquals(listOf(stored()!!.alias), fake.aliases())
    }

    @Test
    fun onlyThePasswordTurnsItOn() {
        PreferencesHelper.setAppLockEnabled(context, true)
        PreferencesHelper.setBiometricEnabled(context, true)
        own.setEncrypted(OLD, true)
        own.restart()
        assertFalse("The setting for the screen", LibraryLock.asksFinger(context))
        assertTrue("But the user is asked", LibraryLock.offersFinger(context))
        LibraryLock.forgetOffer(context)
        own.restart()
        assertFalse(LibraryLock.offersFinger(context))

        refused(Refusal.WRONG_PASSWORD) { LibraryLock.newFinger(context, NEW.toCharArray()) }
        assertEquals(emptyList<String>(), fake.aliases())
        val new = LibraryLock.newFinger(context, OLD.toCharArray())
        assertFalse("Not before the finger", LibraryLock.asksFinger(context))
        LibraryLock.discardFinger(new)
        assertTrue(new.secret.all { it == 0.toByte() })
        assertEquals(emptyList<String>(), fake.aliases())
        assertFalse(LibraryLock.hasFinger.value)
        own.opensWith(OLD, true, ALL)
    }

    @Test
    fun aPlainLibraryHasNoKeyForAFinger() {
        assertThrows(IllegalStateException::class.java) { LibraryLock.newFinger(context, OLD.toCharArray()) }
        own.setEncrypted(OLD, true)
        turnOn()
        own.setEncrypted(OLD, false)
        assertFalse(LibraryLock.hasFinger.value)
        assertEquals(emptyList<String>(), fake.aliases())
        own.opensWith(OLD, false, ALL)
    }

    /** The app dies after any step of anything that has to do with it. */
    @Test
    fun noInterruptionLeavesALibraryThatThePasswordDoesNotOpen() {
        val convert = listOf("copied", "named", "key prepared", "announced", "key file settled", "settled", "recovery")
        /** @param at the step from which on [hasIt] and [password] count */
        fun survives(what: String, at: String, steps: List<String>, hadIt: Boolean, hasIt: Boolean, password: String = OLD, change: () -> Unit) {
            val was = stored()?.alias
            val moments = own.moments(change)
            assertEquals(what, steps, moments.drop(1).dropLast(1).map { it.name })
            var isDone = false
            var last: String? = null
            for (moment in moments) {
                if (moment.name == at) isDone = true
                moment.comeBack()
                val name = "$what, ${moment.name}"
                last = stored()?.alias
                assertEquals(name, if (isDone) hasIt else hadIt, last != null)
                if (isDone && hasIt) assertFalse(name, last == was)
                if (last != null) opensWithFinger() else assertNull(name, LibraryLock.fingerKey(context))
                own.opensWith(if (isDone) password else OLD, LibraryLock.isEncrypted(context), ALL)
                assertEquals("$name: no key without a slot", listOfNotNull(last), fake.aliases())
                assertEquals(name, last, stored()?.alias)
            }
        }
        own.setEncrypted(OLD, true)
        survives("on", "stored", listOf("made", "stored"), hadIt = false, hasIt = true) { turnOn() }
        survives("on again", "stored", listOf("made", "stored", "deleted"), hadIt = true, hasIt = true) { turnOn() }
        survives("off", "stored", listOf("stored", "deleted"), hadIt = true, hasIt = false) { LibraryLock.removeFinger(context) }
        turnOn()
        survives("new password", "announced", convert, hadIt = true, hasIt = false, NEW) { own.changePassword(OLD, NEW) }
        assertTrue(LibraryLock.offersFinger(context))
        own.changePassword(NEW, OLD)
        turnOn()
        assertFalse(LibraryLock.offersFinger(context))
        val decrypt = listOf("pictures out", "settings out", "copied", "named", "announced", "key file settled", "settled", "recovery", "pictures pointed out", "rows gone")
        survives("decrypted", "announced", decrypt, hadIt = true, hasIt = false) { own.setEncrypted(OLD, false) }
    }

    /** Another finger was added to the phone, or its lock was taken away. */
    @Test
    fun aLostKeyIsOnlyTakenAwayWithThePassword() {
        own.setEncrypted(OLD, true)
        val code = LibraryLock.newCode(context, OLD.toCharArray())
        LibraryLock.confirmCode(context, code)
        for (lose in listOf({ fake.trouble = KeyPermanentlyInvalidatedException() }, { fake.keys.clear() })) {
            turnOn()
            own.restart()
            lose()
            val whole = own.keyFile.readBytes()
            repeat(2) {
                assertTrue(LibraryLock.fingerKey(context) is FingerKey.Gone)
                own.restart()
            }
            assertArrayEquals("Nobody has logged in", whole, own.keyFile.readBytes())
            own.opensWith(OLD, true, ALL)
            assertNull(stored())
            assertFalse(LibraryLock.asksFinger(context))
            assertFalse("The user was told at the login", LibraryLock.offersFinger(context))
            assertEquals("Only this way in is gone", code.slot.made, LibraryLock.recoveryMade(context))
            fake.trouble = null
            own.restart()
            assertNull("It does not come back", LibraryLock.fingerKey(context))
        }
    }

    @Test
    fun aKeystoreThatDoesNotAnswerChangesNothing() {
        own.setEncrypted(OLD, true)
        turnOn()
        own.restart()
        fake.trouble = KeyStoreException("not now")
        assertTrue(LibraryLock.fingerKey(context) is FingerKey.Silent)
        own.opensWith(OLD, true, ALL)
        fake.trouble = null
        opensWithFinger()

        own.logIn(OLD)
        val keys = own.keyFile.readBytes()
        fake.trouble = KeyStoreException("not now")
        refused(Refusal.FINGER) { LibraryLock.newFinger(context, OLD.toCharArray()) }
        assertArrayEquals(keys, own.keyFile.readBytes())
        fake.trouble = null
        opensWithFinger()
    }

    /** The app was left after the finger was recognized and before the library was open. */
    @Test
    fun whoeverLeavesHasToShowTheFingerAgain() {
        own.setEncrypted(OLD, true)
        turnOn()
        own.restart()
        val cipher = cipher()
        val since = LibraryLock.moment
        LibraryLock.lock(context)
        val late = LibraryLock.unlock(context, cipher, since)
        assertFalse(LibraryLock.publish(context, late))
        assertTrue(RadioDatabase.isLocked(context))
        val second = LibraryLock.unlock(context, cipher(), LibraryLock.moment)
        LibraryLock.lock(context)
        assertFalse(LibraryLock.publish(context, second))
        assertTrue(RadioDatabase.isLocked(context))
        assertTrue(RadioDatabase.awaitRelease(own.file))
        opensWithFinger()
    }

    @Test
    fun aKeyThatCameTooLateIsNotStored() {
        own.setEncrypted(OLD, true)
        val late = LibraryLock.newFinger(context, OLD.toCharArray())
        own.changePassword(OLD, NEW)
        refused(Refusal.FAILED) { LibraryLock.confirmFinger(context, late, late.cipher) }
        assertNull(stored())
        assertEquals(emptyList<String>(), fake.aliases())
        own.opensWith(NEW, true, ALL)
        // The key of before opens nothing: the library has another one
        turnOn(NEW)
        val old = own.keyFile.readBytes()
        own.changePassword(NEW, OLD)
        LibraryLock.forgetEverything()
        own.keyFile.writeBytes(old)
        LibraryLock.start(context)
        assertFalse(LibraryLock.asksFinger(context))
    }

    /** Then nobody can tell whose library it will be. */
    @Test
    fun noFingerIsAskedForIfTheLibraryIsAnotherOne() {
        own.setEncrypted(OLD, true)
        turnOn()
        own.close()
        val whole = own.file.readBytes()
        own.restart()
        assertTrue(LibraryLock.asksFinger(context))
        own.clear()
        own.restart()
        assertFalse(LibraryLock.asksFinger(context))
        own.file.writeBytes(whole.copyOf().also { it[0] = (it[0] + 1).toByte() })
        own.restart()
        assertFalse(LibraryLock.asksFinger(context))
        own.file.writeBytes(whole)
        opensWithFinger()
    }

    @Test
    fun itCanBeTurnedOffWithoutRoomOnTheDisk() {
        own.setEncrypted(OLD, true)
        turnOn()
        assertTrue(own.lock.setWritable(false))
        LibraryLock.removeFinger(context)
        assertFalse(LibraryLock.hasFinger.value)
        assertEquals(emptyList<String>(), fake.aliases())
        own.lock.setWritable(true)
        own.restart()
        assertTrue("The slot is still there, but nothing opens it", LibraryLock.fingerKey(context) is FingerKey.Gone)
        own.opensWith(OLD, true, ALL)
        assertNull(stored())
    }

    @Test
    fun theRecoveryCodeEndsIt() {
        own.setEncrypted(OLD, true)
        val code = LibraryLock.newCode(context, OLD.toCharArray())
        LibraryLock.confirmCode(context, code)
        turnOn()
        own.restart()
        var isDone = false
        LibraryLock.recover(context, code.text, NEW.toCharArray()) { isDone = true }
        assertTrue(isDone)
        assertNull(stored())
        assertEquals(emptyList<String>(), fake.aliases())
        assertTrue(LibraryLock.offersFinger(context))
        own.opensWith(NEW, true, ALL)
    }

    /**
     * The converted library is in its place, but the disk was full when the key file should say so. The new key is only in what was
     * announced, and turning off the finger, which needs no password, must not lose that.
     */
    @Test
    fun turningItOffDoesNotLoseAChangeThatIsNotSettled() {
        for (encrypts in listOf(true, false)) for (isFullStill in listOf(false, true)) {
            val name = "encrypts: $encrypts, still full: $isFullStill"
            own.setEncrypted(OLD, true)
            turnOn()
            LibraryLock.afterStep = { if (it == "announced") assertTrue(own.lock.setWritable(false)) }
            refused(Refusal.FAILED) { if (encrypts) own.changePassword(OLD, NEW) else own.setEncrypted(OLD, false) }
            LibraryLock.afterStep = {}
            assertEquals(name, encrypts, LibraryFile.kindOf(own.file) == LibraryFile.Kind.ENCRYPTED)
            if (!isFullStill) own.lock.setWritable(true)
            assertTrue("The switch is still on", LibraryLock.hasFinger.value)
            val whole = own.keyFile.readBytes()
            val aliases = fake.aliases()
            repeat(2) { refused(Refusal.FAILED) { LibraryLock.removeFinger(context) } }
            assertArrayEquals(name, whole, own.keyFile.readBytes())
            assertEquals("Nothing was half done", aliases, fake.aliases())
            own.lock.setWritable(true)

            own.opensWith(if (encrypts) NEW else OLD, encrypts, ALL)
            assertNull(name, stored())
            assertFalse(LibraryLock.hasFinger.value)
            assertEquals(name, emptyList<String>(), fake.aliases())
            if (encrypts) {
                own.changePassword(NEW, OLD)
                own.setEncrypted(OLD, false)
            }
        }
    }

    private fun oldLock() = KeyFile.parse(own.keyFile.readBytes()).old

    /** As 1.8.1 has left it, after the first login and with a finger in the same process. */
    private fun upgradeAndTurnOn() {
        own.end()
        own.begin()
        LibraryLock.fingers = fake
        own.makeOld(10, ALL)
        own.encryptOld(OLD)
        own.oldSettings(true, OLD)
        own.restart()
        own.logIn(OLD)
        turnOn()
        LibraryLock.lock(context)
        assertFalse("In this process the password would end nothing", LibraryLock.wantsPasswordFirst(context))
        logIn()
        assertEquals("A finger says nothing about the lock of the password", OldLock.KEPT, oldLock())
        LibraryLock.lock(context)
        own.close()
    }

    /** Whoever only uses the finger would keep the weak lock of 1.8.1 for good. */
    @Test
    fun afterAnUpgradeThePasswordComesOnceMoreBeforeTheFinger() {
        upgradeAndTurnOn()
        repeat(2) {
            own.restart()
            assertTrue(LibraryLock.hasFinger.value)
            assertFalse(LibraryLock.asksFinger(context))
            assertTrue(LibraryLock.wantsPasswordFirst(context))
            assertNull(LibraryLock.fingerKey(context))
        }
        own.opensWith(OLD, true, ALL)
        assertEquals(OldLock.FENCED, oldLock())
        assertFalse(LibraryLock.wantsPasswordFirst(context))
        opensWithFinger()
        assertFalse(PasswordHashUtil.verifyPassword(OLD, LegacyLock.read(context).passwordHash!!))
    }

    /** The finger must not wait for ever for settings that can't be made useless. */
    @Test
    fun oldSettingsThatCannotBeWrittenDoNotKeepTheFingerOut() {
        upgradeAndTurnOn()
        own.withoutOldSettings {
            own.opensWith(OLD, true, ALL)
            assertEquals(OldLock.RETIRED, oldLock())
            opensWithFinger()
        }
        own.opensWith(OLD, true, ALL)
        assertEquals(OldLock.FENCED, oldLock())
        opensWithFinger()
    }

    private companion object {
        const val OLD = "invented password"
        const val NEW = "another invented one"
        val ALL = listOf("Abendwelle", "Jazz", "Zebra")
    }
}
