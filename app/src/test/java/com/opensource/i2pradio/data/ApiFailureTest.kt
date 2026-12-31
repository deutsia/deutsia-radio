package com.opensource.i2pradio.data

import android.content.Context
import android.net.ConnectivityManager
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.radiobrowser.HttpStatusException
import com.opensource.i2pradio.data.radiobrowser.RadioBrowserClient
import com.opensource.i2pradio.data.radiobrowser.RadioBrowserOfflineCatalog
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
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream

/** A directory that is down is a failure, never an empty list of stations. */
class ApiFailureTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val server = MockWebServer()
    private val context = mockk<Context>(relaxed = true)
    private var answer = MockResponse()
    private var hasCopy = false
    private var blanksInCopy = 0
    private val asked = java.util.Collections.synchronizedList(mutableListOf<String>())

    @Before
    fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                if (!path.startsWith("/backup/")) return answer
                asked += path
                return when {
                    !hasCopy -> MockResponse().setResponseCode(503)
                    path == "/backup/" -> MockResponse().setBody("<a href=\"$DUMP\">$DUMP</a>")
                    else -> MockResponse().setBody(Buffer().write(ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { zip -> repeat(blanksInCopy) { zip.write(ByteArray(1024 * 1024) { 32 }) }; zip.write(COPY.toByteArray()) } }.toByteArray()))
                }
            }
        }
        server.start()
        RadioBrowserOfflineCatalog.reset()
        RadioBrowserOfflineCatalog.host = server.url("/backup/").toString()
        every { context.cacheDir } returns folder.root
        every { context.getSystemService(ConnectivityManager::class.java) } returns mockk(relaxed = true)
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
        RadioBrowserOfflineCatalog.reset()
        unmockkAll()
        server.shutdown()
    }

    private fun search(response: MockResponse): RadioBrowserResult<WebPage> {
        answer = response
        return runBlocking { RadioBrowserClient(context).search(WebSearch(name = "jazz")) }
    }

    @Test
    fun `a directory that is down is answered from its copy, which is loaded once and never told the words`() {
        hasCopy = true
        val page = (search(MockResponse().setResponseCode(503)) as RadioBrowserResult.Success).data
        assertEquals(listOf("Jazz copy"), page.stations.map { it.name })
        assertEquals(RadioBrowserOfflineCatalog.timeOf(DUMP), page.copyAt)
        search(MockResponse().setResponseCode(503))
        assertEquals(listOf("/backup/", "/backup/$DUMP"), asked.toList())
        val countries = runBlocking { RadioBrowserClient(context).getCountries() } as RadioBrowserResult.Success
        assertEquals(listOf("DE" to 2), countries.data.map { it.iso3166_1 to it.stationCount })
    }

    @Test
    fun `the copy is not asked for while the directory answers or refuses`() {
        hasCopy = true
        assertEquals(null, (search(MockResponse().setBody("[]")) as RadioBrowserResult.Success).data.copyAt)
        assertTrue(search(MockResponse().setResponseCode(404)) is RadioBrowserResult.Error)
        assertEquals(emptyList<String>(), asked.toList())
    }

    @Test
    fun `nobody is asked for the copy when Tor is required and missing or the directory is switched off`() {
        hasCopy = true
        every { PreferencesHelper.isForceTorAll(any()) } returns true
        assertTrue((search(MockResponse().setResponseCode(503)) as RadioBrowserResult.Error).exception is RequestBlockedException)
        every { PreferencesHelper.isForceTorAll(any()) } returns false
        every { PreferencesHelper.isRadioBrowserApiDisabled(any()) } returns true
        assertEquals(0, (search(MockResponse().setResponseCode(503)) as RadioBrowserResult.Success).data.stations.size)
        assertEquals(emptyList<String>(), asked.toList())
    }

    @Test
    fun `without a copy it stays a failure, and the server of the copy is left alone for a while`() {
        repeat(3) { assertTrue(search(MockResponse().setResponseCode(503)) is RadioBrowserResult.Error) }
        assertEquals(listOf("/backup/"), asked.toList())
    }

    private fun registry(response: MockResponse) = runBlocking {
        answer = response
        RadioRegistryClient(context).getStations()
    }

    @Test
    fun `an error page is a failure`() {
        val result = search(MockResponse().setBody(HTML)) as RadioBrowserResult.Error
        assertEquals(UNAVAILABLE, result.message)
        assertEquals("every server is tried", 3, server.requestCount - asked.size)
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

    @Test
    fun `a copy that unpacks to far too much is not kept`() {
        hasCopy = true
        blanksInCopy = 300
        assertTrue(search(MockResponse().setResponseCode(503)) is RadioBrowserResult.Error)
        assertEquals(emptyList<String>(), folder.root.list().orEmpty().toList())
    }

    /** A small packed answer can be hundreds of MB. */
    @Test
    fun `an answer without an end is a failure`() {
        val packed = Buffer().write(ByteArrayOutputStream().also { out ->
            GZIPOutputStream(out).use { zip ->
                zip.write("{\"stations\":[".toByteArray())
                repeat(40) { zip.write(ByteArray(1024 * 1024) { ' '.code.toByte() }) }
                zip.write("]}".toByteArray())
            }
        }.toByteArray())
        fun answer() = MockResponse().setHeader("Content-Encoding", "gzip").setBody(packed.clone())
        assertTrue(registry(answer()) is RadioRegistryResult.Error)
        assertTrue((search(answer()) as RadioBrowserResult.Error).exception is java.io.IOException)
        assertTrue(packed.size < 1_000_000)
    }

    private companion object {
        const val DUMP = "radiobrowser_stations_20261224_104721.json.gz"
        const val COPY = """[{"stationuuid":"1","name":"Jazz copy","url_stream":"http://a.example/s","tags":"jazz","iso_3166_1":"DE"},{"stationuuid":"2","name":"Rock copy","url_stream":"http://b.example/s","tags":"rock","iso_3166_1":"DE"}]"""
        const val UNAVAILABLE = "translated outage message"
        const val HTML = "<html><body>503 Service Unavailable</body></html>"
        const val STATION = "{\"stationuuid\":\"1\",\"name\":\"A\",\"url\":\"http://a.example/s\"}"
    }
}
