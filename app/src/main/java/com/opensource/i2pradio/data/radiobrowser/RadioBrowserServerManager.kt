package com.opensource.i2pradio.data.radiobrowser

import android.content.Context
import android.util.Log
import androidx.annotation.VisibleForTesting
import com.opensource.i2pradio.net.ApiHttpClient
import com.opensource.i2pradio.net.readable
import com.opensource.i2pradio.net.text
import com.opensource.i2pradio.ui.PreferencesHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import java.net.InetAddress
import kotlin.random.Random

/**
 * Manages RadioBrowser API server discovery and selection.
 *
 * Implements dynamic server discovery similar to RadioDroid:
 * 1. DNS lookup of all.api.radio-browser.info to get available server IPs
 * 2. Reverse DNS lookup to get server hostnames
 * 3. Fallback to API endpoint if DNS fails
 * 4. Caching with periodic refresh
 *
 * This approach ensures the app always uses up-to-date servers rather than
 * relying on a hardcoded list that may become stale.
 */
object RadioBrowserServerManager {
    private const val TAG = "RadioBrowserServerMgr"

    // DNS discovery domain
    private const val DNS_LOOKUP_HOST = "all.api.radio-browser.info"

    // Whoever answers the DNS questions chooses the names too. Only below this one the certificate proves something.
    private val SERVER_NAME = Regex("""([a-z0-9-]+\.)+api\.radio-browser\.info\.?""", RegexOption.IGNORE_CASE)

    // Fallback API endpoint to fetch server list (if DNS fails)
    internal const val DISCOVERY_URL = "https://all.api.radio-browser.info/json/servers"

    // Hardcoded fallback servers (last resort)
    private val FALLBACK_SERVERS = listOf(
        "de1.api.radio-browser.info",
        "de2.api.radio-browser.info",
        "fi1.api.radio-browser.info"
    )

    // Cache settings
    private const val CACHE_DURATION_MS = 30 * 60 * 1000L // 30 minutes
    private const val DNS_TIMEOUT_MS = 5000L

    // Longer through a proxy, to account for Tor latency
    private const val DIRECT_TIMEOUT_SECONDS = 10L
    private const val PROXY_TIMEOUT_SECONDS = 60L

    // Cached server list
    private var cachedServers: List<String> = emptyList()
    private var cacheTimestamp: Long = 0
    private var currentServerIndex = 0
    private val mutex = Mutex()

    /**
     * Get the current API server to use.
     * If no servers are cached, discovers them first.
     *
     * @param context For proxy-aware server discovery. Without it no discovery is done.
     */
    suspend fun getCurrentServer(context: Context? = null): String = mutex.withLock {
        if (cachedServers.isEmpty() || isCacheExpired()) {
            refreshServerList(context)
        }

        if (cachedServers.isEmpty()) {
            Log.w(TAG, "No servers available, using fallback")
            return@withLock FALLBACK_SERVERS.first()
        }

        return@withLock cachedServers[currentServerIndex % cachedServers.size]
    }

    /**
     * Cycle to the next available server.
     * Call this when the current server fails.
     */
    suspend fun cycleToNextServer(): String = mutex.withLock {
        if (cachedServers.isEmpty()) {
            Log.w(TAG, "No servers to cycle, using fallback")
            return@withLock FALLBACK_SERVERS.first()
        }

        currentServerIndex = (currentServerIndex + 1) % cachedServers.size
        val server = cachedServers[currentServerIndex]
        Log.d(TAG, "Cycled to server: $server (index $currentServerIndex of ${cachedServers.size})")
        return@withLock server
    }

    /**
     * Get the full API base URL for the current server.
     *
     * @param context For proxy-aware server discovery.
     */
    suspend fun getApiBaseUrl(context: Context? = null): String {
        return "https://${getCurrentServer(context)}/json"
    }

    /**
     * Force refresh the server list.
     *
     * @param context For proxy-aware server discovery.
     */
    suspend fun forceRefresh(context: Context? = null) = mutex.withLock {
        refreshServerList(context)
    }

    /**
     * Get all available servers (for debugging/display).
     *
     * @param context For proxy-aware server discovery.
     */
    suspend fun getAllServers(context: Context? = null): List<String> = mutex.withLock {
        if (cachedServers.isEmpty() || isCacheExpired()) {
            refreshServerList(context)
        }
        return@withLock cachedServers.ifEmpty { FALLBACK_SERVERS }
    }

    private fun isCacheExpired(): Boolean {
        return System.currentTimeMillis() - cacheTimestamp > CACHE_DURATION_MS
    }

