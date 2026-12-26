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
import com.opensource.i2pradio.recording.isHlsStream
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.util.BandwidthTrackingInterceptor
import com.opensource.i2pradio.util.PlaylistResolver
import com.opensource.i2pradio.util.StreamResolver
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

/** What plays. [isHls] if its playlist or its ending says so. */
internal class CarStream(val url: HttpUrl, val isHls: Boolean)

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
    private const val READ_LIMIT_SECONDS = 120L
    private const val START_BYTES = 16L
    private const val PLAYLIST_BYTES = 64 * 1024L

    /** The address and the proxy of a station. Reads the password of the proxy, so not on the main thread. */
    fun settingsOf(context: Context, station: RadioStation): StationRoute {
        // As on the phone, see PlayIntentFactory.routeFrom.
        val (type, proxy) = StreamRouter.pinToNetwork(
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
        return StationRoute(station.streamUrl, type, proxy)
    }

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

    /**
     * The address that plays: that of [station], or the one in its playlist. The playlist is read with [client], and
     * what it names is only let through if it has the same [route]. Not on the main thread.
     */
    fun streamOf(context: Context, station: StationRoute, route: StreamRoute, client: OkHttpClient): CarStream {
        // With the hint for HLS it is false only for the endings of a playlist. All others go to the player as before.
        if (PlaylistResolver.canSkipWithHints(station.url, hlsHint = true, codecHint = "")) return CarStream(station.url.toHttpUrl(), isHlsStream(station.url))
        // The phone may have read it hours ago, and it may name another server by now.
        PlaylistResolver.forget(station.url)
        fun hasThisRoute(url: String) = StreamRouteInputs.decide(context, station.type, station.proxy, url) == route
        // The client of a stream waits forever for the next byte. The limits are those of the phone: what a playlist
        // names may be a stream that only shows itself after many seconds.
        val timeout = StreamResolver.timeoutSeconds(route)
        val reader = client.newBuilder()
            .connectTimeout(timeout, TimeUnit.SECONDS)
            .readTimeout(timeout, TimeUnit.SECONDS)
            // Unlike the phone, nobody can cancel it here.
            .callTimeout(READ_LIMIT_SECONDS, TimeUnit.SECONDS)
            .build()
        val found = PlaylistResolver.resolve(station.url, reader, ::hasThisRoute) as? PlaylistResolver.Result.Resolved
            ?: throw IOException("The playlist cannot be read")
        if (!hasThisRoute(found.url)) throw IOException("Stream blocked: the playlist leads to another route")
        val url = found.url.toHttpUrlOrNull() ?: throw IOException("The playlist names no web address")
        return CarStream(url, found.hlsDetected || isHlsStream(found.url))
    }

    /** Whether a station with an ordinary address has answered with HLS. Leaves [response] as it is. */
    fun isHls(response: Response): Boolean {
        // For a stream this must not wait for more than its first bytes.
        if (!response.isSuccessful || !response.peekBody(START_BYTES).string().trimStart().startsWith("#EXTM3U")) return false
        // A plain list of stations can begin like that too.
        return "#EXT-X-" in response.peekBody(PLAYLIST_BYTES).string()
    }

    /** What must never be shown to the car or played there without the second consent. Also when the type says NONE. */
    fun needsProxy(station: RadioStation): Boolean =
        station.getProxyTypeEnum() != ProxyType.NONE || StreamRouter.isHiddenServiceUrl(station.streamUrl)

    /** Whether the consents and the rule of the app let the car have this station now. */
    fun isAllowed(context: Context, station: RadioStation): Boolean =
        AndroidAutoComponentManager.isEffectivelyEnabled(context) &&
            (!needsProxy(station) || PreferencesHelper.isAndroidAutoProxyStationsAllowed(context))
}
