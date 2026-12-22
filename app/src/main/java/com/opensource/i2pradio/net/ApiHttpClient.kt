package com.opensource.i2pradio.net

import android.content.Context
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** Clients for the station directories. Same routes, DNS rules and proxy logins as streams. */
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
        val route = StreamRouteInputs.decideApi(context, url)
        if (route is StreamRoute.Blocked) return null
        val timeout = if (route is StreamRoute.Proxied) proxiedTimeoutSeconds else directTimeoutSeconds
        return StreamHttpClient.apply(OkHttpClient.Builder(), route)
            .connectTimeout(timeout, TimeUnit.SECONDS)
            .readTimeout(timeout, TimeUnit.SECONDS)
    }
}
