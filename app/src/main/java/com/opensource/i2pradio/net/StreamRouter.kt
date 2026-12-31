package com.opensource.i2pradio.net

import com.opensource.i2pradio.data.ProxyType
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.URI

/** The Force modes, read once per decision. */
data class ForceFlags(
    val torAll: Boolean = false,
    val torExceptI2P: Boolean = false,
    val customProxy: Boolean = false,
    val customProxyExceptTorI2P: Boolean = false
) {
    val any: Boolean get() = torAll || torExceptI2P || customProxy || customProxyExceptTorI2P
}

/** Tor state, host and port, read once so a decision cannot mix two states. */
data class TorSnapshot(val connected: Boolean, val host: String, val port: Int)

/**
 * A proxy address with the protocol and login that belong to it. The two always
 * travel together, so one proxy is never offered another proxy's login.
 */
data class ProxySettings(
    val host: String = "",
    val port: Int = 0,
    val protocol: String = "HTTP",
    val username: String = "",
    val password: String = "",
    val authType: String = "NONE",
    val connectionTimeoutSeconds: Int = 0
) {
    /** One of the two is enough: some proxies want a name alone. */
    val hasLogin: Boolean get() = username.isNotEmpty() || password.isNotEmpty()

    /** How long to wait for it. A station can have been saved with more than OkHttp takes, which would end the app. */
    val connectSeconds: Long get() = if (connectionTimeoutSeconds > 0) minOf(connectionTimeoutSeconds, MAX_TIMEOUT_SECONDS).toLong() else 60L

    // The generated version would print the login.
    override fun toString() = "ProxySettings($protocol, login=$hasLogin)"

    companion object {
        const val MAX_TIMEOUT_SECONDS = 3600
    }
}

/** A station's own URL and proxy, as the user or the catalog set them. */
data class StationRoute(val url: String, val type: ProxyType, val proxy: ProxySettings) {

    /** Whether [other] is reached the same way. Ignores fields its proxy type does not use. */
    fun connectsLike(other: StationRoute): Boolean =
        url == other.url && type == other.type && usedProxy() == other.usedProxy()

    private fun usedProxy() = when (type) {
        ProxyType.NONE -> ProxySettings()
        ProxyType.TOR, ProxyType.I2P -> ProxySettings(proxy.host, proxy.port)
        ProxyType.CUSTOM -> proxy
    }

    // The generated version would print the address of a Tor or I2P station.
    override fun toString() = "StationRoute($type)"
}

/** Where the settings of a [StreamRoute.Proxied] route came from. */
enum class SettingsSource { STATION, GLOBAL, TOR_MANAGER, DEFAULT }

enum class BlockReason {
    TOR_NOT_CONNECTED,
    GLOBAL_PROXY_NOT_CONFIGURED,
    STATION_PROXY_INVALID,
    /** An .i2p address while everything goes through Tor, which cannot open it and would only pass its name on. */
    I2P_NEEDED,
    MALFORMED_URL
}

sealed class StreamRoute {
    /** Everything goes through [proxy]. [type] is never [ProxyType.NONE]. */
    data class Proxied(
        val type: ProxyType,
        val proxy: ProxySettings,
        val source: SettingsSource
    ) : StreamRoute()

    /** Only for an ordinary host, proxy type NONE and no Force mode. */
    object Direct : StreamRoute() {
        override fun toString() = "Direct"
    }

    /** No connection may be opened at all. A missing proxy never means "direct". */
    data class Blocked(val reason: BlockReason) : StreamRoute()
}

/**
 * The only place that chooses how a stream reaches the network: playback,
 * recording, playlist resolution and Android Auto all ask here.
 *
 * Free of Android types, so the whole decision table can be unit tested.
 */
object StreamRouter {

    private const val LOOPBACK = "127.0.0.1"

