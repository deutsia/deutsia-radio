package com.opensource.i2pradio.data

import android.app.Activity
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.view.View
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.opensource.i2pradio.AuthenticationActivity
import com.opensource.i2pradio.MainActivity
import com.opensource.i2pradio.R
import com.opensource.i2pradio.utils.BiometricAuthManager
import com.opensource.i2pradio.utils.DatabaseEncryptionManager
import com.opensource.i2pradio.utils.OldSettings
import com.opensource.i2pradio.utils.forget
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
import java.io.RandomAccessFile

/** The real library of the installed app, moved aside for each test. Whatever is wrong with it, it is kept. */
class LibraryTroubleTest {

    private val test = InstrumentationRegistry.getInstrumentation()
    private val context = test.targetContext
    private val file = context.getDatabasePath(RadioDatabase.NAME)
    private val aside = File(context.noBackupFilesDir, "library_aside")

    private fun files() = file.parentFile!!.listFiles().orEmpty().filter { it.name.startsWith(RadioDatabase.NAME) }

    @Before
    fun setUp() {
        // Not a skip: a run that was cut off can have left it encrypted
        assertFalse(BiometricAuthManager.hasPassword(context))
        assertFalse(DatabaseEncryptionManager.isDatabaseEncryptionEnabled(context))
        test.uiAutomation.executeShellCommand("pm grant ${context.packageName} android.permission.POST_NOTIFICATIONS").close()
        RadioDatabase.closeDatabase()
        aside.mkdirs()
        files().forEach { it.renameTo(File(aside, it.name)) }
        runBlocking {
            val library = RadioDatabase.getDatabase(context).radioDao()
            repeat(STATIONS) { library.insertStation(RadioStation(name = "Station $it", streamUrl = "http://127.0.0.1:9/$it")) }
        }
        RadioDatabase.closeDatabase()
        // Something may still have been reading. Then a part of it is in the journal only, and not in what is copied here.
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING).use { db ->
            db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
        }
    }

    @After
    fun tearDown() {
        test.runOnMainSync {
            Stage.entries.flatMap(ActivityLifecycleMonitorRegistry.getInstance()::getActivitiesInStage).forEach(Activity::finish)
        }
        test.waitForIdleSync()
        // Room ends the process if a list is still being read when its library is closed
        if (wasShown) Thread.sleep(3_000)
        RadioDatabase.clearSessionPassword()
        RadioDatabase.closeDatabase()
        if (DatabaseEncryptionManager.isDatabaseEncryptionEnabled(context)) {
            DatabaseEncryptionManager.convertDatabase(context, RadioDatabase.NAME, PASSWORD, null) {}
        }
        BiometricAuthManager.clearPassword(context)
        context.getSharedPreferences("encrypted_auth", 0).edit().commit()
        files().forEach { it.delete() }
        aside.listFiles().orEmpty().forEach { it.renameTo(File(file.parentFile, it.name)) }
        aside.delete()
        RadioDatabase.forgetTrouble()
    }

    private fun cannotOpen(trouble: LibraryTrouble) {
        val before = file.readBytes()
        val error = assertThrows(LibraryException::class.java) { RadioDatabase.getDatabase(context) }
        assertEquals(trouble, error.trouble)
        assertEquals(trouble, RadioDatabase.trouble)
        assertTrue(RadioDatabase.isLocked(context))
        assertFalse(RadioDatabase.opens(context))
        // The first thing the app does with it
        assertThrows(IllegalStateException::class.java) { runBlocking { RadioRepository(context).getAllStationsSync() } }
        assertArrayEquals("The library was changed", before, file.readBytes())
    }

    private fun hasAllStations() {
        assertEquals(STATIONS, runBlocking { RadioDatabase.getDatabase(context).radioDao().getAllStationsSync() }.size)
        assertNull(RadioDatabase.trouble)
        RadioDatabase.closeDatabase()
    }

    private fun setVersion(version: Int) = RandomAccessFile(file, "rw").use {
        // Where SQLite keeps the user_version
        it.seek(60)
        it.writeInt(version)
    }

    private fun encrypt() {
        BiometricAuthManager.setPassword(context, PASSWORD)
        DatabaseEncryptionManager.convertDatabase(context, RadioDatabase.NAME, null, PASSWORD) {}
    }

    @Test
    fun anEncryptedFileIsNotTakenForAPlainOne() {
        val whole = file.readBytes()
        file.writeBytes(ByteArray(whole.size) { (it * 31 + 7).toByte() })
        cannotOpen(LibraryTrouble.MISMATCH)
        file.writeBytes(whole)
        hasAllStations()
    }

    @Test
    fun aLibraryOfANewerAppWaitsForIt() {
        setVersion(99)
        cannotOpen(LibraryTrouble.TOO_NEW)
        setVersion(11)
        hasAllStations()
    }

    @Test
    fun aLibraryThatLostItsVersionIsRepaired() {
        setVersion(0)
        hasAllStations()
        setVersion(0)
        encrypt()
        RadioDatabase.setSessionPassword(PASSWORD.toCharArray())
        hasAllStations()
    }

    /** SQLite only finds it when it reads that page. The app may end then, and knows it at the next start. */
    @Test
    fun aDamagedLibraryIsKept() {
        val whole = file.readBytes()
        file.writeBytes(whole.copyOf().also { for (i in 4096 until it.size) it[i] = (it[i].toInt() xor 0x5a).toByte() })
        assertTrue(runCatching { runBlocking { RadioDatabase.getDatabase(context).radioDao().getAllStationsSync() } }.isFailure)
        RadioDatabase.closeDatabase()
        cannotOpen(LibraryTrouble.DAMAGED)
        files().forEach { it.delete() }
        file.writeBytes(whole)
        hasAllStations()
    }

    @Test
    fun aPlainFileIsNotTakenForTheEncryptedOne() {
        val plain = file.readBytes()
        encrypt()
        val encrypted = file.readBytes()
        RadioDatabase.setSessionPassword(PASSWORD.toCharArray())
        file.writeBytes(plain)
        cannotOpen(LibraryTrouble.MISMATCH)
        file.writeBytes(encrypted)
        hasAllStations()
    }

    @Test
    fun aWrongKeyDoesNotDeleteAnEncryptedLibrary() {
        encrypt()
        // As if the password had changed without the file
        RadioDatabase.setSessionPassword("another one".toCharArray())
        cannotOpen(LibraryTrouble.MISMATCH)
        RadioDatabase.setSessionPassword(PASSWORD.toCharArray())
        hasAllStations()
    }

    @Test
    fun aDamagedEncryptedLibraryIsKept() {
        encrypt()
        val whole = file.readBytes()
        RadioDatabase.setSessionPassword(PASSWORD.toCharArray())
        file.writeBytes(whole.copyOf().also { for (i in 4096 until it.size) it[i] = (it[i].toInt() xor 0x5a).toByte() })
        val size = file.length()
        assertTrue(runCatching { runBlocking { RadioDatabase.getDatabase(context).radioDao().getAllStationsSync() } }.isFailure)
        assertTrue(file.length() >= size)
        RadioDatabase.closeDatabase()
        assertFalse(RadioDatabase.opens(context))
        assertTrue(file.length() >= size)
        files().forEach { it.delete() }
        file.writeBytes(whole)
        hasAllStations()
    }

    /** As at a new start of the app. */
    private fun forgetSettings() = forget(DatabaseEncryptionManager, "cachedPrefs" to null, "isConversionChecked" to false)

    /** The settings hold only [entries], as at a new start of the app. Afterwards they are as before. */
    private fun withSettings(vararg entries: Pair<String, String>, block: () -> Unit) {
        val settings = context.getSharedPreferences(OldSettings.DATABASE, 0)
        val before = settings.all
        fun write(all: List<Pair<String, String>>) {
            // Not the one from before: that can have been deleted
            context.getSharedPreferences(OldSettings.DATABASE, 0).edit().clear().apply { all.forEach { (key, value) -> putString(key, value) } }.commit()
            forgetSettings()
        }
        try {
            write(entries.toList())
            block()
        } finally {
            write(before.map { (key, value) -> key to value as String })
        }
    }

    /** A plain library needs no settings. Only a second file beside it leaves open which one is valid. */
    @Test
    fun unreadableSettingsMatterOnlyBesideACopy() {
        val copy = File("${file.path}.converted")
        withSettings("a damaged file" to "has no keysets") {
            hasAllStations()

            copy.writeText("maybe the valid one")
            forgetSettings()
            cannotOpen(LibraryTrouble.KEY_STORE)
            assertEquals("maybe the valid one", copy.readText())
            copy.delete()
        }
        hasAllStations()
    }

    /** The copy would be encrypted with a salt that is stored nowhere, and shut the library at the next start. */
    @Test
    fun encryptionIsNotSwitchedOnWithUnreadableSettings() {
        BiometricAuthManager.setPassword(context, PASSWORD)
        withSettings("a damaged file" to "has no keysets") {
            hasAllStations()
            assertThrows(OldSettings.UnreadableException::class.java) {
                DatabaseEncryptionManager.convertDatabase(context, RadioDatabase.NAME, null, PASSWORD) {}
            }
            assertEquals(emptyList<File>(), files().filter { ".convert" in it.name })
            forgetSettings()
            hasAllStations()
        }
        hasAllStations()
    }

    /** The app ended between the two keysets. Nothing else was in the file yet, so no copy can be valid. */
    @Test
    fun settingsWithOnlyOneKeysetAreMadeAnew() {
        val keyset = "__androidx_security_crypto_encrypted_prefs_key_keyset__"
        val copy = File("${file.path}.converted")
        withSettings(keyset to "12ab") {
            copy.writeText("maybe finished, but its salt was never stored")
            hasAllStations()
            assertFalse(copy.exists())
        }
        withSettings(keyset to "12ab") {
            encrypt()
            RadioDatabase.setSessionPassword(PASSWORD.toCharArray())
            hasAllStations()
            forgetSettings()
            hasAllStations()
            DatabaseEncryptionManager.convertDatabase(context, RadioDatabase.NAME, PASSWORD, null) {}
        }
    }

    private fun wait(what: String, done: (Activity) -> Boolean) {
        val end = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < end) {
            var isDone = false
            test.runOnMainSync {
                isDone = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).firstOrNull()?.let(done) == true
            }
            if (isDone) return
            Thread.sleep(100)
        }
        throw AssertionError("$what never came")
    }

    private var wasShown = false

    private fun says(screen: Activity, text: Int) =
        screen is AuthenticationActivity && screen.findViewById<TextView>(R.id.explanation).text == context.getString(text)

    @Test
    fun theAppSaysWhatIsWrongAndGoesOnWhenItIsSolved() {
        setVersion(99)
        wasShown = true
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        wait("The explanation") { says(it, R.string.library_trouble_too_new) }

        fun tryAgain() = wait("The button") { screen ->
            screen.findViewById<View>(R.id.unlockButton).let { it.isEnabled && it.performClick() }
        }
        tryAgain()
        Thread.sleep(2_000)
        wait("The same explanation") { says(it, R.string.library_trouble_too_new) }

        setVersion(11)
        tryAgain()
        wait("The library") { it is MainActivity && it.findViewById<View>(R.id.viewPager).let { pager -> (pager as androidx.viewpager2.widget.ViewPager2).adapter != null } }
        assertFalse(RadioDatabase.isLocked(context))
    }

    private companion object {
        const val STATIONS = 40
        const val PASSWORD = "nur ein Test"
    }
}
