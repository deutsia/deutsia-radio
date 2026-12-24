package com.opensource.i2pradio.net

import com.opensource.i2pradio.data.ProxyType
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Decides whether editing a station has to interrupt what is playing. */
class StationRouteTest {

    private val url = "http://radio.example/live"
    private val proxy = ProxySettings("10.1.2.3", 1081, "SOCKS5", "user", "pass", "BASIC", 45)
    private fun route(type: ProxyType, proxy: ProxySettings = this.proxy, url: String = this.url) =
        StationRoute(url, type, proxy)

    @Test
    fun `another address or proxy type connects differently`() {
        for (type in ProxyType.values()) {
            assertTrue(route(type).connectsLike(route(type)))
            assertFalse(route(type).connectsLike(route(type, url = "http://radio.example/other")))
            for (other in ProxyType.values()) {
                if (other != type) assertFalse("$type to $other", route(type).connectsLike(route(other)))
            }
        }
    }

    @Test
    fun `another proxy address matters for every type that uses one`() {
        for (type in listOf(ProxyType.TOR, ProxyType.I2P, ProxyType.CUSTOM)) {
            assertFalse(route(type).connectsLike(route(type, proxy.copy(host = "10.1.2.4"))))
            assertFalse(route(type).connectsLike(route(type, proxy.copy(port = 1082))))
        }
    }

    @Test
    fun `every custom proxy field matters`() {
        for (changed in listOf(
            proxy.copy(protocol = "HTTP"),
            proxy.copy(username = "other"),
            proxy.copy(password = "other"),
            proxy.copy(authType = "DIGEST"),
            proxy.copy(connectionTimeoutSeconds = 30)
        )) {
            assertFalse(route(ProxyType.CUSTOM).connectsLike(route(ProxyType.CUSTOM, changed)))
        }
    }

    @Test
    fun `leftover fields the type does not use do not interrupt playback`() {
        assertTrue(route(ProxyType.NONE).connectsLike(route(ProxyType.NONE, ProxySettings("", 4444))))
        for (type in listOf(ProxyType.TOR, ProxyType.I2P)) {
            assertTrue(route(type).connectsLike(route(type, ProxySettings("10.1.2.3", 1081))))
        }
    }
}
