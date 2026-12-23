package com.opensource.i2pradio.auto

import android.content.Context
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.data.RadioStationPasswordHelper
import com.opensource.i2pradio.ui.PreferencesHelper
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy

class AndroidAutoProxyHttpTest {

    private val context = mockk<Context>()

    @Before
    fun setUp() {
        mockkObject(PreferencesHelper, RadioStationPasswordHelper)
        every { PreferencesHelper.isAndroidAutoEnabled(any()) } returns true
        every { PreferencesHelper.isForceTorAll(any()) } returns false
        every { PreferencesHelper.isForceTorExceptI2P(any()) } returns false
        every { PreferencesHelper.isForceCustomProxy(any()) } returns false
        every { PreferencesHelper.isForceCustomProxyExceptTorI2P(any()) } returns false
        every { PreferencesHelper.isEmbeddedTorEnabled(any()) } returns false
        every { RadioStationPasswordHelper.getDecryptedPassword(any(), any()) } returns ""
    }

    @After fun tearDown() = unmockkAll()

    private fun client(type: ProxyType, url: String = "http://radio.example/x.mp3", host: String = "", port: Int = 4444) =
        AndroidAutoProxyHttp.buildClient(
            context,
            RadioStation(name = "s", streamUrl = url, proxyType = type.name, proxyHost = host, proxyPort = port)
        )

    private fun assertProxy(proxy: Proxy?, type: Proxy.Type, port: Int) {
        assertEquals(type, proxy?.type())
        assertEquals("127.0.0.1:$port", (proxy?.address() as InetSocketAddress).let { "${it.hostString}:${it.port}" })
    }

    @Test
    fun `hidden service with type NONE goes through its proxy`() {
        assertProxy(client(ProxyType.NONE, "http://abc.onion/x").proxy, Proxy.Type.SOCKS, 9050)
        assertProxy(client(ProxyType.NONE, "http://abc.i2p/x").proxy, Proxy.Type.HTTP, 4444)
    }

    @Test
    fun `tor station saved with the I2P preset uses the tor port`() =
        assertProxy(client(ProxyType.TOR, host = "127.0.0.1", port = 4444).proxy, Proxy.Type.SOCKS, 9050)

    @Test
    fun `ordinary station is direct`() = assertNull(client(ProxyType.NONE).proxy)

    @Test
    fun `custom station without a proxy cannot connect`() {
        val blocked = client(ProxyType.CUSTOM)
        assertThrows(IOException::class.java) {
            blocked.newCall(Request.Builder().url("http://127.0.0.1:1/").build()).execute()
        }.also { assertEquals("Stream blocked: no permitted route", it.message) }
    }

    @Test
    fun `no client while a force mode is on`() {
        every { PreferencesHelper.isForceTorAll(any()) } returns true
        assertThrows(IllegalStateException::class.java) { client(ProxyType.NONE) }
    }

    @Test
    fun `the consents decide what the car gets`() {
        fun allowed(type: ProxyType, url: String = "http://radio.example/x.mp3") =
            AndroidAutoProxyHttp.isAllowed(context, RadioStation(name = "s", streamUrl = url, proxyType = type.name))
        every { PreferencesHelper.isAndroidAutoProxyStationsAllowed(any()) } returns false
        assertTrue(allowed(ProxyType.NONE))
        for (type in listOf(ProxyType.TOR, ProxyType.I2P, ProxyType.CUSTOM)) assertFalse(allowed(type))
        // The type alone does not say it.
        assertFalse(allowed(ProxyType.NONE, "http://abc.onion/x"))
        assertFalse(allowed(ProxyType.NONE, "http://abc.i2p/x"))

        every { PreferencesHelper.isAndroidAutoProxyStationsAllowed(any()) } returns true
        for (type in ProxyType.entries) assertTrue(allowed(type))
        every { PreferencesHelper.isForceCustomProxy(any()) } returns true
        for (type in ProxyType.entries) assertFalse(allowed(type))
        every { PreferencesHelper.isForceCustomProxy(any()) } returns false
        every { PreferencesHelper.isAndroidAutoEnabled(any()) } returns false
        for (type in ProxyType.entries) assertFalse(allowed(type))
    }

    @Test
    fun `a client made before a rule was chosen connects no more`() {
        val client = client(ProxyType.NONE)
        every { PreferencesHelper.isForceTorAll(any()) } returns true
        assertThrows(IOException::class.java) {
            client.newCall(Request.Builder().url("http://127.0.0.1:1/").build()).execute()
        }.also { assertEquals("Stream blocked: not allowed in Android Auto", it.message) }
    }
}
