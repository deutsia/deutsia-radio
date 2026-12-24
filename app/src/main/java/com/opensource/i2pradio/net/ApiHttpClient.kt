package com.opensource.i2pradio.net

import android.content.Context
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Response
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

/** Sends it and reads the answer on this thread. If the coroutine is cancelled, the connection ends too. */
suspend fun <T> Call.read(answer: (Response) -> T): T = suspendCancellableCoroutine { waiting ->
    waiting.invokeOnCancellation { cancel() }
    try {
        waiting.resume(execute().use(answer))
    } catch (e: Exception) {
        waiting.resumeWithException(e)
    }
}
