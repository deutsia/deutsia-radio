package com.opensource.i2pradio.ui.schedule

import android.view.View
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isOff
import androidx.compose.ui.test.isOn
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import com.opensource.i2pradio.MainActivity
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.data.RadioRepository
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.data.ScheduledRecording
import com.opensource.i2pradio.recording.ScheduleRepository
import com.opensource.i2pradio.recording.ScheduleTiming
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.RealAppTest
import com.opensource.i2pradio.ui.state.AppRule
import com.opensource.i2pradio.ui.state.StripLook
import com.opensource.i2pradio.data.LibraryView
import java.util.TimeZone
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** From the page to the library and back. That a recording really starts is tested in ScheduledRecordingTest. */
class SchedulePageTest : RealAppTest() {
    private val library = RadioRepository(context)
    private val schedules = ScheduleRepository(context)
    private lateinit var station: RadioStation
    private lateinit var other: RadioStation

    /** Before the activity starts, so that nothing chosen earlier hides the stations. */
    private val view = PreferencesHelper.getLibraryView(context).also { PreferencesHelper.setLibraryView(context, LibraryView()) }

    @Before
    fun addStations() = runBlocking {
        fun add(name: String) = RadioStation(name = name, streamUrl = "http://radio.invalid/live.mp3").let { it.copy(id = runBlocking { library.insertStation(it) }) }
        station = add("Pier nine")
        other = add("Lighthouse")
    }

    @After
    fun removeStations() = runBlocking {
        if (!::other.isInitialized) return@runBlocking
        PreferencesHelper.setLibraryView(context, view)
        all().forEach { schedules.delete(it.id) }
        library.deleteStation(station)
        library.deleteStation(other)
    }

    private fun all() = runBlocking { schedules.observeAll().first() }.filter { it.stationId == station.id || it.stationId == other.id }
    private fun save() = rule.onNode(hasTestTag("save")).performScrollTo().performClick()
    private fun open(station: RadioStation?) {
        screen.onActivity { it.schedule(station) }
        see(R.string.sch_next_title)
    }

    private fun plan(of: RadioStation, weekdays: Int = 0b1100000) = runBlocking {
        val timing = ScheduleTiming(weekdays, dayAt(System.currentTimeMillis()), 3 * 60, 4 * 60, TimeZone.getDefault().id)
        schedules.save(ScheduledRecording(0, of.id, of.name, timing, true)).id
    }

    @Test
    fun aNewOneIsSavedShownChangedAndDeleted() {
        open(station)
        wait("The station") { shown(hasText("Pier nine")) }
        tap(R.string.sch_weekly)
        val today = ScheduleForm.new(System.currentTimeMillis(), null).epochDay
        val day = (ScheduleTiming.weekday(today) + 3) % 7
        rule.onNode(hasContentDescription(weekdayName(day)) and isToggleable()).performClick()
        save()
        wait("One in the library") { all().size == 1 }
        gone(R.string.sch_next_title)
        val saved = all().single()
        assertEquals((1 shl day) or (1 shl ScheduleTiming.weekday(today)), saved.timing.weekdays)
        assertEquals(60, (saved.timing.endMinute - saved.timing.startMinute).mod(1440))
        assertTrue(saved.isEnabled)

        openRecordings()
        wait("Its card") { shown(hasContentDescription("Pier nine") and isToggleable()) }
        // Switched off here, and it is not lost.
        rule.onNode(hasContentDescription("Pier nine") and isToggleable()).performScrollTo().performClick()
        wait("Off") { !all().single().isEnabled && shown(hasContentDescription("Pier nine") and isOff()) }

        // A touch beside the switch opens the page, and does not switch.
        rule.onNode(hasTestTag("schedule") and hasText("Pier nine")).performScrollTo().performTouchInput { click(Offset(60f, 60f)) }
        see(R.string.sch_edit)
        rule.onNode(hasText(text(R.string.sch_on)) and isToggleable()).performScrollTo().performClick()
        save()
        wait("On again") { all().single().isEnabled }
        gone(R.string.sch_edit)

        screen.onActivity { main -> main.edit(main.schedules.items.value!!.first { it.schedule.id == saved.id }) }
        see(R.string.sch_edit)
        rule.onNode(hasContentDescription(text(R.string.sch_delete))).performClick()
        see(R.string.sch_delete_title)
        assertEquals(1, all().size)
        tap(R.string.sch_delete)
        wait("Nothing left") { all().isEmpty() }
        gone(R.string.sch_edit)
    }

    private fun openRecordings() {
        link(MainActivity.TAB_SETTINGS)
        see(R.string.set_recordings)
        rule.onNode(hasText(text(R.string.set_recordings)) and isButton()).performScrollTo().performClick()
        see(R.string.schedule_channel_name)
    }

    private fun weekdayName(day: Int): String {
        var name = ""
        main { name = android.icu.text.DateFormatSymbols(java.util.Locale.forLanguageTag(context.resources.configuration.locales[0].toLanguageTag())).weekdays[(day + 1) % 7 + 1] }
        return name
    }

