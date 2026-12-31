package com.opensource.i2pradio.utils

import androidx.test.platform.app.InstrumentationRegistry
import com.opensource.i2pradio.data.LibraryException
import com.opensource.i2pradio.data.LibraryTrouble
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.utils.LibraryFile.Kind
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/** The recovery code on a real phone. Whatever happens, one known password or one known code opens the library, and nothing that was revoked does. */
class RecoveryCodeTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val own = OwnLibrary(context)
    private val current = PreferencesHelper.getCurrentStation(context)
    private val copy = File(own.file.path + ".recovery")

    @Before
    fun setUp() {
        own.begin()
        own.restart()
        own.add(*ALL.toTypedArray())
        own.setPassword(OLD)
    }

    @After
    fun tearDown() {
        own.file.parentFile!!.setWritable(true)
        own.end()
        PreferencesHelper.saveCurrentStation(context, current)
    }

    private fun encrypt(code: String?) {
        var isDone = false
        LibraryLock.setEncrypted(context, OLD.toCharArray(), true, code = code) { isDone = true }
        assertTrue(isDone)
    }

    private fun make(password: String = OLD): String = LibraryLock.newCode(context, password.toCharArray()).run {
        LibraryLock.confirmCode(context, this)
        text
    }

    /** @return why not, or null if it did */
    private fun recover(code: String, password: String = NEW): Refusal? = try {
        var isDone = false
        LibraryLock.recover(context, code, password.toCharArray()) { isDone = true }
        assertTrue(isDone)
        null
    } catch (e: RefusedException) {
        e.why
    }

    /** Whether [code] would open the library now. Changes nothing. */
    private fun opens(code: String): Boolean {
        val slot = LibraryLock::class.java.getDeclaredMethod("recoverable", android.content.Context::class.java).apply { isAccessible = true }
            .invoke(LibraryLock, context) as RecoverySlot? ?: return false
        return try {
            CipherFile.opens(own.file, Recovery.open(slot, code))
        } catch (e: RefusedException) {
            assertEquals(Refusal.WRONG_CODE, e.why)
            false
        }
    }

    private fun news() = LibraryLock.news(context)?.what

    /** The lock is gone, as after a tool has restored only the library. */
    private fun loseLock() {
        LibraryLock.forgetEverything()
        own.lock.deleteRecursively()
        LibraryLock.start(context)
        assertEquals(LibraryTrouble.LOCK_LOST, LibraryLock.trouble)
    }

    @Test
    fun aForgottenPasswordIsReplacedWithTheCode() {
        val code = Recovery.newCode()
        encrypt(code)
        own.opensWith(OLD, true, ALL)
        assertEquals(RecoveryNews.What.MADE, news())
        own.restart()
        assertTrue(LibraryLock.offersRecovery(context))
        val before = own.file.readBytes()
        assertNull(recover(code))
        assertFalse(before.contentEquals(own.file.readBytes()))
        assertEquals(RecoveryNews.What.USED, news())
        own.opensWith(NEW, true, ALL)
        assertEquals(Refusal.WRONG_PASSWORD, own.refusal(OLD))
        assertEquals("Told until the user knows it", RecoveryNews.What.USED, news())
        LibraryLock.forgetNews(context, LibraryLock.news(context)!!)
        own.restart()
        assertNull(news())
    }

    /** Also if somebody has kept the files from before. */
    @Test
    fun aCodeWorksOnce() {
        encrypt(null)
        val code = make()
        val keys = own.keyFile.readBytes()
        val beside = copy.readBytes()
        val slot = KeyFile.parse(keys).now.recovery!!
        assertTrue(opens(code))
        assertNull(recover(code))
        own.restart()
        assertFalse(LibraryLock.offersRecovery(context))
        assertNull(LibraryLock.recoveryMade(context))
        assertFalse(copy.exists())
        assertEquals(Refusal.WRONG_CODE, recover(code, OLD))
        assertFalse("The library has another key", CipherFile.opens(own.file, Recovery.open(slot, code)))

        // The old files are put back beside the new library
        LibraryLock.forgetEverything()
        copy.writeBytes(beside)
        own.lock.listFiles()!!.forEach { it.delete() }
        LibraryLock.start(context)
        assertEquals(LibraryTrouble.LOCK_LOST, LibraryLock.trouble)
        assertFalse("It belongs to the library of before", LibraryLock.offersRecovery(context))
        LibraryLock.forgetEverything()
        own.keyFile.writeBytes(keys)
        LibraryLock.start(context)
        assertEquals(LibraryTrouble.MISMATCH, LibraryLock.trouble)
        assertFalse(LibraryLock.offersRecovery(context))
        assertEquals(Refusal.WRONG_CODE, recover(code, OLD))
    }

    @Test
    fun wrongAndMistypedCodesChangeNothing() {
        encrypt(null)
        assertFalse(LibraryLock.offersRecovery(context))
        assertEquals("There is none", Refusal.WRONG_CODE, recover(Recovery.newCode()))
        val code = make()
        own.restart()
        val library = own.file.readBytes()
        val keys = own.keyFile.readBytes()
        val mistyped = code.replaceRange(12, 13, if (code[12] == 'A') "B" else "A")
        for (wrong in listOf(Recovery.newCode(), mistyped, code.dropLast(1), code + code[0], "")) assertEquals(wrong, Refusal.WRONG_CODE, recover(wrong))
        assertEquals(Refusal.TOO_SHORT, recover(code, "7 chars"))
        assertArrayEquals(library, own.file.readBytes())
        assertArrayEquals(keys, own.keyFile.readBytes())
        own.opensWith(OLD, true, ALL)
        // As somebody types it from paper
        assertNull(recover(Recovery.clean(code.lowercase().replace('0', 'o').replace('1', 'l').chunked(4).joinToString(" "))))
        own.opensWith(NEW, true, ALL)
    }

    /** What the code is for, beside a forgotten password. */
    @Test
    fun theCodeHelpsIfThePhoneHasLostItsKey() {
        encrypt(null)
        val code = make()
        own.loseKeys()
        own.restart()
        assertEquals(Refusal.KEY_STORE, own.refusal(OLD))
        assertTrue(LibraryLock.offersRecovery(context))
        assertEquals(Refusal.WRONG_CODE, recover(Recovery.newCode()))
        assertNull(recover(code))
        own.opensWith(NEW, true, ALL)
    }

    @Test
    fun aKeystoreThatDoesNotAnswerLeavesTheCode() {
        encrypt(null)
        val code = make()
        own.restart()
        own.slots(beforeKeystore = { throw java.security.KeyStoreException("not now") })
        assertEquals(Refusal.KEY_STORE, recover(code))
        own.realSlots()
        assertTrue(opens(code))
        own.opensWith(OLD, true, ALL)
        loseLock()
        own.slots(beforeKeystore = { throw java.security.KeyStoreException("not now") })
        assertEquals(Refusal.KEY_STORE, recover(code))
        own.realSlots()
        assertEquals(LibraryTrouble.LOCK_LOST, LibraryLock.trouble)
        assertNull(recover(code))
        own.opensWith(NEW, true, ALL)
    }

    // ===== Changes =====

    @Test
    fun aNewPasswordTakesTheCodeAndCanBringANewOne() {
        encrypt(null)
        val first = make()
        own.changePassword(OLD, NEW)
        assertNull(LibraryLock.recoveryMade(context))
        assertFalse(copy.exists())
        assertFalse(opens(first))
        own.opensWith(NEW, true, ALL)

        val second = make(NEW)
        val third = Recovery.newCode()
        LibraryLock.changePassword(context, NEW.toCharArray(), OLD.toCharArray(), third) {}
        assertEquals(RecoveryNews.What.REPLACED, news())
        assertFalse(opens(second))
        assertTrue(opens(third))
        own.opensWith(OLD, true, ALL)

        own.setEncrypted(OLD, false)
        assertFalse(copy.exists())
        assertNull(LibraryLock.recoveryMade(context))
        assertNull(news())
        assertThrows(IllegalStateException::class.java) { LibraryLock.newCode(context, OLD.toCharArray()) }
        own.opensWith(OLD, false, ALL)
    }

    @Test
    fun onlyThePasswordMakesOrRemovesACodeAndOnlyAConfirmedOneCounts() {
        encrypt(null)
        fun refused(work: () -> Unit) = assertEquals(Refusal.WRONG_PASSWORD, assertThrows(RefusedException::class.java) { work() }.why)
        refused { LibraryLock.newCode(context, NEW.toCharArray()) }
        val first = make()
        val made = LibraryLock.recoveryMade(context)!!
        assertTrue(System.currentTimeMillis() - made in 0..60_000)

        val shown = LibraryLock.newCode(context, OLD.toCharArray())
        assertFalse(opens(shown.text))
        assertTrue("The one before still works", opens(first))
        LibraryLock.confirmCode(context, shown)
        assertEquals(RecoveryNews.What.REPLACED, news())
        assertTrue(opens(shown.text))
        assertFalse(opens(first))

        refused { LibraryLock.removeCode(context, NEW.toCharArray()) }
        assertTrue(opens(shown.text))
        LibraryLock.removeCode(context, OLD.toCharArray())
        assertFalse(LibraryLock.offersRecovery(context))
        assertFalse(copy.exists())

        val late = LibraryLock.newCode(context, OLD.toCharArray())
        own.changePassword(OLD, NEW)
        assertEquals(Refusal.FAILED, assertThrows(RefusedException::class.java) { LibraryLock.confirmCode(context, late) }.why)
        assertFalse(LibraryLock.offersRecovery(context))
        own.opensWith(NEW, true, ALL)
    }

    /** Somebody who knows the password could make a code, copy the files and take the code away again. */
    @Test
    fun aCodeThatIsGoneAgainIsStillTold() {
        encrypt(null)
        make()
        val made = LibraryLock.news(context)!!
        LibraryLock.removeCode(context, OLD.toCharArray())
        own.opensWith(OLD, true, ALL)
        assertEquals(RecoveryNews.What.MADE to made.at, LibraryLock.news(context)!!.run { what to at })
        LibraryLock.forgetNews(context, made)
        own.restart()
        assertNull("Told once", news())

        make()
        LibraryLock.forgetNews(context, LibraryLock.news(context)!!)
        LibraryLock.removeCode(context, OLD.toCharArray())
        assertNull("The user knew of it", news())

        make()
        make()
        own.changePassword(OLD, NEW)
        own.opensWith(NEW, true, ALL)
        assertEquals("Also after a new password", RecoveryNews.What.REPLACED, news())
        own.setEncrypted(NEW, false)
        assertNull(news())
    }

    /** The app dies after any step of anything that has to do with the code. */
    @Test
    fun noInterruptionLeavesALibraryThatNothingOpens() {
        /** @param at the step from which [after] counts */
        fun survives(at: String, steps: List<String>, before: Pair<String, String?>, after: Pair<String, String?>, change: () -> Unit) {
            val moments = own.moments(change)
            assertEquals(steps, moments.drop(1).dropLast(1).map { it.name })
            var isDone = false
            for (moment in moments) {
                if (moment.name == at) isDone = true
                moment.comeBack()
                val (password, code) = if (isDone) after else before
                val (otherPassword, otherCode) = if (isDone) before else after
                assertEquals(moment.name, code != null && LibraryLock.isEncrypted(context), LibraryLock.offersRecovery(context))
                if (code != null) assertTrue(moment.name, opens(code))
                if (otherCode != null && otherCode != code) assertFalse(moment.name, opens(otherCode))
                // At the start it has followed
                assertEquals(moment.name, code != null, copy.exists())
                if (otherPassword != password) assertEquals(moment.name, Refusal.WRONG_PASSWORD, own.refusal(otherPassword))
                own.opensWith(password, LibraryLock.isEncrypted(context), ALL)
            }
        }
        val convert = listOf("copied", "named", "key prepared", "announced", "key file settled", "settled", "recovery")
        val first = Recovery.newCode()
        survives("announced", convert, OLD to null, OLD to first) { encrypt(first) }
        val second = LibraryLock.newCode(context, OLD.toCharArray())
        survives("stored", listOf("stored", "recovery"), OLD to first, OLD to second.text) { LibraryLock.confirmCode(context, second) }
        survives("stored", listOf("stored", "recovery"), OLD to second.text, OLD to null) { LibraryLock.removeCode(context, OLD.toCharArray()) }
        val third = LibraryLock.newCode(context, OLD.toCharArray())
        survives("stored", listOf("stored", "recovery"), OLD to null, OLD to third.text) { LibraryLock.confirmCode(context, third) }
        val fourth = Recovery.newCode()
        survives("announced", convert, OLD to third.text, NEW to fourth) {
            LibraryLock.changePassword(context, OLD.toCharArray(), NEW.toCharArray(), fourth) {}
        }
        survives("announced", convert, NEW to fourth, OLD to null) { assertNull(recover(fourth, OLD)) }
        val fifth = LibraryLock.newCode(context, OLD.toCharArray())
        LibraryLock.confirmCode(context, fifth)
        survives("announced", convert, OLD to fifth.text, NEW to null) { own.changePassword(OLD, NEW) }
        assertTrue(LibraryFile.kindOf(own.file) == Kind.ENCRYPTED)
    }

    // ===== The file beside the library =====

    @Test
    fun theCodeOpensALibraryThatWasRestoredWithoutItsLock() {
        encrypt(null)
        val code = make()
        // Also with a second code that a kill has kept from this copy: then the older one counts, which fits to it
        loseLock()
        assertTrue(LibraryLock.offersRecovery(context))
        assertEquals(Refusal.WRONG_CODE, recover(Recovery.newCode()))
        assertEquals(LibraryTrouble.LOCK_LOST, LibraryLock.trouble)

        val moments = own.moments { assertNull(recover(code)) }
        assertEquals(listOf("restored", "copied", "named", "key prepared", "announced", "key file settled", "settled", "recovery"), moments.drop(1).dropLast(1).map { it.name })
        moments.first().comeBack()
        assertEquals(LibraryTrouble.LOCK_LOST, LibraryLock.trouble)
        assertTrue(opens(code))
        // From the first step on the new password counts, and the code does not
        for (moment in moments.drop(1)) {
            moment.comeBack()
            assertFalse(moment.name, LibraryLock.offersRecovery(context))
            assertFalse(moment.name, copy.exists())
            assertEquals(moment.name, RecoveryNews.What.USED, news())
            own.opensWith(NEW, true, ALL)
        }
    }

    /** The key file is damaged, and so is its backup. */
    @Test
    fun theCodeHelpsIfTheKeyFileIsDamaged() {
        encrypt(null)
        val code = make()
        LibraryLock.forgetEverything()
        own.lock.listFiles()!!.forEach { it.writeText("half") }
        LibraryLock.start(context)
        assertEquals(LibraryTrouble.LOCK_LOST, LibraryLock.trouble)
        assertNull(recover(code))
        own.opensWith(NEW, true, ALL)
    }

    /** Somebody has started the app without the library, and then put it back. The lock is that of the new, empty one. */
    @Test
    fun theCodeOpensALibraryThatWasRestoredOverANewOne() {
        encrypt(null)
        val code = make()
        own.close()
        val files = own.files().associate { it.name to it.readBytes() }
        for (isNewEncrypted in listOf(false, true)) {
            own.end()
            own.begin()
            own.restart()
            own.setPassword(OTHER)
            own.add("Neu")
            if (isNewEncrypted) own.setEncrypted(OTHER, true)
            own.close()
            LibraryLock.forgetEverything()
            own.clear()
            files.forEach { (name, bytes) -> File(own.file.parentFile, name).writeBytes(bytes) }
            LibraryLock.start(context)
            assertEquals(LibraryTrouble.MISMATCH, LibraryLock.trouble)
            assertTrue(copy.exists())
            assertTrue(LibraryLock.offersRecovery(context))
            assertNull(recover(code))
            own.opensWith(NEW, true, ALL)
        }
    }

    /** As the app leaves its lock if it ends before the new library was opened, or if that could not be stored. */
    private fun forgetHead() {
        val store = KeyFileStore(own.lock)
        val keys = (store.read() as KeyFileStore.Found.Valid).keys
        LibraryLock.forgetEverything()
        assertTrue(store.write(keys.following(now = keys.now.copy(head = null))))
    }

    @Test
    fun aLockThatHasNotOpenedAnythingLeavesTheCodeOfARestoredLibrary() {
        encrypt(null)
        val code = make()
        own.close()
        val files = own.files().associate { it.name to it.readBytes() }
        own.restart()
        assertTrue(LibraryLock.publish(context, LibraryLock.startNew(context, OTHER.toCharArray())))
        own.close()
        forgetHead()
        own.clear()
        files.forEach { (name, bytes) -> File(own.file.parentFile, name).writeBytes(bytes) }
        LibraryLock.start(context)
        assertNull(LibraryLock.trouble)
        assertTrue(copy.exists())
        assertTrue(LibraryLock.offersRecovery(context))
        // The lock is that of the library that is gone
        assertThrows(LibraryException::class.java) { LibraryLock.unlock(context, OTHER.toCharArray()) }
        assertTrue(copy.exists())
        assertEquals(Refusal.WRONG_CODE, recover(Recovery.newCode()))
        assertNull(recover(code))
        own.opensWith(NEW, true, ALL)
        assertFalse(copy.exists())
    }

    /** Until the login nobody can tell whose library it is. Then the file beside it follows again. */
    @Test
    fun theCopyWaitsForTheLoginIfTheLockHasNoHead() {
        encrypt(null)
        val code = make()
        val good = copy.readBytes()
        forgetHead()
        copy.writeText("half")
        LibraryLock.start(context)
        assertEquals("half", copy.readText())
        assertFalse(LibraryLock.offersRecovery(context))
        own.opensWith(OLD, true, ALL)
        assertArrayEquals(good, copy.readBytes())
        assertTrue(opens(code))
    }

    @Test
    fun aMissingCopyComesBackAndAnOldOneIsReplaced() {
        encrypt(null)
        make()
        val old = copy.readBytes()
        val code = make()
        val good = copy.readBytes()
        for (bytes in listOf(null, old, "half".toByteArray(), ByteArray(0))) {
            LibraryLock.forgetEverything()
            if (bytes == null) assertTrue(copy.delete()) else copy.writeBytes(bytes)
            LibraryLock.start(context)
            assertArrayEquals(good, copy.readBytes())
            assertTrue(opens(code))
        }
        // Without the lock as well, there is nothing left that could tell the code
        for (bytes in listOf(null, "half".toByteArray())) {
            if (bytes == null) copy.delete() else copy.writeBytes(bytes)
            loseLock()
            assertFalse(LibraryLock.offersRecovery(context))
            assertEquals(Refusal.WRONG_CODE, recover(code))
            assertEquals(LibraryTrouble.LOCK_LOST, LibraryLock.trouble)
        }
        copy.writeBytes(good)
        assertNull(recover(code))
        own.opensWith(NEW, true, ALL)
    }

    /** A lock that was lost is made anew before the library gets another key. If that fails, the new password counts all the same. */
    @Test
    fun withoutRoomTheLibraryIsOpenedAndKeepsItsKey() {
        encrypt(null)
        val code = make()
        own.restart()
        fun withoutRoom(step: String, work: () -> Unit) {
            LibraryLock.afterStep = { if (it == step) assertTrue(own.file.parentFile!!.setWritable(false)) }
            if (step.isEmpty()) assertTrue(own.file.parentFile!!.setWritable(false))
            try { work() } finally {
                LibraryLock.afterStep = {}
                assertTrue(own.file.parentFile!!.setWritable(true))
            }
        }
        withoutRoom("") { assertEquals(Refusal.FAILED, recover(code)) }
        assertTrue("With a lock that works nothing has changed", opens(code))
        own.opensWith(OLD, true, ALL)

        loseLock()
        withoutRoom("restored") { assertNull(recover(code)) }
        own.restart()
        assertFalse(LibraryLock.offersRecovery(context))
        assertFalse(copy.exists())
        assertEquals(RecoveryNews.What.USED, news())
        own.opensWith(NEW, true, ALL)
    }

    /** What is only in the journal when the app ends is not lost either. */
    @Test
    fun whatIsStillInTheJournalIsRecovered() {
        encrypt(null)
        val code = make()
        own.restart()
        own.logIn(OLD)
        own.add("Late")
        val files = own.files().associate { it.name to it.readBytes() }
        assertTrue(files.getValue("${own.file.name}-wal").isNotEmpty())
        LibraryLock.forgetEverything()
        own.clear()
        files.forEach { (name, bytes) -> if (!name.endsWith("-shm")) File(own.file.parentFile, name).writeBytes(bytes) }
        LibraryLock.start(context)
        assertNull(recover(code))
        own.opensWith(NEW, true, (ALL + "Late").sorted())
    }

    @Test
    fun aNewLibraryKeepsTheCopyWithTheOldOne() {
        encrypt(null)
        val code = make()
        own.loseKeys()
        own.restart()
        assertNotNull(own.refusal(OLD))
        assertTrue(LibraryLock.publish(context, LibraryLock.startNew(context, NEW.toCharArray())))
        assertFalse(copy.exists())
        assertFalse(LibraryLock.offersRecovery(context))
        val kept = LibraryLock.keptFolders(context).single()
        val slot = RecoveryFile(File(kept, own.file.name)).read(LibraryFile.headOf(File(kept, own.file.name)))!!
        assertTrue("The code still opens it", CipherFile.opens(File(kept, own.file.name), Recovery.open(slot, code)))
        assertEquals("It is not taken for a copy without encryption", emptyList<File>(), OpenCopies.find(context))
        assertFalse(RadioDatabase.isLocked(context))
    }

    /** Neither the code nor the key stands in any file. */
    @Test
    fun noFileHoldsTheCode() {
        val code = Recovery.newCode()
        encrypt(code)
        val files = context.dataDir.walk().filter { it.isFile && it.length() < 20_000_000 && "/cache/" !in it.path && "/code_cache/" !in it.path }.toList()
        assertTrue(copy in files && own.keyFile in files)
        for (file in files) assertFalse(file.path, String(file.readBytes(), Charsets.ISO_8859_1).contains(code))
    }

    private companion object {
        const val OLD = "das alte Wort"
        const val NEW = "das neue Wort"
        const val OTHER = "ein anderes"
        val ALL = listOf("Eins", "Zwei")
    }
}
