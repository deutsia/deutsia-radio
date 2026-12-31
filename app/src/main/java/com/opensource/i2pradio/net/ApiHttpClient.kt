package com.opensource.i2pradio.net

import android.content.Context
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Clients for the station directories. Same routes, DNS rules and proxy logins as streams. Each is
 * good for the rule it was made under, see [RuleGuard].
 */
object ApiHttpClient {

    /**
     * @param url Any URL of the API, to choose the route by.
     * @return null when the route is blocked: then nothing may be sent at all.
     */
    fun builder(
        context: Context,
        url: String,
        directTimeoutSeconds: Long,
        proxiedTimeoutSeconds: Long
    ): OkHttpClient.Builder? {
        val rule = RuleGuard.ruleNow(context)
        val route = StreamRouteInputs.decideApi(context, url)
        if (route is StreamRoute.Blocked) return null
        val timeout = if (route is StreamRoute.Proxied) proxiedTimeoutSeconds else directTimeoutSeconds
        return RuleGuard.builder(context, rule, route)
            .connectTimeout(timeout, TimeUnit.SECONDS)
            .readTimeout(timeout, TimeUnit.SECONDS)
    }
}

/** Unpacked. A page of stations is far shorter. */
private const val MAX_TEXT_BYTES = 16L * 1024 * 1024

/** @throws IOException also if there is too much of it */
fun Response.text(): String {
    val body = body ?: return ""
    if (body.source().request(MAX_TEXT_BYTES + 1)) throw IOException("The answer is too long")
    return body.string()
}

/** An answer that is too much for the app, or has too many brackets in each other, is a bad answer and must not end the app. */
inline fun <T> readable(read: () -> T): T = try {
    read()
} catch (e: OutOfMemoryError) {
    throw IOException("The answer can't be read")
} catch (e: StackOverflowError) {
    throw IOException("The answer can't be read")
}

/** Sends it and reads the answer on this thread. If the coroutine is cancelled, the connection ends too. */
suspend fun <T> Call.read(answer: (Response) -> T): T = suspendCancellableCoroutine { waiting ->
    waiting.invokeOnCancellation { cancel() }
    try {
        waiting.resume(readable { execute().use(answer) })
    } catch (e: Exception) {
        waiting.resumeWithException(e)
    }
}
