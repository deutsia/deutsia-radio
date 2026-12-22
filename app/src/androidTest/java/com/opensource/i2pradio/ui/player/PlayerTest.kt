package com.opensource.i2pradio.ui.player

import android.provider.MediaStore
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import com.opensource.i2pradio.MainActivity
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.RadioRepository
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.recording.RecordingPhase
import com.opensource.i2pradio.ui.FakeSocks
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.RealAppTest
import com.opensource.i2pradio.ui.state.AppRule
import com.opensource.i2pradio.ui.state.Phase
import com.opensource.i2pradio.ui.state.Way
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The player of the real app, with real playback. */
class PlayerTest : RealAppTest() {
    private val library = RadioRepository(context)
    private val saved = mutableListOf<Long>()
    private val sort = PreferencesHelper.getSortOrder(context)
    private val genre = PreferencesHelper.getGenreFilter(context)

    @After
    fun forget() = runBlocking {
        for (id in saved) library.getStationById(id)?.let { library.deleteStation(it) }
        PreferencesHelper.setSortOrder(context, sort)
        PreferencesHelper.setGenreFilter(context, genre)
    }

    private fun save(station: RadioStation): RadioStation = runBlocking {
        val id = library.insertStation(station.copy(id = 0, genre = GENRE))
        saved += id
        library.getStationById(id)!!
    }

    private fun open() {
        link(MainActivity.TAB_NOW_PLAYING)
        wait("The player") { shown(hasTestTag("dial")) }
        rule.waitForIdle()
    }

