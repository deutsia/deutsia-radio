package com.opensource.i2pradio.utils

import androidx.test.platform.app.InstrumentationRegistry
import com.opensource.i2pradio.data.LibraryException
import com.opensource.i2pradio.data.LibraryLockedException
import com.opensource.i2pradio.data.LibraryTrouble
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.utils.LibraryFile.Kind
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
import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

/** The lock on a real phone: Argon2, Keystore, SQLCipher and files. The file, its key and the password must fit together whenever the app dies. */
class LibraryLockTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val own = OwnLibrary(context)

    @Before
    fun setUp() {
        own.begin()
        own.restart()
        own.add(*ALL.toTypedArray())
    }

    @After
    fun tearDown() = own.end()

    private fun encrypted() {
        own.setPassword(OLD)
        own.setEncrypted(OLD, true)
    }

    @Test
    fun argon2GivesTheNumbersOfTheStandard() {
        // The reference program: echo -n password | argon2 somesalt -id -t 2 -m 16 -p 1
        val hash = Argon2.stretch("password".toByteArray(), "somesalt".toByteArray(), Cost(65536, 2, 1))
        assertEquals("09316115d5cf24ed5a15a31a3ba326e5cf32edc24702987c02b6566f61913cf7", hash.toHex())
    }

    @Test
    fun encryptsChangesThePasswordAndDecrypts() {
        own.setPassword(OLD)
        own.opensWith(OLD, false, ALL)
        own.setEncrypted(OLD, true)
        own.opensWith(OLD, true, ALL)
        own.changePassword(OLD, NEW)
        own.opensWith(NEW, true, ALL)
        assertEquals(Refusal.WRONG_PASSWORD, own.refusal(OLD))
        own.setEncrypted(NEW, false)
        own.opensWith(NEW, false, ALL)
        own.changePassword(NEW, OLD)
        own.opensWith(OLD, false, ALL)
        assertEquals(Refusal.WRONG_PASSWORD, own.refusal(NEW))
    }

    /** The app dies after any step of any change. */
    @Test
    fun noInterruptionOfAnyChangeLosesAStation() {
        own.setPassword(OLD)
        fun survives(before: Pair<String, Boolean>, after: Pair<String, Boolean>, change: () -> Unit) {
            val moments = own.moments(change)
            assertTrue("${moments.map { it.name }}", moments.map { it.name }.containsAll(listOf("copied", "named", "announced", "settled")))
            var isValid = false
            for (moment in moments) {
                if (moment.name == "announced") {
                    isValid = true
                    // Between the rename and the end of the change
                    moment.comeBack { assertTrue(own.converted.renameTo(own.file)); LibraryFile.deleteJournals(own.file) }
                    own.opensWith(after.first, after.second, ALL)
                }
                moment.comeBack()
                val (password, isEncrypted) = if (isValid) after else before
                own.opensWith(password, isEncrypted, ALL)
                val other = if (isValid) before.first else after.first
                if (other != password) assertEquals(moment.name, Refusal.WRONG_PASSWORD, own.refusal(other))
            }
        }
        survives(OLD to false, OLD to true) { own.setEncrypted(OLD, true) }
        survives(OLD to true, NEW to true) { own.changePassword(OLD, NEW) }
        survives(NEW to true, NEW to false) { own.setEncrypted(NEW, false) }
    }

    /** SQLite would remove the journal of the new library when the query ends, and with it what was written there. */
    @Test
    fun aQueryThatStillRunsIsWaitedFor() {
        own.setPassword(OLD)
        val library = RadioDatabase.getDatabase(context).openHelper.writableDatabase
        fun count(rows: Long): Long {
            val began = System.nanoTime()
            library.query("WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < $rows) SELECT count(*) FROM n").use { it.moveToFirst() }
            return System.nanoTime() - began
        }
        count(1_000)
        val rows = 200_000 * 4_000_000_000 / count(200_000)
        val steps = Collections.synchronizedList(mutableListOf<String>())
        LibraryLock.afterStep = { steps += it }
        val query = thread { count(rows); steps += "the query has ended" }
        Thread.sleep(500)
        own.setEncrypted(OLD, true)
        query.join()
        assertEquals("$steps", "the query has ended", steps.first())
        assertTrue("$steps", "settled" in steps)
        own.opensWith(OLD, true, ALL)
    }

    /** Neither the password nor the files of before open the library after a change of the password. */
    @Test
    fun whatOpenedTheOldLibraryDoesNotOpenTheNewOne() {
        encrypted()
        val before = own.keyFile.readBytes()
        assertArrayEquals(before, File(own.lock, "keys.bak.json").readBytes())
        own.changePassword(OLD, NEW)
        val old = KeyFile.parse(before).now
        val opened = PasswordSlots.of(context).open(old.password!!, OLD.toCharArray())
        assertFalse(CipherFile.opens(own.file, opened.secret))
        assertFalse(own.lock.walk().filter { it.isFile }.any { it.readBytes().contentEquals(before) })
        LibraryLock.forgetEverything()
        own.keyFile.writeBytes(before)
        LibraryLock.start(context)
        assertEquals(LibraryTrouble.MISMATCH, LibraryLock.trouble)
    }

    @Test
    fun everyActionStretchesOnlyAsOftenAsItMust() {
        fun counts(work: () -> Unit): List<Int> {
            val all = listOf(StretchCount.password, StretchCount.cipher, StretchCount.argon2)
            all.forEach { it.set(0) }
            work()
            return all.map { it.get() }
        }
        assertEquals(listOf(0, 0, 1), counts { own.setPassword(OLD) })
        assertEquals(listOf(0, 0, 1), counts { own.setEncrypted(OLD, true) })
        assertEquals(listOf(0, 0, 1), counts { own.logIn(OLD); own.names() })
        assertEquals(listOf(0, 0, 1), counts { assertEquals(Refusal.WRONG_PASSWORD, own.refusal("wrong one")) })
        // More than one connection at once
        assertEquals(listOf(0, 0, 0), counts { List(4) { thread { own.names() } }.forEach(Thread::join) })
        assertEquals(listOf(0, 0, 2), counts { own.changePassword(OLD, NEW) })
        assertEquals(listOf(0, 0, 1), counts { own.setEncrypted(NEW, false) })
        assertEquals(listOf(0, 0, 2), counts { own.changePassword(NEW, OLD) })
        assertEquals(listOf(0, 0, 0), counts { own.restart(); own.names() })
    }

    @Test
    fun passwordsMayHoldAnything() {
        own.setPassword(ODD[0])
        own.setEncrypted(ODD[0], true)
        for ((from, to) in ODD.zipWithNext()) {
            own.changePassword(from, to)
            own.opensWith(to, true, ALL)
        }
    }

    /** Also if Browse is never opened again, and if the app died before they were deleted. */
    @Test
    fun theListsOfTheDirectoriesGoWhenTheLibraryIsEncrypted() {
        val folder = File(context.cacheDir, "directories")
        fun write() { folder.mkdirs(); File(folder, "list").writeText("plain") }
        write()
        own.setPassword(OLD)
        own.restart()
        assertTrue("Without encryption they stay", File(folder, "list").exists())
        own.setEncrypted(OLD, true)
        assertFalse(folder.exists())
        write()
        own.restart()
        assertFalse(folder.exists())
    }

    // ===== Locking =====

    @Test
    fun aLoginThatEndsAfterTheAppWasLeftOpensNothing() {
        encrypted()
        own.restart()
        val unlocked = LibraryLock.unlock(context, OLD.toCharArray())
        LibraryLock.lock(context)
        assertFalse(LibraryLock.publish(context, unlocked))
        assertTrue(RadioDatabase.isLocked(context))
        assertThrows(LibraryLockedException::class.java) { RadioDatabase.getDatabase(context) }

        // Left while the password is being stretched
        val isAsked = CountDownLatch(1)
        val isLeft = CountDownLatch(1)
        val real = PasswordSlots.of(context)
        val slow = PasswordSlots({ password, salt, cost -> isAsked.countDown(); isLeft.await(); Argon2.stretch(password, salt, cost) }, phoneOf(real))
        forget(LibraryLock, "cachedSlots" to slow)
        var late: LibraryLock.Unlocked? = null
        val login = thread { late = LibraryLock.unlock(context, OLD.toCharArray()) }
        isAsked.await()
        LibraryLock.lock(context)
        isLeft.countDown()
        login.join()
        assertFalse(LibraryLock.publish(context, late!!))
        assertTrue(RadioDatabase.isLocked(context))
        forget(LibraryLock, "cachedSlots" to null)
        own.logIn(OLD)
        assertEquals(ALL, own.names())
    }

    private fun phoneOf(slots: PasswordSlots) =
        PasswordSlots::class.java.getDeclaredField("phone").apply { isAccessible = true }.get(slots) as PhoneKeys

    /** Something that still holds the library may ask after it was locked. */
    @Test
    fun aLateQueryMakesNoFileAndOpensNothing() {
        encrypted()
        own.restart()
        own.logIn(OLD)
        val database = RadioDatabase.getDatabase(context)
        LibraryLock.lock(context)
        StretchCount.argon2.set(0)
        for (isThere in listOf(true, false)) {
            if (!isThere) own.clear()
            val before = own.files().map { it.name }
            assertTrue(runCatching { runBlocking { database.radioDao().getAllStationsSync() } }.isFailure)
            assertTrue(runCatching { database.openHelper.writableDatabase }.exceptionOrNull() is LibraryLockedException)
            assertThrows(LibraryLockedException::class.java) { RadioDatabase.getDatabase(context) }
            assertEquals(before, own.files().map { it.name })
        }
        assertEquals(0, StretchCount.argon2.get())
    }

    @Test
    fun nobodyGetsTheLibraryBeforeTheStartIsOver() {
        encrypted()
        val moment = own.moments { own.changePassword(OLD, NEW) }.single { it.name == "announced" }
        var error: Throwable? = null
        moment.comeBack {
            RadioDatabase.withFile {
                val other = thread { error = runCatching { RadioDatabase.getDatabase(context) }.exceptionOrNull() }
                Thread.sleep(500)
                assertTrue("It did not wait", other.isAlive)
                LibraryLock.start(context)
                assertFalse(own.converted.exists())
                other
            }.join()
        }
        assertTrue("$error", error is LibraryLockedException)
        own.opensWith(NEW, true, ALL)
    }

    // ===== What is wrong =====

    /** Every answer, and nothing in the files, says that the library is encrypted: it must not become a plain one in silence. */
    @Test
    fun aMissingLibraryIsMadeAnewEncryptedAndTheUserIsTold() {
        encrypted()
        for (make in listOf({ own.clear() }, { own.clear(); own.file.writeBytes(ByteArray(0)) })) {
            LibraryLock.forgetEverything()
            make()
            own.restart()
            assertTrue(RadioDatabase.isLocked(context))
            assertThrows(LibraryLockedException::class.java) { RadioDatabase.getDatabase(context) }
            own.logIn(OLD)
            assertEquals(LibraryNotice.GONE, LibraryLock.takeNotice())
            assertNull(LibraryLock.takeNotice())
            assertEquals(emptyList<String>(), own.names())
            own.add("New")
            assertEquals(Kind.ENCRYPTED, LibraryFile.kindOf(own.file))
            own.opensWith(OLD, true, listOf("New"))
            assertNull(LibraryLock.takeNotice())
        }
    }

    @Test
    fun aPlainFileInThePlaceOfTheEncryptedOneIsAQuestion() {
        val plain = File(context.cacheDir, "plain")
        RadioDatabase.closeDatabase()
        own.file.copyTo(plain, overwrite = true)
        encrypted()
        fun swap() {
            LibraryLock.forgetEverything()
            own.clear()
            plain.copyTo(own.file)
            own.restart()
            assertTrue(LibraryLock.isEncrypted(context))
            assertThrows(LibraryLockedException::class.java) { RadioDatabase.getDatabase(context) }
            assertEquals(Refusal.WRONG_PASSWORD, own.refusal(NEW))
        }
        swap()
        val asked = LibraryLock.unlock(context, OLD.toCharArray())
        assertTrue(asked.isUndecided)
        assertThrows(LibraryLockedException::class.java) { RadioDatabase.getDatabase(context) }
        // The app is left without an answer: asked again
        own.restart()
        assertTrue(LibraryLock.isEncrypted(context))
        var isDone = false
        LibraryLock.encryptAgain(context, LibraryLock.unlock(context, OLD.toCharArray())) { isDone = true }
        assertTrue(isDone)
        own.opensWith(OLD, true, ALL)

        swap()
        assertTrue(LibraryLock.publish(context, LibraryLock.keepPlain(context, LibraryLock.unlock(context, OLD.toCharArray()))))
        assertEquals(ALL, own.names())
        own.opensWith(OLD, false, ALL)
        plain.delete()
    }

    @Test
    fun withoutTheKeyFileNothingOpensAndNothingIsDeleted() {
        encrypted()
        val library = own.file.readBytes()
        for (damage in listOf<(File) -> Unit>({ it.delete() }, { it.writeText("half") })) {
            val moment = own.Moment("whole")
            LibraryLock.forgetEverything()
            own.lock.listFiles()!!.forEach(damage)
            LibraryLock.start(context)
            assertEquals(LibraryTrouble.LOCK_LOST, LibraryLock.trouble)
            assertTrue(LibraryLock.isEncrypted(context))
            assertFalse(LibraryLock.canRemoveLock(context))
            assertThrows(LibraryException::class.java) { RadioDatabase.getDatabase(context) }
            assertThrows(LibraryException::class.java) { LibraryLock.unlock(context, OLD.toCharArray()) }
            assertArrayEquals(library, own.file.readBytes())
            moment.comeBack()
        }
        own.opensWith(OLD, true, ALL)
    }

    /** Whoever can open the phone may take the lock of a plain library away. */
    @Test
    fun theLockOfAPlainLibraryCanBeRemovedIfItsDataIsLost() {
        own.setPassword(OLD)
        PreferencesHelper.setAppLockEnabled(context, true)
        LibraryLock.forgetEverything()
        assertFalse(LibraryLock.canRemoveLock(context))
        LibraryLock.forgetEverything()
        own.lock.deleteRecursively()
        LibraryLock.start(context)
        assertEquals(LibraryTrouble.LOCK_LOST, LibraryLock.trouble)
        assertTrue(LibraryLock.hasPassword(context))
        assertTrue(LibraryLock.canRemoveLock(context))
        LibraryLock.removeLock(context)
        assertNull(RadioDatabase.trouble)
        assertFalse(LibraryLock.hasPassword(context))
        assertFalse(PreferencesHelper.isAppLockEnabled(context))
        assertEquals(ALL, own.names())
        own.restart()
        assertEquals(ALL, own.names())
    }

    @Test
    fun aNewLibraryKeepsEverythingOfTheOldOne() {
        encrypted()
        val library = own.file.readBytes()
        val keys = own.keyFile.readBytes()
        LibraryLock.forgetEverything()
        own.file.writeBytes(library.copyOf().also { it[0]++ })
        LibraryLock.start(context)
        assertEquals(LibraryTrouble.MISMATCH, LibraryLock.trouble)
        assertThrows(IllegalArgumentException::class.java) { LibraryLock.startNew(context, null) }

        val moments = own.moments {
            assertTrue(LibraryLock.publish(context, LibraryLock.startNew(context, NEW.toCharArray())))
            runBlocking { LibraryLock.tidying?.join() }
        }
        assertEquals(LibraryNotice.NEW, LibraryLock.takeNotice())
        assertEquals(emptyList<String>(), own.names())
        own.add("New")
        own.opensWith(NEW, true, listOf("New"))

        val kept = own.lock.listFiles()!!.single { it.isDirectory }
        assertArrayEquals(keys, File(kept, "keys.json").readBytes())
        val file = File(kept, own.file.name)
        assertEquals(library.size, file.readBytes().size)
        val opened = PasswordSlots.of(context).open(KeyFile.parse(keys).now.password!!, OLD.toCharArray())
        file.writeBytes(library)
        assertTrue("The old library can still be opened", CipherFile.opens(file, opened.secret))

        // Dead between the old library and the new one: the old lock still counts, and the choice comes again
        moments.single { it.name == "moved" }.comeBack()
        assertTrue(LibraryLock.isEncrypted(context))
        own.logIn(OLD)
        assertEquals(LibraryNotice.GONE, LibraryLock.takeNotice())
    }

    // ===== What fails =====

    @Test
    fun aFullStorageChangesNothing() {
        encrypted()
        for (folder in listOf(own.file.parentFile!!, own.lock)) {
            own.restart()
            assertTrue(folder.setWritable(false))
            try {
                for (change in listOf({ own.changePassword(OLD, NEW) }, { own.setEncrypted(OLD, false) })) {
                    assertEquals(Refusal.FAILED, assertThrows(RefusedException::class.java) { change() }.why)
                }
            } finally {
                assertTrue(folder.setWritable(true))
            }
            own.logIn(OLD)
            assertEquals("Without a new start", ALL, own.names())
            own.opensWith(OLD, true, ALL)
        }
        assertEquals(Refusal.WRONG_PASSWORD, own.refusal(NEW))
    }

    @Test
    fun aKeystoreOrAMemoryThatFailsIsNoWrongPassword() {
        encrypted()
        own.restart()
        val keys = own.keyFile.readBytes()
        val phone = phoneOf(PasswordSlots.of(context))
        val dead = object : PhoneKeys {
            override fun make(alias: String) = throw java.security.GeneralSecurityException("For the test")
            override fun hmac(alias: String, data: ByteArray) = throw java.security.GeneralSecurityException("For the test")
        }
        forget(LibraryLock, "cachedSlots" to PasswordSlots(Argon2, dead) {})
        assertEquals(Refusal.KEY_STORE, own.refusal(OLD))
        forget(LibraryLock, "cachedSlots" to PasswordSlots({ _, _, _ -> throw OutOfMemoryError("For the test") }, phone))
        assertEquals(Refusal.NO_MEMORY, own.refusal(OLD))
        forget(LibraryLock, "cachedSlots" to null)
        assertArrayEquals(keys, own.keyFile.readBytes())
        own.opensWith(OLD, true, ALL)
    }

    @Test
    fun aWeakSlotIsMadeStrongerAfterTheLogin() {
        forget(LibraryLock, "cachedSlots" to PasswordSlots(Argon2, phoneOf(PasswordSlots.of(context)), isLowRam = true))
        encrypted()
        assertEquals(PasswordSlots.WEAK, KeyFile.parse(own.keyFile.readBytes()).now.password!!.cost)
        forget(LibraryLock, "cachedSlots" to null)
        own.restart()
        own.logIn(OLD)
        assertEquals(PasswordSlots.STRONG, KeyFile.parse(own.keyFile.readBytes()).now.password!!.cost)
        own.opensWith(OLD, true, ALL)
    }

    private companion object {
        const val OLD = "old password"
        const val NEW = "neues Paßwort"
        val ALL = listOf("A", "B", "C")
        val ODD = listOf("  with spaces  ", "Grüße aus Köln", "🎷🎺 jazz 🥁", "密码密码密码", "quote ' \" \\ $ ;--")
    }
}
