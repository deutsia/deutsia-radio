package com.opensource.i2pradio.playback

import com.opensource.i2pradio.RadioService.Companion.ERROR_TYPE_STATION_AUTH_REQUIRED
import com.opensource.i2pradio.RadioService.Companion.ERROR_TYPE_STATION_GEOBLOCKED
import com.opensource.i2pradio.RadioService.Companion.ERROR_TYPE_STATION_GONE
import com.opensource.i2pradio.RadioService.Companion.ERROR_TYPE_STREAM_FAILED
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HttpFailureTest {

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
