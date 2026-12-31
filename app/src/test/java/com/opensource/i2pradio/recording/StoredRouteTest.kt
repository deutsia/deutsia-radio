package com.opensource.i2pradio.recording

import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.net.BlockReason
import com.opensource.i2pradio.net.ForceFlags
import com.opensource.i2pradio.net.ProxySettings
import com.opensource.i2pradio.net.SettingsSource
import com.opensource.i2pradio.net.StationRoute
import com.opensource.i2pradio.net.StreamRoute
import com.opensource.i2pradio.net.StreamRouter
import com.opensource.i2pradio.net.TorSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class StoredRouteTest {
    private val address = "http://radio.example/live"
    private val proxy = ProxySettings("proxy.example", 1080)
    private val both = listOf(true, false)
    private val rules = listOf(
        ForceFlags(), ForceFlags(torAll = true), ForceFlags(torExceptI2P = true), ForceFlags(customProxy = true), ForceFlags(customProxyExceptTorI2P = true)
    )

    private fun decide(station: StationRoute, force: ForceFlags, tor: Boolean, integration: Boolean, global: ProxySettings?) = StreamRouter.decide(
        force, if (tor) TorSnapshot(true, "127.0.0.1", 9050) else TorSnapshot(false, "", -1), integration, station.type, station.proxy, station.url, global
    )

    /** Whatever the state of Tor, the rules and the copy. */
    @Test
    fun whatNeedsAnotherWayNeverGoesDirectly() {
        val stations = listOf(
            StationRoute(address, ProxyType.TOR, ProxySettings()), StationRoute(address, ProxyType.TOR, proxy),
            StationRoute("http://abc.onion/", ProxyType.TOR, ProxySettings()), StationRoute(address, ProxyType.I2P, ProxySettings()),
            StationRoute("http://abc.i2p/", ProxyType.I2P, ProxySettings()), StationRoute(address, ProxyType.CUSTOM, proxy),
            // A proxy that is required, but was never set up
            StationRoute(address, ProxyType.CUSTOM, ProxySettings())
        )
        for (station in stations) for (force in rules) for (tor in both) for (integration in both) for (global in listOf(null, proxy))
            for (isCurrent in both) for (isStored in both) {
                val route = StoredRoute.check(decide(station, force, tor, integration, global), { isCurrent }, { isStored })
                assertNotEquals(StreamRoute.Direct, route)
            }
    }

    @Test
    fun aRuleOfTheAppCountsForEveryStation() {
        for (force in rules.drop(1)) for (tor in both) for (global in listOf(null, proxy)) {
            val route = StoredRoute.check(decide(StationRoute(address, ProxyType.NONE, ProxySettings()), force, tor, true, global), { true }, { true })
            assertNotEquals(StreamRoute.Direct, route)
        }
    }

    @Test
    fun aCopyThatMayBeOldIsNotTrusted() {
        val own = StreamRoute.Proxied(ProxyType.CUSTOM, proxy, SettingsSource.STATION)
        for (route in listOf(StreamRoute.Direct, own)) {
            assertSame(StoredRoute.OUT_OF_DATE, StoredRoute.check(route, { false }, { true }))
            assertSame(StoredRoute.OUT_OF_DATE, StoredRoute.check(route, { true }, { false }))
            assertEquals(route, StoredRoute.check(route, { true }, { true }))
        }
        // Tor is right for every station
        val tor = StreamRoute.Proxied(ProxyType.TOR, proxy, SettingsSource.TOR_MANAGER)
        assertEquals(tor, StoredRoute.check(tor, { false }, { false }))
    }

    @Test
    fun whenTorIsMissing() {
        assertTrue(StoredRoute.lacksTor(StreamRoute.Blocked(BlockReason.TOR_NOT_CONNECTED)))
        assertTrue(StoredRoute.lacksTor(StreamRoute.Proxied(ProxyType.TOR, proxy, SettingsSource.DEFAULT)))
        assertFalse(StoredRoute.lacksTor(StreamRoute.Proxied(ProxyType.TOR, proxy, SettingsSource.TOR_MANAGER)))
        assertFalse(StoredRoute.lacksTor(StreamRoute.Direct))
    }
}
