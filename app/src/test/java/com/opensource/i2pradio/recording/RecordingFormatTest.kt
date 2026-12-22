package com.opensource.i2pradio.recording

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RecordingFormatTest {

    @get:Rule val folder = TemporaryFolder()

    @Test
    fun `codec hint wins over content type, which wins over the url`() {
        assertEquals("aac", RecordingFormat.choose("AAC+", "audio/mpeg", "http://x/live.ogg"))
        assertEquals("mp3", RecordingFormat.choose("UNKNOWN", "audio/mpeg; charset=x", "http://x/live.ogg"))
        assertEquals("ogg", RecordingFormat.choose("", "application/octet-stream", "http://x/live.ogg"))
        assertEquals("mp3", RecordingFormat.choose("", "", "http://x/live"))
    }

    @Test
    fun `streams with video keep their container`() {
        assertEquals("ts", RecordingFormat.choose("AAC,H.264", "", ""))
        assertEquals("mp4", RecordingFormat.choose("MP4,H.264", "", ""))
    }

    @Test
    fun `recordings of the same second do not overwrite each other`() {
        val names = List(3) { RecordingStorage.createUnique(folder.root, "T_1", "mp3").name }
        assertEquals(listOf("T_1.mp3", "T_1 (2).mp3", "T_1 (3).mp3"), names)
        assertTrue(folder.root.listFiles()!!.size == 3)
    }
}
