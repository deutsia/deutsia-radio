package com.opensource.i2pradio.ui.alarm

import android.content.res.Configuration
import android.graphics.Bitmap
import android.text.format.DateFormat
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isOff
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.platform.app.InstrumentationRegistry
import com.opensource.i2pradio.MainActivity
import com.opensource.i2pradio.R
import com.opensource.i2pradio.alarm.Alarm
import com.opensource.i2pradio.alarm.AlarmRepository
import com.opensource.i2pradio.alarm.AlarmScheduler
import com.opensource.i2pradio.alarm.AlarmStore
import com.opensource.i2pradio.data.LibraryView
import com.opensource.i2pradio.data.RadioRepository
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.RealAppTest
import com.opensource.i2pradio.ui.ScreenSize
import com.opensource.i2pradio.ui.shell.clock
import java.io.File
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/** From the library, the settings and the player to an alarm and back. That one really rings is tested in AlarmServiceTest. */
class AlarmScreensTest : RealAppTest() {
    private val library = RadioRepository(context)
    private val alarms = AlarmRepository(context)
    private val size = ScreenSize(test)
    private lateinit var station: RadioStation
    private val view = PreferencesHelper.getLibraryView(context).also { PreferencesHelper.setLibraryView(context, LibraryView()) }

    private fun all() = AlarmStore.get(context).state.value.alarms

    @Before
    fun addStation() = runBlocking {
        all().forEach { alarms.delete(it.id) }
        station = RadioStation(name = "Pier nine", streamUrl = "${server.url}/live.wav").let { it.copy(id = library.insertStation(it)) }
    }

    @After
    fun removeStation() = runBlocking {
        if (!::station.isInitialized) return@runBlocking
        size.reset()
        PreferencesHelper.setLibraryView(context, view)
        all().forEach { alarms.delete(it.id) }
        library.deleteStation(station)
    }

    private fun save() = rule.onNode(hasTestTag("save")).performScrollTo().performClick()
    private fun openList() {
        wait("The button") { shown(hasTestTag("alarms")) }
        rule.onNode(hasTestTag("alarms")).performClick()
        wait("The list") { screenValue { it.alarms.listOpen } }
    }
    private fun add(minute: Int = 420, weekdays: Int = 0b0011111) =
        runBlocking { alarms.save(Alarm(minute = minute, weekdays = weekdays, stationId = station.id)).id }

    @Test
    fun anAlarmIsMadeSwitchedOffChangedAndDeleted() {
        openList()
        see(R.string.alarm_none)
        rule.onNode(hasTestTag("new alarm")).performClick()
        see(R.string.alarm_rings)
        // Nothing plays, so a station has to be chosen first.
        save()
        see(R.string.sch_no_station)
        assertTrue(all().isEmpty())
        rule.onNode(hasTestTag("station")).performScrollTo().performClick()
        wait("The station") { shown(hasText("Pier nine") and hasAnyAncestorSheet()) }
        rule.onNode(hasText("Pier nine") and hasAnyAncestorSheet()).performClick()
        tap(R.string.sch_weekly)
        // Seven in the evening, and back.
        if (!DateFormat.is24HourFormat(context)) {
            rule.onNode(hasText("PM") and isSelectable()).performClick()
            wait("The evening") { screenValue { it.alarms.form?.minute } == 19 * 60 }
            rule.onNode(hasText("AM") and isSelectable()).performClick()
        }
        save()
        wait("One alarm") { all().size == 1 }
        val saved = all().single()
        assertEquals(listOf<Any>(420, 0b0011111, station.id, true), listOf<Any>(saved.minute, saved.weekdays, saved.stationId, saved.isEnabled))

        // Back in the list.
        wait("Its card") { shown(hasTestTag("alarm") and hasText("Pier nine")) }
        see(R.string.alarm_next)
        rule.onNode(isToggleable()).performClick()
        wait("Off") { !all().single().isEnabled && shown(isToggleable() and isOff()) }
        gone(R.string.alarm_next)

        rule.onNode(hasTestTag("alarm")).performClick()
        see(R.string.alarm_title)
        tap(R.string.sch_once)
        // Changes are not lost by accident.
        back()
        see(R.string.edit_discard_title)
        tap(R.string.edit_keep)
        save()
        wait("Saved, and on again") { all().single().let { it.isEnabled && !it.isWeekly } }

        wait("Its card") { shown(hasTestTag("alarm")) }
        rule.onNode(hasTestTag("alarm")).performClick()
        see(R.string.alarm_title)
        rule.onNode(hasContentDescription(text(R.string.alarm_delete))).performClick()
        see(R.string.alarm_delete_title)
        tap(R.string.alarm_delete)
        wait("Nothing left") { all().isEmpty() }
        see(R.string.alarm_none)
        back()
        wait("The library") { screenValue { !it.alarms.isOpen } && shown(hasTestTag("alarms")) }
    }

