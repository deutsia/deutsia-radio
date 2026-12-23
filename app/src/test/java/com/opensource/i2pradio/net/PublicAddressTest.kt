package com.opensource.i2pradio.net

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.InetAddress

class PublicAddressTest {

    private fun assertPublic(expected: Boolean, vararg addresses: String) = addresses.forEach {
        assertEquals(it, expected, PublicAddress.isPublic(InetAddress.getByName(it)))
    }

    private fun assertName(expected: Boolean, vararg urls: String) = urls.forEach {
        assertEquals(it, expected, PublicAddress.mayBePublic(it.toHttpUrl()))
    }

    @Test
    fun `addresses of this phone and its network are not public`() = assertPublic(
        false,
        "0.0.0.0", "10.0.2.2", "127.0.0.1", "127.9.9.9", "100.64.0.1", "100.127.255.255", "169.254.169.254",
        "172.16.0.1", "172.31.255.255", "192.168.1.1", "192.0.0.1", "198.18.0.1", "198.19.0.1",
        "224.0.0.251", "240.0.0.1", "255.255.255.255",
        "::", "::1", "fe80::1", "fc00::1", "fd12:3456::1", "ff02::1"
    )

    @Test
    fun `an IPv4 address inside an IPv6 one counts as itself`() {
        assertPublic(false, "::ffff:192.168.1.1", "64:ff9b::192.168.1.1", "2002:c0a8:0101::1", "2001:0:4136:e378::1")
        assertPublic(false, "64:ff9b:1::8.8.8.8", "::8.8.8.8")
        assertPublic(true, "64:ff9b::8.8.8.8", "2002:0808:0808::1")
    }

    @Test
    fun `addresses on the internet are public`() = assertPublic(
        true, "8.8.8.8", "100.63.0.1", "100.128.0.1", "172.15.0.1", "172.32.0.1", "169.253.0.1", "192.1.0.1",
        "198.17.0.1", "223.255.255.1", "2606:4700::1111", "2a00:1450::1"
    )

    @Test
    fun `names of a local network are refused`() {
        assertName(
            false, "http://localhost/a", "http://localhost./a", "http://router/a", "http://printer.local/a",
            "http://nas.lan/a", "http://x.home.arpa/a", "http://a.internal/", "http://fritz.home/"
        )
        assertName(true, "http://pictures.example/a", "https://mylocal.example/", "http://lan.example./")
    }

    @Test
    fun `every way to write a local address is refused`() {
        assertName(
            false, "http://127.0.0.1/", "http://127.1/", "http://2130706433/", "http://0x7f000001/", "http://0x7f.1/",
            "http://0177.0.0.1/", "http://192.168.1.1./", "http://[::1]/", "http://[::ffff:127.0.0.1]/", "http://[fe80::1]/"
        )
        assertName(true, "http://8.8.8.8/", "http://[2606:4700::1111]/")
    }
}