    private fun dial() = rule.onNode(hasTestTag("dial"))
    private fun dialSays(words: String) = wait(words) { shown(hasTestTag("dial") and hasContentDescription(words, substring = true)) }
    private fun touch(id: Int) = SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick) and (hasText(text(id)) or hasContentDescription(text(id), substring = true))

    @Test
    fun startTorOnTheDialPlaysAsSoonAsTorRuns() {
        rule(AppRule.TOR)
        play(far, until = Phase.BLOCKED)
        open()
        see(R.string.route_tor_failed)
        dialSays(text(R.string.route_start_tor))
        assertEquals(0, server.visits.get())
        tor = FakeSocks(9050, server.url.substringAfterLast(':').toInt())
        dial().performClick()
        phase(Phase.PLAYING)
        see(R.string.sheet_through_tor)
        assertEquals(Way.TOR, states.playback.value.way)
        assertTrue("radio.invalid" in tor!!.asked)
        dial().performClick()
        phase(Phase.STOPPED)
        see(R.string.player_will_tor)
        assertFalse(shown(hasText(text(R.string.sheet_through_tor))))
    }

    @Test
    fun torStartedElsewhereDoesNotStartTheStation() {
        rule(AppRule.TOR)
        play(far, until = Phase.BLOCKED)
        open()
        torRuns()
        dialSays(text(R.string.notification_action_play))
        see(R.string.player_will_tor)
        Thread.sleep(1_500)
        assertFalse(states.playback.value.phase.active)
        assertEquals(0, server.visits.get())
    }

    @Test
    fun nextAndPreviousFollowTheListOfTheLibrary() {
        val list = listOf("A one", "B two", "C three").map { save(near.copy(name = it, streamUrl = "${server.url}/$it")) }
        PreferencesHelper.setSortOrder(context, "NAME")
        PreferencesHelper.setGenreFilter(context, GENRE)
        play(list[1])
        open()
        wait("The neighbours") { shown(hasTestTag("next") and hasContentDescription("C three", substring = true)) }
        assertTrue(shown(hasTestTag("previous") and hasContentDescription("A one", substring = true)))
        rule.onNode(hasTestTag("next")).performClick()
        wait("The next one") { states.playback.value.station?.id == list[2].id && states.playback.value.phase == Phase.PLAYING }
        // Round and round.
        wait("The first one again") { shown(hasTestTag("next") and hasContentDescription("A one", substring = true)) }
        rule.onNode(hasTestTag("previous")).performClick()
        wait("The one before") { states.playback.value.station?.id == list[1].id }
    }

    @Test
    fun theHeartComesAndGoesButTheStationStays() {
        val station = save(near)
        play(station)
        open()
        val heart = hasContentDescription(text(R.string.player_liked))
        fun liked() = runBlocking { library.getStationById(station.id) }?.isLiked
        rule.onNode(heart).performClick()
        wait("Liked") { liked() == true && states.playback.value.station?.isLiked == true }
        wait("The heart") { shown(heart and SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On)) }
        rule.onNode(heart).performClick()
        wait("Not liked") { liked() == false && states.playback.value.station?.isLiked == false }
        assertNotNull(runBlocking { library.getStationById(station.id) })
        assertEquals(Phase.PLAYING, states.playback.value.phase)
    }

    @Test
    fun aStationOfADirectoryIsSavedWithoutAnotherConnection() {
        val uuid = "test ${System.nanoTime()}"
        // The library has it already, with an address that the user has changed.
        val changed = save(near.copy(radioBrowserUuid = uuid, streamUrl = "${server.url}/changed"))
        play(near.copy(id = 0, name = "From afar", streamUrl = "${server.url}/afar", radioBrowserUuid = uuid))
        open()
        val visits = server.visits.get()
        rule.onNode(hasContentDescription(text(R.string.cd_add_to_library))).performClick()
        wait("Saved") { (states.playback.value.station?.id ?: 0) > 0 }
        saved += states.playback.value.station!!.id
        wait("A heart") { shown(hasContentDescription(text(R.string.player_liked))) }
        assertEquals(Phase.PLAYING, states.playback.value.phase)
        assertEquals(visits, server.visits.get())
        assertEquals(changed.streamUrl, runBlocking { library.getStationById(changed.id) }?.streamUrl)
        assertEquals(1, runBlocking { library.getAllStationsSync() }.count { it.streamUrl == "${server.url}/afar" })
    }

    @Test
    fun volumeAndMuteOutliveTheStation() {
        play(near)
        open()
        rule.onNode(touch(R.string.player_sound)).performClick()
        val volume = hasContentDescription(text(R.string.cd_volume)) and SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress)
        wait("The slider") { shown(volume) }
        rule.onNode(volume).performSemanticsAction(SemanticsActions.SetProgress) { it(0.4f) }
        wait("Quieter") { states.playback.value.volume in 0.35f..0.45f }
        rule.onNode(hasContentDescription(text(R.string.player_mute))).performClick()
        wait("Muted") { states.playback.value.muted }
        play(near.copy(id = 4800, name = "Another"))
        assertTrue(states.playback.value.muted)
        assertEquals(0.4f, states.playback.value.volume, 0.05f)
        rule.onNode(hasContentDescription(text(R.string.player_unmute))).performClick()
        wait("Heard again") { !states.playback.value.silent }
        assertEquals(0.4f, states.playback.value.volume, 0.05f)
    }

    @Test
    fun theSleepSheetStartsATimerAndMakesItLonger() {
        play(near)
        open()
        rule.onNode(touch(R.string.player_sleep)).performClick()
        see(R.string.player_sleep_start)
        rule.onNode(hasText(text(R.string.mini_minutes, "10")) and SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick)).performClick()
        tap(R.string.player_sleep_start)
        fun left() = states.playback.value.sleepEndsAt?.let { (it - System.currentTimeMillis()) / 60_000f } ?: 0f
        wait("Ten minutes") { left() in 9f..10f }
        gone(R.string.player_sleep_start)
        rule.onNode(touch(R.string.player_sleep)).performClick()
        see(R.string.player_sleep_longer)
        tap(R.string.player_sleep_longer)
        wait("Fifteen more") { left() in 24f..25f }
        see(R.string.timer_cancel)
        tap(R.string.timer_cancel)
        wait("No timer") { states.playback.value.sleepEndsAt == null }
        gone(R.string.timer_cancel)
    }

    @Test
    fun theRecordBarStartsAndSaves() {
        play(near)
        open()
        rule.onNode(touch(R.string.player_record)).performClick()
        wait("Recording") { states.playback.value.recording?.phase == RecordingPhase.RECORDING }
        Thread.sleep(1_500)
        // The covered mini player says it after the name of the station.
        val said = SemanticsMatcher("begins with the recording") {
            it.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull()?.startsWith(text(R.string.mini_recording_said, "").trimEnd(' ', ',')) == true
        }
        rule.onNode(said and SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick))
            .performClick()
        wait("Saved") { states.playback.value.recording == null && states.playback.value.lastRecording?.files?.isNotEmpty() == true }
        assertEquals(Phase.PLAYING, states.playback.value.phase)
        states.playback.value.lastRecording!!.files.forEach {
            context.contentResolver.delete(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, "_display_name = ?", arrayOf(it.path.substringAfterLast('/')))
        }
    }

    @Test
    fun thePlayerIsOnlyComposedWhileItIsSeen() {
        play(near)
        open()
        back()
        wait("Nothing of it") { !shown(hasTestTag("dial")) }
        assertFalse(playerShown())
    }

    private companion object {
        const val GENRE = "Player test"
    }
}
