package com.opensource.i2pradio.net

import android.content.Context
import com.opensource.i2pradio.ui.PreferencesHelper
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import okhttp3.Credentials
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Requests to the station directories log in to the forced proxy the way it is configured. */
class ApiHttpClientTest {

    private val proxy = MockWebServer()
    private val context = mockk<Context>(relaxed = true)

    @Before
    fun setUp() {
        proxy.start()
        mockkObject(PreferencesHelper)
        every { PreferencesHelper.isForceTorAll(any()) } returns false
        every { PreferencesHelper.isForceTorExceptI2P(any()) } returns false
        every { PreferencesHelper.isForceCustomProxy(any()) } returns true
        every { PreferencesHelper.isForceCustomProxyExceptTorI2P(any()) } returns false
        every { PreferencesHelper.isEmbeddedTorEnabled(any()) } returns false
        every { PreferencesHelper.getCustomProxyHost(any()) } returns "127.0.0.1"
        every { PreferencesHelper.getCustomProxyPort(any()) } returns proxy.port
        every { PreferencesHelper.getCustomProxyProtocol(any()) } returns "HTTP"
        every { PreferencesHelper.getCustomProxyUsername(any()) } returns "me"
        every { PreferencesHelper.getCustomProxyPassword(any()) } returns "secret"
        every { PreferencesHelper.getCustomProxyConnectionTimeout(any()) } returns 30
    }

    @After
    fun tearDown() {
        unmockkAll()
        proxy.shutdown()
    }

    /** The login sent after the proxy asked for one with [challenges]. */
    private fun loginFor(authType: String, vararg challenges: String): String? {
        every { PreferencesHelper.getCustomProxyAuthType(any()) } returns authType
        val refusal = MockResponse().setResponseCode(407)
        challenges.forEach { refusal.addHeader("Proxy-Authenticate", it) }
        proxy.enqueue(refusal)
        proxy.enqueue(MockResponse().setBody("[]"))
        val url = "http://api.example/json"
        val client = ApiHttpClient.builder(context, url, 5, 5)!!.build()
        client.newCall(Request.Builder().url(url).build()).execute().use { assertEquals(200, it.code) }
        assertNull(proxy.takeRequest().getHeader("Proxy-Authorization"))
        return proxy.takeRequest().getHeader("Proxy-Authorization")
    }

    @Test
    fun `digest login`() {
        val login = loginFor("DIGEST", "Digest realm=\"p\", nonce=\"n\", qop=\"auth\"").orEmpty()
        assertTrue(login, login.startsWith("Digest username=\"me\""))
    }

    @Test
    fun `digest login to a proxy that also accepts basic`() {
        val digest = "Digest realm=\"p\", nonce=\"n\", qop=\"auth\""
        for (challenges in listOf(arrayOf(digest, "Basic realm=\"p\""), arrayOf("Basic realm=\"p\"", digest))) {
            val login = loginFor("DIGEST", *challenges).orEmpty()
            assertTrue(login, login.startsWith("Digest username=\"me\""))
        }
    }

    @Test
    fun `digest login saved under its translated name`() {
        val login = loginFor("다이제스트", "Digest realm=\"p\", nonce=\"n\", qop=\"auth\"").orEmpty()
        assertTrue(login, login.startsWith("Digest username=\"me\""))
    }

    @Test
    fun `basic login`() {
        assertEquals(Credentials.basic("me", "secret"), loginFor("BASIC", "Basic realm=\"p\""))
    }

    @Test
    fun `a forced proxy without an address blocks the request`() {
        every { PreferencesHelper.getCustomProxyAuthType(any()) } returns "NONE"
        every { PreferencesHelper.getCustomProxyHost(any()) } returns ""
        assertNull(ApiHttpClient.builder(context, "https://api.example/", 5, 5))
    }

    /** The client was made under the old rule, and waited. */
    @Test
    fun `a client refuses once the rule has changed`() {
        every { PreferencesHelper.getCustomProxyAuthType(any()) } returns "NONE"
        val client = ApiHttpClient.builder(context, "http://api.example/", 5, 5)!!.build()
        val request = Request.Builder().url("http://api.example/").build()
        proxy.enqueue(MockResponse())
        client.newCall(request).execute().close()
        for (change in listOf<() -> Unit>(
            { every { PreferencesHelper.getCustomProxyPort(any()) } returns proxy.port + 1 },
            { every { PreferencesHelper.isForceTorAll(any()) } returns true }
        )) {
            change()
            assertThrows(IOException::class.java) { client.newCall(request).execute() }
        }
        assertEquals(1, proxy.requestCount)
    }

    @Test
    fun `a request that is under way ends when the rule changes`() {
        every { PreferencesHelper.getCustomProxyAuthType(any()) } returns "NONE"
        proxy.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val call = ApiHttpClient.builder(context, "http://api.example/", 30, 30)!!.build()
            .newCall(Request.Builder().url("http://api.example/").build())
        thread {
            proxy.takeRequest()
            RuleGuard.rulesChanged()
        }
        assertThrows(IOException::class.java) { call.execute() }
        assertTrue(call.isCanceled())
    }

    /** A logo or a list that is large, or comes slowly. */
    @Test
    fun `an answer that is still being read ends when the rule changes`() {
        every { PreferencesHelper.getCustomProxyAuthType(any()) } returns "NONE"
        proxy.enqueue(MockResponse().setBody("x".repeat(1000)).throttleBody(10, 1, TimeUnit.SECONDS))
        val call = ApiHttpClient.builder(context, "http://api.example/", 30, 30)!!.build()
            .newCall(Request.Builder().url("http://api.example/").build())
        call.execute().use { answer ->
            val body = answer.body!!.source()
            assertEquals('x'.code.toByte(), body.readByte())
            RuleGuard.rulesChanged()
            assertThrows(IOException::class.java) { body.readUtf8() }
        }
        assertTrue(call.isCanceled())
    }
}
