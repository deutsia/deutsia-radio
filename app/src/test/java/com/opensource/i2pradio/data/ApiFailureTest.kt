package com.opensource.i2pradio.data

import android.content.Context
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.radiobrowser.HttpStatusException
import com.opensource.i2pradio.data.radiobrowser.RadioBrowserClient
import com.opensource.i2pradio.data.radiobrowser.RadioBrowserResult
import com.opensource.i2pradio.data.radiobrowser.RadioBrowserServerManager
import com.opensource.i2pradio.data.radiobrowser.RadioBrowserStation
import com.opensource.i2pradio.data.radiobrowser.WebPage
import com.opensource.i2pradio.data.radiobrowser.WebSearch
import com.opensource.i2pradio.data.radioregistry.RadioRegistryClient
import com.opensource.i2pradio.data.radioregistry.RadioRegistryResult
import com.opensource.i2pradio.data.radioregistry.RequestBlockedException
import com.opensource.i2pradio.ui.PreferencesHelper
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** A directory that is down is a failure, never an empty list of stations. */
class ApiFailureTest {

    private val server = MockWebServer()
    private val context = mockk<Context>(relaxed = true)
    private var answer = MockResponse()

    @Before
    fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = answer
        }
        server.start()
        every { context.getString(R.string.error_radio_browser_unavailable) } returns UNAVAILABLE
        mockkObject(PreferencesHelper, RadioBrowserServerManager)
        every { PreferencesHelper.isForceTorAll(any()) } returns false
        every { PreferencesHelper.isForceTorExceptI2P(any()) } returns false
        every { PreferencesHelper.isForceCustomProxy(any()) } returns false
        every { PreferencesHelper.isForceCustomProxyExceptTorI2P(any()) } returns false
        every { PreferencesHelper.isEmbeddedTorEnabled(any()) } returns false
        every { PreferencesHelper.isRadioBrowserApiDisabled(any()) } returns false
        every { PreferencesHelper.isRadioRegistryApiDisabled(any()) } returns false
        coEvery { RadioBrowserServerManager.getApiBaseUrl(any()) } returns server.url("/json").toString()
        coEvery { RadioBrowserServerManager.cycleToNextServer() } returns "next"
        RadioRegistryClient.testInterceptor = okhttp3.Interceptor { chain ->
            val url = server.url(chain.request().url.encodedPath)
            chain.proceed(chain.request().newBuilder().url(url).build())
        }
    }

    @After
    fun tearDown() {
        RadioRegistryClient.testInterceptor = null
        unmockkAll()
        server.shutdown()
    }

    private fun search(response: MockResponse): RadioBrowserResult<WebPage> {
        answer = response
        return runBlocking { RadioBrowserClient(context).search(WebSearch(name = "jazz")) }
    }

    private fun registry(response: MockResponse) = runBlocking {
        answer = response
        RadioRegistryClient(context).getStations()
    }

    @Test
    fun `an error page is a failure`() {
        val result = search(MockResponse().setBody(HTML)) as RadioBrowserResult.Error
        assertEquals(UNAVAILABLE, result.message)
        assertEquals("every server is tried", 3, server.requestCount)
        assertTrue(registry(MockResponse().setBody(HTML)) is RadioRegistryResult.Error)
    }

    @Test
    fun `a cut off list is a failure`() {
        val result = search(MockResponse().setBody("[$STATION,{\"name\":\"B")) as RadioBrowserResult.Error
        assertEquals(UNAVAILABLE, result.message)
        assertTrue(registry(MockResponse().setBody("{\"stations\":[{\"name\":\"B")) is RadioRegistryResult.Error)
    }

    @Test
    fun `an empty body is a failure`() {
        assertEquals(UNAVAILABLE, (search(MockResponse()) as RadioBrowserResult.Error).message)
        assertTrue(registry(MockResponse()) is RadioRegistryResult.Error)
    }

    @Test
    fun `a 503 is reported as an outage`() {
        val result = search(MockResponse().setResponseCode(503)) as RadioBrowserResult.Error
        assertEquals(UNAVAILABLE, result.message)
        assertEquals(503, (result.exception as HttpStatusException).code)
        assertTrue(registry(MockResponse().setResponseCode(503)) is RadioRegistryResult.Error)
    }

    @Test
    fun `a lost connection is reported as an outage`() {
        val result = search(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)) as RadioBrowserResult.Error
        assertEquals(UNAVAILABLE, result.message)
    }

    @Test
    fun `a request without its forced proxy is refused with a translated reason`() {
        every { PreferencesHelper.isForceCustomProxy(any()) } returns true
        every { PreferencesHelper.getCustomProxyHost(any()) } returns ""
        every { PreferencesHelper.getCustomProxyPort(any()) } returns 0
        every { PreferencesHelper.getCustomProxyProtocol(any()) } returns "HTTP"
        every { PreferencesHelper.getCustomProxyUsername(any()) } returns ""
        every { PreferencesHelper.getCustomProxyPassword(any()) } returns ""
        every { PreferencesHelper.getCustomProxyAuthType(any()) } returns "NONE"
        every { PreferencesHelper.getCustomProxyConnectionTimeout(any()) } returns 30
        every { context.getString(R.string.error_directory_blocked) } returns "translated refusal"
        val refused = search(MockResponse()) as RadioBrowserResult.Error
        assertEquals("translated refusal", refused.message)
        assertTrue(refused.exception is RequestBlockedException)
        assertTrue((registry(MockResponse()) as RadioRegistryResult.Error).exception is RequestBlockedException)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `other statuses keep their code`() {
        assertEquals("HTTP 404", (search(MockResponse().setResponseCode(404)) as RadioBrowserResult.Error).message)
    }

    @Test
    fun `an empty list is a success`() {
        val page = (search(MockResponse().setBody("[]")) as RadioBrowserResult.Success).data
        assertEquals(emptyList<RadioBrowserStation>(), page.stations)
        assertEquals(0, page.received)
    }

    @Test
    fun `one bad entry does not lose the others`() {
        val result = search(MockResponse().setBody("[42,$STATION]")) as RadioBrowserResult.Success
        assertEquals(listOf("A"), result.data.stations.map { it.name })
        assertEquals("it still counts for the next page", 2, result.data.received)
    }

    private companion object {
        const val UNAVAILABLE = "translated outage message"
        const val HTML = "<html><body>503 Service Unavailable</body></html>"
        const val STATION = "{\"stationuuid\":\"1\",\"name\":\"A\",\"url\":\"http://a.example/s\"}"
    }
}
