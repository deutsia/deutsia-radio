package com.opensource.i2pradio.ui.shell

import android.content.ComponentName
import androidx.media3.common.MediaItem
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaBrowser
import androidx.media3.session.SessionToken
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.ListenableFuture
import com.opensource.i2pradio.auto.AndroidAutoComponentManager
import com.opensource.i2pradio.auto.CarPictures
import com.opensource.i2pradio.auto.DeutsiaMediaLibraryService
import com.opensource.i2pradio.playback.LockScreenNames
import org.junit.Assert.assertThrows
import java.io.FileNotFoundException
import java.util.concurrent.TimeUnit
import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.app.Instrumentation
import android.app.UiAutomation
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.net.Uri
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performScrollTo
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.viewpager2.widget.ViewPager2
import com.opensource.i2pradio.AuthenticationActivity
import com.opensource.i2pradio.MainActivity
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.LibraryView
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.data.RadioRepository
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.data.SortOrder
import com.opensource.i2pradio.recording.ScheduleRepository
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.ScreenSize
import com.opensource.i2pradio.util.StationImportExport
import com.opensource.i2pradio.utils.BiometricAuthManager
import com.opensource.i2pradio.utils.DatabaseEncryptionManager
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** The real app with an encrypted library, which is locked whenever the screen is left. */
class EncryptedLibraryTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val test = InstrumentationRegistry.getInstrumentation()
    private val context = test.targetContext
    private val current = PreferencesHelper.getCurrentStation(context)
    private val view = PreferencesHelper.getLibraryView(context)
    private var stations = emptyList<RadioStation>()

    @Before
    fun setUp() {
        // A run that was killed can have left it encrypted, with its stations.
        if (BiometricAuthManager.verifyPassword(context, PASSWORD)) decrypt()
        assumeFalse(BiometricAuthManager.hasPassword(context))
        assumeFalse(DatabaseEncryptionManager.isDatabaseEncryptionEnabled(context))
        test.uiAutomation.executeShellCommand("pm grant ${context.packageName} android.permission.POST_NOTIFICATIONS").close()
        forget()
        stations = runBlocking {
            val library = RadioRepository(context)
            NAMES.map { name ->
                val station = RadioStation(name = name, streamUrl = "http://127.0.0.1:9/$name", genre = GENRE)
                library.getStationById(library.insertStation(station))!!
            }
        }
        PreferencesHelper.setLibraryView(context, LibraryView(genres = setOf(GENRE), sort = SortOrder.NAME))
        PreferencesHelper.saveCurrentStation(context, stations[1])
        BiometricAuthManager.setPassword(context, PASSWORD)
        DatabaseEncryptionManager.convertDatabase(context, RadioDatabase.NAME, null, PASSWORD) {}
    }

    @After
    fun tearDown() {
        test.runOnMainSync {
            Stage.entries.flatMap(ActivityLifecycleMonitorRegistry.getInstance()::getActivitiesInStage).forEach(Activity::finish)
        }
        test.waitForIdleSync()
        if (BiometricAuthManager.verifyPassword(context, PASSWORD)) decrypt()
        forget()
        PreferencesHelper.setLibraryView(context, view)
        PreferencesHelper.saveCurrentStation(context, current)
    }

    private fun forget() = runBlocking {
        RadioRepository(context).run { getAllStationsSync().filter { it.genre == GENRE }.forEach { deleteStation(it) } }
    }

    private fun decrypt() {
        if (DatabaseEncryptionManager.isDatabaseEncryptionEnabled(context)) {
            DatabaseEncryptionManager.convertDatabase(context, RadioDatabase.NAME, PASSWORD, null) {}
        }
        BiometricAuthManager.clearPassword(context)
        // The process of the last test ends at once, before that is on the disk.
        context.getSharedPreferences("encrypted_auth", Context.MODE_PRIVATE).edit().commit()
    }

    private fun wait(what: String, done: () -> Boolean) = try {
        rule.waitUntil(30_000) { done() }
    } catch (e: Throwable) {
        throw AssertionError("$what never came", e)
    }

    private fun shown(matcher: SemanticsMatcher) = rule.onAllNodes(matcher).fetchSemanticsNodes(false).isNotEmpty()

    private fun resumed(): Activity? {
        var found: Activity? = null
        test.runOnMainSync { found = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).firstOrNull() }
        return found
    }

    private fun <T> onScreen(read: (Activity) -> T): T {
        wait("The app") { resumed() is MainActivity }
        val screen = resumed()!!
        var value: T? = null
        test.runOnMainSync { value = read(screen) }
        @Suppress("UNCHECKED_CAST") return value as T
    }

    private fun open(place: Int? = null) {
        val intent = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (place != null) intent.putExtra(MainActivity.EXTRA_SCROLL_TO_TAB, place).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)
        context.startActivity(intent)
    }

    /** The login that has stayed the same for a while. It is made again if the phone lies on its side. */
    private fun login(): Activity {
        var seen: Activity? = null
        var since = 0L
        wait("The login") {
            val now = resumed()
            if (now !== seen) {
                seen = now
                since = System.currentTimeMillis()
            }
            now is AuthenticationActivity && System.currentTimeMillis() - since > 1_000
        }
        return seen!!
    }

    /** Only the password opens the library, and it is asked for once. */
    private fun logIn() {
        login()
        assertTrue("The library is open before the login", RadioDatabase.isLocked(context))
        rule.onNodeWithTag("password").performTextReplacement(PASSWORD)
        // Not with a finger: the keyboard still moves it.
        rule.onNodeWithTag("unlock").performSemanticsAction(SemanticsActions.OnClick)
        wait("The app after the login") { resumed() is MainActivity }
        staysOpen()
    }

    /** As a new theme does it. The app is not left, so nobody has to log in again. */
    private fun recreate() {
        val old = onScreen { it.apply { recreate() } }
        wait("The new screen") { resumed().let { it is MainActivity && it !== old } }
        staysOpen()
    }

    private fun staysOpen() {
        val end = System.currentTimeMillis() + 2_000
        while (System.currentTimeMillis() < end) {
            assertFalse("The password is asked for again", resumed() is AuthenticationActivity)
            Thread.sleep(100)
        }
    }

    private fun leave() {
        val left = onScreen { it }
        test.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
        wait("The lock") { RadioDatabase.isLocked(context) }
        wait("The end") { stageOf(left) == Stage.STOPPED }
    }

    private fun stageOf(screen: Activity): Stage? {
        var stage: Stage? = null
        test.runOnMainSync { stage = ActivityLifecycleMonitorRegistry.getInstance().getLifecycleStageOf(screen) }
        return stage
    }

    /** The screen is made anew while the library is locked, from what it had saved. */
    private fun recreateLocked() {
        val old = onScreen { it }
        leave()
        test.runOnMainSync { old.recreate() }
        wait("The end of the old screen") { stageOf(old) == Stage.DESTROYED }
        open()
        logIn()
    }

    /** A row says its name first. The mini player, which names a station too, is not in the list. */
    private fun rows(): List<String> {
        onScreen { }
        val inList = hasAnyAncestor(hasTestTag("library")) and SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription)
        return rule.onAllNodes(inList).fetchSemanticsNodes(false).map { it.config[SemanticsProperties.ContentDescription].first().substringBefore(',') }.filter { it in NAMES }
    }

    private fun libraryIsShown() = wait("The stations") { rows() == NAMES }
    private fun isAt(text: Int) = wait(context.getString(text)) { shown(hasText(context.getString(text)) and isSelectable() and isSelected()) }

    private fun dialTurns() {
        wait("The next station") { shown(hasTestTag("next") and hasContentDescription(NAMES[2], substring = true)) }
        wait("The previous station") { shown(hasTestTag("previous") and hasContentDescription(NAMES[0], substring = true)) }
    }

    @Test
    fun everyPlaceComesBackWithoutAnotherLogin() {
        open(MainActivity.TAB_LIBRARY)
        logIn()
        libraryIsShown()
        recreate()
        libraryIsShown()
        for ((tab, text) in listOf(R.string.tab_browse, R.string.tab_settings).withIndex()) {
            rule.onNode(hasText(context.getString(text)) and isSelectable()).performClick()
            isAt(text)
            recreate()
            isAt(text)
            wait("The place") { onScreen { it.findViewById<ViewPager2>(R.id.viewPager).currentItem } == tab + 1 }
        }
    }

    @Test
    fun everyPlaceComesBackAfterTheLibraryWasLocked() {
        open(MainActivity.TAB_LIBRARY)
        logIn()
        libraryIsShown()
        recreateLocked()
        libraryIsShown()
        for (text in listOf(R.string.tab_browse, R.string.tab_settings)) {
            rule.onNode(hasText(context.getString(text)) and isSelectable()).performClick()
            isAt(text)
            recreateLocked()
            isAt(text)
        }
    }

    /** recreate() keeps the old window, which is drawn although the login comes at once. */
    @Test
    fun aScreenMadeAnewWhileItIsSeenWaitsForTheLogin() {
        open(MainActivity.TAB_LIBRARY)
        logIn()
        libraryIsShown()
        repeat(3) {
            onScreen {
                RadioDatabase.clearSessionPassword()
                RadioDatabase.closeDatabase()
                it.recreate()
            }
            logIn()
            libraryIsShown()
        }
    }

    @Test
    fun thePlayerComesBackAndItsDialTurns() {
        open(MainActivity.TAB_NOW_PLAYING)
        logIn()
        dialTurns()
        recreate()
        dialTurns()
        recreateLocked()
        dialTurns()
    }

    @Test
    fun turningThePhoneKeepsThePlayer() {
        open(MainActivity.TAB_NOW_PLAYING)
        logIn()
        dialTurns()
        for ((way, wide) in listOf(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE to true, ActivityInfo.SCREEN_ORIENTATION_PORTRAIT to false)) {
            onScreen { it.requestedOrientation = way }
            wait("The turned screen") { onScreen { it.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE } == wide }
            staysOpen()
            dialTurns()
        }
    }

    /** Another size makes the screen anew, but the app is not left. */
    @Test
    fun aTabletOpensTheLibraryOnceForAllItsSizes() {
        val size = ScreenSize(test)
        try {
            size.set(800, 1280)
            open(MainActivity.TAB_LIBRARY)
            logIn()
            libraryIsShown()
            for ((width, height) in listOf(1280 to 800, 800 to 360, 360 to 800, 1280 to 800)) {
                size.set(width, height)
                wait("$width x $height") { onScreen { it.resources.configuration.screenWidthDp } == width }
                staysOpen()
                // A list only has the rows that fit, and on a phone on its side those are not all.
                if (height < 480) wait("The first stations") { rows().let { it.isNotEmpty() && it == NAMES.take(it.size) } } else libraryIsShown()
                if (width == 1280) dialTurns()
            }
        } finally {
            size.reset()
        }
    }

    /** The link pauses the open app, which locks the library, and then asks for a place that is not there yet. */
    @Test
    fun aLinkToAnotherPlaceWaitsForTheLogin() {
        open(MainActivity.TAB_LIBRARY)
        logIn()
        libraryIsShown()
        for ((place, text) in listOf(MainActivity.TAB_SETTINGS to R.string.tab_settings, MainActivity.TAB_BROWSE to R.string.tab_browse)) {
            context.startActivity(
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra(MainActivity.EXTRA_SCROLL_TO_TAB, place)
            )
            logIn()
            isAt(text)
            wait("The place") { onScreen { it.findViewById<ViewPager2>(R.id.viewPager).currentItem } == Tab.entries.first { it.number == place }.ordinal }
        }
    }

    /** A car can ask at any time. It gets empty lists, and the names once the library is open. */
    @Test
    fun aLockedLibraryIsEmptyInTheCar() {
        assertTrue(LockScreenNames.areHidden(context))
        AndroidAutoComponentManager.setAndroidAutoEnabled(context, true)
        lateinit var connecting: ListenableFuture<MediaBrowser>
        try {
            test.runOnMainSync {
                val service = SessionToken(context, ComponentName(context, DeutsiaMediaLibraryService::class.java))
                connecting = MediaBrowser.Builder(context, service).buildAsync()
            }
            val car = connecting.get(20, TimeUnit.SECONDS)
            fun names(): List<String> {
                lateinit var children: ListenableFuture<LibraryResult<ImmutableList<MediaItem>>>
                test.runOnMainSync { children = car.getChildren("all_stations", 0, 1000, null) }
                return children.get(20, TimeUnit.SECONDS).value.orEmpty().map { it.mediaMetadata.title.toString() }.filter { it in NAMES }
            }
            RadioDatabase.clearSessionPassword()
            RadioDatabase.closeDatabase()
            assertEquals(emptyList<String>(), names())
            assertThrows(FileNotFoundException::class.java) { context.contentResolver.openInputStream(CarPictures.uriOf(context, stations[0])) }
            open(MainActivity.TAB_LIBRARY)
            logIn()
            assertEquals(NAMES, names().sorted())
        } finally {
            test.runOnMainSync { MediaBrowser.releaseFuture(connecting) }
            AndroidAutoComponentManager.setAndroidAutoEnabled(context, false)
        }
    }

    /** As a tap on a notification does it. The login goes with the link, and must come again. */
    @Test
    fun aLinkDoesNotGetAroundTheLogin() {
        open(MainActivity.TAB_LIBRARY)
        val login = login()
        context.startActivity(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        )
        wait("The end of the first login") { stageOf(login) == Stage.DESTROYED }
        logIn()
        libraryIsShown()
    }

    /** The login is upright. The screen behind it is turned back when it goes. */
    @Test
    fun onePasswordIsEnoughForAPhoneOnItsSide() {
        test.uiAutomation.setRotation(UiAutomation.ROTATION_FREEZE_90)
        try {
            open(MainActivity.TAB_NOW_PLAYING)
            // The upright login has ended a rotation that is not from the sensor.
            login()
            assertTrue(test.uiAutomation.setRotation(UiAutomation.ROTATION_FREEZE_90))
            logIn()
            dialTurns()
            wait("The turned screen") { onScreen { it.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE } }
            staysOpen()
            dialTurns()
        } finally {
            test.uiAutomation.setRotation(UiAutomation.ROTATION_FREEZE_0)
        }
    }

    @Test
    fun theLibraryWorksAfterTheAppWasLeft() {
        open(MainActivity.TAB_LIBRARY)
        logIn()
        libraryIsShown()
        leave()
        open()
        logIn()
        libraryIsShown()
        fun liked() = runBlocking { RadioRepository(context).getStationById(stations[0].id)!!.isLiked }
        assertFalse(liked())
        val row = rule.onNode(hasAnyAncestor(hasTestTag("library")) and hasContentDescription(NAMES[0], substring = true)).fetchSemanticsNode()
        test.runOnMainSync { row.config[SemanticsActions.CustomActions].first { it.label == context.getString(R.string.player_like) }.action() }
        wait("The heart") { liked() }
        // The list follows the library that is open now.
        runBlocking { RadioRepository(context).deleteStation(stations[2]) }
        wait("The shorter list") { rows() == NAMES.take(2) }
    }

    @Test
    fun aScheduleSaysWhatIsStoredOutsideAndWaitsForTheLogin() {
        open(MainActivity.TAB_LIBRARY)
        logIn()
        libraryIsShown()
        onScreen { (it as MainActivity).schedule(stations[0]) }
        fun has(id: Int) = shown(hasText(context.getString(id)))
        wait("The note") { has(R.string.schedule_encrypted_library_note) }
        rule.onNode(hasText(context.getString(R.string.sch_weekly))).performClick()
        recreateLocked()
        wait("The page") { has(R.string.schedule_encrypted_library_note) && shown(hasText(NAMES[0])) }
        rule.onNode(hasTestTag("save")).performScrollTo().performClick()
        val schedules = ScheduleRepository(context)
        fun saved() = runBlocking { schedules.observeAll().first() }.filter { it.stationId == stations[0].id }
        wait("The schedule") { saved().size == 1 }
        assertTrue(saved().single().timing.isWeekly)
        libraryIsShown()
        // The list of them belongs to the library that is open now.
        fun shownItems() = onScreen { (it as MainActivity).schedules.items.value }.orEmpty().count { it.schedule.stationId == stations[0].id }
        wait("Its line") { shownItems() == 1 }
        leave()
        open()
        logIn()
        runBlocking { saved().forEach { schedules.delete(it.id) } }
        wait("The empty list") { shownItems() == 0 }
    }

    /** Saves the stations as JSON. The picker of the system is not shown, but its answer pauses the app as a real one does. */
    private fun export(): File {
        val file = File(context.cacheDir, "export-test.json").apply { writeText("") }
        val picker = test.addMonitor(
            IntentFilter(Intent.ACTION_CREATE_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); addDataType("*/*") },
            Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(Uri.fromFile(file))), true
        )
        try {
            isAt(R.string.tab_settings)
            fun press(id: Int) {
                val button = hasText(context.getString(id)) and hasClickAction()
                wait(context.getString(id)) { rule.onAllNodes(button).fetchSemanticsNodes(false).isNotEmpty() }
                rule.onNode(button).performScrollTo().performClick()
            }
            press(R.string.set_stations)
            press(R.string.settings_export_stations)
            press(R.string.set_export_choose)
            wait("The picker") { picker.hits == 1 }
        } finally {
            test.removeMonitor(picker)
        }
        login()
        assertEquals("Something was written before the login", "", file.readText())
        return file
    }

    private fun isExported(file: File) {
        wait("The file") { runCatching { StationImportExport.importFromUri(context, Uri.fromFile(file)).stations.map { it.name }.containsAll(NAMES) }.getOrDefault(false) }
        file.delete()
    }

    @Test
    fun anExportWaitsForTheLogin() {
        open(MainActivity.TAB_SETTINGS)
        logIn()
        val file = export()
        logIn()
        isExported(file)
    }

    @Test
    fun anExportOutlivesAScreenMadeAnewWhileLocked() {
        open(MainActivity.TAB_SETTINGS)
        logIn()
        val old = onScreen { it }
        val file = export()
        wait("The end") { stageOf(old) == Stage.STOPPED }
        test.runOnMainSync { old.recreate() }
        wait("The end of the old screen") { stageOf(old) == Stage.DESTROYED }
        logIn()
        isExported(file)
    }

    /** Why export and import must not take every CancellationException for their own end. */
    @Test
    fun aClosedLibraryLooksLikeACancellation() = runBlocking {
        RadioDatabase.setSessionPassword(PASSWORD.toCharArray())
        val library = RadioRepository(context)
        assertTrue(library.getStationsByCustomOrderSync().size >= NAMES.size)
        RadioDatabase.clearSessionPassword()
        RadioDatabase.closeDatabase()
        val error = runCatching { library.getStationsByCustomOrderSync() }.exceptionOrNull()
        assertTrue("$error", error is CancellationException)
        // This coroutine was not cancelled.
        currentCoroutineContext().ensureActive()
    }

    private companion object {
        const val PASSWORD = "nur ein Test"
        const val GENRE = "Encrypted test"
        val NAMES = listOf("A one", "B two", "C three")
    }
}
