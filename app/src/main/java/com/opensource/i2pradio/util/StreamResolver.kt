package com.opensource.i2pradio.util

import android.content.Context
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.net.ProxySettings
import com.opensource.i2pradio.net.RuleGuard
import com.opensource.i2pradio.net.StreamRoute
import com.opensource.i2pradio.net.StreamRouteInputs
import okhttp3.Call
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit

/**
 * Outcome of blocking URL resolution: the final direct URL plus whether
 * the probe revealed HLS content. [hlsDetected] overrides a missing
 * catalog hlsHint when the URL extension lied about the real format
 * (classic case: .pls URLs that serve an HLS manifest directly).
 * [wasResolved] is false if the route was blocked: [url] can then still be a
 * playlist, which must be read before the next attempt to play it.
 */
data class ResolvedStream(
    val url: String, val hlsDetected: Boolean, val wasResolved: Boolean = true
)

/** Finds the stream behind a station's playlist, for playback and for recordings. */
object StreamResolver {

    private const val TAG = "StreamResolver"

    /**
     * Resolve a playlist pointer over the same route playback will use.
     * Returns [ResolvedStream] with the final URL and an HLS-detected flag, or
     * null if the pointer couldn't be parsed/fetched.
     *
     * This runs BEFORE the caller's own check, so a blocked route must stop it
     * here: the original URL is returned untouched, without opening a socket,
     * and the caller then blocks and shows the right error.
     *
     * Runs on the caller's thread - callers must ensure they're off the
     * main thread when invoking.
     *
     * @param track gets every request before it is sent, so that the caller can cancel it
     * @param onFailed gets the reason, if it is known, before null is returned
     */
    fun resolveBlocking(
        context: Context,
        streamUrl: String,
        proxyType: ProxyType,
        stationProxy: ProxySettings,
        hlsHint: Boolean = false,
        codecHint: String = "",
        track: (Call) -> Unit = {},
        onFailed: (PlaylistResolver.Result.Failed) -> Unit = {},
        stillWanted: () -> Boolean = { true }
    ): ResolvedStream? {
        // Fast path: if Radio Browser's catalog hints are authoritative for
        // this URL (codec is a direct audio codec, or HLS flag is set), skip
        // the probe entirely. This saves a full round-trip (painful over
        // Tor/I2P) for the majority of extensionless Shoutcast/Icecast URLs
        // that previously triggered a content-type probe.
        //
        // This does NOT bypass the proxy - it just skips OUR probe request.
        // ExoPlayer's subsequent stream fetch still goes through the proper
        // proxy pipeline in playStream().
        if (PlaylistResolver.canSkipWithHints(streamUrl, hlsHint, codecHint)) {
            return ResolvedStream(streamUrl, hlsDetected = hlsHint)
        }
        return try {
            val rule = RuleGuard.ruleNow(context)
            val route = StreamRouteInputs.decide(context, proxyType, stationProxy, streamUrl)
            if (route is StreamRoute.Blocked) {
                android.util.Log.w(TAG, "Resolver skipping: ${route.reason} - deferring to playStream")
                return ResolvedStream(streamUrl, hlsDetected = false, wasResolved = false)
            }

            // Short on a direct route: a slow pointer host shouldn't stall playback start
            // for tens of seconds. Tor and I2P may need as long as the player gives them.
            val timeout = timeoutSeconds(route)
            val client = RuleGuard.builder(context, rule, route)
                .addInterceptor { chain ->
                    track(chain.call())
                    chain.proceed(chain.request())
                }
                .connectTimeout(timeout, TimeUnit.SECONDS)
                .readTimeout(timeout, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .build()
            when (val result = PlaylistResolver.resolve(streamUrl, client) { next ->
                // Fails this resolution, which is never cached.
                if (!stillWanted()) throw CancellationException("play request superseded")
                // A playlist can point somewhere that needs another route, e.g. from
                // a clearnet .pls to a .onion stream. playStream decides that one anew.
                StreamRouteInputs.decide(context, proxyType, stationProxy, next) == route
            }) {
                is PlaylistResolver.Result.Resolved ->
                    ResolvedStream(result.url, result.hlsDetected)
                is PlaylistResolver.Result.Failed -> {
                    android.util.Log.w(TAG, "Playlist resolution failed: ${result.reason}")
                    onFailed(result)
                    null
                }
            }
        } catch (e: Exception) {
            android.util.Log.w(TAG, "Unexpected error during playlist resolution: ${e.javaClass.simpleName}")
            // Fall through - caller will treat null as a failure.
            null
        }
    }

    /** A proxy of one's own can lead to Tor as well. */
    internal fun timeoutSeconds(route: StreamRoute): Long = if (route is StreamRoute.Proxied) 60 else 6
}
