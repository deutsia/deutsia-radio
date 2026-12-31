package com.opensource.i2pradio.util

import androidx.test.platform.app.InstrumentationRegistry
import coil.request.CachePolicy
import coil.request.ErrorResult
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.opensource.i2pradio.net.LogoOwner
import com.opensource.i2pradio.ui.LocalServer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.GZIPOutputStream

/** A logo whose server sends on and on. */
class EndlessLogoTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun load(url: String) = runBlocking {
        SecureImageLoader.execute(context, ImageRequest.Builder(context).data(url).memoryCachePolicy(CachePolicy.DISABLED).build(), LogoOwner(false))
    }

    @Test
    fun aLogoWithoutAnEndIsGivenUp() {
        val sent = AtomicLong()
        LocalServer {
            val out = it.getOutputStream()
            out.write("HTTP/1.1 200 OK\r\nContent-Type: image/png\r\nConnection: close\r\n\r\n".toByteArray())
            val some = ByteArray(64 * 1024)
            while (sent.get() < 60_000_000) {
                out.write(some)
                sent.addAndGet(some.size.toLong())
            }
        }.use { server ->
            assertTrue(load("${server.url}/endless.png") is ErrorResult)
            assertTrue("$sent", sent.get() < 20_000_000)
        }
    }

    @Test
    fun aPackedLogoIsCountedUnpacked() {
        val packed = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { zip -> repeat(100) { zip.write(ByteArray(1024 * 1024)) } } }.toByteArray()
        LocalServer {
            it.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Type: image/png\r\nContent-Encoding: gzip\r\nContent-Length: ${packed.size}\r\nConnection: close\r\n\r\n".toByteArray() + packed)
        }.use { server ->
            val error = (load("${server.url}/packed.png") as ErrorResult).throwable
            assertTrue("$error", error is java.io.IOException)
        }
    }

    @Test
    fun anOrdinaryLogoIsLoaded() {
        val png = android.graphics.Bitmap.createBitmap(64, 64, android.graphics.Bitmap.Config.ARGB_8888).let { bitmap ->
            ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        }
        LocalServer.bytes("image/png", png).use { assertTrue(load("${it.url}/logo.png") is SuccessResult) }
    }
}
