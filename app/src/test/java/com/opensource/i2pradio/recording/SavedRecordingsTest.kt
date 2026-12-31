package com.opensource.i2pradio.recording

import android.net.Uri
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SavedRecordingsTest {

    private fun file(name: String, bytes: Long) = KeptRecording(mockk<Uri>(), name, "audio/mpeg", bytes, 0)

    @Test
    fun aFileInBothFoldersIsListedOnce() {
        val usual = listOf(file("A_20261224_103311.mp3", 5000))
        val same = file("A_20261224_103311.mp3", 5000)
        val others = listOf(file("A_20261224_103311.mp3", 6000), file("B_20261224_103311.mp3", 5000))
        assertEquals(usual + others, SavedRecordings.joined(usual, others + same, emptySet()))
    }

    @Test
    fun whatTheUserHasMadeIsNoRecording() {
        val stamp = "20240101_123456"
        for (name in listOf(
            "Radio_Eins_$stamp.mp3", "Радио_$stamp.oga", "A_${stamp}_part2.ts", "A_$stamp (1).m4a", "A_$stamp(2).mp4", "A_${stamp}_part3 (1).flac", "A_$stamp.MP3",
            // Android has no ending for Opus and WebM
            "Radio_$stamp", "_$stamp.aac"
        )) assertTrue(name, SavedRecordings.canBeOurs(name))
        for (name in listOf(
            "IMG_$stamp.jpg", "VID_$stamp.mp4", "PXL_${stamp}789.jpg", "PXL_$stamp.mp4", "PXL_${stamp}789.TS.mp4", "Screenshot_${stamp}_Chrome.jpg", "Screen_Recording_$stamp.mp4",
            "Recording_$stamp.m4a", "VID_$stamp (1).mp4", "A_$stamp.pdf", "A_$stamp.mp3.part", "$stamp.mp4", "A_${stamp}_edited.mp4", "Letter.mp3"
        )) assertFalse(name, SavedRecordings.canBeOurs(name))
    }

    @Test
    fun aRunningFileIsNotListedUnderItsOtherAddressEither() {
        val finished = file("B_20261224_103311.mp3", 5000)
        // It has grown between the two looks.
        val usual = listOf(file("A_20261224_103311.mp3", 5000), finished)
        val running = file("A_20261224_103311.mp3", 6000)
        assertEquals(listOf(finished), SavedRecordings.joined(usual, listOf(running), setOf(running.uri.toString())))
    }
}
