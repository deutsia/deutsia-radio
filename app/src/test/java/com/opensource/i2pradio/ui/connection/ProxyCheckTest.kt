package com.opensource.i2pradio.ui.connection

import com.opensource.i2pradio.R
import com.opensource.i2pradio.net.ProxySettings
import com.opensource.i2pradio.ui.state.Say
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.Credentials
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ProxyCheckTest {
    private val proxy = MockWebServer()

    @Before fun setUp() = proxy.start()
    @After fun tearDown() = proxy.shutdown()

    private fun check(seconds: Int, user: String = "") = runBlocking {
        ProxyCheck.run(ProxySettings("127.0.0.1", proxy.port, "HTTP", user, user, "NONE", seconds))
    }

    /** 10 seconds is the usual limit of OkHttp. */
    @Test
    fun aSlowProxyGetsTheTimeThatIsSet() {
        proxy.enqueue(MockResponse().setHeadersDelay(11, TimeUnit.SECONDS))
        assertTrue(check(30).works)
    }

    @Test
    fun aTestThatGivesUpSaysAfterHowLongAndBlamesNothing() {
        proxy.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val began = System.nanoTime()
        val check = check(1)
        assertFalse(check.works)
        assertEquals(Say(R.string.conn_test_slow, 1), check.says)
        assertTrue(System.nanoTime() - began < 5_000_000_000)
    }

    @Test
    fun aProxyThatIsNotThereIsNamedAsSuch() {
        proxy.shutdown()
        assertEquals(Say(R.string.conn_test_silent), check(30).says)
    }

    @Test
    fun aLoginWithoutATypeIsSentAsBasic() {
        proxy.enqueue(MockResponse().setResponseCode(407).addHeader("Proxy-Authenticate", "Basic realm=\"p\""))
        proxy.enqueue(MockResponse())
        assertTrue(check(30, "me").works)
        proxy.takeRequest()
        assertEquals(Credentials.basic("me", "me"), proxy.takeRequest().getHeader("Proxy-Authorization"))
    }
}
