package com.opensource.i2pradio.net

import com.opensource.i2pradio.data.ProxyType

/**
 * Chooses how a station logo is fetched, by the same rules as [StreamRouter].
 *
 * - A logo on a .onion or .i2p host goes through that network, whatever the station.
 * - Any other logo of a Tor or I2P station goes through Tor: a direct request would
 *   show the logo's host which hidden service somebody has in their library.
 * - A station with its own custom proxy still loads its ordinary logos directly. That
 *   proxy is for the stream; Force custom proxy is the setting that covers everything.
 *
 * With no Tor known to be connected, the Tor route is the usual local port. Nothing
 * listens there without Tor, so the logo fails and the placeholder stays.
 */
object ImageRouter {

    fun decide(
        force: ForceFlags,
        tor: TorSnapshot,
        globalCustomProxy: ProxySettings?,
        imageUrl: String,
        isHiddenStation: Boolean
    ): StreamRoute = StreamRouter.decide(
        force = force,
        tor = tor,
        torIntegrationEnabled = true,
        // With NONE the image's own host decides, so .i2p images do not end up in Tor.
        stationType = if (isHiddenStation && !StreamRouter.isHiddenServiceUrl(imageUrl)) {
            ProxyType.TOR
        } else {
            ProxyType.NONE
        },
        stationProxy = ProxySettings(),
        url = imageUrl,
        globalCustomProxy = globalCustomProxy
    )
}
