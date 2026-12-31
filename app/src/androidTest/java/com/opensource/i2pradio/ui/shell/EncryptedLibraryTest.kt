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
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.net.Uri
import android.view.View
import android.view.WindowManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.lifecycle.ViewModelProvider
import android.content.Context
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
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.doesNotExist
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withText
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
import com.opensource.i2pradio.recording.RecordingStorage
import com.opensource.i2pradio.recording.SavedRecordings
import com.opensource.i2pradio.recording.ScheduleRepository
import com.opensource.i2pradio.ui.LoginModel
import com.opensource.i2pradio.ui.RadioViewModel
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.ScreenSize
import com.opensource.i2pradio.ui.browse.BrowseViewModel
import com.opensource.i2pradio.ui.library.LibraryModel
import com.opensource.i2pradio.ui.library.LibrarySheet
import com.opensource.i2pradio.ui.settings.PasswordField
import com.opensource.i2pradio.ui.settings.PrivacyModel
import com.opensource.i2pradio.ui.state.RadioStates
import com.opensource.i2pradio.util.StationImportExport
import com.opensource.i2pradio.utils.LibraryLock
import com.opensource.i2pradio.utils.OwnLibrary
import com.opensource.i2pradio.utils.withoutStoredPasswords
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.hamcrest.CoreMatchers.containsString
import org.hamcrest.CoreMatchers.startsWith
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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
    private val showsIntro = PreferencesHelper.showsIntro(context)
    private val own = OwnLibrary(context)
    private var stations = emptyList<RadioStation>()

    @Before
    fun setUp() {
        own.begin()
        own.restart()
        // A new installation begins with the introduction, and says nothing about the library before that is over
        PreferencesHelper.setShowsIntro(context, false)
        test.uiAutomation.executeShellCommand("pm grant ${context.packageName} android.permission.POST_NOTIFICATIONS").close()
        stations = runBlocking {
            val library = RadioRepository(context)
            NAMES.map { name ->
                val station = RadioStation(name = name, streamUrl = "http://127.0.0.1:9/$name", genre = GENRE)
                library.getStationById(library.insertStation(station))!!
            }
        }
        PreferencesHelper.setLibraryView(context, LibraryView(genres = setOf(GENRE), sort = SortOrder.NAME))
        PreferencesHelper.saveCurrentStation(context, stations[1])
        own.setPassword(PASSWORD)
        own.setEncrypted(PASSWORD, true)
    }

    @After
    fun tearDown() {
        test.runOnMainSync {
            Stage.entries.flatMap(ActivityLifecycleMonitorRegistry.getInstance()::getActivitiesInStage).forEach(Activity::finish)
        }
        test.waitForIdleSync()
        // Room ends the process if a list is still being read when its library is closed
        Thread.sleep(3_000)
        own.end()
        PreferencesHelper.setShowsIntro(context, showsIntro)
        PreferencesHelper.setLibraryView(context, view)
        PreferencesHelper.saveCurrentStation(context, current)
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
    private fun logIn(password: String = PASSWORD) {
        login()
        assertTrue("The library is open before the login", RadioDatabase.isLocked(context))
        rule.onNodeWithTag("password").performTextReplacement(password)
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

    /** Whoever opens the app next must not find it filled in, also if the password was right and the login still ran. */
    @Test
    fun noPasswordWaitsForTheNextOne() {
        open(MainActivity.TAB_LIBRARY)
        fun typed() = rule.onNodeWithTag("password").fetchSemanticsNode().config[SemanticsProperties.EditableText].text
        for (isTapped in listOf(false, true)) {
            val login = login()
            val isLeft = CountDownLatch(1)
            if (isTapped) own.slots { isLeft.await() }
            rule.onNodeWithTag("password").performTextReplacement(PASSWORD)
            assertEquals(PASSWORD.length, typed().length)
            if (isTapped) rule.onNodeWithTag("unlock").performSemanticsAction(SemanticsActions.OnClick)
            test.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
            wait("The end") { stageOf(login) == Stage.STOPPED }
            isLeft.countDown()
            own.realSlots()
            // The screen is not told before it is seen again
            Thread.sleep(2_000)
            assertTrue(RadioDatabase.awaitRelease(own.file))
            open()
            login()
            assertEquals("", typed())
            Thread.sleep(1_000)
            assertTrue(resumed() is AuthenticationActivity)
            assertTrue(RadioDatabase.isLocked(context))
        }
        logIn()
        libraryIsShown()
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
                LibraryLock.lock(context)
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
            LibraryLock.lock(context)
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

    /** The app was ended while it waited for this login. */
    @Test
    fun aChangeThatWasLostIsSaidOnce() {
        val mark = File(context.noBackupFilesDir, "change_waits")
        val isLost = Class.forName("com.opensource.i2pradio.data.LostChange").getDeclaredField("isLost").apply { isAccessible = true }
        try {
            mark.createNewFile()
            isLost.set(null, null)
            open(MainActivity.TAB_LIBRARY)
            logIn()
            dialogSays(R.string.library_change_lost)
            // Not answered yet
            assertTrue(mark.exists())
            press(android.R.string.ok)
            wait("The end of it") { !mark.exists() }
            leave()
            open()
            logIn()
            libraryIsShown()
        } finally {
            mark.delete()
            isLost.set(null, false)
        }
    }

    @Test
    fun aStationThatIsNotInTheLibraryComesBackAfterTheLock() {
        open(MainActivity.TAB_LIBRARY)
        logIn()
        val radio = model(RadioViewModel::class.java)
        wait("The last station") { radio.getCurrentStation()?.id == stations[1].id }
        val other = RadioStation(name = "From a directory", streamUrl = "http://127.0.0.1:9/directory", codec = "MP3")
        test.runOnMainSync { radio.setCurrentStation(other) }
        leave()
        test.runOnMainSync { assertEquals(null, radio.getCurrentStation()) }
        open()
        logIn()
        wait("The last station") { radio.getCurrentStation() == other }
    }

    /** The encrypted library keeps it, so it has to wait for the login. */
    @Test
    fun theLastStationComesBackAfterTheAppWasEnded() {
        own.forgetStation()
        open(MainActivity.TAB_NOW_PLAYING)
        login()
        assertEquals(null, PreferencesHelper.getCurrentStation(context))
        logIn()
        wait("The last station") { PreferencesHelper.getCurrentStation(context)?.id == stations[1].id }
        dialTurns()
    }

    private fun openPrivacy() {
        isAt(R.string.tab_settings)
        val line = hasText(context.getString(R.string.set_privacy)) and hasClickAction()
        wait("The line") { shown(line) }
        rule.onNode(line).performScrollTo().performClick()
        isOn(R.string.set_privacy)
    }

    private fun isOn(page: Int) = wait("The page " + context.getString(page)) {
        shown(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading) and hasText(context.getString(page)))
    }

    private fun line(title: Int) = rule.onNode(hasText(context.getString(title)) and hasClickAction()).performScrollTo()
    private fun type(field: PasswordField, text: String) = rule.onNodeWithTag(field.name).performScrollTo().performTextReplacement(text)
    private fun answer() = rule.onNodeWithTag("answer").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
    private fun says(text: Int) = wait(context.getString(text)) { shown(hasText(context.getString(text))) }
    private fun back() = onScreen { (it as MainActivity).onBackPressedDispatcher.onBackPressed() }

    private fun has(field: PasswordField, text: String, error: Int? = null) {
        val config = rule.onNodeWithTag(field.name).fetchSemanticsNode().config
        // Dots, or the text itself: only its length can be compared, and what the page knows.
        assertEquals(field.name, text.length, config[SemanticsProperties.EditableText].text.length)
        assertEquals(field.name, text, onScreen { ViewModelProvider(it as MainActivity)[PrivacyModel::class.java].text(field) })
        assertEquals(field.name, error?.let(context::getString), config.getOrNull(SemanticsProperties.Error))
    }

    private fun fails(field: PasswordField, text: Int) = wait("The mistake") {
        rule.onAllNodes(hasTestTag(field.name)).fetchSemanticsNodes(false).singleOrNull()?.config?.getOrNull(SemanticsProperties.Error) == context.getString(text)
    }

    private fun isSecret() = onScreen { it.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0 }

    /** Ends the screens instead of the process, in which the test runs too. */
    private fun withoutRestart(work: () -> Unit) {
        val hasRestarted = CountDownLatch(1)
        val old = onScreen {
            ViewModelProvider(it as MainActivity)[PrivacyModel::class.java].restart = { _ ->
                test.runOnMainSync(it::finish)
                hasRestarted.countDown()
            }
            it
        }
        work()
        assertTrue("The app never began anew", hasRestarted.await(60, TimeUnit.SECONDS))
        wait("The end") { stageOf(old) == Stage.DESTROYED }
        // Room ends the process if a list is still being read when its library is closed
        Thread.sleep(3_000)
        own.restart()
    }

    /** Also if the user wants no toasts. What was typed stays there. */
    @Test
    fun aWrongPasswordIsSaidBesideItsField() {
        val isQuiet = PreferencesHelper.isToastMessagesDisabled(context)
        PreferencesHelper.setToastMessagesDisabled(context, true)
        try {
            open(MainActivity.TAB_SETTINGS)
            logIn()
            openPrivacy()
            line(R.string.settings_change_password).performClick()
            isOn(R.string.settings_change_password)
            type(PasswordField.CURRENT, "nicht dieses")
            type(PasswordField.NEW, NEXT)
            type(PasswordField.AGAIN, NEXT)
            answer()
            fails(PasswordField.CURRENT, R.string.lock_wrong)
            has(PasswordField.CURRENT, "nicht dieses", R.string.lock_wrong)
            has(PasswordField.NEW, NEXT)
            has(PasswordField.AGAIN, NEXT)
            // Turning the screen keeps it all, and shows nothing.
            recreate()
            isOn(R.string.settings_change_password)
            has(PasswordField.CURRENT, "nicht dieses", R.string.lock_wrong)
            has(PasswordField.NEW, NEXT)
            assertTrue(rule.onNodeWithTag(PasswordField.NEW.name).fetchSemanticsNode().config.contains(SemanticsProperties.Password))
            back()
            isOn(R.string.set_privacy)

            // The other question asks for this password only
            line(R.string.prv_encrypt).performClick()
            isOn(R.string.dec_title)
            has(PasswordField.CURRENT, "")
            for (wrong in listOf("nicht dieses", "auch nicht")) {
                type(PasswordField.CURRENT, wrong)
                has(PasswordField.CURRENT, wrong)
                answer()
                fails(PasswordField.CURRENT, R.string.lock_wrong)
                has(PasswordField.CURRENT, wrong, R.string.lock_wrong)
            }
            back()
            isOn(R.string.set_privacy)
            line(R.string.prv_encrypt).assertIsOn()
            assertTrue(LibraryLock.isEncrypted(context))
        } finally {
            PreferencesHelper.setToastMessagesDisabled(context, isQuiet)
        }
    }

    /** The key of the settings of an old version is lost, and nothing needs them. */
    @Test
    fun unreadableSettingsOfAnOldLockCanBeForgotten() {
        own.end()
        own.begin()
        own.makeOld(10, listOf("Anton"))
        own.startWithUnreadableSettings()
        assertTrue(LibraryLock.canForgetOld(context))
        open(MainActivity.TAB_SETTINGS)
        openPrivacy()
        line(R.string.settings_app_lock).assertIsOff().performClick()
        isOn(R.string.auth_dialog_title)
        type(PasswordField.NEW, NEXT)
        type(PasswordField.AGAIN, NEXT)
        answer()
        says(R.string.lock_forget_old_title)
        rule.onNode(hasText(context.getString(R.string.button_cancel)) and hasClickAction()).performClick()
        // What was typed is still there
        wait("The reason") { shown(hasText(context.getString(R.string.library_trouble_key_store), substring = true)) }
        has(PasswordField.NEW, NEXT)
        assertFalse(LibraryLock.hasPassword(context))
        assertFalse(PreferencesHelper.isAppLockEnabled(context))
        answer()
        says(R.string.lock_forget_old_title)
        rule.onNode(hasText(context.getString(R.string.auth_dialog_set)) and hasClickAction()).performClick()
        wait("The password") { LibraryLock.hasPassword(context) }
        wait("The lock") { PreferencesHelper.isAppLockEnabled(context) }
        isOn(R.string.set_privacy)
        line(R.string.settings_app_lock).assertIsOn()
        assertEquals(listOf("Anton"), own.names())
        PreferencesHelper.setAppLockEnabled(context, false)
    }

    /** The lock was off, and its password can be forgotten since. */
    @Test
    fun theLockIsOnlyTurnedOnAgainWithItsPassword() {
        own.setEncrypted(PASSWORD, false)
        val before = PreferencesHelper.isAppLockEnabled(context)
        PreferencesHelper.setAppLockEnabled(context, false)
        try {
            open(MainActivity.TAB_SETTINGS)
            openPrivacy()
            line(R.string.settings_app_lock).assertIsOff().performClick()
            isOn(R.string.settings_app_lock)
            type(PasswordField.CURRENT, "nicht dieses")
            answer()
            fails(PasswordField.CURRENT, R.string.lock_wrong)
            assertFalse(PreferencesHelper.isAppLockEnabled(context))
            type(PasswordField.CURRENT, PASSWORD)
            answer()
            wait("The lock") { PreferencesHelper.isAppLockEnabled(context) }
            isOn(R.string.set_privacy)
            line(R.string.settings_app_lock).assertIsOn()
        } finally {
            PreferencesHelper.setAppLockEnabled(context, before)
        }
    }

    /** The current one is asked for first, and tried only with the new one. */
    @Test
    fun aWrongShortPasswordIsAskedForAgain() {
        own.setEncrypted(PASSWORD, false)
        open(MainActivity.TAB_SETTINGS)
        openPrivacy()
        line(R.string.prv_encrypt).performClick()
        isOn(R.string.prv_encrypt)
        type(PasswordField.CURRENT, "falsch")
        answer()
        says(R.string.encrypt_new_password)
        type(PasswordField.NEW, "kurz")
        answer()
        fails(PasswordField.NEW, R.string.auth_error_password_too_short_encrypted)
        type(PasswordField.NEW, NEXT)
        type(PasswordField.AGAIN, "$NEXT!")
        answer()
        fails(PasswordField.AGAIN, R.string.auth_error_passwords_dont_match)
        type(PasswordField.AGAIN, NEXT)
        answer()
        fails(PasswordField.CURRENT, R.string.lock_wrong)
        has(PasswordField.CURRENT, "falsch", R.string.lock_wrong)
        has(PasswordField.NEW, NEXT)
        has(PasswordField.AGAIN, NEXT)
        // Leaving the page leaves everything
        back()
        isOn(R.string.set_privacy)
        line(R.string.prv_encrypt).assertIsOff().performClick()
        isOn(R.string.prv_encrypt)
        has(PasswordField.CURRENT, "")
        assertFalse(shown(hasTestTag(PasswordField.NEW.name)))
        back()
        assertFalse(LibraryLock.isEncrypted(context))
    }

    /** Whoever opens the app next must not find a password in the settings, nor in a picture of them. */
    @Test
    fun noPasswordWaitsInTheSettings() {
        own.setEncrypted(PASSWORD, false)
        open(MainActivity.TAB_SETTINGS)
        fun leaveAndComeBack() {
            val left = onScreen { it }
            test.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
            wait("The end") { stageOf(left) == Stage.STOPPED }
            open()
            onScreen { }
        }
        openPrivacy()
        assertFalse(isSecret())
        line(R.string.settings_change_password).performClick()
        isOn(R.string.settings_change_password)
        wait("No pictures") { isSecret() }
        PasswordField.entries.forEach { type(it, PASSWORD) }
        leaveAndComeBack()
        isOn(R.string.settings_change_password)
        PasswordField.entries.forEach { has(it, "") }
        assertTrue("It can be photographed", isSecret())
        // Other places and pages lie over it, and it is still open below them.
        val search: (MainActivity) -> Unit = { it.find("jazz") }
        val connections: (MainActivity) -> Unit = { it.openConnections() }
        for ((leave, comeBack) in listOf(
            search to { rule.onNode(hasText(context.getString(R.string.tab_settings)) and isSelectable()).performClick(); Unit }, connections to { back() }
        )) {
            PasswordField.entries.forEach { type(it, PASSWORD) }
            has(PasswordField.CURRENT, PASSWORD)
            onScreen { leave(it as MainActivity) }
            wait("Pictures again") { !isSecret() }
            comeBack()
            isOn(R.string.settings_change_password)
            wait("No pictures") { isSecret() }
            PasswordField.entries.forEach { has(it, "") }
        }
        back()
        isOn(R.string.set_privacy)
        wait("Pictures again") { !isSecret() }

        line(R.string.prv_encrypt).performClick()
        isOn(R.string.prv_encrypt)
        wait("No pictures") { isSecret() }
        type(PasswordField.CURRENT, "kurz")
        answer()
        says(R.string.encrypt_new_password)
        type(PasswordField.NEW, NEXT)
        leaveAndComeBack()
        isOn(R.string.prv_encrypt)
        has(PasswordField.CURRENT, "")
        assertFalse(shown(hasTestTag(PasswordField.NEW.name)))
        back()
        isOn(R.string.set_privacy)
        line(R.string.prv_encrypt).assertIsOff()
        assertFalse(LibraryLock.isEncrypted(context))
    }

    /** What the encryption does not cover is said before the password is asked for. */
    @Test
    fun anOpenCopyIsAskedAboutBeforeTheEncryption() {
        own.setEncrypted(PASSWORD, false)
        val copy = File("${own.file.path}.decrypted").apply { writeText("http://a.example") }
        open(MainActivity.TAB_SETTINGS)
        openPrivacy()
        fun turnOn() {
            line(R.string.prv_encrypt).assertIsOff().performClick()
            isOn(R.string.prv_encrypt)
        }
        fun asks() = wait("The question") { shown(hasText(context.getString(R.string.library_open_copy_delete))) }
        fun formIsShown() = wait("The password") { shown(hasTestTag(PasswordField.CURRENT.name)) }
        turnOn()
        asks()
        assertFalse(shown(hasTestTag(PasswordField.CURRENT.name)))
        back()
        isOn(R.string.set_privacy)
        turnOn()
        asks()
        line(R.string.library_open_copy_keep).performClick()
        formIsShown()
        has(PasswordField.CURRENT, "")
        assertTrue(copy.exists())
        back()
        isOn(R.string.set_privacy)
        // The answer is only kept for the copies that were there then.
        context.getSharedPreferences("DeutsiaRadioPrefs", Context.MODE_PRIVATE).edit().remove("open_copies_kept").commit()
        turnOn()
        asks()
        line(R.string.library_open_copy_delete).performClick()
        formIsShown()
        assertFalse(copy.exists())
        back()
    }

    /** From an app without a password to an encrypted library, with another password, and back again. */
    @Test
    fun theWholeWayThroughThePages() {
        own.end()
        own.begin()
        own.restart()
        own.add(*NAMES.toTypedArray())
        val before = listOf(PreferencesHelper.isAppLockEnabled(context), PreferencesHelper.isRequireAuthOnLaunch(context))
        PreferencesHelper.setAppLockEnabled(context, false)
        try {
            open(MainActivity.TAB_SETTINGS)
            openPrivacy()
            assertFalse(shown(hasText(context.getString(R.string.settings_change_password))))
            line(R.string.prv_encrypt).performClick()
            isOn(R.string.prv_encrypt)
            type(PasswordField.NEW, PASSWORD)
            type(PasswordField.AGAIN, PASSWORD)
            withoutRestart(::answer)
            assertTrue(LibraryLock.isEncrypted(context))
            assertTrue(PreferencesHelper.isAppLockEnabled(context))

            open(MainActivity.TAB_SETTINGS)
            logIn()
            openPrivacy()
            // It can't be turned off now, and what stays outside is said.
            line(R.string.settings_app_lock).assertIsOn().assertIsNotEnabled()
            line(R.string.set_hide_names).assertIsOn().assertIsNotEnabled()
            assertTrue(shown(hasText(context.getString(R.string.prv_outside), substring = true)))
            assertTrue(shown(hasText(context.getString(R.string.encrypt_schedules_note), substring = true)))
            assertTrue(shown(hasText(context.getString(R.string.alarm_library_note), substring = true)))
            line(R.string.settings_change_password).performClick()
            isOn(R.string.settings_change_password)
            type(PasswordField.CURRENT, PASSWORD)
            type(PasswordField.NEW, NEXT)
            type(PasswordField.AGAIN, NEXT)
            withoutRestart(::answer)
            own.opensWith(NEXT, true, NAMES)

            own.restart()
            open(MainActivity.TAB_SETTINGS)
            logIn(NEXT)
            openPrivacy()
            line(R.string.prv_encrypt).performClick()
            isOn(R.string.dec_title)
            says(R.string.dec_asks)
            type(PasswordField.CURRENT, NEXT)
            withoutRestart(::answer)
            assertFalse(LibraryLock.isEncrypted(context))
            own.opensWith(NEXT, false, NAMES)
        } finally {
            PreferencesHelper.setAppLockEnabled(context, before[0])
            PreferencesHelper.setRequireAuthOnLaunch(context, before[1])
        }
    }

    private fun shownCode(): String {
        wait("The code") { shown(hasTestTag("the code")) }
        val read = rule.onNodeWithTag("the code").fetchSemanticsNode().config[SemanticsProperties.ContentDescription].first()
        assertEquals("One by one", 26, read.split(' ').size)
        assertTrue("It can be photographed", isSecret())
        return read.replace(" ", "")
    }

    private fun dialogSays(text: Int, vararg args: String) = wait(context.getString(text)) {
        runCatching { onView(withText(startsWith(context.getString(text, *args).substringBefore('(')))).inRoot(isDialog()).check(matches(isDisplayed())) }.isSuccess
    }

    /** Offered with the encryption, used at the login, and made anew in the settings. */
    @Test
    fun theRecoveryCodeFromTheOfferToTheForgottenPassword() {
        own.setEncrypted(PASSWORD, false)
        open(MainActivity.TAB_SETTINGS)
        openPrivacy()
        assertFalse("Not without encryption", shown(hasText(context.getString(R.string.rcv_title))))
        line(R.string.prv_encrypt).performClick()
        isOn(R.string.prv_encrypt)
        line(R.string.rcv_make).assertIsOff().performClick()
        says(R.string.enc_text_code)
        says(R.string.rcv_logins)
        // The password is tried before anybody writes down a code
        type(PasswordField.CURRENT, NEXT)
        answer()
        fails(PasswordField.CURRENT, R.string.lock_wrong)
        type(PasswordField.CURRENT, PASSWORD)
        answer()
        val first = shownCode()
        back()
        says(R.string.rcv_lost)
        has(PasswordField.CURRENT, PASSWORD)
        assertFalse(LibraryLock.isEncrypted(context))

        // Whoever opens the app next must not find a code either
        answer()
        assertFalse(first == shownCode())
        val left = onScreen { it }
        test.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
        wait("The end") { stageOf(left) == Stage.STOPPED }
        open()
        isOn(R.string.prv_encrypt)
        says(R.string.rcv_lost)
        assertFalse(shown(hasTestTag("the code")))
        has(PasswordField.CURRENT, "")

        type(PasswordField.CURRENT, PASSWORD)
        assertFalse("It was read", shown(hasText(context.getString(R.string.rcv_lost))))
        answer()
        val code = shownCode()
        withoutRestart { rule.onNodeWithTag("confirm").performScrollTo().performClick() }
        assertTrue(LibraryLock.isEncrypted(context))

        // It is said at the next login, but only until the user knows it
        open(MainActivity.TAB_SETTINGS)
        logIn()
        dialogSays(R.string.rcv_told_made, "")
        press(android.R.string.ok)
        wait("The end of the news") { LibraryLock.news(context) == null }
        openPrivacy()
        wait("The day") { shown(hasText(context.getString(R.string.rcv_made, "").trim(), substring = true)) }
        leave()

        open()
        login()
        rule.onNodeWithTag("recovery").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        wait("The question") { shown(hasTestTag("CODE")) }
        fun set(tag: String, text: String) = rule.onNodeWithTag(tag).performScrollTo().performTextReplacement(text)
        fun yes() = rule.onNodeWithTag("yes").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        fun error() = rule.onNodeWithTag("CODE").fetchSemanticsNode().config.getOrNull(SemanticsProperties.Error)
        yes()
        wait("The missing code") { error() == context.getString(R.string.rcv_length, "0") }
        set("CODE", "abcu")
        yes()
        wait("The stranger") { error() == context.getString(R.string.rcv_stranger, "U") }
        set("CODE", first)
        set("NEW", NEXT)
        set("AGAIN", NEXT)
        yes()
        wait("The wrong code") { error() == context.getString(R.string.rcv_wrong) }
        assertTrue(RadioDatabase.isLocked(context))

        // The question is gone with everything in it when the app is left
        val login = login()
        test.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
        wait("The end") { stageOf(login) == Stage.STOPPED }
        open()
        login()
        assertFalse(shown(hasTestTag("CODE")))
        rule.onNodeWithTag("recovery").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        wait("The question") { shown(hasTestTag("CODE")) }
        assertEquals("", rule.onNodeWithTag("CODE").fetchSemanticsNode().config[SemanticsProperties.EditableText].text)

        val hasRestarted = CountDownLatch(1)
        val screen = login()
        test.runOnMainSync {
            ViewModelProvider(screen as AuthenticationActivity)[LoginModel::class.java].restart = { _ -> hasRestarted.countDown() }
        }
        set("CODE", code.lowercase().chunked(4).joinToString("-"))
        set("NEW", NEXT)
        set("AGAIN", NEXT)
        yes()
        assertTrue("The app never began anew", hasRestarted.await(60, TimeUnit.SECONDS))
        test.runOnMainSync { Stage.entries.flatMap(ActivityLifecycleMonitorRegistry.getInstance()::getActivitiesInStage).forEach(Activity::finish) }
        wait("The end") { stageOf(screen) == Stage.DESTROYED }
        Thread.sleep(3_000)
        own.restart()

        open(MainActivity.TAB_LIBRARY)
        login()
        assertFalse("It worked once", shown(hasTestTag("recovery")))
        logIn(NEXT)
        dialogSays(R.string.rcv_told_used, "")
        onView(withText(containsString(context.getString(R.string.rcv_told_logins)))).inRoot(isDialog()).check(doesNotExist())
        press(R.string.rcv_replace)
        isOn(R.string.rcv_title)
        assertFalse(shown(hasTestTag("remove")))
        type(PasswordField.CURRENT, NEXT)
        answer()
        shownCode()
        rule.onNodeWithTag("confirm").performScrollTo().performClick()
        isOn(R.string.set_privacy)
        assertTrue(LibraryLock.recoveryMade(context) != null)
        line(R.string.rcv_title).performClick()
        isOn(R.string.rcv_title)
        type(PasswordField.CURRENT, NEXT)
        rule.onNodeWithTag("remove").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        isOn(R.string.set_privacy)
        assertTrue(LibraryLock.recoveryMade(context) == null)
        own.opensWith(NEXT, true, NAMES)
    }

    /** What had a code gets a new one with the next password, unless the user says no. */
    @Test
    fun aNewPasswordOffersANewCode() {
        LibraryLock.newCode(context, PASSWORD.toCharArray()).let { LibraryLock.confirmCode(context, it) }
        LibraryLock.forgetNews(context, LibraryLock.news(context)!!)
        open(MainActivity.TAB_SETTINGS)
        logIn()
        openPrivacy()
        line(R.string.settings_change_password).performClick()
        isOn(R.string.settings_change_password)
        // The code goes with the password, whatever the switch says
        says(R.string.rcv_change_ends)
        fun hasNone() = shown(hasText(context.getString(R.string.rcv_change_none)))
        assertFalse(hasNone())
        line(R.string.rcv_replace).assertIsOn().performClick()
        wait("The warning") { hasNone() }
        says(R.string.rcv_change_ends)
        line(R.string.rcv_replace).assertIsOff().performClick()
        wait("The end of the warning") { !hasNone() }
        type(PasswordField.CURRENT, PASSWORD)
        type(PasswordField.NEW, NEXT)
        type(PasswordField.AGAIN, NEXT)
        answer()
        val code = shownCode()
        withoutRestart { rule.onNodeWithTag("confirm").performScrollTo().performClick() }
        LibraryLock.recover(context, code, PASSWORD.toCharArray()) {}
        own.opensWith(PASSWORD, true, NAMES)
    }

    /** The library is back, but not the key of the passwords in it. */
    @Test
    fun afterTheCodeLostProxyPasswordsAreNamed() = withoutStoredPasswords(context) {
        LibraryLock.publish(context, LibraryLock.unlock(context, PASSWORD.toCharArray()))
        val ofAnotherPhone = android.util.Base64.encodeToString(ByteArray(40) { it.toByte() }, android.util.Base64.NO_WRAP)
        runBlocking { RadioRepository(context).updateStation(stations[0].copy(proxyHost = "proxy.example", proxyUsername = "user", proxyPassword = ofAnotherPhone)) }
        val code = LibraryLock.newCode(context, PASSWORD.toCharArray()).also { LibraryLock.confirmCode(context, it) }.text
        LibraryLock.recover(context, code, NEXT.toCharArray()) {}
        own.restart()
        open(MainActivity.TAB_LIBRARY)
        logIn(NEXT)
        dialogSays(R.string.rcv_told_used, "")
        onView(withText(containsString(context.getString(R.string.rcv_told_logins)))).inRoot(isDialog()).check(matches(isDisplayed()))
        press(R.string.library_found_later)
        wait("The end of the news") { LibraryLock.news(context) == null }
    }

    /** The password is there, but the storage is full. The page says exactly that, and goes on from there. */
    @Test
    fun aFirstPasswordStaysIfTheEncryptionFails() {
        own.end()
        own.begin()
        own.restart()
        own.add(*NAMES.toTypedArray())
        open(MainActivity.TAB_SETTINGS)
        openPrivacy()
        line(R.string.prv_encrypt).performClick()
        isOn(R.string.prv_encrypt)
        type(PasswordField.NEW, PASSWORD)
        type(PasswordField.AGAIN, PASSWORD)
        val isSeen = CountDownLatch(1)
        LibraryLock.afterStep = {
            if (it == "locked") {
                assertTrue("Nobody would hear of it if the app ended now", PreferencesHelper.isEncryptionAsked(context))
                isSeen.await(30, TimeUnit.SECONDS)
            }
            if (it == "copied") throw IOException("full")
        }
        try {
            answer()
            // The app has the password now, and the page still waits for the encryption.
            wait("The lock") { LibraryLock.hasPassword(context) && PreferencesHelper.isAppLockEnabled(context) }
            rule.waitForIdle()
            assertFalse(shown(hasTestTag(PasswordField.CURRENT.name)))
            rule.onNodeWithTag(PasswordField.AGAIN.name).performScrollTo().performImeAction()
            has(PasswordField.NEW, PASSWORD)
            has(PasswordField.AGAIN, PASSWORD)
            isSeen.countDown()
            wait("What went wrong") { shown(hasText(context.getString(R.string.enc_only_locked), substring = true)) }
        } finally {
            isSeen.countDown()
            LibraryLock.afterStep = {}
        }
        assertTrue(LibraryLock.hasPassword(context))
        assertFalse(LibraryLock.isEncrypted(context))
        assertTrue(PreferencesHelper.isAppLockEnabled(context))
        has(PasswordField.CURRENT, PASSWORD)
        assertEquals(NAMES, own.names())
        // The library was closed for it, and the screens follow the one that is open now
        runBlocking { RadioRepository(context).insertStation(RadioStation(name = "Added later", streamUrl = "http://later.example")) }
        wait("The new station") { onScreen { ViewModelProvider(it as MainActivity)[LibraryModel::class.java].page?.stations.orEmpty().any { it.name == "Added later" } } }
        runBlocking { RadioDatabase.getDatabase(context).radioDao().run { deleteStation(getAllStationsSync().single { it.name == "Added later" }) } }
        assertFalse("It was said already", PreferencesHelper.isEncryptionAsked(context))
        withoutRestart(::answer)
        assertTrue(LibraryLock.isEncrypted(context))
        own.opensWith(PASSWORD, true, NAMES)
        PreferencesHelper.setAppLockEnabled(context, false)
    }

    /** The password is there and the app asks for it, but it was ended before the library was encrypted. */
    @Test
    fun anEncryptionThatWasCutOffIsSaidAfterTheLogin() {
        own.end()
        own.begin()
        own.restart()
        own.add(*NAMES.toTypedArray())
        own.setPassword(PASSWORD)
        PreferencesHelper.setAppLockEnabled(context, true)
        PreferencesHelper.setEncryptionAsked(context, true)
        own.restart()
        try {
            open(MainActivity.TAB_LIBRARY)
            login()
            rule.onNodeWithTag("password").performTextReplacement(PASSWORD)
            rule.onNodeWithTag("unlock").performSemanticsAction(SemanticsActions.OnClick)
            press(R.string.enc_unfinished_now)
            isOn(R.string.prv_encrypt)
            assertFalse("Only once", PreferencesHelper.isEncryptionAsked(context))
            assertFalse(LibraryLock.isEncrypted(context))
        } finally {
            PreferencesHelper.setEncryptionAsked(context, false)
            PreferencesHelper.setAppLockEnabled(context, false)
        }
    }

    /** As after the app was ended by Android: the page is there again, and nothing that was typed. */
    @Test
    fun aPasswordPageComesBackEmptyAfterTheLock() {
        open(MainActivity.TAB_SETTINGS)
        logIn()
        openPrivacy()
        line(R.string.settings_change_password).performClick()
        isOn(R.string.settings_change_password)
        PasswordField.entries.forEach { type(it, NEXT) }
        recreateLocked()
        isAt(R.string.tab_settings)
        isOn(R.string.settings_change_password)
        PasswordField.entries.forEach { has(it, "") }
        assertTrue("It can be photographed", isSecret())
    }

    /** One that was there before, or that came with the update. */
    @Test
    fun anOpenCopyIsSaidAfterTheLogin() {
        val copy = File("${own.file.path}.decrypted").apply { writeText("http://a.example") }
        open(MainActivity.TAB_LIBRARY)
        logIn()
        wait("The question") { runCatching { onView(withText(R.string.library_open_copy_delete)).inRoot(isDialog()).perform(click()) }.isSuccess }
        wait("The end of the copy") { !copy.exists() }
        libraryIsShown()
    }

    private fun press(text: Int) = wait(context.getString(text)) {
        runCatching { onView(withText(text)).inRoot(isDialog()).perform(click()) }.isSuccess
    }

    private fun staysUnasked(text: Int) {
        val end = System.currentTimeMillis() + 4_000
        while (System.currentTimeMillis() < end) {
            assertFalse(context.getString(text), runCatching { onView(withText(text)).inRoot(isDialog()).check(matches(isDisplayed())) }.isSuccess)
            Thread.sleep(200)
        }
    }

    /** It can be the only copy of those stations, so nobody may offer to delete it as if it was only old. */
    @Test
    fun aCopyThatCouldNotBeAddedIsNotOfferedForDeletion() {
        val copy = File("${own.file.path}.decrypted")
        own.makeOld(10, listOf("Only here"), copy)
        fun database() = RadioDatabase.getDatabase(context).openHelper.writableDatabase
        open(MainActivity.TAB_LIBRARY)
        logIn()
        wait("The question") { runCatching { onView(withText(R.string.library_open_copy_title)).inRoot(isDialog()).check(matches(isDisplayed())) }.isSuccess }
        // As if the storage was full
        database().execSQL("CREATE TRIGGER full BEFORE INSERT ON radio_stations BEGIN SELECT RAISE(ABORT, 'full'); END")
        press(R.string.library_found_add)
        wait("What went wrong") { runCatching { onView(withText(R.string.library_found_failed)).inRoot(isDialog()).check(matches(isDisplayed())) }.isSuccess }
        press(android.R.string.ok)
        staysUnasked(R.string.library_open_copy_delete)
        assertTrue(copy.exists())
        database().execSQL("DROP TRIGGER full")

        // The next login asks again
        leave()
        open()
        logIn()
        press(R.string.library_found_add)
        wait("The end of the copy") { !copy.exists() }
        assertTrue("Only here" in own.names())
        staysUnasked(R.string.library_found_failed)
    }

    /** Not in the same process, whether at once or after another login. */
    @Test
    fun aCopyThatWasPutOffIsNotOfferedForDeletion() {
        val copy = File("${own.file.path}.decrypted")
        own.makeOld(10, listOf("Only here"), copy)
        open(MainActivity.TAB_LIBRARY)
        try {
            logIn()
            press(R.string.library_found_later)
            staysUnasked(R.string.library_open_copy_delete)
            leave()
            open()
            logIn()
            staysUnasked(R.string.library_open_copy_delete)
            assertTrue(copy.exists())
        } finally {
            // A new process would ask again
            val notices = Class.forName("com.opensource.i2pradio.ui.LibraryNotices")
            notices.getDeclaredField("isAsked").apply { isAccessible = true }.setBoolean(null, false)
        }
    }

    /** One that was put aside with the lock of an earlier version. After that, which files would be moved. */
    @Test
    fun anOldLibraryWithAWeakLockIsAskedAboutOnce() {
        val folder = File(own.lock, "kept-0123456789abcdef").apply { mkdirs() }
        val library = File(folder, own.file.name).apply { writeText("encrypted") }
        File(folder, "encrypted_auth.xml").writeText("<map />")
        val notices = Class.forName("com.opensource.i2pradio.ui.LibraryNotices").getDeclaredField("areRecordingsAsked").apply { isAccessible = true }
        val wasAsked = notices.getBoolean(null)
        notices.setBoolean(null, false)
        val before = SavedRecordings.ordinary(context).map { it.uri }.toSet()
        RecordingStorage(context).create("Offen_20261224_103311", "mp3", segmented = false).run {
            stream.use { it.write(ByteArray(5_000)) }
            keep()
        }
        // With a number if a run that was cut off has left one
        val name = SavedRecordings.ordinary(context).single { it.uri !in before }.fileName
        try {
            open(MainActivity.TAB_LIBRARY)
            logIn()
            wait("The question") { runCatching { onView(withText(R.string.library_weak_message)).inRoot(isDialog()).check(matches(isDisplayed())) }.isSuccess }
            picture("old-lock")
            press(R.string.library_weak_keep)
            wait("The names") { runCatching { onView(withText(containsString(name))).inRoot(isDialog()).check(matches(isDisplayed())) }.isSuccess }
            picture("move-names")
            press(R.string.rec_leave)
            leave()
            open()
            logIn()
            staysUnasked(R.string.library_weak_title)
            assertTrue(library.exists())
        } finally {
            SavedRecordings.ordinary(context).filter { it.uri !in before }.forEach { SavedRecordings.delete(context, it) }
            notices.setBoolean(null, wasAsked)
        }
    }

    @Test
    fun anOldLibraryWithAWeakLockCanBeDeleted() {
        val folder = File(own.lock, "kept-0123456789abcdef").apply { mkdirs() }
        File(folder, own.file.name).writeText("encrypted")
        File(folder, "encrypted_auth.xml").writeText("<map />")
        open(MainActivity.TAB_LIBRARY)
        logIn()
        press(R.string.library_weak_delete)
        wait("The end of it") { !folder.exists() }
        libraryIsShown()
    }

    private fun picture(name: String) {
        Thread.sleep(600)
        // Null on Android 11 while a window is protected
        val shot = test.uiAutomation.takeScreenshot() ?: return
        File(context.getExternalFilesDir(null), "$name.png").outputStream().use { shot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun <T : androidx.lifecycle.ViewModel> model(of: Class<T>): T = onScreen { androidx.lifecycle.ViewModelProvider(it as MainActivity)[of] }

    /** Neither the screen nor a sheet, which is a window of its own. */
    @Test
    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    fun theServicesOfThePhoneGetNothing() {
        androidx.compose.ui.contentcapture.ContentCaptureManager.isEnabled = true
        open(MainActivity.TAB_LIBRARY)
        logIn()
        libraryIsShown()
        assertFalse(androidx.compose.ui.contentcapture.ContentCaptureManager.isEnabled)
        fun windows() = onScreen { android.view.inspector.WindowInspector.getGlobalWindowViews().map { it.importantForAutofill } }
        val before = windows().size
        val library = model(LibraryModel::class.java)
        test.runOnMainSync { library.sheet = LibrarySheet.Show }
        wait("The sheet") { windows().size > before }
        rule.waitForIdle()
        assertEquals(List(before + 1) { View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS }, windows())
        test.runOnMainSync { library.sheet = null }
    }

    /** The settings of an encrypted library are read after the screen was made. */
    @Test
    fun theChosenViewComesBackWithTheLogin() {
        open(MainActivity.TAB_LIBRARY)
        logIn()
        libraryIsShown()
        val chosen = LibraryView(genres = setOf(GENRE), sort = SortOrder.NAME)
        val library = model(LibraryModel::class.java)
        assertEquals(chosen, library.view.value)
        // This stores the whole view
        test.runOnMainSync {
            library.openSearch()
            library.search("A")
            library.closeSearch()
        }
        assertEquals(chosen, PreferencesHelper.getLibraryView(context))
    }

    /** Nothing plays, so nothing that the screens have read stays in the memory of the locked app. */
    @Test
    fun theScreensForgetTheLibraryWhenItIsLocked() {
        open(MainActivity.TAB_LIBRARY)
        logIn()
        libraryIsShown()
        val library = model(LibraryModel::class.java)
        val browse = model(BrowseViewModel::class.java)
        val radio = model(RadioViewModel::class.java)
        wait("The last station") { radio.getCurrentStation()?.id == stations[1].id }
        test.runOnMainSync { browse.find("words") }
        leave()
        test.runOnMainSync {
            assertEquals(null, library.page)
            assertEquals("", browse.choice.query)
            assertEquals(null, radio.getCurrentStation())
            assertEquals(null, PreferencesHelper.getCurrentStation(context))
        }
        assertEquals(null, RadioStates.get(context).playback.value.station)
        open()
        logIn()
        libraryIsShown()
        wait("The last station") { radio.getCurrentStation()?.id == stations[1].id }
        onScreen { (it as MainActivity).openPlayer() }
        dialTurns()
    }

    /** Why export and import must not take every CancellationException for their own end. */
    @Test
    fun aClosedLibraryLooksLikeACancellation() = runBlocking {
        own.logIn(PASSWORD)
        val library = RadioRepository(context)
        assertTrue(library.getStationsByCustomOrderSync().size >= NAMES.size)
        LibraryLock.lock(context)
        val error = runCatching { library.getStationsByCustomOrderSync() }.exceptionOrNull()
        assertTrue("$error", error is CancellationException)
        // This coroutine was not cancelled.
        currentCoroutineContext().ensureActive()
    }

    private companion object {
        const val PASSWORD = "nur ein Test"
        const val NEXT = "noch ein Test"
        const val GENRE = "Encrypted test"
        val NAMES = listOf("A one", "B two", "C three")
    }
}
