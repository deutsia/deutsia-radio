package com.opensource.i2pradio.ui.settings

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isOff
import androidx.compose.ui.test.isOn
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import com.google.android.material.materialswitch.MaterialSwitch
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
        fun toggle(id: Int) = screenValue { it.findViewById<MaterialSwitch>(id) }
        val songs = toggle(R.id.songPicturesSwitch)
        val covers = toggle(R.id.disableCoverArtSwitch)
        assertTrue(songs.isShown && songs.isEnabled)
        assertFalse(songs.isChecked)
        assertFalse(PreferencesHelper.isStreamArtworkEnabled(context))
        main { songs.performClick() }
        assertTrue(PreferencesHelper.isStreamArtworkEnabled(context))
        main { covers.performClick() }
        assertFalse(songs.isEnabled)
        assertTrue(songs.isChecked)
        main { covers.performClick() }
        assertTrue(songs.isEnabled && songs.isChecked)
        main { songs.performClick() }
        assertFalse(PreferencesHelper.isStreamArtworkEnabled(context))
    }

    @Test
    fun everyOldPrivacyFunctionIsOnItsPage() {
        openPage(R.string.set_privacy)
        val ids = listOf(
            R.id.appLockSwitch, R.id.databaseEncryptionSwitch, R.id.disableRadioBrowserApiSwitch, R.id.disableRadioRegistryApiSwitch, R.id.disableCoverArtSwitch
        )
        ids.forEach { id -> assertTrue(context.resources.getResourceEntryName(id), screenValue { it.findViewById<View>(id).isShown }) }
        back()
        assertFalse(screenValue { it.findViewById<View>(R.id.privacyPage).isShown })
        see(R.string.set_stations_detail)
    }

    /** What TalkBack says about a switch, whose title is another view. */
    @Test
    fun everySwitchOnThePrivacyPageHasAName() {
        openPage(R.string.set_privacy)
        fun switches(view: View): List<MaterialSwitch> = when (view) {
            is MaterialSwitch -> listOf(view)
            is ViewGroup -> (0 until view.childCount).flatMap { switches(view.getChildAt(it)) }
            else -> emptyList()
        }
        val names = screenValue { switches(it.findViewById(R.id.privacyPage)).map { switch -> switch.contentDescription?.toString().orEmpty() } }
        assertEquals(9, names.size)
        assertEquals(names.size, names.filter { it.isNotEmpty() }.toSet().size)
        assertTrue(text(R.string.set_song_pictures) in names)
        assertTrue(text(R.string.set_hide_names) in names)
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