    /** The spoken name of the fourth bar. */
    private fun bar(minute: Int) = hasContentDescription(text(R.string.alarm_title) + ", " + timeOf(minute)) and hasAnyAncestor(hasTestTag("radio"))
    private fun timeOf(minute: Int) = clock(context, Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, minute / 60); set(Calendar.MINUTE, minute % 60) }.timeInMillis)
    private fun anyBar() = shown(hasContentDescription(text(R.string.alarm_title) + ", ", substring = true) and hasAnyAncestor(hasTestTag("radio")))
    private fun read(count: Int) {
        wait("$count alarms") { screenValue { it.alarms.items.value?.size == count } }
        rule.waitForIdle()
    }

    @Test
    fun thePlayerShowsOnlyAnAlarmOfItsStation() {
        val other = runBlocking { RadioStation(name = "Another", streamUrl = "${server.url}/other.wav").let { it.copy(id = library.insertStation(it)) } }
        try {
            play(station)
            screen.onActivity { it.openPlayer() }
            see(R.string.player_sleep)
            read(0)
            assertFalse(anyBar())

            // Of another station, of none, and one that is off.
            runBlocking {
                alarms.save(Alarm(minute = 300, weekdays = 0b1111111, stationId = other.id))
                alarms.save(Alarm(minute = 310, weekdays = 0b1111111))
            }
            val off = add(320, 0b1111111)
            runBlocking { alarms.setEnabled(off, false) }
            wait("The one that is off") { screenValue { it.alarms.items.value?.run { size == 3 && count { item -> item.next != null } == 2 } == true } }
            wait("The end of the bar") { !anyBar() }

            add(420, 0b1111111)
            wait("Its time") { shown(bar(420)) }
            rule.onNode(bar(420)).performClick()
            wait("The list") { shown(hasTestTag("alarm")) && screenValue { it.alarms.listOpen && it.alarms.form == null } && !playerShown() }
            back()
            wait("The player") { playerShown() && screenValue { !it.alarms.isOpen } }
            wait("Its time") { shown(bar(420)) }

            // It goes with the station.
            play(other)
            wait("The other time") { shown(bar(300)) && !shown(bar(420)) }
        } finally {
            runBlocking { library.deleteStation(other) }
        }
    }

    @Test
    fun theSettingsLeadToTheAlarmsAndBack() {
        link(MainActivity.TAB_SETTINGS)
        fun line(detail: String) = hasText(text(R.string.alarm_list)) and hasText(detail, substring = true) and isButton()
        wait("The line") { shown(line(text(R.string.alarm_none))) }
        rule.onNode(line(text(R.string.alarm_none))).performScrollTo().performClick()
        wait("The list") { screenValue { it.alarms.listOpen } }
        rule.onNode(hasTestTag("new alarm")).performClick()
        see(R.string.alarm_rings)
        rule.onNode(hasTestTag("station")).performScrollTo().performClick()
        wait("The station") { shown(hasText("Pier nine") and hasAnyAncestorSheet()) }
        rule.onNode(hasText("Pier nine") and hasAnyAncestorSheet()).performClick()
        save()
        wait("One alarm") { all().singleOrNull()?.stationId == station.id }
        wait("Its card") { shown(hasTestTag("alarm")) }
        back()
        wait("The settings") { screenValue { !it.alarms.isOpen } }
        onTab(R.string.tab_settings)
        wait("Its time") { shown(line(timeOf(420))) }
    }

    @Test
    fun theSettingsDoNotSayThatAlarmsAreGoneWhenTheyAreOff() {
        val id = add()
        link(MainActivity.TAB_SETTINGS)
        fun line(detail: String) = hasText(text(R.string.alarm_list)) and hasText(detail, substring = true) and isButton()
        wait("Its time") { shown(line(timeOf(420))) }
        runBlocking { alarms.setEnabled(id, false) }
        wait("Off") { shown(line(text(R.string.sch_off))) }
    }

    /** Saving takes a while on some phones. */
    @Test
    fun goingBackWhileItIsSavedDoesNotCloseTheList() {
        add()
        openList()
        rule.onNode(hasTestTag("alarm")).performClick()
        see(R.string.alarm_title)
        val goOn = CountDownLatch(1)
        val holds = CountDownLatch(1)
        thread {
            AlarmScheduler.change(context) { state, _, _ ->
                holds.countDown()
                goOn.await(20, TimeUnit.SECONDS)
                state
            }
        }
        assertTrue(holds.await(5, TimeUnit.SECONDS))
        screen.onActivity { it.alarms.save() }
        Thread.sleep(500)
        back()
        // What is changed now would be lost.
        screen.onActivity { it.alarms.form?.let { form -> it.alarms.change(form.at(500)) } }
        goOn.countDown()
        wait("The list") { screenValue { it.alarms.form == null } && shown(hasTestTag("alarm")) }
        Thread.sleep(1_500)
        assertTrue(screenValue { it.alarms.listOpen })
        assertEquals(420, all().single().minute)
    }

    /** The player keeps a station that is no longer in the library. */
    @Test
    fun aDeletedStationIsNotTakenForANewAlarm() {
        val gone = near.copy(id = 987_654)
        play(gone)
        openList()
        rule.onNode(hasTestTag("new alarm")).performClick()
        see(R.string.alarm_rings)
        assertEquals(0L, screenValue { it.alarms.form!!.stationId })
        screen.onActivity { it.alarms.change(it.alarms.form!!.copy(stationId = gone.id)) }
        see(R.string.sch_station_gone)
        save()
        Thread.sleep(1_500)
        assertTrue(all().isEmpty())
        see(R.string.alarm_rings)
        // One of the library is.
        back(); tap(R.string.edit_discard)
        play(station)
        wait("The new one") { shown(hasTestTag("new alarm")) }
        rule.onNode(hasTestTag("new alarm")).performClick()
        wait("Its station") { screenValue { it.alarms.form?.stationId } == station.id }
    }

    /** The lines of the title of the library, in the language of the app. */
    private fun titleLines(tongue: String, tag: String): String {
        val words = context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocale(Locale(tongue)) }).getString(R.string.tab_radios)
        val title = hasText(words) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
        wait("$tag $words") { shown(title) }
        val layouts = mutableListOf<TextLayoutResult>()
        rule.runOnUiThread { rule.onNode(title).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(layouts) }
        return layouts.single().run { (0 until lineCount).joinToString("|") { words.substring(getLineStart(it), getLineEnd(it)) } + if (hasVisualOverflow) "..." else "" }
    }

    @Test
    fun theTitleOfTheLibraryIsNotBroken() {
        val language = PreferencesHelper.getAppLanguage(context)
        val broken = mutableListOf<String>()
        try {
            add(22 * 60, 0b1111111)
            for (width in listOf(360, 393)) {
                size.set(width, 760)
                for (tongue in listOf("en", "de", "es", "fr", "ru", "uk", "ja", "ko", "my")) {
                    PreferencesHelper.setAppLanguage(context, tongue)
                    screen.recreate()
                    wait("The time") { screenValue { it.alarms.items.value?.size == 1 } }
                    rule.waitForIdle()
                    val lines = titleLines(tongue, "$width $tongue")
                    if ('|' in lines || lines.endsWith("...")) broken += "$width $tongue $lines"
                    assertTrue(shown(hasTestTag("alarms")))
                }
            }
        } finally {
            PreferencesHelper.setAppLanguage(context, language)
        }
        assertEquals(emptyList<String>(), broken)
    }

    /** The alarm is heard then, but the phone stays dark. */
    @Test
    fun saysThatTheRingScreenMayNotOpen() {
        assumeTrue(android.os.Build.VERSION.SDK_INT >= 34)
        fun allow(mode: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(
            test.uiAutomation.executeShellCommand("appops set --uid ${context.packageName} USE_FULL_SCREEN_INTENT $mode")
        ).use { it.readBytes() }
        add()
        openList()
        assertFalse(shown(hasText(text(R.string.alarm_why_full_screen))))
        back()
        try {
            allow("deny")
            openList()
            see(R.string.alarm_why_full_screen)
            see(R.string.alarm_allow_full_screen)
        } finally {
            allow("default")
        }
    }

    /** The words of the other bars can be too long for icons. */
    @Test
    fun theBarOfAnAlarmKeepsItsSign() {
        val language = PreferencesHelper.getAppLanguage(context)
        try {
            add(420, 0b1111111)
            play(station)
            for (tongue in listOf("de", "fr", "en")) {
                PreferencesHelper.setAppLanguage(context, tongue)
                screen.recreate()
                screen.onActivity { it.openPlayer() }
                val said = context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocale(Locale(tongue)) }).getString(R.string.alarm_title)
                val sign = hasTestTag("sign") and hasAnyAncestor(hasContentDescription("$said, ", substring = true))
                wait("The sign $tongue") { rule.onAllNodes(sign, useUnmergedTree = true).fetchSemanticsNodes(false).isNotEmpty() }
            }
        } finally {
            PreferencesHelper.setAppLanguage(context, language)
        }
    }

    @Test
    fun theListIsStillOpenOnATurnedScreen() {
        add()
        openList()
        rule.onNode(hasTestTag("alarm")).performClick()
        see(R.string.alarm_title)
        tap(R.string.sch_once)
        screen.recreate()
        see(R.string.alarm_title)
        back()
        see(R.string.edit_discard_title)
        tap(R.string.edit_discard)
        wait("The list") { shown(hasTestTag("alarm")) }
        assertTrue(all().single().isWeekly)
    }

    /** Only with "-e pictures 1": for looking at, not a check. */
    @Test
    fun pictures() {
        assumeTrue(InstrumentationRegistry.getArguments().containsKey("pictures"))
        val folder = File(context.getExternalFilesDir(null), "pictures").apply { deleteRecursively(); mkdirs() }
        fun shoot(name: String) {
            rule.waitForIdle()
            Thread.sleep(900)
            test.uiAutomation.takeScreenshot().let { shot -> File(folder, "$name.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        }
        shoot("1-library-none")
        openList()
        shoot("2-list-empty")
        back()
        add()
        add(9 * 60 + 30, 0b1100000).let { runBlocking { alarms.setEnabled(it, false) } }
        wait("The time") { screenValue { it.alarms.items.value?.size == 2 } }
        shoot("3-library-set")
        openList()
        shoot("4-list")
        rule.onNode(hasTestTag("alarm") and hasText("Pier nine") and hasText("7:00", substring = true)).performClick()
        see(R.string.alarm_title)
        shoot("5-edit")
        rule.onNode(hasTestTag("save")).performScrollTo()
        shoot("6-edit-end")
        back(); back()
        link(MainActivity.TAB_SETTINGS)
        see(R.string.alarm_list)
        shoot("7-settings-set")
        play(station)
        screen.onActivity { it.openPlayer() }
        for ((name, set) in listOf("four-bars" to true, "three-bars" to false)) {
            all().filter { it.minute == 420 }.forEach { runBlocking { alarms.setEnabled(it.id, set) } }
            size.reset()
            Thread.sleep(2500)
            shoot("8-$name")
            for ((shape, w, h) in listOf(Triple("small", 360, 640), Triple("landscape", 800, 360))) {
                size.set(w, h)
                Thread.sleep(2500)
                shoot("8-$name-$shape")
            }
        }
        assertEquals(Configuration.ORIENTATION_LANDSCAPE, screenValue { it.resources.configuration.orientation })
    }
}
