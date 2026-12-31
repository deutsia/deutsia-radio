package com.opensource.i2pradio.net

import android.content.Context
import com.opensource.i2pradio.tor.TorManager
import com.opensource.i2pradio.ui.PreferencesHelper
import com.opensource.i2pradio.ui.state.AppRule
import com.opensource.i2pradio.util.appScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Ends requests that were let out by a rule which does not count any more: those for logos, the
 * directories and playlists. Streams and recordings are ended by what runs them.
 */
object RuleGuard {

    private val requests = Dispatcher()
    // Of all these requests, so that one call reaches everything that is on its way.
    private val calls = OpenCalls()
    private val connections = ConnectionPool()

    /** To be read before the route is chosen: if the rule changes in between, the client refuses. */
    fun ruleNow(context: Context): AppRule = AppRule.of(StreamRouteInputs.forceFlags(context))

    /**
     * Client settings for [route], which was chosen under [rule].
     *
     * @throws IllegalStateException for a blocked route
     */
    fun builder(context: Context, rule: AppRule, route: StreamRoute): OkHttpClient.Builder {
        val app = context.applicationContext ?: context
        val builder = OkHttpClient.Builder().dispatcher(requests).connectionPool(connections).eventListener(calls)
            // Before everything else, because a request may have waited while its route went away.
            .addInterceptor { chain ->
                if (!isStillAllowed(app, rule, route)) throw IOException("Blocked: the route changed")
                chain.proceed(chain.request())
            }
        // OkHttp does not look at a SOCKS login when it uses a connection again. Two stations can have different ones.
        if (route is StreamRoute.Proxied && route.source == SettingsSource.STATION && route.proxy.hasLogin) {
            builder.connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
        }
        return StreamHttpClient.apply(builder, route)
    }

    /**
     * The rule of the app or its proxy was changed, and is stored. What is on its way the old way
     * ends, and connections that were kept for the next request are closed. A request that has not
     * asked for its connection yet is refused by its client.
     */
    fun rulesChanged() {
        calls.cancelAll()
        // Closing an encrypted connection says goodbye to the server, which Android forbids on the main thread.
        appScope.launch(Dispatchers.IO) { connections.evictAll() }
    }

    /** Another rule may send the same request another way. */
    private fun isStillAllowed(context: Context, rule: AppRule, route: StreamRoute): Boolean = when {
        ruleNow(context) != rule -> false
        route !is StreamRoute.Proxied -> true
        route.source == SettingsSource.TOR_MANAGER -> TorManager.isConnected()
        route.source == SettingsSource.GLOBAL ->
            PreferencesHelper.getCustomProxy(context).let { it.copy(host = it.host.trim()) } == route.proxy
        else -> true
    }
}
