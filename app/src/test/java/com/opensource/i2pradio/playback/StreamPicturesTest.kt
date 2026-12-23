package com.opensource.i2pradio.playback

import com.opensource.i2pradio.playback.PictureSource.Embedded
import com.opensource.i2pradio.playback.PictureSource.Linked
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StreamPicturesTest {
    private val pictures = StreamPictures()
    private val picture = byteArrayOf(1, 2)
    private fun current() = pictures.current { true }

    @Test
    fun `a new song without a picture has none`() {
        pictures.add("One", picture, "http://a.example/1")
        assertEquals(Embedded(picture), current())
        pictures.add("Two", null, null)
        assertNull(current())
    }

    @Test
    fun `what comes before the first title belongs to it`() {
        pictures.add(null, picture, null)
        pictures.add("One", null, null)
        assertEquals(Embedded(picture), current())
    }

    @Test
    fun `the same or an empty title changes nothing`() {
        pictures.add("One", null, "http://a.example/1")
        val before = current()
        pictures.add(" One ", null, " ")
        pictures.add("", ByteArray(0), null)
        pictures.add(null, null, null)
        assertEquals(before, current())
    }

    @Test
    fun `one address for all songs is a new picture for each`() {
        pictures.add("One", null, "http://a.example/now")
        val first = current()
        pictures.add("Two", null, "http://a.example/now")
        assertNotEquals(first, current())
        assertEquals("http://a.example/now", (current() as Linked).url)
    }

    @Test
    fun `an embedded picture needs no request, so it comes first`() {
        pictures.add("One", null, "http://a.example/1")
        pictures.add("One", picture, null)
        assertEquals(Embedded(byteArrayOf(1, 2)), current())
    }

    @Test
    fun `an address that is not allowed is not used`() {
        pictures.add("One", null, "http://a.example/1")
        assertNull(pictures.current { false })
        assertFalse(current().toString().contains("example"))
    }
}