    /**
     * Refresh the server list using DNS discovery with API fallback.
     *
     * SECURITY: When force proxy mode is enabled, this method ensures NO clearnet
     * DNS or HTTP requests are made. Discovery either uses the configured proxy
     * or falls back to hardcoded servers (no network request).
     *
     * @param context For checking proxy settings.
     */
    private suspend fun refreshServerList(context: Context?) {
        Log.d(TAG, "Refreshing server list...")

        if (context == null) {
            // The proxy settings are unknown, so nothing may be sent
            cachedServers = FALLBACK_SERVERS.shuffled(Random)
            currentServerIndex = 0
            return
        }

        // Check if force proxy mode is enabled
        val forceTorEnabled = PreferencesHelper.isForceTorActive(context)
        val forceCustomProxyEnabled = PreferencesHelper.isForceCustomProxy(context) ||
            PreferencesHelper.isForceCustomProxyExceptTorI2P(context)
        val forceProxyEnabled = forceTorEnabled || forceCustomProxyEnabled

        Log.d(TAG, "Force proxy mode: $forceProxyEnabled (ForceTor: $forceTorEnabled, ForceCustomProxy: $forceCustomProxyEnabled)")

        var servers: List<String> = emptyList()

        if (forceProxyEnabled) {
            // SECURITY: Skip DNS discovery entirely in force proxy mode
            // Java's InetAddress.getAllByName() bypasses proxies and would leak DNS queries
            Log.d(TAG, "Force proxy mode enabled - skipping DNS discovery to prevent leaks")

            // Try API discovery with proper proxy routing
            servers = discoverServersViaApi(context)

            if (servers.isEmpty()) {
                // Proxy unavailable or API failed - use hardcoded fallbacks
                // This is safe because no network request is made
                Log.w(TAG, "Proxied API discovery failed - using hardcoded fallbacks (no network request)")
                servers = FALLBACK_SERVERS
            }
        } else {
            // Normal flow - no force proxy mode
            // Try DNS lookup first
            servers = discoverServersViaDns(context)

            // If DNS fails, try the API endpoint
            if (servers.isEmpty()) {
                Log.d(TAG, "DNS discovery failed, trying API endpoint")
                servers = discoverServersViaApi(context)
            }

            // If both fail, use hardcoded fallbacks
            if (servers.isEmpty()) {
                Log.w(TAG, "All discovery methods failed, using hardcoded fallbacks")
                servers = FALLBACK_SERVERS
            }
        }

        // Shuffle servers to distribute load
        cachedServers = servers.shuffled(Random)
        currentServerIndex = 0
        cacheTimestamp = System.currentTimeMillis()

        Log.d(TAG, "Server list refreshed: ${cachedServers.size} servers available")
        cachedServers.forEachIndexed { index, server ->
            Log.d(TAG, "  [$index] $server")
        }
    }

    /**
     * Discover servers via DNS lookup of all.api.radio-browser.info.
     * This is the recommended approach from radio-browser.info.
     */
    private suspend fun discoverServersViaDns(context: Context): List<String> = withContext(Dispatchers.IO) {
        val servers = mutableListOf<String>()
        // Asked before each name: these can take long, and a rule can come into force meanwhile.
        fun isRefused() = PreferencesHelper.getForceFlags(context).any

        try {
            Log.d(TAG, "Performing DNS lookup for $DNS_LOOKUP_HOST")

            if (isRefused()) return@withContext emptyList()
            // Get all IP addresses for the DNS lookup host
            val addresses = InetAddress.getAllByName(DNS_LOOKUP_HOST)
            Log.d(TAG, "DNS lookup returned ${addresses.size} addresses")

            for (address in addresses) {
                if (isRefused()) return@withContext emptyList()
                try {
                    val ip = address.hostAddress ?: continue

                    // Reverse DNS lookup to get the server hostname
                    val reverseLookup = InetAddress.getByName(ip)
                    val hostname = reverseLookup.canonicalHostName

                    // Filter out entries that are just IPs or the lookup host itself
                    if (hostname != DNS_LOOKUP_HOST &&
                        hostname != ip &&
                        SERVER_NAME.matches(hostname)) {
                        servers.add(hostname.removeSuffix("."))
                        Log.d(TAG, "Discovered server: $hostname (from IP: $ip)")
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Reverse DNS lookup failed: ${e.javaClass.simpleName}")
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "DNS discovery failed: ${e.javaClass.simpleName}")
        }

        // Remove duplicates and return
        return@withContext servers.distinct()
    }

    /**
     * Discover servers via the API endpoint, over the route the Force settings ask for.
     *
     * @return The server hostnames, or empty if the request failed or was not allowed
     */
    private suspend fun discoverServersViaApi(context: Context): List<String> = withContext(Dispatchers.IO) {
        val servers = mutableListOf<String>()

        try {
            val client = ApiHttpClient.builder(
                context, DISCOVERY_URL, DIRECT_TIMEOUT_SECONDS, PROXY_TIMEOUT_SECONDS
            )?.build()
            if (client == null) {
                Log.e(TAG, "BLOCKING server discovery: proxy required but not available")
                return@withContext emptyList()
            }

            Log.d(TAG, "Fetching server list from API: $DISCOVERY_URL")

            val request = Request.Builder()
                .url(DISCOVERY_URL)
                .header("User-Agent", "DeutsiaRadio/1.0")
                .get()
                .build()

            val response = client.newCall(request).execute()

            if (response.isSuccessful) {
                val body = response.use { it.text() }

                if (body.isNotEmpty()) {
                    val jsonArray = readable { JSONArray(body) }
                    for (i in 0 until jsonArray.length()) {
                        val obj = jsonArray.getJSONObject(i)
                        val name = obj.optString("name", "")
                        if (SERVER_NAME.matches(name)) {
                            servers.add(name)
                            Log.d(TAG, "API discovered server: $name")
                        }
                    }
                }
            } else {
                response.close()
                Log.w(TAG, "API server list request failed: ${response.code}")
            }
        } catch (e: Exception) {
            Log.e(TAG, "API discovery failed: ${e.javaClass.simpleName}")
        }

        return@withContext servers
    }

    /** These, so that nobody is asked for servers. */
    @VisibleForTesting
    internal suspend fun use(servers: List<String>) = mutex.withLock {
        cachedServers = servers
        cacheTimestamp = System.currentTimeMillis()
        currentServerIndex = 0
    }

    /**
     * Reset the server manager (for testing or when network changes).
     */
    suspend fun reset() = mutex.withLock {
        cachedServers = emptyList()
        cacheTimestamp = 0
        currentServerIndex = 0
        Log.d(TAG, "Server manager reset")
    }
}
