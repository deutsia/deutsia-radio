package com.opensource.i2pradio.util

import android.content.Context
import android.widget.ImageView
import coil.ImageLoader
import coil.load
import coil.request.Disposable
import coil.request.ImageRequest
import coil.request.ImageResult
import com.opensource.i2pradio.R
import com.opensource.i2pradio.net.SettingsSource
import com.opensource.i2pradio.net.StreamHttpClient
import com.opensource.i2pradio.net.StreamRoute
import com.opensource.i2pradio.net.StreamRouteInputs
import com.opensource.i2pradio.tor.TorManager
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.state.AppRule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import java.io.IOException

/**
 * Loads station logos over the route that [ImageRouter][com.opensource.i2pradio.net.ImageRouter]
 * chooses for them.
 *
 * Local content (file://, content://) and drawables never touch the network. When a
 * route needs a proxy that is not there, the image is BLOCKED: it is never fetched
 * directly instead.
 */
object SecureImageLoader {

    private const val TAG = "SecureImageLoader"

    // One loader per rule and route: usually one, two when Tor or I2P stations are shown.
    private val loaders = mutableMapOf<Pair<AppRule, StreamRoute>, ImageLoader>()

    // Of all loaders, so that one call reaches everything that is on its way.
    private val requests = Dispatcher()
    private val connections = ConnectionPool()

    /**
     * The loader for one image.
     *
     * @param isHiddenStation Whether the image belongs to a Tor or I2P station.
     */
    @Synchronized
    fun getImageLoader(context: Context, uri: String?, isHiddenStation: Boolean): ImageLoader {
        // Read before the route: if the rule changes in between, the loader refuses.
        val rule = AppRule.of(StreamRouteInputs.forceFlags(context))
        val route = StreamRouteInputs.decideImage(context, uri.orEmpty(), isHiddenStation)
        return loaders.getOrPut(rule to route) { buildImageLoader(context.applicationContext, rule, route) }
    }

    suspend fun execute(context: Context, request: ImageRequest, isHiddenStation: Boolean): ImageResult {
        val uri = request.data.toString()
        if (isCoverArtDisabled(context) && isRemoteUrl(uri)) {
            return coil.request.ErrorResult(null, request, Throwable("Cover art disabled"))
        }
        return getImageLoader(context, uri, isHiddenStation).execute(request)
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

    /**
     * The rule of the app or its proxy was changed. A picture that still loads the old way ends,
     * and connections that were kept for the next one are closed. One that has not asked for its
     * connection yet is refused by [isStillAllowed].
     */
    fun rulesChanged() {
        requests.cancelAll()
        // Closing an encrypted connection says goodbye to the server, which Android forbids on the main thread.
        appScope.launch(Dispatchers.IO) { connections.evictAll() }
    }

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
        android.util.Log.d(TAG, "Clearing remote image cache")

        loaders.values.forEach {
            it.memoryCache?.clear()
            it.diskCache?.clear()
        }
        loaders.clear()

        // Also clear the default Coil image loader cache
        coil.Coil.imageLoader(context).memoryCache?.clear()
        coil.Coil.imageLoader(context).diskCache?.clear()

        android.util.Log.d(TAG, "Image cache cleared")
    }

    private fun buildImageLoader(context: Context, rule: AppRule, route: StreamRoute): ImageLoader {
        android.util.Log.d(TAG, "Image route: $route")
        val client = if (route is StreamRoute.Blocked) {
            StreamHttpClient.blocked()
        } else {
            StreamHttpClient.apply(OkHttpClient.Builder().dispatcher(requests).connectionPool(connections), route)
                // Images queue up. Do not send one that waited while the route went away.
                .addInterceptor { chain ->
                    if (!isStillAllowed(context, rule, route)) throw IOException("Image blocked: the route changed")
                    chain.proceed(chain.request())
                }
                .build()
        }
        return ImageLoader.Builder(context).okHttpClient(client).build()
    }

    /** The route was chosen under [rule]. Another rule may send the same image another way. */
    private fun isStillAllowed(context: Context, rule: AppRule, route: StreamRoute): Boolean = when {
        AppRule.of(StreamRouteInputs.forceFlags(context)) != rule -> false
        route !is StreamRoute.Proxied -> true
        route.source == SettingsSource.TOR_MANAGER -> TorManager.isConnected()
        route.source == SettingsSource.GLOBAL ->
            PreferencesHelper.getCustomProxy(context).let { it.copy(host = it.host.trim()) } == route.proxy
        else -> true
    }
}

/**
 * Loads an image over the route chosen for it, see [SecureImageLoader].
 *
 * Cover art behavior when disabled:
 * - Remote URLs (http/https): BLOCKED - shows placeholder
 * - Local URIs (file://, content://): ALLOWED - still loads
 *
 * @param data The image source (URL string, Uri, DrawableRes, etc.)
 * @param isHiddenStation Whether the image belongs to a Tor or I2P station. There is no
 *        default: forgetting it would fetch such a station's logo directly.
 * @param builder Optional builder to customize the image request
 * @return Disposable to cancel the request if needed
 */
fun ImageView.loadSecure(
    data: Any?,
    isHiddenStation: Boolean,
    builder: ImageRequest.Builder.() -> Unit = {}
): Disposable {
    val uri = data?.toString()
    // Local files (file://, content://) are ALWAYS allowed even when cover art is disabled
    if (SecureImageLoader.isCoverArtDisabled(context) && SecureImageLoader.isRemoteUrl(uri)) {
        // Show the default radio icon instead of leaving the image view empty
        this.scaleType = ImageView.ScaleType.FIT_CENTER
        return this.load(R.drawable.ic_radio) {
            crossfade(true)
            memoryCachePolicy(coil.request.CachePolicy.DISABLED)
            diskCachePolicy(coil.request.CachePolicy.DISABLED)
        }
    }

    return this.load(data, SecureImageLoader.getImageLoader(context, uri, isHiddenStation), builder)
}
