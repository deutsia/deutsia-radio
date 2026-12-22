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
        val force = ForceFlags(
            torAll = PreferencesHelper.isForceTorAll(context),
            torExceptI2P = PreferencesHelper.isForceTorExceptI2P(context),
            customProxy = PreferencesHelper.isForceCustomProxy(context),
            customProxyExceptTorI2P = PreferencesHelper.isForceCustomProxyExceptTorI2P(context)
        )
        return StreamRouter.decide(
            force = force,
            tor = TorSnapshot(TorManager.isConnected(), TorManager.getProxyHost(), TorManager.getProxyPort()),
            torIntegrationEnabled = PreferencesHelper.isEmbeddedTorEnabled(context),
            stationType = stationType,
            stationProxy = stationProxy,
            url = url,
            globalCustomProxy = if (force.customProxy || force.customProxyExceptTorI2P) {
                globalCustomProxy(context)
            } else {
                null
            }
        )
    }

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
