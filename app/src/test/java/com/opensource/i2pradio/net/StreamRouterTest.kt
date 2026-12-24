package com.opensource.i2pradio.net

import com.opensource.i2pradio.data.ProxyType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamRouterTest {

    private val clearnet = "http://radio.example/stream.mp3"
    private val onion = "http://abcdef.onion/stream.mp3"
    private val i2p = "http://station.i2p/stream.mp3"

    private val torUp = TorSnapshot(true, "127.0.0.1", 9150)
    private val torDown = TorSnapshot(false, "127.0.0.1", -1)
    private val torBadPort = TorSnapshot(true, "127.0.0.1", -1)

    private val none = ForceFlags()
    private val station = ProxySettings("10.1.1.1", 1234, "SOCKS5", "station-user", "station-pass", "BASIC", 7)
    private val global = ProxySettings("10.2.2.2", 3128, "HTTP", "global-user", "global-pass", "DIGEST", 9)

    private fun decide(
        url: String = clearnet,
        type: ProxyType = ProxyType.NONE,
        proxy: ProxySettings = ProxySettings(),
        force: ForceFlags = none,
        tor: TorSnapshot = torDown,
        integration: Boolean = false,
        global: ProxySettings? = this.global
    ) = StreamRouter.decide(force, tor, integration, type, proxy, url, global)

    private fun assertRoute(route: StreamRoute, type: ProxyType, address: String, source: SettingsSource) {
        assertTrue("expected a proxied route, got $route", route is StreamRoute.Proxied)
        route as StreamRoute.Proxied
        assertEquals(type, route.type)
        assertEquals(address, "${route.proxy.host}:${route.proxy.port}")
        assertEquals(source, route.source)
    }

    private fun assertBlocked(route: StreamRoute, reason: BlockReason) =
        assertEquals(StreamRoute.Blocked(reason), route)

    // ---- The invariant, over every combination ----

    @Test
    fun `direct only for an ordinary host with type NONE and no force mode`() {
        val forces = listOf(
            none, ForceFlags(torAll = true), ForceFlags(torExceptI2P = true),
            ForceFlags(customProxy = true), ForceFlags(customProxyExceptTorI2P = true)
        )
        val hosts = listOf("", " ", "127.0.0.1", "10.1.1.1")
        val ports = listOf(-1, 0, 4444, 9050, 70000)
        // URL to whether its host is ordinary.
        val urls = mapOf(
            clearnet to true,
            "https://example.com/x.onion/a.i2p.mp3" to true,
            onion to false,
            i2p to false,
            "HTTP://ABC.ONION/" to false,
            "http://abc.onion./" to false,
            "http://abc%2Eonion/" to false,
            "http://[bad.onion/" to false
        )
        var direct = 0
        var total = 0
        for (force in forces) for (type in ProxyType.values()) for (host in hosts) for (port in ports)
            for (tor in listOf(torUp, torDown, torBadPort)) for (integration in listOf(true, false))
                for (globalProxy in listOf(null, ProxySettings(), ProxySettings("h", 0), global))
                    for ((url, ordinary) in urls) {
                        total++
                        val label = "$force $type $host:$port $tor $integration $url"
                        val route = decide(url, type, ProxySettings(host, port), force, tor, integration, globalProxy)
                        val mayBeDirect = !force.any && type == ProxyType.NONE && ordinary
                        assertEquals(label, mayBeDirect, route is StreamRoute.Direct)
                        if (route is StreamRoute.Direct) direct++
                        if (route is StreamRoute.Proxied) {
                            assertTrue(label, route.type != ProxyType.NONE)
                            assertTrue(label, route.proxy.host.isNotBlank() && route.proxy.port in 1..65535)
                        }
                    }
        assertTrue(direct in 1 until total)
    }

    // ---- No Force mode ----

    @Test
    fun `tor station without integration uses its own address`() {
        assertRoute(
            decide(clearnet, ProxyType.TOR, station, tor = torUp),
            ProxyType.TOR, "10.1.1.1:1234", SettingsSource.STATION
        )
    }

    @Test
    fun `tor station without an address falls back to port 9050`() {
        assertRoute(
            decide(onion, ProxyType.TOR), ProxyType.TOR, "127.0.0.1:9050", SettingsSource.DEFAULT
        )
    }

    @Test
    fun `tor station uses connected integration, and its own address when that is down`() {
        assertRoute(
            decide(onion, ProxyType.TOR, station, tor = torUp, integration = true),
            ProxyType.TOR, "127.0.0.1:9150", SettingsSource.TOR_MANAGER
        )
        assertRoute(
            decide(onion, ProxyType.TOR, station, tor = torDown, integration = true),
            ProxyType.TOR, "10.1.1.1:1234", SettingsSource.STATION
        )
        assertBlocked(
            decide(onion, ProxyType.TOR, station, tor = torBadPort, integration = true),
            BlockReason.TOR_NOT_CONNECTED
        )
    }

    @Test
    fun `saved I2P preset on a tor station means the tor port`() {
        for (host in listOf("127.0.0.1", "localhost", "::1", "[::1]")) {
            val route = decide(onion, ProxyType.TOR, ProxySettings(host, 4444)) as StreamRoute.Proxied
            assertEquals(host, 9050, route.proxy.port)
        }
        assertRoute(
            decide(onion, ProxyType.TOR, ProxySettings("10.1.1.1", 4444)),
            ProxyType.TOR, "10.1.1.1:4444", SettingsSource.STATION
        )
        assertRoute(
            decide(i2p, ProxyType.I2P, ProxySettings("127.0.0.1", 4444)),
            ProxyType.I2P, "127.0.0.1:4444", SettingsSource.STATION
        )
    }

    @Test
    fun `tor station with a bad port is blocked`() {
        assertBlocked(
            decide(onion, ProxyType.TOR, ProxySettings("127.0.0.1", 0)), BlockReason.STATION_PROXY_INVALID
        )
    }

    @Test
    fun `i2p station uses its own address or the default`() {
        assertRoute(
            decide(i2p, ProxyType.I2P, station), ProxyType.I2P, "10.1.1.1:1234", SettingsSource.STATION
        )
        assertRoute(decide(i2p, ProxyType.I2P), ProxyType.I2P, "127.0.0.1:4444", SettingsSource.DEFAULT)
    }

    @Test
    fun `custom station keeps its proxy for every host, with its own login`() {
        for (url in listOf(clearnet, onion, i2p)) {
            val route = decide(url, ProxyType.CUSTOM, station, tor = torUp, integration = true)
            assertEquals(StreamRoute.Proxied(ProxyType.CUSTOM, station, SettingsSource.STATION), route)
        }
    }

    @Test
    fun `custom station without a usable proxy is blocked`() {
        for (proxy in listOf(ProxySettings("", 8080), ProxySettings("h", 0), ProxySettings("h", -1), ProxySettings("h", 65536))) {
            assertBlocked(decide(clearnet, ProxyType.CUSTOM, proxy), BlockReason.STATION_PROXY_INVALID)
        }
    }

    @Test
    fun `type NONE with a hidden host uses the default proxy`() {
        assertRoute(decide(onion), ProxyType.TOR, "127.0.0.1:9050", SettingsSource.DEFAULT)
        assertRoute(decide(i2p), ProxyType.I2P, "127.0.0.1:4444", SettingsSource.DEFAULT)
        assertRoute(
            decide(onion, tor = torUp, integration = true),
            ProxyType.TOR, "127.0.0.1:9150", SettingsSource.TOR_MANAGER
        )
    }

    // ---- Force modes ----

    @Test
    fun `force tor all sends everything to tor or nowhere`() {
        val force = ForceFlags(torAll = true)
        for (type in ProxyType.values()) for (url in listOf(clearnet, onion)) {
            assertRoute(
                decide(url, type, station, force, torUp), ProxyType.TOR, "127.0.0.1:9150", SettingsSource.TOR_MANAGER
            )
            assertBlocked(decide(url, type, station, force, torDown), BlockReason.TOR_NOT_CONNECTED)
            assertBlocked(decide(url, type, station, force, torBadPort), BlockReason.TOR_NOT_CONNECTED)
        }
    }

    /** Tor cannot open them, and whoever runs its end would see the name. */
    @Test
    fun `force tor all sends no i2p name anywhere`() {
        for (type in ProxyType.values()) for (url in listOf(i2p, "HTTP://ABC.I2P./x")) for (tor in listOf(torUp, torDown, torBadPort)) {
            assertBlocked(decide(url, type, station, ForceFlags(torAll = true), tor), BlockReason.I2P_NEEDED)
        }
    }

    @Test
    fun `force tor except i2p`() {
        val force = ForceFlags(torExceptI2P = true)
        assertRoute(decide(i2p, force = force), ProxyType.I2P, "127.0.0.1:4444", SettingsSource.DEFAULT)
        assertRoute(
            decide(clearnet, ProxyType.I2P, station, force), ProxyType.I2P, "10.1.1.1:1234", SettingsSource.STATION
        )
        // Another type's address is not an I2P proxy.
        assertRoute(
            decide(i2p, ProxyType.TOR, station, force), ProxyType.I2P, "127.0.0.1:4444", SettingsSource.DEFAULT
        )
        assertRoute(
            decide(clearnet, ProxyType.CUSTOM, station, force, torUp),
            ProxyType.TOR, "127.0.0.1:9150", SettingsSource.TOR_MANAGER
        )
        assertBlocked(decide(clearnet, force = force), BlockReason.TOR_NOT_CONNECTED)
    }

    @Test
    fun `force custom proxy uses the global proxy and login for every station`() {
        val force = ForceFlags(customProxy = true)
        for (type in ProxyType.values()) for (url in listOf(clearnet, onion, i2p)) {
            assertEquals(
                StreamRoute.Proxied(ProxyType.CUSTOM, global, SettingsSource.GLOBAL),
                decide(url, type, station, force, torUp)
            )
            for (bad in listOf(null, ProxySettings("", 8080), ProxySettings("h", 0))) {
                assertBlocked(
                    decide(url, type, station, force, torUp, global = bad), BlockReason.GLOBAL_PROXY_NOT_CONFIGURED
                )
            }
        }
    }

    @Test
    fun `force custom proxy except tor and i2p`() {
        val force = ForceFlags(customProxyExceptTorI2P = true)
        assertRoute(decide(i2p, force = force), ProxyType.I2P, "127.0.0.1:4444", SettingsSource.DEFAULT)
        // Tor integration counts as on in this mode.
        assertRoute(
            decide(onion, force = force, tor = torUp), ProxyType.TOR, "127.0.0.1:9150", SettingsSource.TOR_MANAGER
        )
        assertRoute(
            decide(onion, ProxyType.TOR, station, force), ProxyType.TOR, "10.1.1.1:1234", SettingsSource.STATION
        )
        assertRoute(decide(onion, force = force), ProxyType.TOR, "127.0.0.1:9050", SettingsSource.DEFAULT)
        assertRoute(
            decide(clearnet, ProxyType.CUSTOM, station, force), ProxyType.CUSTOM, "10.2.2.2:3128", SettingsSource.GLOBAL
        )
        assertBlocked(
            decide(clearnet, force = force, global = ProxySettings()), BlockReason.GLOBAL_PROXY_NOT_CONFIGURED
        )
    }

    // ---- Pinning a station to its network ----

    @Test
    fun `hidden service station without a proxy type is pinned to its network`() {
        val none = ProxyType.NONE
        assertEquals(ProxyType.TOR to ProxySettings(), StreamRouter.pinToNetwork(none, station, "http://A.onion./x.pls"))
        assertEquals(ProxyType.I2P to ProxySettings(), StreamRouter.pinToNetwork(none, station, "http://a.i2p/x.pls"))
        assertEquals(none to station, StreamRouter.pinToNetwork(none, station, clearnet))
        for (type in listOf(ProxyType.TOR, ProxyType.I2P, ProxyType.CUSTOM)) {
            assertEquals(type to station, StreamRouter.pinToNetwork(type, station, "http://a.onion/x.pls"))
        }
    }

    // ---- Host matching ----

    @Test
    fun `only the host makes a hidden service`() {
        for (url in listOf(
            "http://example.com/a.onion", "http://example.com/?u=x.i2p", "http://user.onion@example.com/",
            "http://x.onion.example.com/", "http://notonion/", "not a url"
        )) {
            assertFalse(url, StreamRouter.isHiddenServiceUrl(url))
            assertEquals(url, StreamRoute.Direct, decide(url))
        }
        for (url in listOf(
            "http://A.ONION/", "HTTPS://b.I2P:8000/x", " http://a.onion/ ", "http://a.onion./", "http:\\\\a.onion\\x",
            "http://example.com@a.onion/", "http://a%2eonion/", "http://a\u3002onion/", "mms://a.onion/x"
        )) {
            assertTrue(url, StreamRouter.isHiddenServiceUrl(url))
            assertTrue(url, decide(url) is StreamRoute.Proxied)
        }
    }

    @Test
    fun `malformed URL that mentions a hidden service is blocked`() {
        for (url in listOf("http://[x.onion/", "http://a b.I2P/", "x.onion/stream", "http://a.onion:99999/")) {
            assertBlocked(decide(url), BlockReason.MALFORMED_URL)
        }
    }

    @Test
    fun `settings never print the login`() {
        val text = decide(clearnet, ProxyType.CUSTOM, station).toString()
        assertFalse(text, text.contains("station-user") || text.contains("station-pass"))
    }

    @Test
    fun plainHttpIsOnlyEncryptedInsideTorOrI2P() {
        val onion = "${"a".repeat(56)}.onion"
        fun through(type: ProxyType) = StreamRoute.Proxied(type, ProxySettings("127.0.0.1", 9050, "SOCKS5"), SettingsSource.STATION)
        assertTrue(StreamRouter.isEncrypted(false, onion, through(ProxyType.TOR)))
        assertTrue(StreamRouter.isEncrypted(false, "radio.i2p", through(ProxyType.I2P)))
        // The proxy gets the request as it is.
        assertFalse(StreamRouter.isEncrypted(false, onion, through(ProxyType.CUSTOM)))
        assertFalse(StreamRouter.isEncrypted(false, "radio.i2p", through(ProxyType.CUSTOM)))
        assertFalse(StreamRouter.isEncrypted(false, onion, StreamRoute.Direct))
        assertFalse(StreamRouter.isEncrypted(false, "radio.example", through(ProxyType.TOR)))
        for (type in listOf(ProxyType.TOR, ProxyType.I2P, ProxyType.CUSTOM)) assertTrue(StreamRouter.isEncrypted(true, "radio.example", through(type)))
        assertTrue(StreamRouter.isEncrypted(true, onion, StreamRoute.Direct))
    }
}
