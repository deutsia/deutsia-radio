package com.opensource.i2pradio.utils

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import net.zetetic.database.sqlcipher.SQLiteDatabase
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** The file, its key and the app password must fit together whenever the app dies. */
@RunWith(AndroidJUnit4::class)
class DatabaseConversionTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val file = context.getDatabasePath(DB)
    private val copy = File("$file.converted")
    /** What the copy is called while it is written. */
    private val unfinished = File("$file.converting")

    @Before
    fun setUp() {
        // The settings are those of the installed app
        assumeFalse(BiometricAuthManager.hasPassword(context))
        assumeFalse(DatabaseEncryptionManager.isDatabaseEncryptionEnabled(context))
        DatabaseEncryptionManager.initializeSQLCipher(context)
        deleteFiles()
        file.parentFile!!.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(file.path, "", null, null).run {
            rawExecSQL("CREATE TABLE stations (name TEXT)")
            rawExecSQL("INSERT INTO stations VALUES ('one'), ('two')")
            version = 7
            close()
        }
        BiometricAuthManager.setPassword(context, OLD)
        isPrepared = true
    }

    private var isPrepared = false

    @After
    fun tearDown() {
        if (!isPrepared) return
        if (DatabaseEncryptionManager.isDatabaseEncryptionEnabled(context)) convert(password(), null)
        BiometricAuthManager.clearPassword(context)
        // Wait until it is on the disk: the process ends after the last test, and the next run would skip these
        assertTrue(context.getSharedPreferences("encrypted_auth", 0).edit().commit())
        deleteFiles()
    }

    private fun deleteFiles() {
        file.parentFile!!.listFiles()?.filter { it.name.startsWith(DB) }?.forEach { it.deleteRecursively() }
    }

    private fun password() = listOf(OLD, NEW).single { BiometricAuthManager.verifyPassword(context, it) }

    /** Reads the library the way the app would after a login with [password]. */
    private fun assertOpensWith(password: String, isEncrypted: Boolean) {
        assertEquals(password, password())
        assertEquals(isEncrypted, DatabaseEncryptionManager.isDatabaseEncryptionEnabled(context))
        val key = DatabaseEncryptionManager.getDatabasePassphrase(context, password)
        val db = if (key == null) SQLiteDatabase.openOrCreateDatabase(file.path, "", null, null)
        else SQLiteDatabase.openOrCreateDatabase(file.path, key, null, null)
        db.rawQuery("SELECT count(*) FROM stations", null).use {
            it.moveToFirst()
            assertEquals(2, it.getInt(0))
        }
        assertEquals(7, db.version)
        db.close()
        assertEquals(!isEncrypted, file.inputStream().use { String(ByteArray(6).also { b -> it.read(b) }) } == "SQLite")
        assertFalse(copy.exists())
    }

    private fun convert(from: String?, to: String?, hash: String? = null) {
        var isDone = false
        DatabaseEncryptionManager.convertDatabase(context, DB, from, to, hash) { isDone = true }
        assertTrue(isDone)
    }

    /** Changes the password as far as the point where it becomes valid. */
    private fun prepareNewPassword() {
        val salt = PasswordHashUtil.generateSalt()
        DatabaseEncryptionManager.prepareConversion(
            context, DB,
            DatabaseEncryptionManager.getDatabasePassphrase(context, OLD),
            PasswordHashUtil.deriveKey(NEW, salt), salt, PasswordHashUtil.hashPassword(NEW)
        )
    }

    /** What the next start of the app does. */
    private fun restart() = assertTrue(DatabaseEncryptionManager.finishConversion(context, DB))

    /** Also if Browse is never opened again, and if the app died before they were deleted. */
    @Test
    fun theListsOfTheDirectoriesGoWhenTheLibraryIsEncrypted() {
        val folder = File(context.cacheDir, "directories")
        fun write() { folder.mkdirs(); File(folder, "list").writeText("plain") }
        write()
        DatabaseEncryptionManager.finishConversion(context, DB)
        assertTrue("Without encryption they stay", File(folder, "list").exists())
        convert(null, OLD)
        assertFalse(folder.exists())
        write()
        DatabaseEncryptionManager.finishConversion(context, DB)
        assertFalse(folder.exists())
    }

    @Test
    fun encryptsChangesThePasswordAndDecrypts() {
        convert(null, OLD)
        assertOpensWith(OLD, isEncrypted = true)
        convert(OLD, NEW, PasswordHashUtil.hashPassword(NEW))
        assertOpensWith(NEW, isEncrypted = true)
        convert(NEW, null)
        assertOpensWith(NEW, isEncrypted = false)
    }

    @Test
    fun aKillBeforeTheCopyIsValidChangesNothing() {
        convert(null, OLD)
        copy.writeText("half a database")
        restart()
        assertOpensWith(OLD, isEncrypted = true)
    }

    @Test
    fun aKillBeforeTheFileIsReplacedIsCompletedAtTheNextStart() {
        convert(null, OLD)
        prepareNewPassword()
        assertEquals(OLD, password())
        restart()
        assertOpensWith(NEW, isEncrypted = true)
    }

    @Test
    fun aKillAfterTheFileIsReplacedIsCompletedAtTheNextStart() {
        convert(null, OLD)
        prepareNewPassword()
        assertTrue(copy.renameTo(file))
        restart()
        assertOpensWith(NEW, isEncrypted = true)
    }

    @Test
    fun aFailedCopyChangesNothing() {
        convert(null, OLD)
        // Cannot be written, as with full storage
        assertTrue(File(copy, "in the way").mkdirs())
        try {
            convert(OLD, NEW, PasswordHashUtil.hashPassword(NEW))
            fail("The conversion should have failed")
        } catch (expected: Exception) {
        }
        copy.deleteRecursively()
        restart()
        assertOpensWith(OLD, isEncrypted = true)
    }

    /** The names of the entries are encrypted, but always in the same way. */
    private fun entriesOnDisk() =
        Regex("<string name=\"([^\"]*)\"").findAll(File(context.dataDir, "shared_prefs/${OldSettings.DATABASE}.xml").readText()).map { it.groupValues[1] }.toSet()

    /**
     * The last change was completed, but that could not be written. On the disk any copy still counts as valid,
     * so none may be begun until that is over: a half one would replace the library at the next start.
     */
    @Test
    fun aHalfCopyNeverReplacesTheLibraryAfterAnUnfinishedChange() {
        convert(null, OLD)
        val settled = entriesOnDisk()
        prepareNewPassword()
        val pending = entriesOnDisk() - settled
        assertTrue(pending.isNotEmpty())
        val hash = PasswordHashUtil.hashPassword(OLD)

        withoutRoomForSettings(context) {
            restart()
            assertOpensWith(NEW, isEncrypted = true)
            assertThrows(IllegalStateException::class.java) { convert(NEW, OLD, hash) }
            assertFalse(copy.exists())
            assertFalse(unfinished.exists())
        }
        assertTrue(entriesOnDisk().containsAll(pending))

        // The copy fails while it is written, as with a kill.
        assertTrue(File(unfinished, "in the way").mkdirs())
        assertTrue(runCatching { convert(NEW, OLD, hash) }.isFailure)
        unfinished.deleteRecursively()
        assertEquals("A copy still counts as valid", emptySet<String>(), entriesOnDisk() intersect pending)
        unfinished.writeText("half a database")
        restart()
        assertFalse(unfinished.exists())
        assertOpensWith(NEW, isEncrypted = true)

        convert(NEW, OLD, hash)
        assertOpensWith(OLD, isEncrypted = true)
    }

    /** The app dies before, between and after the two steps that make a change valid and complete it. */
    @Test
    fun noInterruptionOfAnyChangeLosesAStation() {
        for ((from, to) in listOf(null to OLD, OLD to NEW, NEW to null)) {
            fun prepare(): Unit = to?.let { PasswordHashUtil.generateSalt() }.let { salt ->
                DatabaseEncryptionManager.prepareConversion(
                    context, DB, from?.let { DatabaseEncryptionManager.getDatabasePassphrase(context, it) },
                    salt?.let { PasswordHashUtil.deriveKey(to!!, it) }, salt, to?.let(PasswordHashUtil::hashPassword)
                )
            }
            val before = password()
            // While the copy is written.
            copy.writeText("half a database")
            File("$copy-journal").writeText("half a journal")
            restart()
            assertOpensWith(before, isEncrypted = from != null)

            // The copy is valid, but not in its place yet.
            prepare()
            restart()
            assertOpensWith(to ?: before, isEncrypted = to != null)

            // Back, and once more until the copy is in its place but the settings are the old ones.
            convert(to, from, from?.let(PasswordHashUtil::hashPassword))
            assertOpensWith(from ?: password(), isEncrypted = from != null)
            prepare()
            assertTrue(copy.renameTo(file))
            restart()
            assertOpensWith(to ?: password(), isEncrypted = to != null)
            // Nothing is left to do at the start after that.
            restart()
            assertOpensWith(to ?: password(), isEncrypted = to != null)
        }
    }

    private companion object {
        const val DB = "conversion_test"
        const val OLD = "old password"
        const val NEW = "neues Paßwort"
    }
}
