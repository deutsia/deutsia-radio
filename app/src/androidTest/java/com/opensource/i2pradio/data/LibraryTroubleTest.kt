package com.opensource.i2pradio.data

import android.app.Activity
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.view.View
import android.widget.EditText
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.textfield.TextInputLayout
import com.opensource.i2pradio.AuthenticationActivity
import com.opensource.i2pradio.MainActivity
import com.opensource.i2pradio.R
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.utils.LibraryLock
import com.opensource.i2pradio.utils.OwnLibrary
import com.opensource.i2pradio.utils.forget
import kotlinx.coroutines.runBlocking
import org.hamcrest.Description
import org.hamcrest.TypeSafeMatcher
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile

/** The real library of the installed app, moved aside for each test. Whatever is wrong with it, it is kept. */
class LibraryTroubleTest {

    @get:Rule
    val rule = createEmptyComposeRule()

    private val test = InstrumentationRegistry.getInstrumentation()
    private val context = test.targetContext
    private val file = context.getDatabasePath(RadioDatabase.NAME)
    private val own = OwnLibrary(context)

    private fun files() = own.files()

    @Before
    fun setUp() {
        own.begin()
        test.uiAutomation.executeShellCommand("pm grant ${context.packageName} android.permission.POST_NOTIFICATIONS").close()
        own.restart()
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
        own.end()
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
        own.setPassword(PASSWORD)
        own.setEncrypted(PASSWORD, true)
    }

    /** As after a login, whatever has become of the file since. */
    private fun logIn() {
        own.logIn(PASSWORD)
        RadioDatabase.closeDatabase()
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
        logIn()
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
        logIn()
        val encrypted = file.readBytes()
        file.writeBytes(plain)
        cannotOpen(LibraryTrouble.MISMATCH)
        file.writeBytes(encrypted)
        hasAllStations()
    }

    @Test
    fun aWrongKeyDoesNotDeleteAnEncryptedLibrary() {
        encrypt()
        logIn()
        // As if the file had changed without the key
        forget(LibraryLock, "key" to ByteArray(32))
        cannotOpen(LibraryTrouble.MISMATCH)
        RadioDatabase.forgetTrouble()
        logIn()
        hasAllStations()
    }

    @Test
    fun aDamagedEncryptedLibraryIsKept() {
        encrypt()
        logIn()
        val whole = file.readBytes()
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

    private fun shown(what: SemanticsMatcher) = rule.onAllNodes(what).fetchSemanticsNodes(false).isNotEmpty()
    private fun says(text: Int) = wait(context.getString(text)) { it is AuthenticationActivity && shown(hasText(context.getString(text))) }

    private fun open() {
        wasShown = true
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
    }

    private fun press(text: Int) = rule.onNode(hasText(context.getString(text)) and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)

    private fun answer(text: Int) {
        val end = System.currentTimeMillis() + 10_000
        while (runCatching { onView(withText(text)).inRoot(isDialog()).perform(click()) }.isFailure) {
            assertTrue("No answer ${context.getString(text)}", System.currentTimeMillis() < end)
            Thread.sleep(100)
        }
    }

    private fun type(hint: Int, text: String) = onView(object : TypeSafeMatcher<View>() {
        override fun describeTo(description: Description) { description.appendText(context.getString(hint)) }
        override fun matchesSafely(view: View) = view is EditText &&
            generateSequence(view.parent) { it.parent }.filterIsInstance<TextInputLayout>().firstOrNull()?.hint == context.getString(hint)
    }).inRoot(isDialog()).perform(replaceText(text))

    private fun libraryIsShown() = wait("The library") { it is MainActivity && it.findViewById<ViewPager2>(R.id.viewPager).adapter != null }

    @Test
    fun theAppSaysWhatIsWrongAndGoesOnWhenItIsSolved() {
        setVersion(99)
        open()
        says(R.string.library_trouble_too_new)
        // A page without a password has no field for one, and nothing that shows it.
        assertFalse(shown(hasTestTag("password")) || shown(hasText(context.getString(R.string.lock_show))))

        rule.onNode(hasTestTag("unlock")).performSemanticsAction(SemanticsActions.OnClick)
        Thread.sleep(2_000)
        says(R.string.library_trouble_too_new)

        setVersion(11)
        rule.onNode(hasTestTag("unlock")).performSemanticsAction(SemanticsActions.OnClick)
        libraryIsShown()
        assertFalse(RadioDatabase.isLocked(context))
    }

    /** Nobody can open it any more. The user begins anew, with another password, and the old one is kept. */
    @Test
    fun aLibraryWithoutItsKeysMakesWayForANewOne() {
        encrypt()
        own.lock.listFiles().orEmpty().filter { it.isFile }.forEach { it.delete() }
        own.restart()
        open()
        says(R.string.library_trouble_lock_lost)
        assertFalse("An encrypted one can't lose its lock", shown(hasText(context.getString(R.string.lock_remove))))
        press(R.string.library_new)
        type(R.string.auth_dialog_new_password, "kurz")
        type(R.string.auth_dialog_confirm_password, "kurz")
        answer(R.string.library_new)
        type(R.string.auth_dialog_new_password, "noch ein Test")
        type(R.string.auth_dialog_confirm_password, "noch ein Test")
        answer(R.string.library_new)
        libraryIsShown()
        answer(android.R.string.ok)
        assertTrue(LibraryLock.isEncrypted(context))
        assertFalse(runBlocking { RadioDatabase.getDatabase(context).radioDao().getAllStationsSync() }.any { it.name.startsWith("Station ") })
        assertTrue(own.lock.walk().any { it.name == RadioDatabase.NAME })
    }

    /** The stations are not encrypted, only the data of the lock is gone. Without the lock of the phone nothing more is asked. */
    @Test
    fun aLostLockOfAPlainLibraryCanBeRemoved() {
        val hadLock = PreferencesHelper.isAppLockEnabled(context)
        own.setPassword(PASSWORD)
        PreferencesHelper.setAppLockEnabled(context, true)
        try {
            own.lock.listFiles().orEmpty().filter { it.isFile }.forEach { it.delete() }
            own.restart()
            open()
            says(R.string.library_trouble_lock_lost)
            press(R.string.lock_remove)
            answer(android.R.string.cancel)
            assertTrue(RadioDatabase.isLocked(context))
            press(R.string.lock_remove)
            answer(R.string.lock_remove)
            libraryIsShown()
            assertFalse(PreferencesHelper.isAppLockEnabled(context))
            assertEquals(STATIONS, runBlocking { RadioDatabase.getDatabase(context).radioDao().getAllStationsSync() }.count { it.name.startsWith("Station ") })
        } finally {
            PreferencesHelper.setAppLockEnabled(context, hadLock)
        }
    }

    private companion object {
        const val STATIONS = 40
        const val PASSWORD = "nur ein Test"
    }
}
