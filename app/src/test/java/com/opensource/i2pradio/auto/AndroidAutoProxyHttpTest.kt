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
    fun `no remote logo of a hidden service is handed to the car`() {
        fun art(type: ProxyType, logo: String?, url: String = "http://radio.example/x.mp3") =
            AndroidAutoProxyHttp.artworkUri(
                RadioStation(name = "s", streamUrl = url, proxyType = type.name, coverArtUri = logo)
            )
        val logo = "https://cdn.example/logo.png"
        assertNull(art(ProxyType.TOR, logo))
        assertNull(art(ProxyType.I2P, logo))
        assertNull(art(ProxyType.NONE, logo, url = "http://abc.onion/x"))
        assertNull(art(ProxyType.NONE, "http://abc.onion/logo.png"))
        assertNull(art(ProxyType.NONE, " "))
        assertEquals(logo, art(ProxyType.NONE, logo))
        assertEquals("file:///covers/a.png", art(ProxyType.TOR, "file:///covers/a.png"))
    }
}
