package com.opensource.i2pradio.data.radioregistry

import android.content.Context
import android.net.ConnectivityManager
import android.util.Log
import androidx.annotation.VisibleForTesting
import com.opensource.i2pradio.net.ApiHttpClient
import com.opensource.i2pradio.net.read
import com.opensource.i2pradio.net.readable
import com.opensource.i2pradio.net.text
import com.opensource.i2pradio.tor.TorManager
import com.opensource.i2pradio.ui.PreferencesHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Client for the Radio Registry API (api.deutsia.com)
 *
 * Provides access to privacy-focused Tor and I2P radio stations.
 * Supports clearnet access, with optional Tor/custom proxy routing.
 */
class RadioRegistryClient(private val context: Context) {

    companion object {
        private const val TAG = "RadioRegistryClient"

        // API Base URLs
        @VisibleForTesting
        internal const val CLEARNET_BASE_URL = "https://api.deutsia.com"
        @VisibleForTesting
        internal const val TOR_BASE_URL = "http://ccq2dfnskeccxmojoo2kwk23oyynf2fvczdfcpapdmek36waqnjhpvid.onion"

        // Timeouts
        private const val TIMEOUT_SECONDS = 15L
        private const val TIMEOUT_PROXY_SECONDS = 30L
        /** For all of the second try, after the wait for the first. */
        private const val TIMEOUT_ONION_SECONDS = 45L

        // User agent
        private const val USER_AGENT = "DeutsiaRadio/1.0 (Android; +https://github.com/deutsia/i2pradio)"

        // Default pagination
        private const val DEFAULT_LIMIT = 50
        private const val MAX_LIMIT = 200

        /**
         * Application interceptor for testing. When set, added to all OkHttpClients
         * built by this class. Allows tests to short-circuit network requests and
         * verify fallback behavior without a real SOCKS5 proxy or network.
         */
        @VisibleForTesting
        internal var testInterceptor: Interceptor? = null
    }

    /**
     * Build an OkHttpClient respecting Force Tor and Force Custom Proxy settings.
     *
     * @param useTorClearnetFallback If true, use the clearnet URL routed through Tor instead
     *        of the .onion URL. Used as a fallback when the .onion mirror is unavailable.
     * @return OkHttpClient configured with appropriate proxy, or null if Force Tor is enabled
     *         but Tor is not available (to prevent IP leaks)
     */
    private fun buildHttpClient(useTorClearnetFallback: Boolean = false): Pair<OkHttpClient?, String> {
        val baseUrl = if (PreferencesHelper.isForceTorActive(context) && !useTorClearnetFallback) {
            TOR_BASE_URL
        } else {
            CLEARNET_BASE_URL
        }
        val client = clientFor(baseUrl) ?: return Pair(null, CLEARNET_BASE_URL)
        return Pair(client, baseUrl)
    }

    /** Null if the route is blocked. */
    private fun clientFor(baseUrl: String): OkHttpClient? {
        val builder = ApiHttpClient.builder(context, baseUrl, TIMEOUT_SECONDS, TIMEOUT_PROXY_SECONDS) ?: return null
        testInterceptor?.let { builder.addInterceptor(it) }
        return builder.build()
    }

    /**
     * After the ordinary address has failed: Android 7.0 refuses its certificate, and some networks
     * block it. Like a Tor station it goes to Tor's port on this phone, also if the app does not know
     * of a Tor there. Without one that is refused at once. Not if a rule sends everything another way.
     */
    private suspend fun <T> askOnion(endpoint: String, parser: (String) -> T): RadioRegistryResult<T>? {
        if (PreferencesHelper.getForceFlags(context).any) return null
        if (context.getSystemService(ConnectivityManager::class.java)?.activeNetwork == null) return null
        return try {
            val client = clientFor(TOR_BASE_URL)?.newBuilder()?.callTimeout(TIMEOUT_ONION_SECONDS, TimeUnit.SECONDS)?.build()
            client?.let { executeSingleRequest(it, TOR_BASE_URL, endpoint, parser) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "The onion service failed too: ${e.javaClass.simpleName}")
            null
        }
    }

    /**
     * Check if the Radio Registry API is disabled by user preference.
     * When disabled, all API calls return empty/default results to enable offline mode.
     */
    private fun isApiDisabled(): Boolean {
        return PreferencesHelper.isRadioRegistryApiDisabled(context)
    }

    /**
     * Execute an API request with a single URL/client configuration.
     *
     * @return the result, or null if a fallback retry should be attempted
     */
    private suspend fun <T> executeSingleRequest(
        client: OkHttpClient,
        baseUrl: String,
        endpoint: String,
        parser: (String) -> T
    ): RadioRegistryResult<T>? {
        val url = "$baseUrl/api$endpoint"

        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .get()
            .build()

        val body = client.newCall(request).read { response ->
            if (!response.isSuccessful) Log.w(TAG, "API request failed with code: ${response.code}")
            if (response.isSuccessful) response.text() else null
        }
        if (body.isNullOrEmpty()) return null

        return RadioRegistryResult.Success(readable { parser(body) })
    }

