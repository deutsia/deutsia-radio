package com.opensource.i2pradio.util

import android.content.Context
import coil.ImageLoader
import coil.request.ImageRequest
import coil.request.ImageResult
import com.opensource.i2pradio.data.RadioStationPasswordHelper
import com.opensource.i2pradio.net.LogoOwner
import com.opensource.i2pradio.net.RuleGuard
import com.opensource.i2pradio.net.SettingsSource
import com.opensource.i2pradio.net.StreamHttpClient
import com.opensource.i2pradio.net.StreamRoute
import com.opensource.i2pradio.net.StreamRouteInputs
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.state.AppRule
import com.opensource.i2pradio.utils.LibraryLock
import okhttp3.Interceptor
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Loads station logos over the route that [ImageRouter][com.opensource.i2pradio.net.ImageRouter]
 * chooses for them.
 *
 * Local content (file://, content://) and drawables never touch the network. When a
 * route needs a proxy that is not there, the image is BLOCKED: it is never fetched
 * directly instead.
 */
object SecureImageLoader {

    // One loader per rule and route: usually one, two when Tor or I2P stations are shown.
    private val loaders = mutableMapOf<Triple<AppRule, StreamRoute, Boolean>, ImageLoader>()

    /**
     * The loader for one image.
     *
     * @param owner whose image it is
     */
    @Synchronized
    fun getImageLoader(context: Context, uri: String?, owner: LogoOwner): ImageLoader {
        val rule = RuleGuard.ruleNow(context)
        val route = StreamRouteInputs.decideImage(context, uri.orEmpty(), owner)
        // The logos on the disk would tell which stations there are
        val keepsNothing = LibraryLock.isEncrypted(context)
        return loaders.getOrPut(Triple(rule, route, keepsNothing)) { buildImageLoader(context.applicationContext, rule, route, keepsNothing) }
    }

    suspend fun execute(context: Context, request: ImageRequest, owner: LogoOwner): ImageResult {
        val uri = request.data.toString()
        if (mayNotAsk(context, uri)) {
            return coil.request.ErrorResult(null, request, Throwable("Not to be loaded"))
        }
        return getImageLoader(context, uri, owner).execute(request)
    }

    /**
     * Check if a URI is a remote URL (http/https).
     * Used to determine if cover art should be blocked when disabled.
     * Local URIs (file://, content://) are NOT considered remote.
     */
    fun isRemoteUrl(uri: String?): Boolean {
        if (uri.isNullOrEmpty()) return false
        val lowerUri = uri.lowercase()
        return lowerUri.startsWith("http://") || lowerUri.startsWith("https://")
    }

    /** Whether [uri] would be loaded from a network, and the user does not want that or was not asked yet. */
    fun mayNotAsk(context: Context, uri: String?): Boolean =
        isRemoteUrl(uri) && (isCoverArtDisabled(context) || FirstLogos.wait(context, uri))

    /**
     * Drop the cached loaders. Not needed for safety, since the route is chosen again
     * for every image; it frees loaders for routes that are gone.
     */
    @Synchronized
    fun invalidateCache() = loaders.clear()

    /**
     * Check if cover art loading is disabled by user preference.
     * When disabled, remote images should not be loaded.
     */
    fun isCoverArtDisabled(context: Context): Boolean {
        return PreferencesHelper.isCoverArtDisabled(context)
    }

    /**
     * Clear the remote image cache (memory and disk).
     * Called when cover art is disabled to remove cached external images.
     * Does not affect local images (content:// or file://).
     */
    @Synchronized
    fun clearRemoteImageCache(context: Context) {
        loaders.values.forEach {
            it.memoryCache?.clear()
            it.diskCache?.clear()
        }
        loaders.clear()

        // Also clear the default Coil image loader cache
        coil.Coil.imageLoader(context).memoryCache?.clear()
        coil.Coil.imageLoader(context).diskCache?.clear()
    }

    private fun buildImageLoader(context: Context, rule: AppRule, route: StreamRoute, keepsNothing: Boolean): ImageLoader {
        // Made on the thread of the first request, because reading a password can take a while.
        return ImageLoader.Builder(context).okHttpClient {
            if (route is StreamRoute.Blocked) StreamHttpClient.blocked()
            else RuleGuard.builder(context, rule, withReadablePassword(context, route)).addInterceptor(LogoLimit)
                .callTimeout(if (route is StreamRoute.Proxied) 180 else 60, TimeUnit.SECONDS).build()
        }.components { add(OwnPictures.Fetchers) }.apply { if (keepsNothing) diskCache(null) }.build()
    }
}

/** Coil stores the whole answer before it looks at it, and goes on when nobody wants it any more. One without an end would fill the phone. */
private object LogoLimit : Interceptor {
    private const val MAX_BYTES = 5L * 1024 * 1024

    override fun intercept(chain: Interceptor.Chain): Response {
        val response = chain.proceed(chain.request())
        val body = response.body ?: return response
        var left = MAX_BYTES
        val source = object : ForwardingSource(body.source()) {
            override fun read(sink: Buffer, byteCount: Long): Long {
                val count = super.read(sink, byteCount)
                left -= count
                if (left < 0) throw IOException("The logo is too large")
                return count
            }
        }
        return response.newBuilder().body(source.buffer().asResponseBody(body.contentType(), body.contentLength())).build()
    }
}

/** Only that of a station can still be the stored one. Without it the proxy refuses, and the plate stays. */
private fun withReadablePassword(context: Context, route: StreamRoute): StreamRoute =
    if (route !is StreamRoute.Proxied || route.source != SettingsSource.STATION || route.proxy.password.isEmpty()) route
    else route.copy(proxy = route.proxy.copy(password = RadioStationPasswordHelper.readable(context, route.proxy.password).orEmpty()))
