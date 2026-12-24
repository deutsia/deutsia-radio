package com.opensource.i2pradio

import android.content.Intent
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.net.ProxySettings
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class PlayIntentFactoryTest {

    private fun station(type: ProxyType) = RadioStation(
        id = 7,
        name = "Station",
        streamUrl = "http://radio.example/live",
        proxyHost = "10.1.2.3",
        proxyPort = 1081,
        useProxy = type != ProxyType.NONE,
        proxyType = type.name,
        coverArtUri = "http://radio.example/logo.png",
        radioBrowserUuid = "a-b-c",
        hlsHint = true,
        codecHint = "AAC",
        customProxyProtocol = "SOCKS5",
        proxyUsername = "user",
        proxyPassword = "encrypted",
        proxyAuthType = "DIGEST",
        proxyConnectionTimeout = 45
    )

    /** An intent as the service sees it. A missing extra gives the caller's default. */
    private fun received(extras: Map<String, Any?>) = mockk<Intent> {
        every { getStringExtra(any()) } answers { extras[firstArg<String>()] as String? }
        every { getIntExtra(any(), any()) } answers { extras[firstArg<String>()] as Int? ?: secondArg() }
    }

    @Test
    fun `every field is present for each proxy type`() {
        for (type in ProxyType.values()) {
            assertEquals(
                type.name,
                mapOf(
                    "stream_url" to "http://radio.example/live",
                    "station_name" to "Station",
                    "cover_art_uri" to "http://radio.example/logo.png",
                    "radio_browser_uuid" to "a-b-c",
                    "hls_hint" to true,
                    "codec_hint" to "AAC",
                    "station_id" to 7L,
                    "proxy_type" to type.name,
                    "proxy_host" to if (type == ProxyType.NONE) "" else "10.1.2.3",
                    "proxy_port" to 1081,
                    "custom_proxy_protocol" to "SOCKS5",
                    "proxy_username" to "user",
                    "proxy_password" to "decrypted",
                    "proxy_auth_type" to "DIGEST",
                    "proxy_connection_timeout" to 45
                ),
                PlayIntentFactory.extras(station(type), "decrypted")
            )
        }
    }

    @Test
    fun `the service reads back what was sent`() {
        for (type in listOf(ProxyType.TOR, ProxyType.I2P, ProxyType.CUSTOM)) {
            val station = station(type)
            val (readType, proxy) = PlayIntentFactory.routeFrom(
                received(PlayIntentFactory.extras(station, "decrypted")), station.streamUrl
            )
            assertEquals(type, readType)
            assertEquals(
                ProxySettings("10.1.2.3", 1081, "SOCKS5", "user", "decrypted", "DIGEST", 45),
                proxy
            )
        }
    }

    @Test
    fun `the stored password never goes out in its encrypted form`() {
        val extras = PlayIntentFactory.extras(station(ProxyType.CUSTOM), "decrypted")
        assertFalse(extras.containsValue("encrypted"))
    }

    @Test
    fun `an onion station without a proxy type is still pinned to Tor`() {
        val station = station(ProxyType.NONE).copy(streamUrl = "http://abc.onion/live")
        val (type, _) = PlayIntentFactory.routeFrom(
            received(PlayIntentFactory.extras(station, "")), station.streamUrl
        )
        assertEquals(ProxyType.TOR, type)
    }
}
