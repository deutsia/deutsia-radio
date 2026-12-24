package com.opensource.i2pradio.ui.settings

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.database.sqlite.SQLiteException
import android.content.Intent
import android.net.Uri
import android.view.accessibility.AccessibilityEvent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasTestTag
import com.opensource.i2pradio.data.DirectoryCache
import com.opensource.i2pradio.data.PlayHistory
import com.opensource.i2pradio.data.PlayedRecently
import com.opensource.i2pradio.data.RadioDatabase
import com.opensource.i2pradio.data.RadioRepository
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isOff
import androidx.compose.ui.test.isOn
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import com.opensource.i2pradio.MainActivity
import com.opensource.i2pradio.R
import com.opensource.i2pradio.RadioService
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.RealAppTest
import com.opensource.i2pradio.ui.state.AppRule
import com.opensource.i2pradio.ui.state.PlaybackError
import com.opensource.i2pradio.ui.state.text
import com.opensource.i2pradio.ui.theme.Look
import com.opensource.i2pradio.ui.theme.Scheme
import com.opensource.i2pradio.auto.AndroidAutoComponentManager
import com.opensource.i2pradio.ui.exportStations
import com.opensource.i2pradio.ui.showToast
import com.opensource.i2pradio.util.StationImportExport.FileFormat
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SettingsTest : RealAppTest() {
    private val store by lazy { context.getSharedPreferences("DeutsiaRadioPrefs", Context.MODE_PRIVATE) }
    private lateinit var old: Map<String, *>

    @Before
    fun keepSettings() {
        old = store.all.toMap()
    }

    @After
    fun bringSettingsBack() {
        AndroidAutoComponentManager.setAndroidAutoEnabled(context, false)
        PreferencesHelper.setAndroidAutoProxyStationsAllowed(context, false)
        store.edit().apply {
            (store.all.keys - old.keys).forEach { remove(it) }
            for ((key, value) in old) when (value) {
                is Boolean -> putBoolean(key, value)
                is Int -> putInt(key, value)
                is String -> putString(key, value)
            }
        }.commit()
    }

    private fun openPage(tile: Int) {
        link(MainActivity.TAB_SETTINGS)
        see(tile)
        rule.onNode(hasText(text(tile)) and isButton()).performScrollTo().performClick()
        wait(text(tile)) { shown(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading) and hasText(text(tile), substring = true)) }
    }

    private fun line(title: Int) = rule.onNode(hasText(text(title)) and isToggleable())

    @Test
    fun theLookChangesAtOnceAndThePageStaysOpen() {
        PreferencesHelper.setMaterialYouEnabled(context, false)
        PreferencesHelper.setColorScheme(context, "classic")
        PreferencesHelper.setPureBlack(context, false)
        openPage(R.string.set_appearance_short)
        see(R.string.set_station_color_detail)
        rule.onNode(hasText(text(R.string.settings_color_green))).performScrollTo().performClick()
        wait("The green scheme") { PreferencesHelper.getColorScheme(context) == "green" && screenValue { Look.stored(it).scheme } == Scheme.GREEN }
        wait("The chosen colour") { shown(hasText(text(R.string.settings_color_green)) and isSelected()) }
        // It would have no effect with another scheme, and says so.
        see(R.string.set_station_color_cream)
        line(R.string.set_station_color).performScrollTo().assertIsNotEnabled()

        line(R.string.set_black).performScrollTo().performClick()
        wait("Black") { PreferencesHelper.isPureBlack(context) }
        wait("The switch") { shown(hasText(text(R.string.set_black)) and isOn()) }
        back()
        see(R.string.set_privacy)
        assertTrue(shown(hasText(text(R.string.settings_color_green), substring = true)))
    }

    @Test
    fun nothingGetsIntoTheCarWithoutConsent() {
        AndroidAutoComponentManager.setAndroidAutoEnabled(context, false)
        PreferencesHelper.setAndroidAutoProxyStationsAllowed(context, false)
        link(MainActivity.TAB_SETTINGS, MainActivity.SETTINGS_SECTION_ANDROID_AUTO)
        see(R.string.set_auto_show)
        assertFalse(shown(hasText(text(R.string.set_auto_hidden))))
        line(R.string.set_auto_show).performClick()
        see(R.string.android_auto_warning_title)
        assertFalse(PreferencesHelper.isAndroidAutoEnabled(context))
        tap(R.string.android_auto_warning_cancel)
        gone(R.string.android_auto_warning_title)
        assertFalse(PreferencesHelper.isAndroidAutoEnabled(context))

        line(R.string.set_auto_show).performClick()
        see(R.string.android_auto_warning_title)
        tap(R.string.android_auto_warning_enable)
        wait("Android Auto") { PreferencesHelper.isAndroidAutoEnabled(context) }
        see(R.string.set_auto_hidden)
        line(R.string.set_auto_hidden).performScrollTo().performClick()
        see(R.string.aa_allow_proxy_warning_title)
        assertFalse(PreferencesHelper.isAndroidAutoProxyStationsAllowed(context))
        tap(R.string.aa_allow_proxy_warning_enable)
        wait("Hidden stations") { PreferencesHelper.isAndroidAutoProxyStationsAllowed(context) }

        // A rule closes it, and it does not look as if it were on.
        rule(AppRule.TOR)
        wait("The closed switch") { shown(hasText(text(R.string.set_auto_show)) and isOff()) }
        line(R.string.set_auto_show).assertIsNotEnabled()
        assertFalse(shown(hasText(text(R.string.set_auto_hidden))))
    }

    @Test
    fun songPicturesAreOffUntilChosenAndKeepTheChoice() {
        store.edit().remove("stream_artwork_enabled").commit()
        PreferencesHelper.setCoverArtDisabled(context, false)
        screen.recreate()
        openPage(R.string.set_privacy)
        val songs = line(R.string.set_song_pictures).performScrollTo()
        val logos = line(R.string.prv_logos)
        songs.assertIsEnabled().assertIsOff()
        assertFalse(PreferencesHelper.isStreamArtworkEnabled(context))
        songs.performClick()
        wait("Pictures") { PreferencesHelper.isStreamArtworkEnabled(context) }
        logos.performScrollTo().performClick()
        // The screen is made anew, and the page stays. They have no effect now, but the choice is kept.
        see(R.string.prv_pictures_off)
        songs.assertIsNotEnabled().assertIsOn()
        assertTrue(PreferencesHelper.isCoverArtDisabled(context))
        logos.performScrollTo().performClick()
        see(R.string.set_song_pictures_detail)
        songs.performScrollTo().assertIsEnabled().assertIsOn().performClick()
        wait("No pictures") { !PreferencesHelper.isStreamArtworkEnabled(context) }
    }

    /** Each one also changes what it is for. */
    @Test
    fun everyOldPrivacyFunctionIsOnItsPage() {
        openPage(R.string.set_privacy)
        val switches = listOf(
            R.string.prv_directory to { !PreferencesHelper.isRadioBrowserApiDisabled(context) },
            R.string.prv_hidden_directory to { !PreferencesHelper.isRadioRegistryApiDisabled(context) },
            R.string.set_hide_names to { PreferencesHelper.hidesNamesOnLockScreen(context) },
            R.string.prv_logos to { !PreferencesHelper.isCoverArtDisabled(context) }
        )
        for ((title, value) in switches) for (step in 1..2) {
            val old = value()
            line(title).performScrollTo().performClick()
            wait(text(title)) { value() != old && shown(hasText(text(title)) and if (old) isOff() else isOn()) }
        }
        // Both are pages of their own, without a password.
        for ((title, page) in listOf(R.string.settings_app_lock to R.string.auth_dialog_title, R.string.prv_encrypt to R.string.prv_encrypt)) {
            line(title).performScrollTo().assertIsOff().performClick()
            wait(text(page)) { shown(hasTestTag("answer") and hasText(text(if (title == page) R.string.enc_button else R.string.pwd_set_button))) }
            back()
            see(R.string.prv_contact)
            line(title).assertIsOff()
        }
        back()
        gone(R.string.prv_contact)
        see(R.string.set_stations_detail)
    }

    /** What TalkBack says about a switch. Nothing is there that does nothing. */
    @Test
    fun everySwitchOnThePrivacyPageHasAName() {
        openPage(R.string.set_privacy)
        val names = rule.onAllNodes(isToggleable()).fetchSemanticsNodes().map { it.config[SemanticsProperties.Text].first().text }
        val expected = listOf(
            R.string.settings_app_lock, R.string.prv_encrypt, R.string.prv_directory, R.string.prv_hidden_directory, R.string.prv_logos,
            R.string.set_song_pictures, R.string.prv_history, R.string.set_hide_names
        ).map { text(it) }
        // The finger is only offered with a lock and a sensor.
        assertEquals(expected, names)
        assertTrue(rule.onAllNodes(isToggleable()).fetchSemanticsNodes().all { it.config[SemanticsProperties.Role] == Role.Switch })
    }

    /** What was played goes at once and is not written again. The last station of the player stays. */
    @Test
    fun theHistoryIsDeletedAndNotWrittenAgain() {
        val dao = RadioDatabase.getDatabase(context).radioDao()
        val played = PlayedRecently(context)
        val station = near.copy(id = 0, name = "Remembered", radioBrowserUuid = "uuid-of-a-test")
        val cache = DirectoryCache.of(context)
        val id = runBlocking { dao.insertStation(station) }
        try {
            PreferencesHelper.setKeepsHistory(context, true)
            fun write() {
                runBlocking { played.add(station); RadioRepository(context).updateLastPlayedAt(id) }
                cache.put("a list of a test", "[]")
            }
            fun last() = runBlocking { dao.getStationById(id)!!.lastPlayedAt }
            write()
            assertEquals(1, runBlocking { dao.countBrowseHistoryByUuid("uuid-of-a-test") })
            assertTrue(last() > 0 && cache.get("a list of a test") != null)
            PreferencesHelper.saveCurrentStation(context, near)

            openPage(R.string.set_privacy)
            line(R.string.prv_history).performScrollTo().assertIsOn().performClick()
            wait("Nothing left") { last() == 0L && runBlocking { played.all() }.isEmpty() }
            line(R.string.prv_history).assertIsOff()
            write()
            assertEquals(0L, last())
            assertTrue(runBlocking { played.all() }.isEmpty())
            PreferencesHelper.setKeepsHistory(context, true)
            assertEquals("The lists were kept", null, cache.get("a list of a test"))
            assertEquals(near.name, PreferencesHelper.getCurrentStation(context)?.name)
            write()
            assertTrue(last() > 0)
            // As if the app had ended before it could delete them
            PreferencesHelper.setKeepsHistory(context, false)
            screen.recreate()
            wait("Made up for") { last() == 0L && runBlocking { played.all() }.isEmpty() }
        } finally {
            runBlocking { dao.deleteStation(dao.getStationById(id)!!) }
        }
    }

    /** As on a full phone. It must not end the app, which would do the same again at its next start. */
    @Test
    fun aHistoryThatCanNotBeDeletedDoesNotStopTheApp() {
        val database = RadioDatabase.getDatabase(context).openHelper.writableDatabase
        val played = PlayedRecently(context)
        fun names() = runBlocking { played.all() }.map { it.station.name }
        runBlocking { played.clear(); PlayHistory.setKept(context, true); played.add(near.copy(name = "Remembered", radioBrowserUuid = "uuid-of-a-test")) }
        database.execSQL("CREATE TRIGGER stays_full BEFORE DELETE ON browse_history BEGIN SELECT RAISE(ABORT, 'full'); END")
        try {
            assertTrue(runCatching { runBlocking { PlayHistory.setKept(context, false) } }.exceptionOrNull() is SQLiteException)
            assertFalse(PreferencesHelper.keepsHistory(context))
            assertFalse(runBlocking { PlayHistory.tidy(context) })
            screen.recreate()
            link(MainActivity.TAB_SETTINGS)
            see(R.string.set_privacy)
            // The start has tried it by now, because the next one waits for it.
            assertFalse(runBlocking { PlayHistory.tidy(context) })
            assertEquals(listOf("Remembered"), names())
        } finally {
            database.execSQL("DROP TRIGGER stays_full")
        }
        screen.recreate()
        wait("Made up for") { names().isEmpty() }
    }

    private fun toasts(what: () -> Unit): List<String> {
        val seen = CopyOnWriteArrayList<String>()
        test.uiAutomation.setOnAccessibilityEventListener {
            if (it.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED && it.className?.contains("Toast") == true) seen += it.text.joinToString()
        }
        try {
            what()
            rule.waitUntil(10_000) { seen.isNotEmpty() }
        } finally {
            test.uiAutomation.setOnAccessibilityEventListener(null)
        }
        return seen
    }

    @Test
    fun errorsAreToldWithoutShortMessages() {
        PreferencesHelper.setToastMessagesDisabled(context, true)
        // The confirmation is muted, so the failure after it is the first message.
        val export = toasts {
            runBlocking { showToast(context, "Muted") }
            exportStations(context, Uri.parse("content://nowhere.invalid/stations"), FileFormat.CSV)
        }
        assertFalse(export.any { "Muted" in it })
        assertTrue("$export", export.any { text(R.string.export_error_message, "").trim() in it })

        val stream = toasts {
            LocalBroadcastManager.getInstance(context).sendBroadcast(
                Intent(RadioService.BROADCAST_STREAM_ERROR).putExtra(RadioService.EXTRA_STREAM_ERROR_TYPE, PlaybackError.GONE.type)
            )
        }
        assertTrue("$stream", stream.any { text(PlaybackError.GONE.text) in it })
    }

    @Test
    fun backLeavesOnePageAfterTheOther() {
        openPage(R.string.set_about)
        tap(R.string.set_licences)
        see(R.string.set_licences)
        wait("The licences") { shown(hasText("OpenSSL")) }
        rule.onNode(hasText("OpenSSL")).performClick()
        wait("The whole text") { shown(hasText("OpenSSL License", substring = true)) }
        // The sheet is a window of its own.
        test.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        wait("The list again") { !shown(hasText("OpenSSL License", substring = true)) && shown(hasText("Geologica")) }
        back()
        see(R.string.set_source)
        back()
        see(R.string.set_stations_detail)
        back()
        onTab(R.string.tab_radios)
    }
}
