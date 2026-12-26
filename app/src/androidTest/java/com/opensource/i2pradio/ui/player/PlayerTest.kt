package com.opensource.i2pradio.ui.player

import kotlin.math.sin
import kotlin.math.cos
import kotlin.math.PI
import com.opensource.i2pradio.ui.state.waitsForTor
import com.opensource.i2pradio.tor.TorManager.TorState
import com.opensource.i2pradio.tor.TorManager
import com.opensource.i2pradio.data.ProxyType
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.geometry.Offset
import android.graphics.Color
import android.provider.MediaStore
import android.view.View
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import com.opensource.i2pradio.ui.LocalServer
import com.opensource.i2pradio.ui.parts.SONG_PICTURE
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import com.opensource.i2pradio.MainActivity
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.LibraryView
import com.opensource.i2pradio.data.RadioRepository
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.data.SortOrder
import com.opensource.i2pradio.recording.RecordingPhase
import com.opensource.i2pradio.ui.FakeSocks
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.RealAppTest
import com.opensource.i2pradio.ui.ScreenSize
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
    private val view = PreferencesHelper.getLibraryView(context)
    private val size = ScreenSize(test)

    @After
    fun forget() = runBlocking {
        size.reset()
        for (id in saved) library.getStationById(id)?.let { library.deleteStation(it) }
        PreferencesHelper.setLibraryView(context, view)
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
        // Logos of the library may come through Tor now, and the proxy leads them to the same server.
        assertFalse("${tor!!.asked}", "radio.invalid" in tor!!.asked)
        assertTrue("${server.paths}", server.paths.none { "live" in it })
    }

    @Test
    fun nextAndPreviousFollowTheListOfTheLibrary() {
        val list = listOf("A one", "B two", "C three").map { save(near.copy(name = it, streamUrl = "${server.url}/$it")) }
        PreferencesHelper.setLibraryView(context, LibraryView(genres = setOf(GENRE), sort = SortOrder.NAME))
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

    /** The picture that a station sends with a song takes the place of its logo, and only while it plays. */
    @Test
    fun thePictureOfTheSongStandsInThePlayer() {
        val picture = hasTestTag(SONG_PICTURE)
        fun seen() = rule.onAllNodes(picture, useUnmergedTree = true).fetchSemanticsNodes(false).isNotEmpty()
        LocalServer.radioWithPicture(Color.BLUE).use { radio ->
            val station = far.copy(streamUrl = "${radio.url}/live.mp3")
            play(station)
            open()
            wait("The picture") { seen() }
            rule.waitForIdle()
            val drawn = rule.onNode(picture, useUnmergedTree = true).captureToImage().toPixelMap()
            assertEquals(Color.BLUE, drawn[drawn.width / 2, drawn.height / 2].toArgb())
            // The same picture never stands with another station.
            play(near)
            wait("The end of the picture") { !seen() }
        }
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
    fun aDeletedStationIsSavedAgainWithItsOwnProxy() {
        torRuns()
        val direct = save(far)
        val station = save(hidden)
        play(station)
        open()
        runBlocking { library.deleteStation(station) }
        val visits = server.visits.get()
        rule.onNode(hasContentDescription(text(R.string.player_liked))).performClick()
        wait("Saved again") { runBlocking { library.getStationById(station.id) } != null }
        // A new connection would come a moment later.
        Thread.sleep(1_500)
        assertEquals(ProxyType.TOR, runBlocking { library.getStationById(station.id) }!!.getProxyTypeEnum())
        assertEquals(ProxyType.NONE, runBlocking { library.getStationById(direct.id) }!!.getProxyTypeEnum())
        assertEquals(station.id, states.playback.value.station?.id)
        assertEquals(Phase.PLAYING, states.playback.value.phase)
        assertEquals(Way.TOR, states.playback.value.way)
        assertEquals(visits, server.visits.get())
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

    /** The station of [from] plays through Tor, and the only other one is direct. */
    private fun askForADirectStation() {
        torRuns()
        val list = listOf(hidden.copy(name = "A hidden"), near.copy(name = "B open")).map(::save)
        PreferencesHelper.setLibraryView(context, LibraryView(genres = setOf(GENRE), sort = SortOrder.NAME))
        play(list[0])
        open()
        dialSays(text(R.string.cd_stop))
        wait("The other one") { shown(hasTestTag("next")) }
        turnToTheOther()
        dialSays("B open")
    }

    private fun turnToTheOther() {
        dial().performTouchInput {
            fun at(degrees: Int) = center + Offset(sin(degrees * PI / 180).toFloat(), -cos(degrees * PI / 180).toFloat()) * (width * 0.36f)
            down(at(200))
            for (i in 1..50) moveTo(at(200 + 3 * i))
            up()
        }
        see(R.string.player_tap_centre)
    }

    @Test
    fun backOnlyTakesTheQuestionAway() {
        askForADirectStation()
        back()
        gone(R.string.player_tap_centre)
        dialSays(text(R.string.cd_stop))
        assertTrue(playerShown())
        assertEquals("A hidden", states.playback.value.station?.name)
        back()
        wait("A closed player") { !playerShown() }
    }

    private fun canGoBack() = screenValue { it.onBackPressedDispatcher.hasEnabledCallbacks() }

    /** There is no player to close there, but the question is the same. */
    @Test
    fun backTakesTheQuestionAwayInThePaneToo() {
        size.set(1280, 800)
        wait("The pane") { screenValue { it.resources.configuration.screenWidthDp == 1280 && it.findViewById<View>(R.id.player).isShown } }
        askForADirectStation()
        assertFalse(playerShown())
        wait("A way back") { canGoBack() }
        back()
        gone(R.string.player_tap_centre)
        dialSays(text(R.string.cd_stop))
        wait("The library, which back leaves") { !canGoBack() }
        // In another place it stays there.
        rule.onNode(hasText(text(R.string.tab_settings)) and isSelectable()).performClick()
        onTab(R.string.tab_settings)
        turnToTheOther()
        back()
        gone(R.string.player_tap_centre)
        onTab(R.string.tab_settings)
        // A station that leaves the list takes its question with it.
        turnToTheOther()
        runBlocking { library.deleteStation(library.getStationById(saved[1])!!) }
        gone(R.string.player_tap_centre)
        dialSays("A hidden")
        back()
        onTab(R.string.tab_radios)
        assertFalse(canGoBack())
        assertEquals("A hidden", states.playback.value.station?.name)
        assertEquals(Phase.PLAYING, states.playback.value.phase)
    }

    @Test
    fun aQuestionEndsWithThePlayer() {
        askForADirectStation()
        rule.onNode(hasContentDescription(text(R.string.player_close))).performClick()
        wait("Nothing of it") { !shown(hasTestTag("dial")) }
        open()
        dialSays(text(R.string.cd_stop))
        assertFalse(shown(hasText(text(R.string.player_tap_centre))))
        dial().performClick()
        phase(Phase.STOPPED)
    }

    /** Without InviZible Tor never says that it is starting, so it is said for it. Then the port is looked at as usual. */
    private fun torIsStarting() = main {
        TorManager::class.java.getDeclaredField("isShuttingDown").apply { isAccessible = true }.setBoolean(TorManager, false)
        TorManager::class.java.getDeclaredMethod("notifyStateChange", TorState::class.java).apply { isAccessible = true }
            .invoke(TorManager, TorState.STARTING)
    }

    private fun waitForTorWith(station: RadioStation) {
        rule(AppRule.TOR)
        play(station, until = Phase.BLOCKED)
        open()
        torIsStarting()
        dialSays(text(R.string.notification_action_play))
        dial().performClick()
        see(R.string.player_waits_tor)
    }

    @Test
    fun aTurnedPhoneStillPlaysWhenTorRuns() {
        waitForTorWith(far)
        screen.recreate()
        see(R.string.player_waits_tor)
        tor = FakeSocks(9050, server.url.substringAfterLast(':').toInt())
        phase(Phase.PLAYING)
        assertEquals(Way.TOR, states.playback.value.way)
    }

    @Test
    fun aRuleThatIsTakenBackWhileTorStartsPlaysNothing() {
        waitForTorWith(near)
        rule(AppRule.NONE)
        wait("No refusal") { !states.route.value.waitsForTor() }
        gone(R.string.player_waits_tor)
        Thread.sleep(1_500)
        assertFalse(states.playback.value.phase.active)
        assertEquals(0, server.visits.get())
    }

    @Test
    fun plainHttpToAHiddenHostThroughAProxyIsNotEncrypted() {
        tor = FakeSocks(0, server.url.substringAfterLast(':').toInt())
        val onion = "http://${"a".repeat(56)}.onion/live.wav"
        play(far.copy(streamUrl = onion, proxyType = ProxyType.CUSTOM.name, useProxy = true, proxyHost = "127.0.0.1", proxyPort = tor!!.port, customProxyProtocol = "SOCKS5"))
        assertEquals(Way.PROXY, states.playback.value.way)
        wait("An open padlock") { states.playback.value.encrypted == false }
        open()
        wait("It is said") { shown(hasContentDescription(text(R.string.row_unencrypted))) }
    }

    private companion object {
        const val GENRE = "Player test"
    }
}
