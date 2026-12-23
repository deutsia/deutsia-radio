package com.opensource.i2pradio.playback

import android.graphics.Bitmap
import android.graphics.Color
import androidx.media3.common.Metadata
import androidx.media3.extractor.metadata.icy.IcyInfo
import androidx.media3.extractor.metadata.id3.ApicFrame
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.net.ProxySettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream

@RunWith(AndroidJUnit4::class)
class TrackPicturesTest {

    private fun png(width: Int, height: Int, color: Int = Color.RED): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.RGB_565).apply { eraseColor(color) }
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun size(bytes: ByteArray) = TrackPictureDecoder.decode(bytes)?.let { it.width to it.height }

    @Test
    fun decodesToAHarmlessSize() {
        assertEquals(600 to 600, size(png(600, 600)))
        assertEquals(1024 to 512, size(png(3000, 1500)))
        assertEquals(1024 to 1024, size(png(1500, 1500)))
    }

    @Test
    fun refusesWhatIsNoCover() {
        assertNull(size(png(1, 1)))
        assertNull(size(png(1000, 10)))
        assertNull(size(png(8000, 7000)))
        assertNull(size("<html>".toByteArray()))
        assertNull(size(ByteArray(0)))
        assertNull(size(png(600, 600).copyOf(60)))
    }

    @Test
    fun showsAnEmbeddedPictureUntilTheNextSong() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        withContext(Dispatchers.Main) {
            val scope = CoroutineScope(Dispatchers.Main)
            val pictures = TrackPictures(context, scope) {}
            pictures.begin("http://radio.example/list.pls", "http://radio.example/live", ProxyType.NONE, ProxySettings())
            pictures.onMetadata(Metadata(ApicFrame("image/png", null, 3, png(300, 300, Color.BLUE))))
            pictures.onMetadata(Metadata(IcyInfo(ByteArray(0), "One", null)))
            val shown = withTimeout(5_000) { TrackPictures.current.first { it != null } }
            assertNotNull(shown)
            assertEquals("http://radio.example/list.pls", shown!!.stationUrl)
            assertEquals(Color.BLUE, shown.bitmap.getPixel(10, 10))
            pictures.onMetadata(Metadata(IcyInfo(ByteArray(0), "Two", null)))
            assertNull(TrackPictures.current.value)
            pictures.release()
            scope.cancel()
        }
    }
}
