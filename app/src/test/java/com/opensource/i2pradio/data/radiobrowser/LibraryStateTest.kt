package com.opensource.i2pradio.data.radiobrowser

import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.data.RadioStation
import org.junit.Assert.assertEquals
import org.junit.Test

class LibraryStateTest {

    private val catalog = RadioStation(name = "Fresh", streamUrl = "http://new.example/live", radioBrowserUuid = "u1")

    @Test
    fun `a station that is not in the library stays as it is`() {
        assertEquals(catalog, catalog.withLibraryState(null))
    }

    @Test
    fun `a saved station keeps its id, like state and own proxy`() {
        val saved = RadioStation(
            id = 9, name = "Old", streamUrl = "http://old.example/live", isLiked = true,
            useProxy = true, proxyType = "CUSTOM", proxyHost = "10.1.2.3", proxyPort = 1081,
            customProxyProtocol = "SOCKS5", proxyUsername = "user", proxyPassword = "pw",
            proxyAuthType = "BASIC", proxyConnectionTimeout = 45, radioBrowserUuid = "u1"
        )
        assertEquals(
            saved.copy(name = "Fresh", streamUrl = "http://new.example/live", addedTimestamp = catalog.addedTimestamp),
            catalog.withLibraryState(saved)
        )
    }

    @Test
    fun `a saved station without a proxy does not remove Tor`() {
        val tor = catalog.copy(useProxy = true, proxyType = "TOR", proxyHost = "127.0.0.1", proxyPort = 9050)
        val merged = tor.withLibraryState(RadioStation(id = 9, name = "Old", streamUrl = "http://old.example/live"))
        assertEquals(9L, merged.id)
        assertEquals(ProxyType.TOR, merged.getProxyTypeEnum())
        assertEquals(9050, merged.proxyPort)
    }
}
