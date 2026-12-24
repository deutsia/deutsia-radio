package com.opensource.i2pradio.util

import com.opensource.i2pradio.net.PublicAddress
import com.opensource.i2pradio.net.StationRoute
import com.opensource.i2pradio.net.StreamHttpClient
import com.opensource.i2pradio.net.StreamRoute
import com.opensource.i2pradio.net.StreamRouter
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.Buffer
import java.io.IOException
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/**
 * Fetches the picture of a song from the address that the station names in its stream.
 *
 * The station chooses the address, for each listener if it likes. So it is only asked
 * when the user allowed it, and never trusted: only http(s) to the internet, only
 * images, a limited size and time. It takes the route of the station's stream, and
 * every redirect is checked and routed anew. Nothing is written to the disk.
 *
 * @param routeOf the route for a station and an address, decided at this moment
 */
class TrackArtworkLoader(
    private val routeOf: (StationRoute, String) -> StreamRoute,
    private val isPublic: (InetAddress) -> Boolean = PublicAddress::isPublic,
    private val directDns: Dns? = null,
    private val timeoutMillis: Long = 15_000,
    interceptor: Interceptor? = null
) {
    sealed class Result {
        class Image(val bytes: ByteArray) : Result()

        /** The address leads to something else, e.g. the station's website. No use to ask again. */
        object NotAnImage : Result()

        /** Not reachable now, or the route is blocked. */
        object Failed : Result()
    }

    // Redirects are followed by hand. No cookies and no cache: both are OkHttp's default.
    private val base = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .apply { interceptor?.let { addInterceptor(it) } }
        .build()

    /** Cancelling this also ends the request. */
    suspend fun load(station: StationRoute, address: String): Result {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
        var url = parse(address) ?: return Result.NotAnImage
        repeat(MAX_REQUESTS) {
            if (!isAcceptable(url, station)) return Result.NotAnImage
            val route = routeOf(station, url.toString())
            if (route is StreamRoute.Blocked) return Result.Failed
            val left = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
            if (left <= 0) return Result.Failed
            when (val answer = ask(client(route, left), url)) {
                is Answer.Redirect -> url = answer.target ?: return Result.NotAnImage
                is Answer.Final -> return answer.result
            }
        }
        return Result.Failed
    }

    private fun parse(address: String): HttpUrl? =
        address.trim().takeIf { it.length <= MAX_ADDRESS_LENGTH }?.toHttpUrlOrNull()

    private fun isAcceptable(url: HttpUrl, station: StationRoute): Boolean =
        if (StreamRouter.isHiddenServiceHost(url.host)) {
            // An ordinary station has no reason to send its listeners into Tor or I2P.
            StreamRouter.isHiddenServiceStation(station.type, station.url)
        } else {
            PublicAddress.mayBePublic(url, isPublic)
        }

    private fun client(route: StreamRoute, leftMillis: Long): OkHttpClient {
        val client = StreamHttpClient.apply(base.newBuilder(), route)
            .connectTimeout(leftMillis, TimeUnit.MILLISECONDS)
            .readTimeout(leftMillis, TimeUnit.MILLISECONDS)
            .callTimeout(leftMillis, TimeUnit.MILLISECONDS)
            .build()
        // Through a proxy the name is looked up there, and this DNS is only asked for the proxy.
        if (route !is StreamRoute.Direct) return client
        return client.newBuilder().dns(PublicOnlyDns(directDns ?: client.dns)).build()
    }

    /** OkHttp connects to exactly these addresses, so the name can't mean another one later. */
    private inner class PublicOnlyDns(private val dns: Dns) : Dns {
        override fun lookup(hostname: String): List<InetAddress> = dns.lookup(hostname).also { found ->
            if (!found.all(isPublic)) throw UnknownHostException("Not an address on the internet")
        }
    }

    private sealed class Answer {
        class Redirect(val target: HttpUrl?) : Answer()
        class Final(val result: Result) : Answer()
    }

    private suspend fun ask(client: OkHttpClient, url: HttpUrl): Answer = suspendCancellableCoroutine { waiting ->
        val request = Request.Builder().url(url)
            .header("User-Agent", StreamUserAgent.VALUE)
            .header("Accept", TYPES.joinToString())
            .build()
        val call = client.newCall(request)
        waiting.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = waiting.resume(Answer.Final(Result.Failed))

            override fun onResponse(call: Call, response: Response) {
                val answer = try {
                    response.use(::read)
                } catch (e: IOException) {
                    Answer.Final(Result.Failed)
                }
                waiting.resume(answer)
            }
        })
    }

    private fun read(response: Response): Answer {
        if (response.code in REDIRECTS) {
            return Answer.Redirect(response.header("Location")?.let { response.request.url.resolve(it) })
        }
        if (response.code != 200) return Answer.Final(Result.Failed)
        val body = response.body ?: return Answer.Final(Result.Failed)
        val type = body.contentType()?.let { "${it.type}/${it.subtype}".lowercase() }
        if (type !in TYPES || body.contentLength() > MAX_BYTES) return Answer.Final(Result.NotAnImage)
        val bytes = Buffer()
        // The length can be missing or wrong, so count what really comes.
        while (body.source().read(bytes, 8192) != -1L) {
            if (bytes.size > MAX_BYTES) return Answer.Final(Result.NotAnImage)
        }
        return Answer.Final(Result.Image(bytes.readByteArray()))
    }

    companion object {
        const val MAX_BYTES = 5L * 1024 * 1024
        private const val MAX_REQUESTS = 5
        private const val MAX_ADDRESS_LENGTH = 2048
        private val REDIRECTS = setOf(301, 302, 303, 307, 308)
        private val TYPES = listOf("image/jpeg", "image/jpg", "image/pjpeg", "image/png", "image/webp", "image/gif")
    }
}
