package com.opensource.i2pradio.recording

import com.opensource.i2pradio.net.StreamHttpClient
import com.opensource.i2pradio.net.StreamRoute
import com.opensource.i2pradio.util.StreamUserAgent
import okhttp3.ConnectionPool
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import java.io.EOFException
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
            throw RouteBlockedException(decided.reason)
        }
        return decided
    }

    /**
     * Ask for [url], which belongs to [source]. The caller closes the response.
     * @throws HttpStatusException if the server refuses
     */
    @Throws(IOException::class)
    fun open(source: RecordingSource, url: String, headers: Map<String, String> = emptyMap()): Response {
        val route = requireRoute(source)
        val client = clientFor(route)
        session.connects(route)
        val request = try {
            Request.Builder().url(url)
        } catch (e: IllegalArgumentException) {
            throw NoStreamException("Not a valid address")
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

    /** @param url where it really came from, after any redirect. The names in it belong to that. */
    class Playlist(val url: String, val text: String)

    /** @param startsWith what every playlist of this kind begins with */
    @Throws(IOException::class)
    fun fetchPlaylist(source: RecordingSource, url: String, startsWith: String = ""): Playlist =
        open(source, url).use { response ->
            val body = response.body ?: throw EOFException()
            // Looked at first: an endless stream may take minutes to reach the limit.
            val input = body.source()
            input.request(PREFIX_BYTES)
            val start = input.buffer.snapshot(minOf(input.buffer.size, PREFIX_BYTES).toInt()).utf8()
            if (!start.trimStart('\uFEFF', ' ', '\r', '\n').startsWith(startsWith)) {
                throw PlaylistException("Not a playlist")
            }
            requireSize(body, MAX_PLAYLIST_BYTES)
            Playlist(response.request.url.toString(), body.string())
        }

    /** @param range the bytes of [url] that are the segment, null for all */
    @Throws(IOException::class)
    fun fetchSegment(source: RecordingSource, url: String, range: LongRange? = null): ByteArray =
        open(source, url, if (range == null) emptyMap() else mapOf("Range" to "bytes=${range.first}-${range.last}")).use { response ->
            val body = response.body ?: throw EOFException()
            if (range == null) {
                requireSize(body, MAX_SEGMENT_BYTES)
                body.bytes()
            } else {
                val length = range.last - range.first + 1
                if (length > MAX_SEGMENT_BYTES) throw PlaylistException("More than $MAX_SEGMENT_BYTES bytes")
                // A server that knows no ranges sends everything
                if (response.code != PARTIAL_CONTENT) body.source().skip(range.first)
                body.source().readByteArray(length)
            }
        }

    /** Whatever is held in memory must end, also if the server never does. */
    private fun requireSize(body: ResponseBody, limit: Long) {
        if (body.contentLength() > limit || body.source().request(limit + 1)) {
            throw PlaylistException("More than $limit bytes")
        }
    }

    private fun clientFor(route: StreamRoute): OkHttpClient {
        client?.let { if (route == this.route) return it }
        close()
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
        session.connects(null)
    }

    companion object {
        private const val PREFIX_BYTES = 64L
        internal const val PARTIAL_CONTENT = 206
        internal const val MAX_PLAYLIST_BYTES = 1024L * 1024
        private const val MAX_SEGMENT_BYTES = 32L * 1024 * 1024

        /** How long a stream may be silent before it counts as lost. */
        fun readTimeoutSeconds(route: StreamRoute): Long = if (route is StreamRoute.Proxied) 90 else 30
    }
}