    fun decide(
        force: ForceFlags,
        tor: TorSnapshot,
        torIntegrationEnabled: Boolean,
        stationType: ProxyType,
        stationProxy: ProxySettings,
        url: String,
        globalCustomProxy: ProxySettings?
    ): StreamRoute {
        val host = hostOf(url)
        if (host == null && mentionsHiddenService(url)) {
            return StreamRoute.Blocked(BlockReason.MALFORMED_URL)
        }
        val isI2P = stationType == ProxyType.I2P || isI2PHost(host)
        val isTor = stationType == ProxyType.TOR || isOnionHost(host)

        return when {
            force.torAll -> if (isI2PHost(host)) StreamRoute.Blocked(BlockReason.I2P_NEEDED) else connectedTor(tor)
            force.torExceptI2P -> if (isI2P) i2p(stationType, stationProxy) else connectedTor(tor)
            force.customProxy -> globalCustom(globalCustomProxy)
            force.customProxyExceptTorI2P -> when {
                isI2P -> i2p(stationType, stationProxy)
                isTor -> if (tor.connected) connectedTor(tor) else externalTor(stationType, stationProxy)
                else -> globalCustom(globalCustomProxy)
            }
            // No Force mode: the station type decides. The host only matters for NONE.
            stationType == ProxyType.CUSTOM -> stationCustom(stationProxy)
            isI2P && stationType != ProxyType.TOR -> i2p(stationType, stationProxy)
            isTor -> if (torIntegrationEnabled && tor.connected) {
                connectedTor(tor)
            } else {
                externalTor(stationType, stationProxy)
            }
            else -> StreamRoute.Direct
        }
    }

    /**
     * The proxy type and settings a station keeps for everything it leads to.
     *
     * A hidden service station saved with type NONE is known as one only by its
     * URL. A playlist it serves can name an ordinary host, and asking [decide]
     * about that host alone would connect directly and reveal the listener.
     * Call this with the station's own URL, before resolving it.
     */
    fun pinToNetwork(
        stationType: ProxyType,
        stationProxy: ProxySettings,
        stationUrl: String
    ): Pair<ProxyType, ProxySettings> {
        val host = hostOf(stationUrl)
        val network = when {
            stationType != ProxyType.NONE -> return stationType to stationProxy
            isOnionHost(host) -> ProxyType.TOR
            isI2PHost(host) -> ProxyType.I2P
            else -> return stationType to stationProxy
        }
        // Type NONE: whatever proxy address is stored was not chosen for this network.
        return network to ProxySettings()
    }

    private fun connectedTor(tor: TorSnapshot): StreamRoute =
        if (tor.connected && isUsable(tor.host, tor.port)) {
            StreamRoute.Proxied(
                ProxyType.TOR, ProxySettings(tor.host, tor.port, "SOCKS5"), SettingsSource.TOR_MANAGER
            )
        } else {
            StreamRoute.Blocked(BlockReason.TOR_NOT_CONNECTED)
        }

    /** Tor run by another app: the station's own address, or the usual SOCKS port. */
    private fun externalTor(stationType: ProxyType, station: ProxySettings): StreamRoute {
        if (stationType != ProxyType.TOR || station.host.isBlank()) {
            return StreamRoute.Proxied(
                ProxyType.TOR,
                ProxySettings(LOOPBACK, ProxyType.TOR.getDefaultPort(), "SOCKS5"),
                SettingsSource.DEFAULT
            )
        }
        val port = if (isI2PPreset(station.host, station.port)) {
            ProxyType.TOR.getDefaultPort()
        } else {
            station.port
        }
        if (!isUsable(station.host, port)) return StreamRoute.Blocked(BlockReason.STATION_PROXY_INVALID)
        return StreamRoute.Proxied(
            ProxyType.TOR, ProxySettings(station.host.trim(), port, "SOCKS5"), SettingsSource.STATION
        )
    }

    private fun i2p(stationType: ProxyType, station: ProxySettings): StreamRoute =
        if (stationType == ProxyType.I2P && isUsable(station.host, station.port)) {
            StreamRoute.Proxied(
                ProxyType.I2P, ProxySettings(station.host.trim(), station.port, "HTTP"), SettingsSource.STATION
            )
        } else {
            StreamRoute.Proxied(
                ProxyType.I2P,
                ProxySettings(LOOPBACK, ProxyType.I2P.getDefaultPort(), "HTTP"),
                SettingsSource.DEFAULT
            )
        }

