package com.opensource.i2pradio.ui.shell

import android.app.Notification
import android.app.NotificationManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import androidx.core.app.NotificationCompat
import com.opensource.i2pradio.PlayIntentFactory
import com.opensource.i2pradio.R
import com.opensource.i2pradio.RadioService
import com.opensource.i2pradio.data.RadioRepository
import com.opensource.i2pradio.playback.StationPictures
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.RealAppTest
import com.opensource.i2pradio.ui.state.AppRule
import com.opensource.i2pradio.ui.state.Phase
import com.opensource.i2pradio.tor.TorManager
import com.opensource.i2pradio.tor.TorService
import com.opensource.i2pradio.tor.TorManager.TorState
import com.opensource.i2pradio.ui.FakeSocks
import com.opensource.i2pradio.utils.OwnLibrary
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the phone shows outside the app: the notifications and the media session behind them. */
class NotificationsTest : RealAppTest() {
    private val hidesBefore = PreferencesHelper.hidesNamesOnLockScreen(context)

    @After
    fun wakeUp() {
        shell("input keyevent KEYCODE_WAKEUP")
        shell("wm dismiss-keyguard")
        // While the lock screen still leaves, Android's own media controls can stop what the next test plays.
        Thread.sleep(3_000)
        PreferencesHelper.setHidesNamesOnLockScreen(context, hidesBefore)
    }

    private fun shell(command: String) = test.uiAutomation.executeShellCommand(command).close()

    private fun posted(channel: String): Notification? =
        context.getSystemService(NotificationManager::class.java).activeNotifications.map { it.notification }
            // Android adds one of its own when it puts the two into a group.
            .firstOrNull { it.channelId == channel && it.flags and Notification.FLAG_GROUP_SUMMARY == 0 }

    private fun radio() = posted(RadioService.CHANNEL_ID)
    private fun torNote() = posted(TorService.CHANNEL_ID)
    private fun Notification?.title() = this?.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()
    private fun Notification?.words() = this?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()
    private fun Notification?.buttons() = this?.actions.orEmpty().map { it.title.toString() }
    private fun Notification.press(label: Int) = actions.first { it.title == text(label) }.actionIntent.send()

    @Suppress("DEPRECATION")
    private fun session() = MediaController(context, radio()!!.extras.getParcelable<MediaSession.Token>(Notification.EXTRA_MEDIA_SESSION)!!)

    /** Everything that another screen could read in the session. */
    private fun MediaMetadata.said() = keySet().mapNotNull { runCatching { getText(it) }.getOrNull()?.toString() }

