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

    /** Passwords can be tried on it quickly, and without the phone. */
    @Test
    fun aNewLibraryKeepsTheOldLockOnlyIfItIsNeeded() {
        val old = listOf("db_encryption_prefs.xml", "encrypted_auth.xml")
        fun kept() = own.lock.listFiles()!!.single { it.isDirectory }
        for (logins in 1..2) {
            own.end()
            own.begin()
            oldEncrypted()
            repeat(logins) {
                own.restart()
                own.logIn(OLD)
            }
            assertEquals(if (logins == 1) OldLock.KEPT else OldLock.FENCED, keys().old)
            val settings = old.associateWith { File(context.dataDir, "shared_prefs/$it").readBytes() }
            assertTrue(LibraryLock.publish(context, LibraryLock.startNew(context, NEW.toCharArray())))
            runBlocking { LibraryLock.tidying?.join() }
            assertTrue(kept().name, Regex("kept-[0-9a-f]{16}").matches(kept().name))
            if (logins == 1) {
                assertTrue(kept().list()!!.toList().containsAll(old))
                assertEquals(listOf(kept()), LibraryLock.weakFolders(context))
                LibraryLock.answerWeak(listOf(kept()), deletes = false)
                assertEquals("asked once", emptyList<File>(), LibraryLock.weakFolders(context))
                assertTrue(kept().list()!!.toList().containsAll(old + own.file.name))
                LibraryLock.answerWeak(listOf(kept()), deletes = true)
                assertEquals(emptyList<File>(), LibraryLock.keptFolders(context))
            } else {
                assertTrue(kept().list()!!.none { it in old })
                assertEquals(emptyList<File>(), LibraryLock.weakFolders(context))
                // As versions before this have left it
                settings.forEach { (name, bytes) -> File(kept(), name).writeBytes(bytes) }
                own.restart()
                own.logIn(NEW)
                assertTrue(kept().list()!!.none { it in old })
                assertTrue(own.file.name in kept().list()!!)
            }
        }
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

    /** What the old settings are kept for: the new key of the phone does not outlive the process that made it. */
    @Test
    fun theOldSettingsOpenTheLibraryIfThePhoneLosesTheNewKey() {
        for (isEncrypted in listOf(true, false)) {
            own.end()
            own.begin()
            if (isEncrypted) oldEncrypted() else {
                own.makeOld(10, ALL)
                own.oldSettings(null, OLD)
            }
            own.restart()
            own.logIn(OLD)
            val keys = own.keyFile.readBytes()

            own.loseKeys()
            own.restart()
            // Only now it is closed
            val library = own.file.readBytes()
            assertEquals("Not a lost library", Refusal.WRONG_PASSWORD, own.refusal(NEW))
            own.withoutOldSettings { assertEquals(Refusal.KEY_STORE, own.refusal(OLD)) }
            assertArrayEquals(keys, own.keyFile.readBytes())
            if (isEncrypted) assertArrayEquals(library, own.file.readBytes())

            own.opensWith(OLD, isEncrypted, ALL)
            assertEquals("The new lock has to work once more", OldLock.KEPT, keys().old)
            own.opensWith(OLD, isEncrypted, ALL)
            assertEquals(OldLock.FENCED, keys().old)
            own.loseKeys()
            own.restart()
            assertEquals("Now they are worth nothing", Refusal.KEY_STORE, own.refusal(OLD))
        }
    }

    /** The old settings could not be made useless when the password was changed. They must not bring the old one back. */
    @Test
    fun aRetiredPasswordStaysRetiredIfThePhoneLosesTheKey() {
        own.makeOld(10, ALL)
        own.oldSettings(null, OLD)
        own.restart()
        own.logIn(OLD)
        own.restart()
        own.withoutOldSettings { own.changePassword(OLD, NEW) }
        assertTrue(PasswordHashUtil.verifyPassword(OLD, LegacyLock.read(context).passwordHash!!))
        own.loseKeys()
        own.restart()
        assertEquals(Refusal.KEY_STORE, own.refusal(OLD))
        assertEquals(Refusal.KEY_STORE, own.refusal(NEW))
        assertEquals("Nothing was deleted", ALL, own.names())
    }

    /** As above, but the library is encrypted. The old hash knows only the password of before, and must not call the new one wrong. */
    @Test
    fun aNewPasswordIsNotCalledWrongIfThePhoneLosesTheKey() {
        oldEncrypted()
        own.restart()
        own.logIn(OLD)
        own.restart()
        own.withoutOldSettings { own.changePassword(OLD, NEW) }
        assertTrue(PasswordHashUtil.verifyPassword(OLD, LegacyLock.read(context).passwordHash!!))
        own.loseKeys()
        own.restart()
        assertEquals(Refusal.KEY_STORE, own.refusal(NEW))
        assertEquals(Refusal.KEY_STORE, own.refusal(OLD))
    }

    /** What could not be made useless when the password was changed is so after the next login. */
    @Test
    fun retiredSettingsAreFencedLater() {
        for (isEncrypted in listOf(true, false)) {
            own.end()
            own.begin()
            if (isEncrypted) oldEncrypted() else {
                own.makeOld(10, ALL)
                own.oldSettings(null, OLD)
            }
            own.restart()
            own.logIn(OLD)
            own.restart()
            own.withoutOldSettings { own.changePassword(OLD, NEW) }
            assertEquals(OldLock.RETIRED, keys().old)
            own.opensWith(NEW, isEncrypted, ALL)
            assertEquals(OldLock.FENCED, keys().old)
            assertFalse(PasswordHashUtil.verifyPassword(OLD, LegacyLock.read(context).passwordHash!!))
            own.opensWith(NEW, isEncrypted, ALL)
        }
    }

    /** The app is ended between making the old settings useless and storing that. Then the phone loses the new key. */
    @Test
    fun aHalfFenceDoesNotCallTheRightPasswordWrong() {
        for (isEncrypted in listOf(true, false)) {
            own.end()
            own.begin()
            if (isEncrypted) oldEncrypted() else {
                own.makeOld(10, ALL)
                own.oldSettings(null, OLD)
            }
            own.restart()
            own.logIn(OLD)
            own.restart()
            val fenced = own.moments { own.logIn(OLD) }.single { it.name == "fenced" }
            fenced.comeBack { own.loseKeys() }
            assertEquals(OldLock.KEPT, keys().old)
            assertEquals(Refusal.KEY_STORE, own.refusal(OLD))
            assertEquals("The way out", !isEncrypted, LibraryLock.canRemoveLock(context))
            if (!isEncrypted) assertEquals("Nothing was deleted", ALL, own.names())
        }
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

    /** As above, but the phone can't make or use the new lock. Then only the old settings open the library, and must stay. */
    @Test
    fun anOldVersionHasChangedThePasswordAndTheNewLockFails() {
        fun oldVersion(isEncrypted: Boolean, password: String, salt: ByteArray, names: List<String>) {
            LibraryLock.forgetEverything()
            own.clear()
            own.makeOld(10, names)
            if (isEncrypted) own.encryptOld(password, salt = salt)
            own.oldSettings(if (isEncrypted) true else null, password, salt)
        }
        for (isEncrypted in listOf(true, false)) for (fails in listOf("Argon2", "the test of what was stored")) {
            val what = "$isEncrypted $fails"
            own.end()
            own.begin()
            oldVersion(isEncrypted, OLD, own.salt, ALL)
            own.restart()
            own.logIn(OLD)
            val before = own.keyFile.readBytes()
            oldVersion(isEncrypted, NEW, ByteArray(32) { 77 }, ALL + "Z")
            own.restart()
            var runs = 0
            // With a plain library the lock of before is tried first
            if (fails == "Argon2") own.slots { if (isEncrypted || ++runs > 1) throw OutOfMemoryError("For the test") }
            else own.slots(beforeKeystore = {
                if (!own.keyFile.readBytes().contentEquals(before)) throw java.security.GeneralSecurityException("For the test")
            })
            val unlocked = own.logIn(NEW)
            assertNull(what, unlocked.proof.keys)
            assertEquals(what, ALL + "Z", own.names())
            assertArrayEquals(what, before, own.keyFile.readBytes())
            assertEquals(what, OldLock.KEPT, keys().old)
            assertTrue(what, PasswordHashUtil.verifyPassword(NEW, LegacyLock.read(context).passwordHash!!))
            own.realSlots()
            own.opensWith(NEW, isEncrypted, ALL + "Z")
            own.opensWith(NEW, isEncrypted, ALL + "Z")
            assertEquals(what, OldLock.FENCED, keys().old)
        }
    }

    /** Phones with little memory do without a WAL. If 1.8.1 was ended while it wrote, SQLite first has to put back what was there. */
    @Test
    fun aChangeThatWasCutOffIsRolledBack() {
        oldEncrypted()
        val whole = own.file.readBytes()
        val db = net.zetetic.database.sqlcipher.SQLiteDatabase.openOrCreateDatabase(own.file.path, PasswordHashUtil.deriveKey(OLD, own.salt), null, null)
        db.query("PRAGMA journal_mode = TRUNCATE").use { it.moveToFirst() }
        db.query("PRAGMA cache_size = 5").use { it.moveToFirst() }
        db.beginTransaction()
        db.execSQL("DELETE FROM radio_stations")
        db.execSQL("WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < 2000) " +
            "INSERT INTO radio_stations (name, streamUrl) SELECT 'Half ' || i || hex(randomblob(200)), 'http://half.example/' || i FROM n")
        val files = own.files().associate { it.name to it.readBytes() }
        db.endTransaction()
        db.close()
        assertFalse(files.getValue(own.file.name).contentEquals(whole))
        assertTrue(files.getValue("${own.file.name}-journal").let { it.isNotEmpty() && it[0] != 0.toByte() })
        own.clear()
        files.forEach { (name, bytes) -> File(own.file.parentFile, name).writeBytes(bytes) }
        val head = LibraryFile.headOf(own.file)!!
        val key = LegacyLock.fileKey(PasswordHashUtil.deriveKey(OLD, own.salt), head)
        assertThrows("Without it there would be no need for this", android.database.sqlite.SQLiteException::class.java) { CipherFile.opens(own.file, key) }
        own.restart()
        assertEquals(Refusal.WRONG_PASSWORD, own.refusal(NEW))
        assertFalse(own.keyFile.exists())
        own.logIn(OLD)
        assertEquals(ALL, own.names())
        own.opensWith(OLD, true, ALL)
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

    /** The phone has lost the key for good. */
    @Test
    fun unreadableSettingsOfAPlainLibraryCanBeForgotten() {
        fun settings() = context.getSharedPreferences(OldSettings.DATABASE, 0)
        own.makeOld(10, ALL)
        own.startWithUnreadableSettings()
        val old = settings().all
        assertTrue(LibraryLock.canForgetOld(context))
        LibraryLock.setPassword(context, OLD.toCharArray(), forgetsOld = true)
        assertFalse(LibraryLock.canForgetOld(context))
        assertEquals("They are kept", old, settings().all)
        own.restart()
        own.opensWith(OLD, false, ALL)
        own.setEncrypted(OLD, true)
        own.restart()
        own.opensWith(OLD, true, ALL)
    }

    /** Then they are needed, and nobody may forget them. */
    @Test
    fun unreadableSettingsThatALibraryNeedsAreNotForgotten() {
        for (isEncrypted in listOf(true, false)) {
            LibraryLock.forgetEverything()
            own.clear()
            own.makeOld(10, ALL)
            if (isEncrypted) own.encryptOld(OLD) else PreferencesHelper.setAppLockEnabled(context, true)
            own.startWithUnreadableSettings()
            assertEquals(LibraryTrouble.KEY_STORE, LibraryLock.trouble)
            assertFalse(LibraryLock.canForgetOld(context))
            assertThrows(RefusedException::class.java) { LibraryLock.setPassword(context, NEW.toCharArray(), forgetsOld = true) }
            assertFalse(own.keyFile.exists())
            PreferencesHelper.setAppLockEnabled(context, false)
        }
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

    /** The library was replaced, but the key file could not say so. Its new key is only in what was announced. */
    @Test
    fun deletingACopyDoesNotLoseAChangeThatIsNotSettled() {
        own.makeOld(10, listOf("X"))
        own.encryptOld(OLD, to = leftover("encrypted"))
        oldEncrypted()
        own.restart()
        own.logIn(OLD)
        LibraryLock.afterStep = { if (it == "announced") assertTrue(own.lock.setWritable(false)) }
        try {
            assertThrows(RefusedException::class.java) { own.changePassword(OLD, NEW) }
        } finally {
            LibraryLock.afterStep = {}
            own.lock.setWritable(true)
        }
        Leftovers.delete(context, leftover("encrypted"))
        own.opensWith(NEW, true, ALL)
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

    /** With a plain copy beside it, too. Both can still be added afterwards. */
    @Test
    fun noCopyLosesItsKeyWhenTheLibraryIsDecrypted() {
        own.makeOld(10, listOf("X"))
        own.encryptOld(OLD, to = leftover("encrypted"))
        own.makeOld(9, listOf("E"), leftover("decrypted"))
        oldEncrypted()
        own.restart()
        own.logIn(OLD)
        assertNotNull(keys().now.leftover)
        // If the copy can't be converted, nothing is
        val copy = leftover("encrypted").readBytes()
        leftover("encrypted").writeBytes(copy.copyOf().also { for (i in 4096 until it.size) it[i] = (it[i].toInt() xor 0x5a).toByte() })
        assertEquals(Refusal.FAILED, assertThrows(RefusedException::class.java) { own.setEncrypted(OLD, false) }.why)
        assertNotNull(keys().now.leftover)
        leftover("encrypted").writeBytes(copy)
        own.setEncrypted(OLD, false)
        own.setEncrypted(OLD, true)
        own.setEncrypted(OLD, false)
        own.restart()
        assertEquals(listOf("E", "X"), found().flatMap { it.stations }.map { it.name }.sorted())
        own.opensWith(OLD, false, ALL)
    }

    /** The user has added the stations again, without what only the copy knows. */
    @Test
    fun aProxyOrALikeThatOnlyTheCopyHasIsOffered() {
        fun put(name: String, password: String, liked: Boolean = false) = runBlocking {
            val station = OwnLibrary.station(name).copy(isLiked = liked, useProxy = password.isNotEmpty(), proxyType = if (password.isEmpty()) "NONE" else "CUSTOM",
                proxyHost = if (password.isEmpty()) "" else "proxy.example", proxyUsername = if (password.isEmpty()) "" else "user")
            RadioDatabase.getDatabase(context).radioDao().insertStation(com.opensource.i2pradio.data.RadioStationPasswordHelper.withNewPassword(context, station, password))
        }
        own.restart()
        put("A", "secret"); put("B", "secret"); put("C", "", liked = true); put("D", ""); put("E", "secret")
        LibraryLock.forgetEverything()
        assertFalse(LibraryFile.hasOpenJournal(own.file))
        assertTrue(own.file.renameTo(leftover("decrypted")))
        LibraryFile.deleteJournals(own.file)
        own.restart()
        // B has the same login, encrypted in another way, and D has a proxy that the copy does not know
        put("A", ""); put("B", "secret"); put("C", ""); put("D", "secret"); put("E", "other")
        val found = found().single()
        assertEquals(emptyList<String>(), found.stations.map { it.name })
        assertEquals(listOf("A", "E"), found.withSettings.map { it.name }.sorted())
        assertEquals(1, found.liked.size)
        runBlocking { Leftovers.add(context, found) }
        assertFalse(leftover("decrypted").exists())
        assertEquals(listOf("A", "A", "B", "C", "D", "E", "E"), own.names())
        val all = runBlocking { RadioDatabase.getDatabase(context).radioDao().getAllStationsSync() }
        assertEquals(listOf("C"), all.filter { it.isLiked }.map { it.name })
        assertEquals(listOf("", "secret"), all.filter { it.name == "A" }.map { com.opensource.i2pradio.data.RadioStationPasswordHelper.getDecryptedPassword(context, it) }.sorted())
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
