package com.opensource.i2pradio.ui.settings

import android.Manifest
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.opensource.i2pradio.MainActivity
import com.opensource.i2pradio.PlayIntentFactory
import com.opensource.i2pradio.R
import com.opensource.i2pradio.RadioService
import com.opensource.i2pradio.recording.KeptRecording
import com.opensource.i2pradio.recording.RecordingPhase
import com.opensource.i2pradio.recording.SavedRecordings
import com.opensource.i2pradio.ui.RealAppTest
import java.text.SimpleDateFormat
import java.util.Locale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordingListTest : RealAppTest() {
    private fun ours() = SavedRecordings.list(context).filter { it.title == near.name }

    @After
    fun deleteOurs() = ours().forEach { SavedRecordings.delete(context, it) }

    @Test
    fun whatWasRecordedIsListedReadAndDeleted() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q)
            test.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.WRITE_EXTERNAL_STORAGE)
        deleteOurs()
        play(near)
        main {
            context.startService(
                Intent(context, RadioService::class.java).setAction(RadioService.ACTION_START_RECORDING)
                    .putExtra(PlayIntentFactory.STATION_NAME, near.name).putExtra(RadioService.EXTRA_RECORDING_ID, System.currentTimeMillis())
            )
        }
        wait("Recording") { states.playback.value.recording?.phase == RecordingPhase.RECORDING }
        Thread.sleep(2_000)
        assertEquals("While it runs", emptyList<KeptRecording>(), ours())
        link(MainActivity.TAB_SETTINGS, MainActivity.SETTINGS_SECTION_RECORDINGS)
        see(R.string.rec_title)
        assertFalse(shown(hasText(near.name) and isButton()))

        // The open page notices that it ended.
        tell(RadioService.ACTION_STOP_RECORDING)
        wait("The recording") { shown(hasContentDescription(text(R.string.rec_more, near.name))) }
        val recording = ours().single()
        assertTrue("${recording.bytes}", recording.bytes > 1_000)
        assertTrue(recording.mimeType, recording.mimeType.startsWith("audio/"))
        assertEquals("content", recording.uri.scheme)
        assertEquals(recording.bytes, context.contentResolver.openInputStream(recording.uri)!!.use { it.readBytes().size.toLong() })

        rule.onNode(hasContentDescription(text(R.string.rec_more, near.name))).performScrollTo().performClick()
        see(R.string.rec_delete)
        rule.onNode(hasText(text(R.string.rec_delete)) and isButton()).performScrollTo().performClick()
        wait("Gone") { ours().isEmpty() && !shown(hasContentDescription(text(R.string.rec_more, near.name))) }
    }

    @Test
    fun sizesHaveTheDigitsOfAllOtherNumbers() {
        val recordings = listOf(KeptRecording(Uri.EMPTY, "a.mp3", "audio/mpeg", 1_234_567, 7), KeptRecording(Uri.EMPTY, "b.mp3", "audio/mpeg", 20_000_000, 7))
        for (language in listOf("ar", "my", "fa", "hi", "en")) {
            val texts = context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocale(Locale(language)) })
            for (some in listOf(recordings, recordings.take(1))) {
                val text = ordinaryText(texts, some)
                assertEquals("$language: $text", "", text.filter { it.isDigit() && it !in '0'..'9' || it == '\u066B' })
                assertTrue("$language: $text", text.any { it in '0'..'9' })
            }
        }
    }

    @Test
    fun theNameOfAFileTellsTheStationAndTheTime() {
        fun of(name: String) = KeptRecording(Uri.EMPTY, name, "audio/mpeg", 1, 7)
        val began = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).parse("20261224_103311")!!.time
        for (end in listOf(".mp3", " (1).mp3", "_2.mp3")) {
            assertEquals("BBC World Service", of("BBC_World_Service_20261224_103311$end").title)
            assertEquals(began, of("BBC_World_Service_20261224_103311$end").startMillis)
        }
        assertEquals("Эхо 88 2", of("Эхо_88_2_20261224_103311.ogg").title)
        // Older versions left out all letters that are not Latin.
        assertEquals("_20261224_103311.mp3", of("_20261224_103311.mp3").title)
        assertEquals("song.mp3" to 7L, of("song.mp3").let { it.title to it.startMillis })
    }
}