    /**
     * Execute an API request.
     *
     * In Force Tor mode, if the .onion URL fails, automatically retries using
     * the clearnet URL routed through Tor. This provides resilience against
     * .onion mirror downtime while still keeping all traffic over Tor.
     */
    private suspend fun <T> executeRequest(
        endpoint: String,
        parser: (String) -> T
    ): RadioRegistryResult<T> {
        // Check if API is disabled by user preference
        if (isApiDisabled()) {
            Log.d(TAG, "Radio Registry API is disabled by user preference")
            // Return an error that indicates API is disabled - callers can handle this gracefully
            return RadioRegistryResult.Error("Radio Registry API is disabled", null)
        }

        return withContext(Dispatchers.IO) {
            try {
                val (client, baseUrl) = buildHttpClient()

                if (client == null) {
                    Log.e(TAG, "API request blocked: proxy required but not available")
                    return@withContext RadioRegistryResult.Error(
                        "Request blocked: Tor/proxy not connected. Enable Tor or disable Force Tor mode.",
                        RequestBlockedException()
                    )
                }

                val result = executeSingleRequest(client, baseUrl, endpoint, parser)
                if (result != null) {
                    return@withContext result
                }

                // If we were using the .onion URL and it failed, fall back to clearnet over Tor
                if (baseUrl == TOR_BASE_URL && PreferencesHelper.isForceTorActive(context)) {
                    Log.w(TAG, "Onion service request failed, falling back to clearnet URL over Tor")
                    val (fallbackClient, fallbackUrl) = buildHttpClient(useTorClearnetFallback = true)
                    if (fallbackClient != null) {
                        val fallbackResult = executeSingleRequest(fallbackClient, fallbackUrl, endpoint, parser)
                        if (fallbackResult != null) {
                            return@withContext fallbackResult
                        }
                    }
                    return@withContext RadioRegistryResult.Error(
                        "Both onion service and clearnet-over-Tor failed for Radio Registry API"
                    )
                }

                askOnion(endpoint, parser) ?: RadioRegistryResult.Error("API request failed")

            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // If the .onion request threw an exception, try clearnet fallback over Tor
                if (PreferencesHelper.isForceTorActive(context)) {
                    Log.w(TAG, "Onion service request failed (${e.javaClass.simpleName}), " +
                            "falling back to clearnet URL over Tor")
                    try {
                        val (fallbackClient, fallbackUrl) = buildHttpClient(useTorClearnetFallback = true)
                        if (fallbackClient != null) {
                            val fallbackResult = executeSingleRequest(fallbackClient, fallbackUrl, endpoint, parser)
                            if (fallbackResult != null) {
                                return@withContext fallbackResult
                            }
                        }
                    } catch (fallbackEx: CancellationException) {
                        throw fallbackEx
                    } catch (fallbackEx: Exception) {
                        Log.e(TAG, "Clearnet-over-Tor fallback also failed: ${fallbackEx.javaClass.simpleName}")
                    }
                    return@withContext RadioRegistryResult.Error(
                        "Both onion service and clearnet-over-Tor failed: ${e.javaClass.simpleName}", e
                    )
                }
                Log.e(TAG, "API request failed: ${e.javaClass.simpleName}")
                askOnion(endpoint, parser) ?: RadioRegistryResult.Error(e.javaClass.simpleName, e)
            }
        }
    }

    /**
     * Get list of stations with optional filtering
     *
     * @param network Filter by network: "tor" or "i2p" (null for all)
     * @param genre Filter by genre
     * @param onlineOnly If true, only return online stations (default: true)
     * @param limit Maximum number of stations (max 200)
     * @param offset Pagination offset
     */
    suspend fun getStations(
        network: String? = null,
        genre: String? = null,
        onlineOnly: Boolean = true,
        limit: Int = DEFAULT_LIMIT,
        offset: Int = 0
    ): RadioRegistryResult<StationListResponse> {
        val params = buildString {
            append("/stations?limit=${limit.coerceAtMost(MAX_LIMIT)}")
            append("&offset=$offset")
            if (onlineOnly) append("&online_only=true")
            network?.let { append("&network=${java.net.URLEncoder.encode(it, "UTF-8")}") }
            genre?.let { append("&genre=${java.net.URLEncoder.encode(it, "UTF-8")}") }
        }

        return executeRequest(params) { body ->
            StationListResponse.fromJson(JSONObject(body))
        }
    }

    /**
     * Get all Tor stations
     */
    suspend fun getTorStations(
        onlineOnly: Boolean = true,
        limit: Int = DEFAULT_LIMIT,
        offset: Int = 0
    ): RadioRegistryResult<StationListResponse> {
        val params = "/stations?network=tor" + if (onlineOnly) "&online_only=true" else ""
        return executeRequest(params) { body ->
            StationListResponse.fromJson(JSONObject(body))
        }
    }

    /**
     * Get all I2P stations
     */
    suspend fun getI2pStations(
        onlineOnly: Boolean = true,
        limit: Int = DEFAULT_LIMIT,
        offset: Int = 0
    ): RadioRegistryResult<StationListResponse> {
        val params = "/stations?network=i2p" + if (onlineOnly) "&online_only=true" else ""
        return executeRequest(params) { body ->
            StationListResponse.fromJson(JSONObject(body))
        }
    }

