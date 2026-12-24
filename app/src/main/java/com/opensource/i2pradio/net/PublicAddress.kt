package com.opensource.i2pradio.net

import okhttp3.HttpUrl
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

/**
 * Tells addresses on the internet from those inside this phone, its network or its
 * provider's network. For addresses that a stranger chose: a station must not make
 * the app send requests to the user's router or to other apps.
 */
object PublicAddress {

    private val LOCAL_NAMES = listOf("localhost", "local", "internal", "intranet", "lan", "home", "home.arpa")

    /**
     * Whether the host of [url] can be on the internet, as far as its name tells. The
     * address behind a name must be checked with [isPublic] where the app looks it up.
     */
    fun mayBePublic(url: HttpUrl, isPublic: (InetAddress) -> Boolean = ::isPublic): Boolean {
        val host = url.host.lowercase().trimEnd('.')
        if (host.contains(':')) return isPublic(InetAddress.getByName(host))
        val lastLabel = host.substringAfterLast('.')
        // "127.1", "2130706433" and "0x7f000001" are other ways to write an IPv4 address.
        if (lastLabel.all { it in '0'..'9' } || lastLabel.startsWith("0x")) {
            val bytes = ipv4(host) ?: return false
            return isPublic(InetAddress.getByAddress(bytes))
        }
        // A name without a dot is one of the local network, or of the proxy's.
        return host.contains('.') && LOCAL_NAMES.none { host == it || host.endsWith(".$it") }
    }

    fun isPublic(address: InetAddress): Boolean = when (address) {
        is Inet4Address -> isPublicV4(address.address)
        is Inet6Address -> isPublicV6(address.address)
        else -> false
    }

    /** Only the usual form, four numbers without leading zeros. */
    private fun ipv4(host: String): ByteArray? {
        val parts = host.split('.')
        if (parts.size != 4) return null
        return ByteArray(4) { i ->
            val number = parts[i].toIntOrNull()?.takeIf { it in 0..255 && it.toString() == parts[i] } ?: return null
            number.toByte()
        }
    }

    private fun isPublicV4(bytes: ByteArray): Boolean {
        val a = bytes[0].toInt() and 0xff
        val b = bytes[1].toInt() and 0xff
        val c = bytes[2].toInt() and 0xff
        return when (a) {
            0, 10, 127 -> false
            100 -> b !in 64..127 // the provider's own network
            169 -> b != 254
            172 -> b !in 16..31
            192 -> b != 168 && !(b == 0 && c == 0)
            198 -> b !in 18..19
            else -> a < 224 // multicast, reserved and broadcast
        }
    }

    private fun isPublicV6(bytes: ByteArray): Boolean {
        fun word(i: Int) = (bytes[2 * i].toInt() and 0xff shl 8) or (bytes[2 * i + 1].toInt() and 0xff)
        return when {
            // NAT64: how an IPv6-only mobile network names an IPv4 address.
            word(0) == 0x64 && word(1) == 0xff9b && (2..5).all { word(it) == 0 } ->
                isPublicV4(bytes.copyOfRange(12, 16))
            // 6to4 has an IPv4 address in it as well.
            word(0) == 0x2002 -> isPublicV4(bytes.copyOfRange(2, 6))
            // Teredo hides one.
            word(0) == 0x2001 && word(1) == 0 -> false
            else -> word(0) in 0x2000..0x3fff
        }
    }
}
