package com.opensource.i2pradio.net

import android.content.Context
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.tor.TorManager
import com.opensource.i2pradio.ui.PreferencesHelper

/** Reads the app's settings and Tor state once and asks [StreamRouter]. */
object StreamRouteInputs {

    fun decide(
        context: Context,
        stationType: ProxyType,
        stationProxy: ProxySettings,
        url: String
    ): StreamRoute = read(context).decide(stationType, stationProxy, url)

    /** [withLogin] false leaves out the login of the global proxy, for code that only shows the route. */
    fun read(context: Context, withLogin: Boolean = true): RouteInputs {
        val force = forceFlags(context)
        return RouteInputs(
            force = force,
            tor = torSnapshot(),
            torIntegrationEnabled = PreferencesHelper.isEmbeddedTorEnabled(context),
            globalCustomProxy = forcedCustomProxy(context, force, withLogin)
        )
    }

    /** For the app's own requests to a station directory: an ordinary host, no station settings. */
    fun decideApi(context: Context, url: String): StreamRoute =
        decide(context, ProxyType.NONE, ProxySettings(), url)

    fun decideImage(context: Context, imageUrl: String, isHiddenStation: Boolean): StreamRoute {
        val force = forceFlags(context)
        return ImageRouter.decide(
            force = force,
            tor = torSnapshot(),
            globalCustomProxy = forcedCustomProxy(context, force),
            imageUrl = imageUrl,
            isHiddenStation = isHiddenStation
        )
    }

    fun forceFlags(context: Context): ForceFlags = PreferencesHelper.getForceFlags(context)

    private fun torSnapshot() =
        TorSnapshot(TorManager.isConnected(), TorManager.getProxyHost(), TorManager.getProxyPort())

    private fun forcedCustomProxy(context: Context, force: ForceFlags, withLogin: Boolean = true): ProxySettings? =
        if (force.customProxy || force.customProxyExceptTorI2P) PreferencesHelper.getCustomProxy(context, withLogin) else null
}
