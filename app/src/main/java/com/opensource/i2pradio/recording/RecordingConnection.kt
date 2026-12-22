package com.opensource.i2pradio.recording

import com.opensource.i2pradio.net.StreamHttpClient
import com.opensource.i2pradio.net.StreamRoute
import com.opensource.i2pradio.util.StreamUserAgent
import okhttp3.ConnectionPool
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * All requests of one recording. The route is decided again for each of them,
 * from the recorded station's own settings and never from what is playing.
 */
class RecordingConnection(
    private val session: RecordingSession,
    private val decide: (RecordingSource) -> StreamRoute,
    private val interceptor: Interceptor? = null
) {
    private var route: StreamRoute? = null
    private var client: OkHttpClient? = null

    /** @throws RouteBlockedException if [source] may not be contacted now */
    fun requireRoute(source: RecordingSource): StreamRoute {
        val decided = decide(source)
        if (decided is StreamRoute.Blocked) {
            close()
            throw RouteBlockedException()
        }
        return decided
    }

    /**
     * Ask for [url], which belongs to [source]. The caller closes the response.
     * @throws HttpStatusException if the server refuses
     */
    @Throws(IOException::class)
    fun open(source: RecordingSource, url: String, headers: Map<String, String> = emptyMap()): Response {
        val client = clientFor(requireRoute(source))
        val request = try {
            Request.Builder().url(url)
        } catch (e: IllegalArgumentException) {
            throw IOException("Not a valid address")
        }
        request.header("User-Agent", StreamUserAgent.VALUE)
            .header("Accept", "*/*")
            // Otherwise a compressed file would have no known length.
            .header("Accept-Encoding", "identity")
        headers.forEach { (name, value) -> request.header(name, value) }
        val response = session.track(client.newCall(request.build())).execute()
        if (!response.isSuccessful) {
            response.close()
            throw HttpStatusException(response.code)
        }
        return response
    }

    private fun clientFor(route: StreamRoute): OkHttpClient {
        client?.let { if (route == this.route) return it }
        close()
        android.util.Log.d("RecordingConnection", "Recording route: $route")
        val builder = OkHttpClient.Builder()
            .connectionPool(ConnectionPool(1, 30, TimeUnit.SECONDS))
            .connectTimeout(60, TimeUnit.SECONDS)
            .readTimeout(readTimeoutSeconds(route), TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
        interceptor?.let { builder.addInterceptor(it) }
        return StreamHttpClient.apply(builder, route).build().also {
            client = it
            this.route = route
        }
    }

    /** Close connections that are kept for the next request. */
    fun close() {
        client?.connectionPool?.evictAll()
        client = null
        route = null
    }

    companion object {
        /** How long a stream may be silent before it counts as lost. */
        fun readTimeoutSeconds(route: StreamRoute): Long = if (route is StreamRoute.Proxied) 90 else 30
    }
}
