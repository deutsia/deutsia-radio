package com.opensource.i2pradio.ui.settings

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.opensource.i2pradio.R
import com.opensource.i2pradio.recording.RecordingStorage
import com.opensource.i2pradio.recording.SavedRecordings
import com.opensource.i2pradio.recording.SealedRecordings
import com.opensource.i2pradio.ui.theme.Look
import com.opensource.i2pradio.ui.theme.RadioTheme
import com.opensource.i2pradio.utils.OwnLibrary
import com.opensource.i2pradio.utils.RecordingKeys
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.File

/** The recordings of an encrypted library on their page. */
@SdkSuppress(minSdkVersion = 29)
class SealedListTest {
    @get:Rule
    val rule = createComposeRule()

    private val test = InstrumentationRegistry.getInstrumentation()
    private val context = test.targetContext
    private val own = OwnLibrary(context)
    private val sound = test.context.assets.open("streams/a.mp3").use { it.readBytes() }
    private var scale by mutableFloatStateOf(1f)
    private lateinit var before: Set<android.net.Uri>

    @Before
    fun setUp() {
        own.begin()
        own.restart()
        own.add("Eins")
        own.setPassword(PASSWORD)
        before = SavedRecordings.ordinary(context).map { it.uri }.toSet()
        own.setEncrypted(PASSWORD, true)
        own.restart()
        own.logIn(PASSWORD)
        for ((name, isWhole) in listOf("Klassik" to true, "Jazz" to false)) {
            val meta = SealedRecordings.metaOf(name, "", "mp3", false, 1_766_000_000_000)
            SealedRecordings.begin(context, RecordingKeys.publicKey(context)!!, meta, isRecording = true).let {
                it.writer.write(sound)
                if (isWhole) it.writer.finish(12_000)
                it.close(keeps = true)
            }
        }
        RecordingStorage(context).create("Offen_20261224_103311", "mp3", segmented = false).run {
            stream.use { it.write(sound) }
            keep()
        }
    }

    @After
    fun tearDown() {
        ordinary().forEach { SavedRecordings.delete(context, it) }
        own.end()
    }

    private fun ordinary() = SavedRecordings.ordinary(context).filter { it.uri !in before }
    private fun text(id: Int, vararg args: Any) = context.getString(id, *args)
    private fun shows(matcher: SemanticsMatcher) = rule.onAllNodes(matcher).fetchSemanticsNodes(false).isNotEmpty()
    private fun wait(isThere: () -> Boolean) = rule.waitUntil(20_000, isThere)
    private fun tap(matcher: SemanticsMatcher) = rule.onNode(matcher).performScrollTo().performClick()
    private fun button(id: Int) = hasText(text(id)) and hasClickAction()

    private fun picture(name: String) {
        rule.waitForIdle()
        Thread.sleep(400)
        // Null on Android 11 while a window is protected
        val shot = test.uiAutomation.takeScreenshot() ?: return
        File(context.getExternalFilesDir(null), "$name.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun position() = rule.onAllNodes(hasTestTag("position")).fetchSemanticsNodes(false).firstOrNull()?.config?.getOrNull(SemanticsProperties.Text)?.joinToString("")

    @Test
    fun theyArePlayedSavedMovedAndDeletedHere() {
        rule.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.FontScale(scale)) {
                RadioTheme(Look()) { key(scale) { Column(Modifier.verticalScroll(rememberScrollState())) { RecordingList(null, null) } } }
            }
        }
        wait { shows(hasText("Klassik")) }
        assertTrue(shows(hasText(text(R.string.rec_cut_off), substring = true)))
        assertTrue(shows(hasText(text(R.string.rec_ordinary), substring = true)))
        assertTrue("what would be moved", shows(hasTestTag("names") and hasText(ordinary().single().fileName, substring = true)))
        picture("list")

        tap(hasText("Klassik") and hasClickAction())
        wait { position() in listOf("00:01", "00:02", "00:03") }
        picture("player")
        rule.onNode(hasContentDescription(text(R.string.rec_position))).assertIsDisplayed()
        tap(button(R.string.rec_pause))
        wait { shows(button(R.string.rec_play)) }
        tap(hasTestTag("save"))
        wait { shows(hasText(text(R.string.rec_save_file_warning))) }
        picture("save")
        tap(hasTestTag("save now"))
        wait { ordinary().size == 2 }
        assertTrue(ordinary().all { it.bytes == sound.size.toLong() })

        // Only what the page shows is moved
        wait { shows(hasTestTag("names") and hasText("Klassik", substring = true)) }
        tap(hasTestTag("move"))
        wait { ordinary().isEmpty() && !shows(hasTestTag("move")) }
        wait { SealedRecordings.list(context).recordings.map { it.title }.sorted() == listOf("Jazz", "Klassik", "Offen") }
        tap(hasContentDescription(text(R.string.rec_more, "Offen")))
        wait { shows(button(R.string.rec_delete)) }
        tap(button(R.string.rec_delete))
        wait { !shows(hasText("Offen")) }
        assertEquals(2, SealedRecordings.list(context).recordings.size)
        scale = 2f
        rule.waitForIdle()
        wait { shows(hasText("Klassik")) }
        picture("large")
        tap(hasText("Klassik") and hasClickAction())
        wait { position() != null }
        picture("large player")
    }

    private companion object {
        const val PASSWORD = "nur ein Test"
    }
}
