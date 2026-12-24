package com.opensource.i2pradio.net

import com.opensource.i2pradio.data.ProxyType

/** What the way of a logo depends on besides its address: whose it is. */
data class LogoOwner(
    /** Whether it is a Tor or I2P station. */
    val isHidden: Boolean,
    /** The station's own proxy, or null if it has none. Its password may still be the stored, encrypted one. */
    val proxy: ProxySettings? = null
)

/**
 * Chooses how a station logo is fetched, by the same rules as [StreamRouter].
 *
 * - A logo on a .onion or .i2p host goes through that network, whatever the station.
 * - Any other logo of a station with its own proxy goes through that proxy, like its stream.
 *   The logo's host would otherwise see who listens. If the proxy is missing, there is no logo.
 * - Any other logo of a Tor or I2P station goes through Tor: a direct request would
 *   show the logo's host which hidden service somebody has in their library.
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
        owner: LogoOwner
    ): StreamRoute {
        // A rule for the whole app takes the place of a station's proxy.
        val own = owner.proxy.takeUnless { force.any }
        return StreamRouter.decide(
            force = force,
            tor = tor,
            torIntegrationEnabled = true,
            stationType = when {
                // With NONE the image's own host decides, so .i2p images do not end up in Tor.
                StreamRouter.isHiddenServiceUrl(imageUrl) -> ProxyType.NONE
                own != null -> ProxyType.CUSTOM
                owner.isHidden -> ProxyType.TOR
                else -> ProxyType.NONE
            },
            stationProxy = own ?: ProxySettings(),
            url = imageUrl,
            globalCustomProxy = globalCustomProxy
        )
    }
}
