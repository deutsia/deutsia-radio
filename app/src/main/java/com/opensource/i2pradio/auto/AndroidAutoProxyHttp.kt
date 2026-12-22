package com.opensource.i2pradio.auto

import android.content.Context
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.data.RadioStationPasswordHelper
import com.opensource.i2pradio.net.ProxySettings
import com.opensource.i2pradio.net.StreamHttpClient
import com.opensource.i2pradio.net.StreamRoute
import com.opensource.i2pradio.net.StreamRouteInputs
import com.opensource.i2pradio.net.StreamRouter
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.util.SecureImageLoader
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * Builds an [OkHttpClient] for streaming a single radio station from the
 * Android Auto media library service.
 *
 * The route comes from [com.opensource.i2pradio.net.StreamRouter], the same as
 * in [com.opensource.i2pradio.RadioService]. The AA service is hard-blocked by
 * [PreferencesHelper.isAndroidAutoBlockedByForceProxy] whenever any force-proxy
 * setting is on, so in practice only the per-station settings matter here.
 */
internal object AndroidAutoProxyHttp {

    /** A blocked route gives a client that fails every request. */
    fun buildClient(context: Context, station: RadioStation): OkHttpClient {
        check(!PreferencesHelper.isAndroidAutoBlockedByForceProxy(context)) {
            "AA proxy client must not be built while force-proxy is active"
        }

        val route = StreamRouteInputs.decide(
            context,
            station.getProxyTypeEnum(),
            ProxySettings(
                host = station.proxyHost,
                port = station.proxyPort,
                protocol = station.customProxyProtocol,
                username = station.proxyUsername,
                password = RadioStationPasswordHelper.getDecryptedPassword(context, station),
                authType = station.proxyAuthType,
                connectionTimeoutSeconds = station.getEffectiveConnectionTimeout()
            ),
            station.streamUrl
        )
        if (route is StreamRoute.Blocked) return StreamHttpClient.blocked()

        val connectTimeoutSeconds = when {
            route !is StreamRoute.Proxied -> 30L
            route.type == ProxyType.CUSTOM -> route.proxy.connectionTimeoutSeconds.toLong()
            else -> 60L
        }
        val builder = OkHttpClient.Builder()
            .connectTimeout(connectTimeoutSeconds, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
        return StreamHttpClient.apply(builder, route).build()
    }

    /**
     * The logo to hand to the media session, or null. The session or the car app may
     * fetch it themselves, outside Tor and I2P, so nothing that belongs to those
     * networks gets a remote logo here. Imported images are local files and are fine.
     */
    fun artworkUri(station: RadioStation): String? =
        station.coverArtUri?.takeIf { uri ->
            uri.isNotBlank() && !(SecureImageLoader.isRemoteUrl(uri) &&
                (station.isHiddenService() || StreamRouter.isHiddenServiceUrl(uri)))
        }
}
