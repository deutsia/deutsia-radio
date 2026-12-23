package com.opensource.i2pradio.utils

import androidx.test.platform.app.InstrumentationRegistry
import com.opensource.i2pradio.data.LibraryLockedException
import com.opensource.i2pradio.data.LibraryTrouble
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.ui.PreferencesHelper
import kotlinx.coroutines.runBlocking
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

/** What versions up to 1.8.1 have left, among it what they leave when they are ended in the middle of a change. */
class UpgradeTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val own = OwnLibrary(context)

    @Before
    fun setUp() = own.begin()

    @After
    fun tearDown() = own.end()

    private fun leftover(name: String) = File("${own.file.path}.$name")
    private fun keys() = KeyFile.parse(own.keyFile.readBytes())
    private fun counts() = listOf(StretchCount.password, StretchCount.cipher, StretchCount.argon2).map { it.getAndSet(0) }

    private fun oldEncrypted(version: Int = 10, password: String = OLD) {
        own.makeOld(version, ALL)
        own.oldSettings(true, password)
        own.encryptOld(password, version = version)
    }

    @Test
    fun withoutAPasswordNothingIsAsked() {
        own.makeOld(10, ALL)
        own.oldSettings(false, null, salt = null)
        own.restart()
        assertFalse(LibraryLock.hasPassword(context))
        assertEquals(ALL, own.names())
        assertEquals(OldLock.NONE, keys().old)
    }

    @Test
    fun theOldPasswordOpensAPlainLibrary() {
        own.makeOld(10, ALL)
        own.oldSettings(null, OLD)
        own.restart()
        assertTrue(LibraryLock.hasPassword(context))
        assertFalse(RadioDatabase.isLocked(context))
        assertEquals("The app lock is a question of the screen", ALL, own.names())
        assertFalse(own.keyFile.exists())
        assertEquals(Refusal.WRONG_PASSWORD, own.refusal(NEW))
        assertFalse(own.keyFile.exists())
        counts()
        own.logIn(OLD)
        assertEquals(listOf(1, 0, 1), counts())
        assertEquals(OldLock.KEPT, keys().old)
        own.opensWith(OLD, false, ALL)
        assertEquals(OldLock.FENCED, keys().old)
        own.changePassword(OLD, NEW)
        own.opensWith(NEW, false, ALL)
    }

    /** All versions of the library that were ever encrypted, and one that lost its number. */
    @Test
    fun theOldPasswordOpensEveryEncryptedLibrary() {
        for (version in listOf(8, 9, 10, 0)) {
            own.end()
            own.begin()
            oldEncrypted(version)
            val before = own.file.readBytes()
            own.restart()
            assertTrue(RadioDatabase.isLocked(context))
            assertThrows(LibraryLockedException::class.java) { RadioDatabase.getDatabase(context) }
            assertEquals(Refusal.WRONG_PASSWORD, own.refusal(NEW))
            assertFalse(own.keyFile.exists())
            assertArrayEquals(before, own.file.readBytes())

            counts()
            var isSame = false
            LibraryLock.afterStep = { if (it == "upgraded") isSame = own.file.readBytes().contentEquals(before) }
            own.logIn(OLD)
            assertTrue("The upgrade has changed the library", isSame)
            assertEquals(listOf(1, 1, 1), counts())
            assertEquals(ALL, own.names())
            own.restart()
            counts()
            own.logIn(OLD)
            assertEquals("Never again", listOf(0, 0, 1), counts())
            assertEquals(ALL, own.names())
        }
    }

    @Test
    fun whatIsOnlyInTheJournalComesAlong() {
        oldEncrypted()
        val key = PasswordHashUtil.deriveKey(OLD, own.salt)
        val db = net.zetetic.database.sqlcipher.SQLiteDatabase.openOrCreateDatabase(own.file.path, key, null, null)
        db.enableWriteAheadLogging()
        db.execSQL("INSERT INTO radio_stations (name, streamUrl) VALUES ('Late', 'http://late.example')")
        val files = own.files().associate { it.name to it.readBytes() }
        assertTrue(files.getValue("${own.file.name}-wal").isNotEmpty())
        db.close()
        own.clear()
        files.forEach { (name, bytes) -> if (!name.endsWith("-shm")) File(own.file.parentFile, name).writeBytes(bytes) }
        own.opensWith(OLD, true, ALL + "Late")
    }

    /** Every version stored the new password before it encrypted the library with it. */
    @Test
    fun aHalfChangedPasswordIsExplained() {
        own.makeOld(10, ALL)
        own.oldSettings(true, NEW)
        own.encryptOld(OLD)
        own.restart()
        assertEquals(Refusal.EARLIER_PASSWORD, own.refusal(NEW))
        assertEquals(Refusal.WRONG_PASSWORD, own.refusal("neither"))
        assertFalse(own.keyFile.exists())
        own.logIn(OLD)
        assertEquals(ALL, own.names())
        own.opensWith(OLD, true, ALL)
    }

    /** 1.8.1 ends itself less than 100 ms after a change of the password. Android 8 and later only write the new salt after that. */
    @Test
    fun aLibraryWhoseKeyAnOldVersionHasLostMakesWayForANewOne() {
        own.makeOld(10, ALL)
        own.oldSettings(true, NEW)
        own.encryptOld(NEW, salt = ByteArray(32) { 99 })
        val lost = own.file.readBytes()
        own.restart()
        assertEquals(Refusal.EARLIER_PASSWORD, own.refusal(NEW))
        assertEquals(Refusal.WRONG_PASSWORD, own.refusal(OLD))
        assertTrue(LibraryLock.needsPasswordForNew(context))
        assertTrue(LibraryLock.publish(context, LibraryLock.startNew(context, NEW.toCharArray())))
        runBlocking { LibraryLock.tidying?.join() }
        own.add("New")
        own.opensWith(NEW, true, listOf("New"))
        val kept = own.lock.listFiles()!!.single { it.isDirectory }.listFiles()!!.associate { it.name to it.readBytes() }
        assertArrayEquals(lost, kept[own.file.name])
        assertTrue(kept.keys.containsAll(listOf("db_encryption_prefs.xml", "encrypted_auth.xml")))
    }

    @Test
    fun noInterruptionOfTheUpgradeLosesAStation() {
        oldEncrypted()
        own.restart()
        val upgrade = own.moments { own.logIn(OLD) }
        assertTrue(upgrade.any { it.name == "upgraded" })
        for (moment in upgrade) {
            moment.comeBack()
            // In a later process, so this one fences
            val fence = own.moments { own.logIn(OLD) }
            assertEquals(moment.name != "before", fence.any { it.name == "fenced" })
            for (later in fence) {
                later.comeBack()
                own.opensWith(OLD, true, ALL)
                assertEquals(Refusal.WRONG_PASSWORD, own.refusal(NEW))
            }
        }
    }

    /** Before the fence the old settings still open it, if the key file is gone. After it they are worth nothing. */
    @Test
    fun theOldSettingsOnlyCountUntilTheNewLockHasWorked() {
        oldEncrypted()
        own.restart()
        own.logIn(OLD)
        LibraryLock.forgetEverything()
        own.lock.deleteRecursively()
        own.opensWith(OLD, true, ALL)
        own.opensWith(OLD, true, ALL)
        assertEquals(OldLock.FENCED, keys().old)
        val old = LegacyLock.read(context)
        assertTrue("An old version must not take it for a plain one", old.isEncrypted)
        assertFalse(PasswordHashUtil.verifyPassword(OLD, old.passwordHash!!))
        assertFalse(own.salt.contentEquals(old.salt))
        LibraryLock.forgetEverything()
        own.lock.deleteRecursively()
        LibraryLock.start(context)
        assertEquals(LibraryTrouble.LOCK_LOST, LibraryLock.trouble)
    }

    /** Somebody goes back to 1.8.1, changes the password there and updates again. */
    @Test
    fun aPasswordThatAnOldVersionHasChangedCounts() {
        oldEncrypted()
        own.restart()
        own.logIn(OLD)
        LibraryLock.forgetEverything()
        // As that version does it
        own.clear()
        own.makeOld(10, ALL + "Z")
        val salt = ByteArray(32) { 77 }
        own.encryptOld(NEW, salt = salt)
        own.oldSettings(true, NEW, salt)
        own.restart()
        assertNull(LibraryLock.trouble)
        assertEquals(Refusal.WRONG_PASSWORD, own.refusal(OLD))
        own.logIn(NEW)
        own.opensWith(NEW, true, ALL + "Z")
    }

    @Test
    fun aPlainPasswordThatAnOldVersionHasChangedCounts() {
        own.makeOld(10, ALL)
        own.oldSettings(null, OLD)
        own.restart()
        own.logIn(OLD)
        LibraryLock.forgetEverything()
        own.oldSettings(null, NEW)
        own.opensWith(NEW, false, ALL)
    }

    @Test
    fun theFlagSaysEncryptedAndTheFileIsPlain() {
        own.makeOld(10, ALL)
        own.oldSettings(true, OLD)
        own.restart()
        assertTrue(RadioDatabase.isLocked(context))
        assertEquals(Refusal.WRONG_PASSWORD, own.refusal(NEW))
        val asked = LibraryLock.unlock(context, OLD.toCharArray())
        assertTrue(asked.isUndecided)
        assertTrue(LibraryLock.publish(context, LibraryLock.keepPlain(context, asked)))
        assertEquals(ALL, own.names())
        own.opensWith(OLD, false, ALL)
    }

    @Test
    fun unreadableOldSettingsShutOnlyWhatNeedsThem() {
        fun unreadable() = context.getSharedPreferences(OldSettings.DATABASE, 0).edit().clear().putString("a damaged file", "has no keysets").commit()
        own.makeOld(10, ALL)
        unreadable()
        own.restart()
        assertEquals(ALL, own.names())
        assertFalse("The next start tries again", own.keyFile.exists())

        PreferencesHelper.setAppLockEnabled(context, true)
        own.restart()
        assertEquals(LibraryTrouble.KEY_STORE, LibraryLock.trouble)
        assertTrue(LibraryLock.canRemoveLock(context))
        PreferencesHelper.setAppLockEnabled(context, false)

        LibraryLock.forgetEverything()
        own.encryptOld(OLD)
        val before = own.file.readBytes()
        own.restart()
        assertEquals(LibraryTrouble.KEY_STORE, LibraryLock.trouble)
        assertFalse(LibraryLock.canRemoveLock(context))
        assertArrayEquals(before, own.file.readBytes())
        assertFalse(own.keyFile.exists())
    }

    /** It would be lost whether the app had a password. */
    @Test
    fun noPasswordIsSetWithUnreadableSettings() {
        own.makeOld(10, ALL)
        context.getSharedPreferences(OldSettings.DATABASE, 0).edit().clear().putString("a damaged file", "has no keysets").commit()
        own.restart()
        assertEquals(Refusal.KEY_STORE, assertThrows(RefusedException::class.java) { own.setPassword(OLD) }.why)
        assertFalse(LibraryLock.hasPassword(context))
        assertEquals(ALL, own.names())
    }

    /** The app ended between the two keysets. Nothing else was in the file yet. */
    @Test
    fun settingsWithOnlyOneKeysetAreNone() {
        own.makeOld(10, ALL)
        context.getSharedPreferences(OldSettings.DATABASE, 0).edit().clear()
            .putString("__androidx_security_crypto_encrypted_prefs_key_keyset__", "12ab").commit()
        own.restart()
        assertEquals(ALL, own.names())
        own.setPassword(OLD)
        own.setEncrypted(OLD, true)
        own.opensWith(OLD, true, ALL)
    }

    // ===== Leftovers without a library =====

    @Test
    fun aLibraryThatWasOnlyRenamedNoMoreComesBack() {
        // Decrypting: the flag is cleared last
        own.makeOld(10, ALL, leftover("decrypted"))
        own.oldSettings(true, OLD)
        own.restart()
        assertEquals(Refusal.WRONG_PASSWORD, own.refusal(NEW))
        own.logIn(OLD)
        own.opensWith(OLD, false, ALL)
    }

    @Test
    fun anEncryptedCopyTakesThePlaceOfTheLibrary() {
        for (name in listOf("encrypted", "rekeyed")) {
            own.end()
            own.begin()
            own.makeOld(10, ALL)
            own.oldSettings(true, OLD)
            own.encryptOld(OLD, to = leftover(name))
            File("${own.file.path}-wal").writeText("of the one that is gone")
            own.restart()
            assertEquals(Refusal.WRONG_PASSWORD, own.refusal(NEW))
            own.logIn(OLD)
            assertNull(LibraryLock.takeNotice())
            own.opensWith(OLD, true, ALL)
        }
    }

    /** 1.8.1 stored the salt of a new password last. If it was ended before, nobody has the key. */
    @Test
    fun aCopyThatNobodyCanOpenIsKept() {
        own.makeOld(10, ALL)
        own.oldSettings(true, NEW)
        own.encryptOld(NEW, to = leftover("rekeyed"), salt = ByteArray(32) { 99 })
        val copy = leftover("rekeyed").readBytes()
        own.restart()
        own.logIn(NEW)
        assertEquals(LibraryNotice.GONE_WITH_COPY, LibraryLock.takeNotice())
        assertEquals(emptyList<String>(), own.names())
        assertEquals(emptyList<Any>(), runBlocking { Leftovers.find(context) })
        assertArrayEquals(copy, leftover("rekeyed").readBytes())
        own.opensWith(NEW, true, emptyList())
    }

    // ===== Leftovers beside a library =====

    private fun found() = runBlocking { Leftovers.find(context) }

    @Test
    fun whatACopyHoldsCanBeAdded() {
        // The app was opened again after the end, and made an empty library
        own.makeOld(10, ALL)
        own.encryptOld(OLD, to = leftover("encrypted"))
        own.makeOld(10, listOf("B", "D"))
        own.encryptOld(OLD)
        own.makeOld(9, listOf("E"), leftover("decrypted"))
        own.oldSettings(true, OLD)
        own.restart()
        own.logIn(OLD)
        own.restart()
        own.logIn(OLD)
        // The key of the copy survives a new password, and the fence
        own.changePassword(OLD, NEW)
        own.restart()
        own.logIn(NEW)
        val found = found().associateBy { it.file.name.substringAfterLast('.') }
        assertEquals(listOf("A", "C"), found.getValue("encrypted").stations.map { it.name }.sorted())
        assertEquals(listOf("E"), found.getValue("decrypted").stations.map { it.name })
        runBlocking { Leftovers.add(context, found.getValue("encrypted")) }
        assertFalse(leftover("encrypted").exists())
        assertNull(keys().now.leftover)
        runBlocking { Leftovers.delete(context, leftover("decrypted")) }
        assertEquals(emptyList<Any>(), found())
        own.opensWith(NEW, true, listOf("A", "B", "C", "D"))
        assertEquals(1, own.files().size)
    }

    @Test
    fun aCopyWithNothingNewGoesByItself() {
        own.makeOld(10, ALL)
        own.oldSettings(false, null, null)
        own.makeOld(10, listOf("B"), leftover("decrypted"))
        own.restart()
        assertEquals(emptyList<Any>(), found())
        assertFalse(leftover("decrypted").exists())
        assertEquals(ALL, own.names())
    }

    @Test
    fun aCopyStaysReadableWhenTheLibraryIsDecrypted() {
        own.makeOld(10, listOf("X"))
        own.encryptOld(OLD, to = leftover("rekeyed"))
        oldEncrypted()
        own.restart()
        own.logIn(OLD)
        assertNotNull(keys().now.leftover)
        own.setEncrypted(OLD, false)
        own.restart()
        assertEquals(listOf("X"), found().single().stations.map { it.name })
    }

    // ===== Builds between 1.8.1 and the key file =====

    @Test
    fun aChangeThatSuchABuildHasBegunIsCompleted() {
        for (isRenamed in listOf(false, true)) {
            own.end()
            own.begin()
            own.makeOld(10, ALL)
            own.oldSettings(true, OLD)
            own.encryptOld(NEW, to = if (isRenamed) own.file else own.converted, salt = ByteArray(32) { 42 })
            if (!isRenamed) { own.makeOld(10, ALL); own.encryptOld(OLD) }
            OldSettings.openOrCreate(context, OldSettings.DATABASE).edit().putBoolean("pending_conversion", true)
                .putString("pending_salt", ByteArray(32) { 42 }.toHex())
                .putString("pending_password_hash", PasswordHashUtil.hashPassword(NEW)).commit()
            own.opensWith(NEW, true, ALL)
        }
    }

    private companion object {
        const val OLD = "old password"
        const val NEW = "neues Paßwort"
        val ALL = listOf("A", "B", "C")
    }
}
