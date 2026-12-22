package com.opensource.i2pradio.net

import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.data.RadioStation

/** Everything outside a station that its route depends on, read once so that no answer mixes two states. */
data class RouteInputs(
    val force: ForceFlags = ForceFlags(),
    val tor: TorSnapshot = TorSnapshot(false, "", -1),
    val torIntegrationEnabled: Boolean = false,
    /** Only when a Force mode uses it. */
    val globalCustomProxy: ProxySettings? = null
) {
    fun decide(stationType: ProxyType, stationProxy: ProxySettings, url: String): StreamRoute =
        StreamRouter.decide(
            force, tor, torIntegrationEnabled, stationType, stationProxy, url, globalCustomProxy
        )

    /** How [station] would be reached now. For showing it: the answer has no login in it. */
    fun decide(station: RadioStation): StreamRoute {
        val (type, proxy) = StreamRouter.pinToNetwork(
            station.getProxyTypeEnum(),
            ProxySettings(
                host = if (station.useProxy) station.proxyHost else "",
                port = station.proxyPort,
                protocol = station.customProxyProtocol
            ),
            station.streamUrl
        )
        return decide(type, proxy, station.streamUrl)
    }
}