    /**
     * Get a single station by ID
     */
    suspend fun getStation(stationId: String): RadioRegistryResult<RadioRegistryStation> {
        return executeRequest("/stations/$stationId") { body ->
            RadioRegistryStation.fromJson(JSONObject(body))
        }
    }

    /**
     * Get API statistics
     */
    suspend fun getStats(): RadioRegistryResult<StatsResponse> {
        return executeRequest("/stats") { body ->
            StatsResponse.fromJson(JSONObject(body))
        }
    }

    /**
     * Get list of all genres
     */
    suspend fun getGenres(): RadioRegistryResult<List<String>> {
        return executeRequest("/genres") { body ->
            val genres = mutableListOf<String>()

            // Try parsing as JSON object first (wrapped response like {"genres": [...]})
            try {
                val json = JSONObject(body)
                val jsonArray = json.optJSONArray("genres")
                if (jsonArray != null) {
                    for (i in 0 until jsonArray.length()) {
                        val genre = jsonArray.optString(i, "")
                        if (genre.isNotEmpty()) {
                            genres.add(genre)
                        }
                    }
                    return@executeRequest genres
                }
            } catch (e: Exception) {
                // Not a JSON object, try as plain array
            }

            // Fall back to plain JSON array
            try {
                val jsonArray = JSONArray(body)
                for (i in 0 until jsonArray.length()) {
                    val genre = jsonArray.optString(i, "")
                    if (genre.isNotEmpty()) {
                        genres.add(genre)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to parse genres response: ${e.javaClass.simpleName}")
            }

            genres
        }
    }

    /**
     * Search stations by name with optional network and genre filters.
     * Uses client-side filtering on the name field since the API doesn't support name search.
     *
     * @param query Search query to match against station names
     * @param network Filter by network: "tor" or "i2p" (null for all)
     * @param genre Filter by genre
     * @param limit Maximum number of results to return
     */
    suspend fun searchStations(
        query: String,
        network: String? = null,
        genre: String? = null,
        limit: Int = DEFAULT_LIMIT
    ): RadioRegistryResult<List<RadioRegistryStation>> {
        // Fetch all stations matching network and genre filters
        val result = getStations(
            network = network,
            genre = genre,
            onlineOnly = true,
            limit = MAX_LIMIT  // Get more to filter client-side
        )

        return when (result) {
            is RadioRegistryResult.Success -> {
                val queryLower = query.lowercase().trim()
                val filtered = result.data.stations.filter { station ->
                    // Match against name and genre
                    station.name.lowercase().contains(queryLower) ||
                    station.genre?.lowercase()?.contains(queryLower) == true
                }.take(limit)
                RadioRegistryResult.Success(filtered)
            }
            is RadioRegistryResult.Error -> result
            is RadioRegistryResult.Loading -> RadioRegistryResult.Loading
        }
    }

    /**
     * Check API health
     */
    suspend fun checkHealth(): RadioRegistryResult<Boolean> {
        return executeRequest("/health") { body ->
            val json = JSONObject(body)
            json.optString("status", "") == "ok" && json.optBoolean("database", false)
        }
    }

    /**
     * Download all stations (including dead stations).
     * Uses the bulk download endpoint for complete station list.
     *
     * @param network Optional network filter: "tor" or "i2p" (applied client-side after download)
     * @return List of all RadioRegistryStations
     */
    suspend fun downloadAllStations(
        network: String? = null
    ): RadioRegistryResult<List<RadioRegistryStation>> {
        Log.d(TAG, "Downloading all stations from bulk endpoint (network filter: $network)")

        return executeRequest("/download/all") { body ->
            val stations = mutableListOf<RadioRegistryStation>()

            // The bulk download endpoint returns {"stations": [...]}
            val json = JSONObject(body)
            val jsonArray = json.optJSONArray("stations") ?: JSONArray()
            for (i in 0 until jsonArray.length()) {
                try {
                    val station = RadioRegistryStation.fromJson(jsonArray.getJSONObject(i))
                    if (station.name.isNotEmpty() && station.streamUrl.isNotEmpty()) {
                        // Apply network filter if specified
                        val matchesNetwork = when (network?.lowercase()) {
                            "tor" -> station.isTorStation
                            "i2p" -> station.isI2pStation
                            else -> true
                        }
                        if (matchesNetwork) {
                            stations.add(station)
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Skipping malformed station entry at index $i: ${e.javaClass.simpleName}")
                }
            }

            Log.d(TAG, "Downloaded ${stations.size} stations" +
                    (network?.let { " (filtered to $it)" } ?: ""))
            stations
        }
    }

    /**
     * Check if Force Tor is enabled but Tor is not connected, whether or not the
     * Tor integration is on.
     */
    fun isTorRequiredButNotConnected(): Boolean {
        return PreferencesHelper.isForceTorActive(context) && !TorManager.isConnected()
    }
}

/** Nothing was sent, because the forced proxy is not available. */
class RequestBlockedException : IOException("Request blocked")
