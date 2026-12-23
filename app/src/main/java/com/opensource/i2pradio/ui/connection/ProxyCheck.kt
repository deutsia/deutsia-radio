package com.opensource.i2pradio.ui.connection

import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.net.ProxySettings
import com.opensource.i2pradio.net.SettingsSource
import com.opensource.i2pradio.net.StreamHttpClient
import com.opensource.i2pradio.net.StreamRoute
import com.opensource.i2pradio.net.read
import com.opensource.i2pradio.ui.state.Say
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** The answer to a test. It is for [proxy] and no other, and is forgotten with the app. */
data class ProxyCheck(val proxy: ProxySettings, val works: Boolean, val says: Say, val at: Long) {
    companion object {
        const val HOST = "example.com"

        /** Asks for a small page with the same proxy, name and login code as the streams. */
        suspend fun run(proxy: ProxySettings): ProxyCheck = withContext(Dispatchers.IO) {
            val route = StreamRoute.Proxied(ProxyType.CUSTOM, proxy, SettingsSource.GLOBAL)
            val client = StreamHttpClient.apply(OkHttpClient.Builder(), route).callTimeout(20, TimeUnit.SECONDS).build()
            val says = try {
                val code = client.newCall(Request.Builder().url("http://$HOST/").build()).read { it.code }
                when (code) {
                    in 200..299 -> Say(R.string.conn_test_works)
                    407 -> Say(R.string.conn_test_login)
                    else -> Say(R.string.conn_test_refused, "HTTP $code")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Also a login that a SOCKS proxy refuses, and a proxy of another kind.
                Say(R.string.conn_test_silent)
            } finally {
                client.connectionPool.evictAll()
            }
            ProxyCheck(proxy, says.id == R.string.conn_test_works, says, System.currentTimeMillis())
        }
    }
}
