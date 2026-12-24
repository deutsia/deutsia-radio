package com.opensource.i2pradio.ui.connection

import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.net.ForceFlags
import com.opensource.i2pradio.net.ImageRouter
import com.opensource.i2pradio.net.LogoOwner
import com.opensource.i2pradio.net.ProxySettings
import com.opensource.i2pradio.net.RouteInputs
import com.opensource.i2pradio.net.StreamRoute
import com.opensource.i2pradio.net.TorSnapshot
import com.opensource.i2pradio.ui.state.AppRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * The four switches of old versions became one rule. Whatever they left behind is shown as the
 * rule that is in force, and choosing that rule must not let anything out that was held back.
 */
class AppRuleFlagsTest {
    private val stored = List(16) { ForceFlags(it and 1 != 0, it and 2 != 0, it and 4 != 0, it and 8 != 0) }

    private val up = TorSnapshot(true, "127.0.0.1", 9050)
    private val down = TorSnapshot(false, "", -1)
    private val hosts = listOf(
        "http://radio.invalid/live", "https://192.0.2.7:8443/live", "http://abc.onion/live", "http://abc.b32.i2p/live", "http://[2001:db8::1]/", "not an address.onion"
    )
    private val own = listOf(ProxySettings(), ProxySettings("10.0.0.1", 3128, "SOCKS5"), ProxySettings("127.0.0.1", 4444), ProxySettings("127.0.0.1", 9050))

    /** Every way a connection can be asked for: streams of all kinds, searches, which look like a plain station, and pictures. */
    private fun routes(force: ForceFlags, tor: TorSnapshot, integration: Boolean, global: ProxySettings): List<StreamRoute> {
        // As StreamRouteInputs reads it: only when a flag may use it.
        val proxy = if (force.customProxy || force.customProxyExceptTorI2P) global else null
        val inputs = RouteInputs(force, tor, integration, proxy)
        return ProxyType.entries.flatMap { type -> own.flatMap { settings -> hosts.map { inputs.decide(type, settings, it) } } } +
            hosts.flatMap { url -> listOf(LogoOwner(true), LogoOwner(false), LogoOwner(false, own[1])).map { ImageRouter.decide(force, tor, proxy, url, it) } }
    }

    private fun everywhere(check: (TorSnapshot, Boolean, ProxySettings) -> Unit) {
        for (tor in listOf(up, down)) for (integration in listOf(true, false))
            for (global in listOf(ProxySettings(), ProxySettings("192.168.1.20", 1080, "SOCKS5", "me", "secret"))) check(tor, integration, global)
    }

    @Test
    fun aRuleIsStoredAsItsFlagsAndReadBack() {
        for (rule in AppRule.entries) assertEquals(rule, AppRule.of(rule.flags))
        assertEquals("Each has its own", AppRule.entries.size, AppRule.entries.map { it.flags }.toSet().size)
        for (rule in AppRule.entries) assertEquals(
            "$rule is at most one flag", if (rule == AppRule.NONE) 0 else 1,
            rule.flags.run { listOf(torAll, torExceptI2P, customProxy, customProxyExceptTorI2P) }.count { it }
        )
    }

    @Test
    fun allSixteenCombinationsHaveTheRuleThatIsInForce() {
        assertEquals(16, stored.toSet().size)
        for (flags in stored) assertEquals(
            "$flags",
            when {
                flags.torAll -> AppRule.TOR
                flags.torExceptI2P -> AppRule.TOR_AND_I2P
                flags.customProxy -> AppRule.PROXY
                flags.customProxyExceptTorI2P -> AppRule.PROXY_TOR_AND_I2P
                else -> AppRule.NONE
            },
            AppRule.of(flags)
        )
    }

    @Test
    fun storingTheRuleThatIsShownChangesNoConnection() = everywhere { tor, integration, global ->
        for (flags in stored) assertEquals(
            "$flags, $tor, integration $integration", routes(flags, tor, integration, global), routes(AppRule.of(flags).flags, tor, integration, global)
        )
    }

    @Test
    fun nothingIsDirectWhileAnyFlagIsStored() = everywhere { tor, integration, global ->
        for (flags in stored) {
            if (!flags.any) {
                assertEquals(AppRule.NONE, AppRule.of(flags))
                continue
            }
            assertNotEquals("$flags is never shown as no rule", AppRule.NONE, AppRule.of(flags))
            assertFalse("$flags, $tor", routes(flags, tor, integration, global).any { it is StreamRoute.Direct })
        }
    }
}
