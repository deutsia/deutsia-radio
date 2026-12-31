package com.opensource.i2pradio.playback

import android.util.Log
import com.opensource.i2pradio.RadioService
import com.opensource.i2pradio.RadioService.Companion.ERROR_TYPE_STATION_AUTH_REQUIRED
import com.opensource.i2pradio.RadioService.Companion.ERROR_TYPE_STATION_GEOBLOCKED
import com.opensource.i2pradio.RadioService.Companion.ERROR_TYPE_STATION_GONE
import com.opensource.i2pradio.RadioService.Companion.ERROR_TYPE_STREAM_FAILED
import com.opensource.i2pradio.util.PlaylistResolver
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HttpFailureTest {

    /** Every address without an ending is looked at first, and only few of them are playlists. */
    @Test
    fun `an ordinary station that is gone is not called a playlist`() = MockWebServer().use { server ->
        mockkStatic(Log::class)
        try {
            every { Log.w(any(), any<String>()) } returns 0
            every { Log.d(any(), any()) } returns 0
            val client = OkHttpClient()
            val address = server.url("").toString().removeSuffix("/")
            fun told(path: String, answer: MockResponse): String {
                server.enqueue(answer)
                val url = address + path
                return HttpFailure.beforePlaying(url, PlaylistResolver.resolve(url, client) { true } as PlaylistResolver.Result.Failed)
            }
            assertEquals(RadioService.ERROR_TYPE_STATION_GONE, told("/live", MockResponse().setResponseCode(404)))
            assertEquals(RadioService.ERROR_TYPE_STATION_GEOBLOCKED, told("/live", MockResponse().setResponseCode(403)))
            assertEquals(RadioService.ERROR_TYPE_STATION_AUTH_REQUIRED, told("/live", MockResponse().setResponseCode(401)))
            assertEquals(RadioService.ERROR_TYPE_STREAM_FAILED, told("/live", MockResponse().setResponseCode(503)))
            assertEquals(RadioService.ERROR_TYPE_PLAYLIST_UNREADABLE, told("/live.pls", MockResponse().setResponseCode(404)))
            assertEquals(RadioService.ERROR_TYPE_PLAYLIST_UNREADABLE, told("/live", MockResponse().setHeader("Content-Type", "audio/x-scpls").setBody("[playlist]")))
            server.shutdown()
            assertEquals(RadioService.ERROR_TYPE_STREAM_FAILED, told("/live", MockResponse()))
        } finally {
            unmockkStatic(Log::class)
        }
    }

    private fun type(status: Int, segment: Boolean = false, refusals: Int = 1, retries: Boolean = true) =
        HttpFailure.errorType(status, segment, refusals, retries)

    @Test
    fun `a first refusal is not shown while the app tries again`() {
        for (status in listOf(403, 404, 410, 451)) {
            assertNull(type(status))
            assertNull(type(status, segment = true))
        }
    }

    @Test
    fun `a refused stream or playlist is named from the second time on`() {
        for (refusals in 2..5) {
            assertEquals(ERROR_TYPE_STATION_GONE, type(404, refusals = refusals))
            assertEquals(ERROR_TYPE_STATION_GONE, type(410, refusals = refusals))
            assertEquals(ERROR_TYPE_STATION_GEOBLOCKED, type(403, refusals = refusals))
            assertEquals(ERROR_TYPE_STATION_GEOBLOCKED, type(451, refusals = refusals))
        }
    }

    @Test
    fun `without auto-reconnect it is named at once`() {
        assertEquals(ERROR_TYPE_STATION_GONE, type(404, retries = false))
        assertEquals(ERROR_TYPE_STATION_GEOBLOCKED, type(403, retries = false))
        assertEquals(ERROR_TYPE_STREAM_FAILED, type(404, segment = true, retries = false))
    }

    @Test
    fun `a missing segment never says that the station is gone`() {
        for (status in listOf(403, 404, 410, 451)) for (refusals in 2..5) {
            assertEquals(ERROR_TYPE_STREAM_FAILED, type(status, segment = true, refusals = refusals))
        }
    }

    @Test
    fun `a missing login is shown at once, retrying does not help`() {
        assertEquals(ERROR_TYPE_STATION_AUTH_REQUIRED, type(401))
        assertEquals(ERROR_TYPE_STATION_AUTH_REQUIRED, type(401, segment = true))
    }

    @Test
    fun `other statuses have no message of their own`() {
        for (status in listOf(400, 429, 500, 502, 503)) assertNull(type(status, refusals = 9, retries = false))
    }
}
