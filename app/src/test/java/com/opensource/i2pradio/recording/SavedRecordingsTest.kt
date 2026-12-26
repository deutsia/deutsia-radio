package com.opensource.i2pradio.recording

import android.net.Uri
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Test

class SavedRecordingsTest {

    private fun file(name: String, bytes: Long) = KeptRecording(mockk<Uri>(), name, "audio/mpeg", bytes, 0)

    @Test
    fun aFileInBothFoldersIsListedOnce() {
        val usual = listOf(file("A_20261224_103311.mp3", 5000))
        val same = file("A_20261224_103311.mp3", 5000)
        val others = listOf(file("A_20261224_103311.mp3", 6000), file("B_20261224_103311.mp3", 5000))
        assertEquals(usual + others, SavedRecordings.joined(usual, others + same))
    }
}
