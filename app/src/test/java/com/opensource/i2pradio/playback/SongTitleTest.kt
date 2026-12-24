package com.opensource.i2pradio.playback

import org.junit.Assert.assertEquals
import org.junit.Test

class SongTitleTest {
    @Test
    fun splitsArtistAndTitle() {
        assertEquals("Artist" to "Song", SongTitle.split("Artist - Song"))
        assertEquals("Artist" to "Song - Live", SongTitle.split("Artist - Song - Live"))
        assertEquals("Artist" to "Song", SongTitle.split("Artist | Song"))
    }

    @Test
    fun aDashWithoutAnArtistIsNotPartOfTheTitle() {
        assertEquals(null to "\"Song.mp3\"", SongTitle.split("- \"Song.mp3\""))
        assertEquals(null to "Song", SongTitle.split(" - Song"))
    }

    @Test
    fun otherLinesStayAsTheyAre() {
        assertEquals(null to "News at 5", SongTitle.split("News at 5"))
        assertEquals(null to "-5 degrees", SongTitle.split("-5 degrees"))
        assertEquals(null to "-", SongTitle.split("-"))
        assertEquals(null to "Artist -", SongTitle.split("Artist -"))
    }
}