    @Test
    fun saysWhatIsMissingAndAsksBeforeChangesAreLost() {
        open(null)
        save()
        see(R.string.sch_no_station)
        rule.onNode(hasTestTag("station")).performScrollTo()
        rule.onNode(hasText(text(R.string.sch_station), substring = true) and isButton()).performClick()
        wait("The stations") { shown(hasText("Lighthouse")) }
        rule.onNode(hasText("Lighthouse")).performScrollTo().performClick()
        wait("No error") { !shown(hasText(text(R.string.sch_no_station))) }
        back()
        see(R.string.edit_discard_title)
        tap(R.string.edit_keep)
        gone(R.string.edit_discard_title)
        // It is still there after the screen was turned.
        screen.recreate()
        wait("The station") { shown(hasText("Lighthouse")) }
        back()
        see(R.string.edit_discard_title)
        tap(R.string.edit_discard)
        gone(R.string.sch_next_title)
        assertTrue(all().isEmpty())
    }

    @Test
    fun aStationThatWasDeletedCannotBePlanned() {
        open(station)
        wait("The station") { shown(hasText("Pier nine")) }
        runBlocking { library.deleteStation(station) }
        see(R.string.sch_station_gone)
        save()
        wait("The error") { screenValue { it.schedules.errors[ScheduleField.STATION] } == R.string.sch_station_gone }
        assertTrue(all().isEmpty())
        see(R.string.sch_next_title)
        rule.onNode(hasTestTag("station")).performScrollTo().performClick()
        wait("The stations") { shown(hasText("Lighthouse")) }
        rule.onNode(hasText("Lighthouse")).performScrollTo().performClick()
        save()
        wait("One in the library") { all().size == 1 }
        assertEquals(other.id, all().single().stationId)
    }

    @Test
    fun oneThatNeverBeganIsNotCalledFinished() {
        val yesterday = dayAt(System.currentTimeMillis()) - 1
        runBlocking { schedules.save(ScheduledRecording(0, station.id, station.name, ScheduleTiming(0, yesterday, 60, 120, TimeZone.getDefault().id), true)).id }
        openRecordings()
        wait("Its state") { shown(hasText(text(R.string.schedule_result_missed), substring = true)) }
        assertFalse(shown(hasText(text(R.string.sch_finished))))
    }

    @Test
    fun aLinkLeadsAwayOnlyAfterTheQuestion() {
        open(station)
        tap(R.string.sch_weekly)
        link(MainActivity.TAB_BROWSE)
        see(R.string.edit_discard_title)
        tap(R.string.edit_discard)
        onTab(R.string.tab_browse)
        assertTrue(all().isEmpty())
    }

    /** Turned while the library is written, which takes a while on a slow phone. */
    @Test
    fun aScreenMadeAnewWhileSavingShowsThePlacesAgain() {
        link(MainActivity.TAB_BROWSE)
        onTab(R.string.tab_browse)
        open(station)
        val busy = CountDownLatch(1)
        val done = CountDownLatch(1)
        val writer = thread { RadioDatabase.getDatabase(context).runInTransaction { busy.countDown(); done.await(30, TimeUnit.SECONDS) } }
        try {
            assertTrue(busy.await(10, TimeUnit.SECONDS))
            save()
            screen.recreate()
            see(R.string.sch_next_title)
        } finally {
            done.countDown()
            writer.join()
        }
        wait("One in the library") { all().size == 1 }
        gone(R.string.sch_next_title)
        wait("The places") { screenValue { it.findViewById<View>(R.id.places).visibility == View.VISIBLE && it.findViewById<View>(R.id.page).visibility == View.GONE } }
        onTab(R.string.tab_browse)
        // The next one can be planned and left as ever.
        open(other)
        back()
        gone(R.string.sch_next_title)
        assertEquals(1, all().size)
    }

    @Test
    fun aPlannedOneOnlyWillUseTor() {
        rule(AppRule.TOR)
        open(station)
        wait("The blocked strip") { strip().look == StripLook.BLOCKED }
        see(R.string.player_will_tor)
        assertFalse(shown(hasText(text(R.string.sheet_through_tor))))
    }

    @Test
    fun namesWhatIsRecordedAtTheSameTime() {
        plan(other)
        val id = plan(station)
        wait("Both") { screenValue { main -> main.schedules.items.value.orEmpty().count { it.overlaps.isNotEmpty() } } == 2 }
        openRecordings()
        see(R.string.sch_overlap, "Lighthouse")
        screen.onActivity { main -> main.edit(main.schedules.items.value!!.first { it.schedule.id == id }) }
        see(R.string.sch_edit)
        wait("The other one") { screenValue { it.schedules.overlaps } == listOf("Lighthouse") }
        // One that is switched off is in nobody's way.
        rule.onNode(hasText(text(R.string.sch_on)) and isToggleable() and isOn()).performScrollTo().performClick()
        wait("No overlap") { screenValue { it.schedules.overlaps }.isEmpty() }
    }

    @Test
    fun theStationSheetOffersIt() {
        link(MainActivity.TAB_LIBRARY)
        val pier = hasContentDescription("Pier nine", substring = true) and SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions)
        // The list has to be read from the library first, and the new one is at its end.
        wait("The station") { runCatching { rule.onNode(hasTestTag("library")).performScrollToNode(pier) }.isSuccess }
        val row = rule.onNode(pier).fetchSemanticsNode()
        main { row.config[SemanticsActions.CustomActions].first { it.label == context.getString(R.string.player_more) }.action() }
        see(R.string.sch_tile)
        tap(R.string.sch_tile)
        see(R.string.sch_next_title)
        assertEquals(station.id, screenValue { it.schedules.form?.stationId })
        // Nothing was changed, so nothing is asked.
        back()
        gone(R.string.sch_next_title)
        onTab(R.string.tab_radios)
    }
}
