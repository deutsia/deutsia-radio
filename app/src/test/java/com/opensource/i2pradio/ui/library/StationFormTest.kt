package com.opensource.i2pradio.ui.library

import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.ProxyAuthType
import com.opensource.i2pradio.data.ProxyProtocol
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.net.LogoOwner
import com.opensource.i2pradio.net.RouteInputs
import com.opensource.i2pradio.net.StreamRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StationFormTest {
    private val saved = RadioStation(
        id = 9, name = "One", streamUrl = "https://one.example/live", genre = "Jazz", isLiked = true, isPreset = true, displayOrder = 4,
        lastPlayedAt = 77, addedTimestamp = 5, radioBrowserUuid = "u", source = "RADIOBROWSER", codec = "MP3", bitrate = 128, codecHint = "MP3",
        hlsHint = true, country = "Ireland"
    )
    private val proxied = saved.copy(
        useProxy = true, proxyType = "CUSTOM", proxyHost = "10.0.0.1", proxyPort = 1080, customProxyProtocol = "SOCKS5",
        proxyUsername = "me", proxyPassword = "x", proxyAuthType = "DIGEST", proxyConnectionTimeout = 60
    )

    @Test
    fun `nothing changes without a change`() {
        for (station in listOf(saved.copy(proxyPort = 0), proxied, saved.copy(genre = "Other", proxyPort = 0))) {
            assertEquals(station, StationForm.of(station, "").applyTo(station, torOfApp = false))
        }
    }

    @Test
    fun `an edit keeps the heart, the place and the history`() {
        val form = StationForm.of(saved, "").copy(name = " Two ", genre = " ")
        val liked = saved.copy(isLiked = false, displayOrder = 1)
        val two = form.applyTo(liked, false)
        assertEquals("Two", two.name)
        assertEquals("Other", two.genre)
        assertEquals("As it is now, not as it was", liked.isLiked to 1, two.isLiked to two.displayOrder)
        assertEquals(77L, two.lastPlayedAt)
        assertEquals("u", two.radioBrowserUuid)
        assertTrue(two.hlsHint)
    }

    @Test
    fun `another address voids what is known about the stream`() {
        val moved = StationForm.of(saved, "").withAddress("https://two.example/aac").applyTo(saved, false)
        assertFalse(moved.hlsHint)
        assertEquals("" to "", moved.codecHint to moved.codec)
        assertEquals(0, moved.bitrate)
        assertEquals("Ireland", moved.country)
    }

    @Test
    fun `the address picks its network, and the user may pick another`() {
        val i2p = StationForm(name = "G").withAddress("http://garlic.i2p/live")
        assertEquals(ProxyType.I2P, i2p.way)
        assertEquals("127.0.0.1" to "4444", i2p.host to i2p.port)
        i2p.applyTo(null, false).run {
            assertEquals("The address goes on deciding", "NONE", proxyType)
            assertEquals(ProxyType.I2P, routeOf(this))
        }
        val tor = i2p.withAddress("http://abc.onion/live")
        assertEquals(ProxyType.TOR to "9050", tor.way to tor.port)
        assertEquals(ProxyType.NONE to "", tor.withAddress("http://a.example").let { it.way to it.port })
        assertFalse(tor.cannotOpen)
        assertTrue(tor.choose(ProxyType.I2P).cannotOpen)
        assertFalse(StationForm(address = "http://a.example").choose(ProxyType.I2P).cannotOpen)
    }

    private fun routeOf(station: RadioStation) = (RouteInputs().decide(station) as? StreamRoute.Proxied)?.type

    @Test
    fun `the address still decides after it was saved`() {
        for ((url, network) in listOf("http://garlic.i2p/live" to ProxyType.I2P, "http://abc.onion/live" to ProxyType.TOR)) for (torOfApp in listOf(true, false)) {
            val station = StationForm(name = "G").withAddress(url).applyTo(null, torOfApp).copy(id = 3)
            assertEquals(network, routeOf(station))
            assertTrue(station.isHiddenService())
            val again = StationForm.of(station, "")
            assertNull(again.chosen)
            assertEquals(network to network.getDefaultPort().toString(), again.way to again.port)
            assertEquals(station, again.applyTo(station, torOfApp))
            val moved = again.withAddress("https://a.example/live").applyTo(station, torOfApp)
            assertEquals(listOf("NONE", false, null), listOf(moved.proxyType, moved.useProxy, routeOf(moved)))
        }
    }

    @Test
    fun `a proxy that was typed in is kept`() {
        val station = StationForm(name = "G").withAddress("http://garlic.i2p/live").copy(host = "10.0.0.3", port = "4445").applyTo(null, false)
        assertEquals(listOf("I2P", true, "10.0.0.3", 4445), station.run { listOf(proxyType, useProxy, proxyHost, proxyPort) })
        assertEquals("10.0.0.3" to "4445", StationForm.of(station, "").run { host to port })
    }

    @Test
    fun `a station that goes through Tor stays there with an ordinary address`() {
        val station = saved.copy(streamUrl = "http://abc.onion/live", useProxy = true, proxyType = "TOR", proxyHost = "127.0.0.1", proxyPort = 9150)
        val moved = StationForm.of(station, "").withAddress("https://a.example/live").applyTo(station, false)
        assertEquals("TOR", moved.proxyType)
        assertEquals(9150, moved.proxyPort)
    }

    @Test
    fun `Tor never gets the proxy of I2P, and keeps its own while the app runs Tor`() {
        val broken = saved.copy(useProxy = true, proxyType = "TOR", proxyHost = "127.0.0.1", proxyPort = 4444)
        assertEquals(9050, StationForm.of(broken, "").applyTo(broken, false).proxyPort)
        val own = broken.copy(proxyHost = "10.0.0.2", proxyPort = 9150)
        val form = StationForm.of(own, "").copy(host = "", port = "")
        assertEquals("10.0.0.2" to 9150, form.applyTo(own, torOfApp = true).run { proxyHost to proxyPort })
        assertEquals(emptyMap<FormField, Int>(), form.errors(torOfApp = true))
    }

    @Test
    fun `the proxy of one way is not taken along to another`() {
        val form = StationForm.of(proxied, "secret")
        assertEquals("127.0.0.1" to "9050", form.choose(ProxyType.TOR).let { it.host to it.port })
        val none = form.choose(null).applyTo(proxied, false)
        assertEquals(listOf("NONE", "", "", "NONE", "HTTP"), listOf(none.proxyType, none.proxyHost, none.proxyUsername, none.proxyAuthType, none.customProxyProtocol))
        assertFalse(none.useProxy)
        assertEquals("" to "8080", form.choose(ProxyType.TOR).choose(ProxyType.CUSTOM).let { it.host to it.port })
    }

    @Test
    fun `everything that is wrong is found`() {
        assertEquals(
            mapOf(FormField.NAME to R.string.edit_name_missing, FormField.ADDRESS to R.string.edit_address_missing), StationForm().errors(false)
        )
        assertEquals(mapOf(FormField.ADDRESS to R.string.edit_address_invalid), StationForm(name = "A", address = "a.example/live").errors(false))
        assertEquals(mapOf(FormField.ADDRESS to R.string.edit_address_invalid), StationForm(name = "A", address = "http://").errors(false))
        val proxy = StationForm(name = "A", address = "http://a.example").choose(ProxyType.CUSTOM)
        assertEquals(mapOf(FormField.HOST to R.string.error_proxy_host_required), proxy.errors(false))
        for (port in listOf("", "0", "65536", "x")) {
            assertEquals(mapOf(FormField.PORT to R.string.error_proxy_port_invalid), proxy.copy(host = "h", port = port).errors(false))
        }
        assertEquals(emptyMap<FormField, Int>(), proxy.copy(host = "h", port = "65535").errors(false))
    }

    @Test
    fun `the time to wait for a proxy has a limit, as in the settings`() {
        val form = StationForm.of(proxied, "")
        for (timeout in listOf("0", "3601", "9999999", "99999999999", "-1", "x"))
            assertEquals(timeout, mapOf(FormField.TIMEOUT to R.string.conn_timeout_invalid), form.copy(timeout = timeout).errors(false))
        for (timeout in listOf("", "1", "3600")) assertEquals(timeout, emptyMap<FormField, Int>(), form.copy(timeout = timeout).errors(false))
        assertEquals("Not asked for", emptyMap<FormField, Int>(), StationForm.of(saved, "").copy(timeout = "0").errors(false))
        assertEquals("3600", StationForm.of(proxied.copy(proxyConnectionTimeout = 9_999_999), "").timeout)
    }

    @Test
    fun `a cover is only asked for openly when that shows nothing new`() {
        val form = StationForm.of(saved, "")
        assertFalse(form.hidesCover)
        assertEquals(LogoOwner(false), form.logoOwner)
        assertTrue("the user may be on the way to a hidden address", form.withAddress("https://one.example/liv").hidesCover)
        assertTrue(form.choose(ProxyType.TOR).hidesCover)
        assertTrue(StationForm().hidesCover)
        assertTrue(StationForm.of(saved.copy(streamUrl = "http://abc.onion/"), "").withAddress("https://one.example").hidesCover)
    }

    @Test
    fun `the saved state holds everything but the password`() {
        val form = StationForm.of(proxied, "secret").copy(name = "Other name")
        assertFalse(form.saved().any { "secret" in it })
        assertFalse("secret" in form.toString())
        // Nor how its proxy was before: the cover then waits as if that was changed.
        assertEquals(form.copy(password = null, wasProxy = null, wasHidden = true), StationForm.restored(form.saved()))
        assertNull(StationForm.restored(listOf("1", "x")))
        assertEquals(ProxyProtocol.SOCKS5 to ProxyAuthType.DIGEST, StationForm.restored(form.saved())!!.let { it.protocol to it.auth })
    }

    @Test
    fun theCoverOfAStationWithItsOwnProxyIsNeverAskedForDirectly() {
        val station = RadioStation(
            id = 4, name = "Own", streamUrl = "https://one.example/live", useProxy = true, proxyType = ProxyType.CUSTOM.name, proxyHost = "own.example",
            proxyPort = 3128, customProxyProtocol = "SOCKS5", proxyUsername = "me", proxyPassword = "stored", proxyAuthType = "BASIC"
        )
        val form = StationForm.of(station, "secret")
        assertEquals(LogoOwner(false, station.logoOwner().proxy), form.logoOwner)
        assertEquals("own.example", form.logoOwner.proxy!!.host)
        assertEquals("another name changes nothing", form.logoOwner, form.copy(name = "Other").logoOwner)
        // Half typed, or on the way to something else.
        for (changed in listOf(
            form.copy(host = "own.exampl"), form.copy(port = "312"), form.copy(user = ""), form.withAddress("https://two.example/"),
            form.choose(ProxyType.NONE), form.choose(ProxyType.TOR), StationForm.restored(form.saved())!!, StationForm.restored(form.choose(ProxyType.NONE).saved())!!
        )) assertEquals("$changed", LogoOwner(true), changed.logoOwner)
    }
}
