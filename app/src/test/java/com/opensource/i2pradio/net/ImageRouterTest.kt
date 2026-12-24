package com.opensource.i2pradio.net

import com.opensource.i2pradio.data.ProxyType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageRouterTest {

    private val torUp = TorSnapshot(true, "127.0.0.1", 9150)
    private val torDown = TorSnapshot(false, "127.0.0.1", -1)
    private val global = ProxySettings("proxy.example", 1080, "SOCKS5")
    private val logo = "https://cdn.example/logo.png"
    private val onionLogo = "http://abc.onion/logo.png"
    private val i2pLogo = "http://abc.i2p/logo.png"

    private fun decide(
        url: String,
        hidden: Boolean = false,
        tor: TorSnapshot = torDown,
        force: ForceFlags = ForceFlags(),
        proxy: ProxySettings? = null,
        own: ProxySettings? = null
    ) = ImageRouter.decide(force, tor, proxy, url, LogoOwner(hidden, own))

    private fun assertProxied(route: StreamRoute, type: ProxyType, port: Int) {
        assertTrue("$route", route is StreamRoute.Proxied)
        route as StreamRoute.Proxied
        assertEquals(type to port, route.type to route.proxy.port)
    }

    @Test
    fun `an ordinary station loads an ordinary logo directly`() =
        assertEquals(StreamRoute.Direct, decide(logo))

    @Test
    fun `the ordinary logo of a tor or i2p station goes through tor`() {
        assertProxied(decide(logo, hidden = true, tor = torUp), ProxyType.TOR, 9150)
        // Not connected as far as the app knows: the local port, where nothing answers without Tor
        assertProxied(decide(logo, hidden = true, tor = torDown), ProxyType.TOR, 9050)
    }

    @Test
    fun `a station with its own proxy loads its logo through it`() {
        val own = ProxySettings("own.example", 3128, "HTTP", "me", "secret")
        for (hidden in listOf(true, false)) for (tor in listOf(torUp, torDown)) {
            assertEquals(StreamRoute.Proxied(ProxyType.CUSTOM, own, SettingsSource.STATION), decide(logo, hidden, tor, own = own))
            // Without an address there is no logo, and it is not loaded directly.
            assertEquals(StreamRoute.Blocked(BlockReason.STATION_PROXY_INVALID), decide(logo, hidden, tor, own = ProxySettings()))
            assertProxied(decide(onionLogo, hidden, tor, own = own), ProxyType.TOR, if (tor.connected) 9150 else 9050)
            for (force in listOf(ForceFlags(torAll = true), ForceFlags(torExceptI2P = true), ForceFlags(customProxy = true), ForceFlags(customProxyExceptTorI2P = true)))
                assertEquals("$force", decide(logo, hidden, tor, force, global), decide(logo, hidden, tor, force, global, own))
        }
    }

    @Test
    fun `a hidden service logo uses its own network whatever the station`() {
        for (hidden in listOf(true, false)) {
            assertProxied(decide(onionLogo, hidden, torUp), ProxyType.TOR, 9150)
            assertProxied(decide(i2pLogo, hidden, torUp), ProxyType.I2P, 4444)
        }
        assertProxied(decide("HTTP://ABC.ONION./logo.png"), ProxyType.TOR, 9050)
    }

    @Test
    fun `force tor blocks every logo while tor is down`() {
        for (url in listOf(logo, onionLogo, i2pLogo)) for (hidden in listOf(true, false)) {
            assertEquals(
                StreamRoute.Blocked(if (url == i2pLogo) BlockReason.I2P_NEEDED else BlockReason.TOR_NOT_CONNECTED),
                decide(url, hidden, force = ForceFlags(torAll = true))
            )
        }
        assertEquals(
            StreamRoute.Blocked(BlockReason.TOR_NOT_CONNECTED),
            decide(logo, force = ForceFlags(torExceptI2P = true))
        )
        assertProxied(decide(i2pLogo, force = ForceFlags(torExceptI2P = true)), ProxyType.I2P, 4444)
    }

    @Test
    fun `force custom proxy covers logos too`() {
        val force = ForceFlags(customProxy = true)
        assertProxied(decide(logo, force = force, proxy = global), ProxyType.CUSTOM, 1080)
        assertTrue(decide(logo, force = force, proxy = null) is StreamRoute.Blocked)
    }

    @Test
    fun `direct only for an ordinary logo of an ordinary station without a force mode`() {
        val forces = listOf(
            ForceFlags(), ForceFlags(torAll = true), ForceFlags(torExceptI2P = true),
            ForceFlags(customProxy = true), ForceFlags(customProxyExceptTorI2P = true)
        )
        val urls = listOf(logo, onionLogo, i2pLogo, "http://bad host.onion/x", "")
        for (force in forces) for (tor in listOf(torUp, torDown)) for (proxy in listOf(null, global))
            for (url in urls) for (hidden in listOf(true, false)) {
                val route = decide(url, hidden, tor, force, proxy)
                if (force.any || hidden || StreamRouter.isHiddenServiceUrl(url)) {
                    assertNotEquals("$force $tor $url hidden=$hidden", StreamRoute.Direct, route)
                }
            }
    }

    @Test
    fun `a station counts as hidden by its type or its url`() {
        assertTrue(StreamRouter.isHiddenServiceStation(ProxyType.TOR, "http://radio.example/x"))
        assertTrue(StreamRouter.isHiddenServiceStation(ProxyType.I2P, "http://radio.example/x"))
        assertTrue(StreamRouter.isHiddenServiceStation(ProxyType.NONE, "http://abc.onion/x"))
        assertTrue(StreamRouter.isHiddenServiceStation(ProxyType.CUSTOM, "http://abc.i2p/x"))
        assertEquals(false, StreamRouter.isHiddenServiceStation(ProxyType.CUSTOM, "http://radio.example/x"))
        assertEquals(false, StreamRouter.isHiddenServiceStation(ProxyType.NONE, "http://radio.example/abc.onion"))
    }
}