    private fun globalCustom(global: ProxySettings?): StreamRoute =
        if (global != null && isUsable(global.host, global.port)) {
            StreamRoute.Proxied(
                ProxyType.CUSTOM, global.copy(host = global.host.trim()), SettingsSource.GLOBAL
            )
        } else {
            StreamRoute.Blocked(BlockReason.GLOBAL_PROXY_NOT_CONFIGURED)
        }

    private fun stationCustom(station: ProxySettings): StreamRoute =
        if (isUsable(station.host, station.port)) {
            StreamRoute.Proxied(
                ProxyType.CUSTOM, station.copy(host = station.host.trim()), SettingsSource.STATION
            )
        } else {
            StreamRoute.Blocked(BlockReason.STATION_PROXY_INVALID)
        }

    private fun isUsable(host: String, port: Int) = host.isNotBlank() && port in 1..65535

    /**
     * The station dialog used to save its I2P preset (127.0.0.1:4444) for Tor
     * stations too. That is I2P's HTTP proxy, never a Tor SOCKS port.
     */
    fun isI2PPreset(host: String, port: Int): Boolean {
        val h = host.trim().removeSurrounding("[", "]").lowercase()
        val loopback = h == "localhost" || h == "::1" || h.startsWith("127.")
        return loopback && port == ProxyType.I2P.getDefaultPort()
    }

    /** Whether [url] points at a .onion or .i2p host, or might and cannot be parsed. */
    fun isHiddenServiceUrl(url: String): Boolean {
        val host = hostOf(url) ?: return mentionsHiddenService(url)
        return isOnionHost(host) || isI2PHost(host)
    }

    /** Whether a station belongs to Tor or I2P, by its type or by its URL alone. */
    fun isHiddenServiceStation(type: ProxyType, streamUrl: String): Boolean =
        type == ProxyType.TOR || type == ProxyType.I2P || isHiddenServiceUrl(streamUrl)

    /** Whether [host] only exists inside Tor or I2P and must never reach normal DNS. */
    fun isHiddenServiceHost(host: String): Boolean {
        val normalized = normalize(host)
        return isOnionHost(normalized) || isI2PHost(normalized)
    }

    /**
     * Whether nobody on the way can read a request. Plain http is only covered by Tor and I2P
     * themselves, and only up to their own hosts: a proxy that gets such a name reads everything.
     */
    fun isEncrypted(isHttps: Boolean, host: String, route: StreamRoute): Boolean = isHttps ||
        route is StreamRoute.Proxied && when (route.type) {
            ProxyType.TOR -> isOnionHost(normalize(host))
            ProxyType.I2P -> isI2PHost(normalize(host))
            else -> false
        }

    private fun isOnionHost(host: String?) = host != null && host.endsWith(".onion")
    private fun isI2PHost(host: String?) = host != null && host.endsWith(".i2p")

    private fun mentionsHiddenService(url: String) =
        url.contains(".onion", ignoreCase = true) || url.contains(".i2p", ignoreCase = true)

    /**
     * For http(s) this must be OkHttp's own parser: it is what connects later, and
     * a second parser that read the host differently would be a way around the
     * checks above (escaped dots, backslashes, user info).
     */
    private fun hostOf(url: String): String? {
        val trimmed = url.trim()
        val isHttp = trimmed.startsWith("http:", ignoreCase = true) ||
            trimmed.startsWith("https:", ignoreCase = true)
        val host = if (isHttp) {
            trimmed.toHttpUrlOrNull()?.host
        } else {
            try { URI(trimmed).host } catch (e: Exception) { null }
        }
        return host?.takeIf { it.isNotEmpty() }?.let { normalize(it) }
    }

    private fun normalize(host: String) = host.lowercase().trimEnd('.')
}