    @Test
    fun aPlayingStationSaysItsNameAndItsRoute() {
        play(near)
        wait("The words") { radio().title() == near.name && radio().words() == text(R.string.way_direct) }
        assertEquals(near.name, session().metadata!!.getString(MediaMetadata.METADATA_KEY_TITLE))
        // The drawn plate, and never an address that the system would load itself.
        assertNotNull(session().metadata!!.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART))
        for (key in listOf(MediaMetadata.METADATA_KEY_ART_URI, MediaMetadata.METADATA_KEY_ALBUM_ART_URI, MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI)) {
            assertNull(session().metadata!!.getString(key))
        }
        assertTrue(text(R.string.notification_action_stop) in radio().buttons())
        radio()!!.press(R.string.notification_action_stop)
        wait("The end") { radio() == null }
    }

    @Test
    fun aRenamedStationHasItsNewNameAtOnce() {
        play(near)
        wait("The name") { radio().title() == near.name }
        val visits = server.visits.get()
        main { context.startService(PlayIntentFactory.stationEdited(context, near.copy(name = "Renamed"))) }
        wait("The new name") { radio().title() == "Renamed" }
        assertEquals("It plays on", visits, server.visits.get())
    }

    /** As if Android had dropped the last update. It drops them if an app posts too fast. */
    private fun postOld(id: Int, channel: String) = context.getSystemService(NotificationManager::class.java).notify(
        id, NotificationCompat.Builder(context, channel).setSmallIcon(R.drawable.ic_media_radio).setContentTitle("Old").build()
    )

    @Test
    fun anUpdateThatAndroidDropsComesAgain() {
        play(near)
        wait("The name") { radio().title() == near.name }
        Thread.sleep(2_000)
        main { context.startService(PlayIntentFactory.stationEdited(context, near.copy(name = "Renamed"))) }
        wait("The new name") { radio().title() == "Renamed" }
        postOld(RadioService.NOTIFICATION_ID, RadioService.CHANNEL_ID)
        wait("The old words") { radio().title() == "Old" }
        wait("The new name again") { radio().title() == "Renamed" }
        tell(RadioService.ACTION_STOP)
        Thread.sleep(2_000)
        assertNull("None comes after the end", radio())
    }

    @Test
    fun theNotificationOfTorComesAgainToo() {
        PreferencesHelper.setEmbeddedTorEnabled(context, true)
        torRuns()
        wait("Tor is on") { torNote().words() == text(R.string.sheet_tor_running, "127.0.0.1:9050") }
        postOld(TorService.NOTIFICATION_ID, TorService.CHANNEL_ID)
        wait("The old words") { torNote().title() == "Old" }
        wait("The state again") { torNote().words() == text(R.string.sheet_tor_running, "127.0.0.1:9050") }
    }

    @Test
    fun aHeartLikesTheStationInTheLibrary() {
        val library = RadioRepository(context)
        val id = runBlocking { library.insertStation(near.copy(id = 0)) }
        try {
            play(near.copy(id = id))
            wait("The heart") { text(R.string.player_like) in radio().buttons() }
            if (Build.VERSION.SDK_INT >= 33) assertTrue(session().playbackState!!.customActions.any { it.name == text(R.string.player_like) })
            radio()!!.press(R.string.player_like)
            wait("The full heart") { text(R.string.lib_unlike) in radio().buttons() }
            assertTrue(runBlocking { library.getStationById(id)!!.isLiked })
            wait("The copy for the next start") { PreferencesHelper.getCurrentStation(context)?.isLiked == true }
        } finally {
            tell(RadioService.ACTION_STOP)
            runBlocking { library.getStationById(id)?.let { library.deleteStation(it) } }
        }
    }

    @Test
    fun aBlockedStreamStartsTorFromTheNotification() {
        rule(AppRule.TOR)
        play(near, until = Phase.BLOCKED)
        wait("The blocked words") { radio().title() == text(R.string.mini_tor_required) }
        assertEquals(listOf(text(R.string.route_start_tor), text(R.string.mini_close)), radio().buttons())
        assertEquals(0, server.visits.get())
        // Android 13 and later draw a button for each of these, and headsets press them.
        val unwanted = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS
        assertEquals(0L, session().playbackState!!.actions and unwanted)
        val socks = FakeSocks(9050, server.url.substringAfterLast(':').toInt()).also { tor = it }
        radio()!!.press(R.string.route_start_tor)
        phase(Phase.PLAYING)
        wait("The middle button") { session().playbackState!!.actions and PlaybackState.ACTION_PLAY_PAUSE != 0L }
        wait("The route") { radio().words() == text(R.string.sheet_through_tor) }
        assertTrue(socks.asked.isNotEmpty())
        assertEquals("Nothing came past Tor", socks.asked.size, server.visits.get())
    }

    @Test
    fun theLockedPhoneShowsNoNames() {
        PreferencesHelper.setHidesNamesOnLockScreen(context, true)
        play(near)
        wait("The name") { radio().title() == near.name }
        // The lock screen shows it for a moment longer than the words, so it never has a letter or a logo.
        val picture = session().metadata!!.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)!!
        assertTrue(picture.sameAs(StationPictures.nameless(context)))
        shell("input keyevent KEYCODE_SLEEP")
        wait("The neutral words") { radio().title() == text(R.string.media_hidden_playing) }
        assertEquals(text(R.string.media_hidden), radio().words())
        assertFalse(session().metadata!!.said().toString(), session().metadata!!.said().any { near.name in it })
        assertFalse(text(R.string.player_like) in radio().buttons())
        assertTrue("It plays on", states.playback.value.phase == Phase.PLAYING)
        shell("input keyevent KEYCODE_WAKEUP")
        shell("wm dismiss-keyguard")
        wait("The name again") { radio().title() == near.name && near.name in session().metadata!!.said() }
    }

    /** The history of the notifications and a headset keep what was there before the lock. */
    @Test
    fun anEncryptedLibraryHidesNamesOnTheUnlockedPhoneToo() {
        PreferencesHelper.setHidesNamesOnLockScreen(context, false)
        val own = OwnLibrary(context)
        own.begin()
        try {
            own.restart()
            own.add("Any")
            own.setPassword("nur ein Test")
            own.setEncrypted("nur ein Test", true)
            play(near)
            wait("The neutral words") { radio().title() == text(R.string.media_hidden_playing) }
            assertEquals(text(R.string.media_hidden_encrypted), radio().words())
            assertFalse(session().metadata!!.said().toString(), session().metadata!!.said().any { near.name in it })
            assertTrue(session().metadata!!.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)!!.sameAs(StationPictures.nameless(context)))
        } finally {
            tell(RadioService.ACTION_STOP)
            own.end()
        }
    }

    @Test
    fun namesStayIfNobodyWantsThemHidden() {
        PreferencesHelper.setHidesNamesOnLockScreen(context, false)
        play(near)
        wait("The name") { radio().title() == near.name }
        shell("input keyevent KEYCODE_SLEEP")
        Thread.sleep(2_000)
        assertEquals("${context.getSystemService(NotificationManager::class.java).activeNotifications.toList()}", near.name, radio().title())
    }

    @Test
    fun theTorNotificationSaysTheStateAndStopsTor() {
        PreferencesHelper.setEmbeddedTorEnabled(context, true)
        torRuns()
        var words: String? = null
        try {
            wait("Tor is on") { torNote().words().also { words = it } == text(R.string.sheet_tor_running, "127.0.0.1:9050") }
        } catch (e: Throwable) {
            throw AssertionError("The notification says: $words", e)
        }
        assertEquals(listOf(text(R.string.sheet_stop_tor)), torNote().buttons())
        torNote()!!.press(R.string.sheet_stop_tor)
        wait("The end of Tor") { TorManager.state == TorState.STOPPED && torNote() == null }
        assertFalse(PreferencesHelper.isEmbeddedTorEnabled(context))
        // One that comes late would stay for ever.
        Thread.sleep(1_000)
        assertNull(torNote())
    }

    /** The button does what it says, also after the rule was changed. */
    @Test
    fun theButtonOfTorFollowsTheRule() {
        PreferencesHelper.setEmbeddedTorEnabled(context, true)
        torRuns()
        wait("The button") { torNote().buttons() == listOf(text(R.string.sheet_stop_tor)) }
        rule(AppRule.TOR)
        wait("The other button") { torNote().buttons() == listOf(text(R.string.sheet_stop_tor_and_playback)) }
        rule(AppRule.NONE)
        wait("The first button") { torNote().buttons() == listOf(text(R.string.sheet_stop_tor)) }
    }

    @Test
    fun underARuleTheButtonStopsPlaybackToo() {
        PreferencesHelper.setEmbeddedTorEnabled(context, true)
        rule(AppRule.TOR)
        torRuns()
        play(near)
        wait("The button") { torNote().buttons() == listOf(text(R.string.sheet_stop_tor_and_playback)) }
        val visits = server.visits.get()
        torNote()!!.press(R.string.sheet_stop_tor_and_playback)
        wait("The end of both") { radio() == null && torNote() == null && TorManager.state == TorState.STOPPED }
        Thread.sleep(1_000)
        assertEquals(visits, server.visits.get())
    }
}
