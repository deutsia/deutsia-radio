package com.opensource.i2pradio.auto

import android.content.Context
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.data.RadioStationPasswordHelper
import com.opensource.i2pradio.net.ProxySettings
import com.opensource.i2pradio.net.StationRoute
import com.opensource.i2pradio.net.StreamHttpClient
import com.opensource.i2pradio.net.StreamRoute
import com.opensource.i2pradio.net.StreamRouteInputs
import com.opensource.i2pradio.net.StreamRouter
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.util.BandwidthTrackingInterceptor
import okhttp3.OkHttpClient
import java.io.IOException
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

    /** The address and the proxy of a station. Reads the password of the proxy, so not on the main thread. */
    fun settingsOf(context: Context, station: RadioStation) = StationRoute(
        station.streamUrl,
        station.getProxyTypeEnum(),
        ProxySettings(
            host = station.proxyHost,
            port = station.proxyPort,
            protocol = station.customProxyProtocol,
            username = station.proxyUsername,
            password = RadioStationPasswordHelper.getDecryptedPassword(context, station),
            authType = station.proxyAuthType,
            connectionTimeoutSeconds = station.getEffectiveConnectionTimeout()
        )
    )

    /** How [station] is reached now. That changes with Tor. */
    fun routeOf(context: Context, station: StationRoute): StreamRoute =
        StreamRouteInputs.decide(context, station.type, station.proxy, station.url)

    /** A blocked route gives a client that fails every request. */
    fun buildClient(context: Context, station: RadioStation, route: StreamRoute = routeOf(context, settingsOf(context, station))): OkHttpClient {
        check(!PreferencesHelper.isAndroidAutoBlockedByForceProxy(context)) {
            "AA proxy client must not be built while force-proxy is active"
        }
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
            .addInterceptor(BandwidthTrackingInterceptor(context))
            // A rule or a consent may have changed since the client was made.
            .addInterceptor { chain ->
                if (!isAllowed(context, station)) throw IOException("Stream blocked: not allowed in Android Auto")
                chain.proceed(chain.request())
            }
        return StreamHttpClient.apply(builder, route).build()
    }

    /** What must never be shown to the car or played there without the second consent. Also when the type says NONE. */
    fun needsProxy(station: RadioStation): Boolean =
        station.getProxyTypeEnum() != ProxyType.NONE || StreamRouter.isHiddenServiceUrl(station.streamUrl)

    /** Whether the consents and the rule of the app let the car have this station now. */
    fun isAllowed(context: Context, station: RadioStation): Boolean =
        AndroidAutoComponentManager.isEffectivelyEnabled(context) &&
            (!needsProxy(station) || PreferencesHelper.isAndroidAutoProxyStationsAllowed(context))
}
