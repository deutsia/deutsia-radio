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
    ): StreamRoute {
        val force = forceFlags(context)
        return StreamRouter.decide(
            force = force,
            tor = torSnapshot(),
            torIntegrationEnabled = PreferencesHelper.isEmbeddedTorEnabled(context),
            stationType = stationType,
            stationProxy = stationProxy,
            url = url,
            globalCustomProxy = forcedCustomProxy(context, force)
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

    fun forceFlags(context: Context) = ForceFlags(
        torAll = PreferencesHelper.isForceTorAll(context),
        torExceptI2P = PreferencesHelper.isForceTorExceptI2P(context),
        customProxy = PreferencesHelper.isForceCustomProxy(context),
        customProxyExceptTorI2P = PreferencesHelper.isForceCustomProxyExceptTorI2P(context)
    )

    private fun torSnapshot() =
        TorSnapshot(TorManager.isConnected(), TorManager.getProxyHost(), TorManager.getProxyPort())

    private fun forcedCustomProxy(context: Context, force: ForceFlags): ProxySettings? =
        if (force.customProxy || force.customProxyExceptTorI2P) globalCustomProxy(context) else null

    private fun globalCustomProxy(context: Context) = ProxySettings(
        host = PreferencesHelper.getCustomProxyHost(context),
        port = PreferencesHelper.getCustomProxyPort(context),
        protocol = PreferencesHelper.getCustomProxyProtocol(context),
        username = PreferencesHelper.getCustomProxyUsername(context),
        password = PreferencesHelper.getCustomProxyPassword(context),
        authType = PreferencesHelper.getCustomProxyAuthType(context),
        connectionTimeoutSeconds = PreferencesHelper.getCustomProxyConnectionTimeout(context)
    )
}
