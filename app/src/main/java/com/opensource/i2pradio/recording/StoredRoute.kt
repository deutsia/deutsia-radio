package com.opensource.i2pradio.recording

import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.net.BlockReason
import com.opensource.i2pradio.net.ProxySettings
import com.opensource.i2pradio.net.SettingsSource
import com.opensource.i2pradio.net.StationRoute
import com.opensource.i2pradio.net.StreamRoute
import com.opensource.i2pradio.net.StreamRouter
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Socket

/**
 * For scheduled recordings and alarms, which know a station only from a copy outside the library.
 * That can be behind, and must then not lead to a direct connection.
 */
internal object StoredRoute {
    /** The stored way to the station may be an old one. Recognized by being this very object. */
    val OUT_OF_DATE = StreamRoute.Blocked(BlockReason.STATION_PROXY_INVALID)

    /** How long a change of the library may take to reach the copy. */
    const val COPY_MILLIS = 3_000L

    /**
     * [route] if it may be used. Tor, I2P and a proxy that the app requires are right for any
     * station. Only a route that comes from the copy itself depends on that being right.
     *
     * @param isCurrent whether the copy is in step with the library. May block.
     * @param isStillStored asked after that, whether the copy still leads to the station this way
     */
    fun check(route: StreamRoute, isCurrent: () -> Boolean, isStillStored: () -> Boolean): StreamRoute {
        val isAsStored = when (route) {
            StreamRoute.Direct -> true
            is StreamRoute.Proxied -> route.type == ProxyType.CUSTOM && route.source == SettingsSource.STATION
            is StreamRoute.Blocked -> false
        }
        return if (!isAsStored || (isCurrent() && isStillStored())) route else OUT_OF_DATE
    }

    /** Whether Tor is needed for [route] and the app does not see one. */
    fun lacksTor(route: StreamRoute): Boolean = when (route) {
        is StreamRoute.Blocked -> route.reason == BlockReason.TOR_NOT_CONNECTED
        // Tor should be there by itself.
        is StreamRoute.Proxied -> route.type == ProxyType.TOR && route.source != SettingsSource.TOR_MANAGER
        StreamRoute.Direct -> false
    }

    /** Whether the proxy of [route] accepts connections. Asks only the proxy itself. Blocks. */
    fun answers(route: StreamRoute.Proxied): Boolean = try {
        Socket().use { it.connect(InetSocketAddress(route.proxy.host, route.proxy.port), PROXY_TIMEOUT_MILLIS) }
        true
    } catch (e: Exception) {
        false
    }

    private const val PROXY_TIMEOUT_MILLIS = 3000
}

/** @param password the station's proxy password, decrypted */
internal fun storedRouteOf(station: RadioStation, password: String): StationRoute {
    // As for playback, see PlayIntentFactory
    val (type, proxy) = StreamRouter.pinToNetwork(
        station.getProxyTypeEnum(),
        ProxySettings(
            host = if (station.useProxy) station.proxyHost else "",
            port = station.proxyPort,
            protocol = station.customProxyProtocol,
            username = station.proxyUsername,
            password = password,
            authType = station.proxyAuthType,
            connectionTimeoutSeconds = station.proxyConnectionTimeout
        ),
        station.streamUrl
    )
    return StationRoute(station.streamUrl, type, proxy)
}

internal fun JSONObject.putStation(station: StationRoute): JSONObject =
    put("url", station.url)
        .put("proxyType", station.type.name)
        .put("proxyHost", station.proxy.host)
        .put("proxyPort", station.proxy.port)
        .put("proxyProtocol", station.proxy.protocol)
        .put("proxyUsername", station.proxy.username)
        .put("proxyPassword", station.proxy.password)
        .put("proxyAuthType", station.proxy.authType)
        .put("proxyTimeout", station.proxy.connectionTimeoutSeconds)

/**
 * Nothing is replaced by a default: without its proxy type a Tor station would
 * look like one to connect to directly.
 * @throws Exception if anything is missing or unknown
 */
internal fun stationRouteOf(json: JSONObject): StationRoute = json.run {
    StationRoute(
        getString("url"),
        ProxyType.valueOf(getString("proxyType")),
        ProxySettings(
            host = getString("proxyHost"),
            port = getInt("proxyPort"),
            protocol = getString("proxyProtocol"),
            username = getString("proxyUsername"),
            password = getString("proxyPassword"),
            authType = getString("proxyAuthType"),
            connectionTimeoutSeconds = getInt("proxyTimeout")
        )
    )
}
