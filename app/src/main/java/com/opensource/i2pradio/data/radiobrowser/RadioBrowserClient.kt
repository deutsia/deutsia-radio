package com.opensource.i2pradio.data.radiobrowser

import android.content.Context
import android.net.ConnectivityManager
import android.util.Log
import androidx.annotation.VisibleForTesting
import com.opensource.i2pradio.R
import com.opensource.i2pradio.data.radioregistry.RequestBlockedException
import com.opensource.i2pradio.net.ApiHttpClient
import com.opensource.i2pradio.net.read
import com.opensource.i2pradio.net.text
import com.opensource.i2pradio.tor.TorManager
import com.opensource.i2pradio.ui.PreferencesHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.util.Locale

/**
 * Client for the RadioBrowser API (radio-browser.info)
 *
 * Supports proxy routing through Tor when Force Tor settings are enabled,
 * ensuring metadata fetches don't leak user's real IP.
 */
class RadioBrowserClient(private val context: Context) {

    companion object {
        private const val TAG = "RadioBrowserClient"

        private const val TIMEOUT_SECONDS = 30L
        private const val TIMEOUT_PROXY_SECONDS = 60L

        // User agent to identify our app to RadioBrowser
        private const val USER_AGENT = "DeutsiaRadio/1.0 (Android; +https://github.com/deutsia/i2pradio)"

        /** Leads the requests to a stand-in, on the same route. Only for tests. */
        @VisibleForTesting
        internal var testInterceptor: Interceptor? = null
    }

    /**
     * A client on the route that the Force settings ask for.
     *
     * @return null if a proxy is required but not available (to prevent IP leaks)
     */
    private fun buildHttpClient(): OkHttpClient? = ApiHttpClient.builder(
        context, RadioBrowserServerManager.DISCOVERY_URL, TIMEOUT_SECONDS, TIMEOUT_PROXY_SECONDS
    )?.apply { testInterceptor?.let(::addInterceptor) }?.build()

    /**
     * Get the current API base URL using dynamic server discovery.
     *
     * SECURITY: Passes context to RadioBrowserServerManager so that server
     * discovery respects force proxy settings and prevents DNS/HTTP leaks.
     */
    private suspend fun getApiBaseUrl(): String {
        return RadioBrowserServerManager.getApiBaseUrl(context)
    }

    /**
     * Cycle to the next API server
     */
    private suspend fun cycleServer() {
        RadioBrowserServerManager.cycleToNextServer()
    }

    /**
     * Check if the RadioBrowser API is disabled by user preference.
     * When disabled, all API calls return empty results to enable offline mode.
     */
    private fun isApiDisabled(): Boolean {
        return PreferencesHelper.isRadioBrowserApiDisabled(context)
    }

    /**
     * Ask one server after the other until one answers. The words of a search never go to the log.
     */
    private suspend fun <T> request(endpoint: String, retries: Int = 2, parse: (String) -> T): RadioBrowserResult<T> = withContext(Dispatchers.IO) {
        val what = endpoint.substringBefore('?')
        var last: Exception? = null
        repeat(retries + 1) { attempt ->
            ensureActive() // a newer load replaced this one while it waited
            // Finding a server can take long, and a rule can come into force meanwhile. So the client
            // is made afterwards, but if there is no way at all, nobody is asked for a server either.
            val server = if (buildHttpClient() == null) null else getApiBaseUrl()
            val client = if (server == null) null else buildHttpClient()
            if (client == null) {
                Log.w(TAG, "$what blocked: proxy required but not available")
                return@withContext RadioBrowserResult.Error(context.getString(R.string.error_directory_blocked), RequestBlockedException())
            }
            try {
                val request = Request.Builder()
                    .url(server + endpoint)
                    .header("User-Agent", USER_AGENT)
                    .header("Accept", "application/json")
                    .build()
                return@withContext RadioBrowserResult.Success(
                    client.newCall(request).read { response ->
                        if (!response.isSuccessful) throw HttpStatusException(response.code)
                        parse(response.text())
                    }
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "$what failed (attempt ${attempt + 1}): ${e.javaClass.simpleName}")
                last = e
                if (attempt < retries) cycleServer()
            }
        }
        RadioBrowserResult.Error(describeFailure(last), last)
    }

    /**
     * The text stays on screen, so it is translated and never the text of an exception.
     * Only a refusal by the server keeps its code. All else means that the directory
     * cannot be reached or does not send a station list.
     */
    private fun describeFailure(e: Exception?): String =
        if (e is HttpStatusException && e.code < 500) {
            "HTTP ${e.code}"
        } else {
            context.getString(R.string.error_radio_browser_unavailable)
        }

    /**
     * If the directory is down, [read] answers from the copy of all stations that its project keeps
     * on another server. The copy takes the same route, and is not asked for if that is blocked.
     */
    private suspend fun <T> RadioBrowserResult<T>.orFromCopy(read: (File) -> T): RadioBrowserResult<T> {
        val why = (this as? RadioBrowserResult.Error)?.exception ?: return this
        if (why is RequestBlockedException || why is HttpStatusException && why.code < 500 || isApiDisabled()) return this
        return withContext(Dispatchers.IO) {
            try {
                val client = buildHttpClient() ?: return@withContext this@orFromCopy
                val online = context.getSystemService(ConnectivityManager::class.java)?.activeNetwork != null
                if (!RadioBrowserOfflineCatalog.ensureAvailable(context, client.takeIf { online })) return@withContext this@orFromCopy
                RadioBrowserResult.Success(read(RadioBrowserOfflineCatalog.cacheFile(context)))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "The copy cannot be read: ${e.javaClass.simpleName}")
                this@orFromCopy
            }
        }
    }

    /** One page of stations. */
    suspend fun search(ask: WebSearch): RadioBrowserResult<WebPage> {
        if (isApiDisabled()) return RadioBrowserResult.Success(WebPage(emptyList(), 0, "[]"))
        val endpoint = buildString {
            append("/stations/search?limit=${ask.limit}&offset=${ask.offset}")
            append("&order=${ask.order.word}&reverse=${ask.order.falling}&hidebroken=true")
            fun add(name: String, value: String?) {
                if (!value.isNullOrBlank()) append("&$name=${URLEncoder.encode(value, "UTF-8")}")
            }
            add("name", ask.name)
            add("tag", ask.tag)
            add("state", ask.city)
            add("country", ask.country)
            add("countrycode", ask.countryCode)
            add("language", ask.language)
        }
        return request(endpoint, parse = WebPage::of).orFromCopy { copy ->
            // It knows no cities, and not how popular a station is.
            val stations = if (!ask.city.isNullOrBlank()) emptyList() else RadioBrowserOfflineCatalog.search(
                copy, ask.name, ask.tag, ask.country, ask.countryCode, ask.language, ask.limit, ask.offset, ask.order == WebOrder.RANDOM
            )
            WebPage(stations, stations.size, "", RadioBrowserOfflineCatalog.madeAt(context))
        }
    }

    /** All countries that have stations. */
    suspend fun getCountries(): RadioBrowserResult<List<CountryInfo>> = lines("/countries") {
        CountryInfo(it.optString("name"), it.optString("iso_3166_1"), it.optInt("stationcount"))
    }.orFromCopy(RadioBrowserOfflineCatalog::countries)

    /** The most frequent tags. */
    suspend fun getTags(limit: Int = 100): RadioBrowserResult<List<TagInfo>> =
        lines("/tags", limit) { TagInfo(it.optString("name"), it.optInt("stationcount")) }
            .orFromCopy { RadioBrowserOfflineCatalog.tags(it, limit) }

    /** The most frequent languages. */
    suspend fun getLanguages(limit: Int = 100): RadioBrowserResult<List<LanguageInfo>> =
        lines("/languages", limit) { LanguageInfo(it.optString("name"), it.optString("iso_639"), it.optInt("stationcount")) }
            .orFromCopy { copy -> RadioBrowserOfflineCatalog.languages(copy, limit).map { it.copy(name = it.name.lowercase(Locale.ROOT)) } }

    private suspend fun <T> lines(endpoint: String, limit: Int? = null, read: (JSONObject) -> T): RadioBrowserResult<List<T>> {
        if (isApiDisabled()) return RadioBrowserResult.Success(emptyList())
        val all = "$endpoint?order=stationcount&reverse=true&hidebroken=true" + if (limit != null) "&limit=$limit" else ""
        return request(all) { body ->
            val array = JSONArray(body)
            List(array.length(), array::getJSONObject).filter { it.optString("name").isNotBlank() }.map(read)
        }
    }

    /** Whether Force Tor waits for Tor. It does not matter whether the Tor integration is on, as for streams. */
    fun isTorRequiredButNotConnected(): Boolean = PreferencesHelper.isForceTorActive(context) && !TorManager.isConnected()
}

/** In which order Radio Browser sends its stations. */
enum class WebOrder(internal val word: String, internal val falling: Boolean = true) {
    POPULAR("clickcount"), VOTED("votes"), UPDATED("changetimestamp"), RANDOM("random")
}

/** What to look for in Radio Browser. Everything that is set must fit. */
data class WebSearch(
    val name: String? = null,
    /** Also a part of one. */
    val tag: String? = null,
    val city: String? = null,
    val country: String? = null,
    val countryCode: String? = null,
    val language: String? = null,
    val order: WebOrder = WebOrder.POPULAR,
    val limit: Int = 50,
    val offset: Int = 0
)

/**
 * [received] also counts the entries that cannot be used, so that it tells whether there are more pages.
 * [copyAt] is when the copy was made that this is from, if the directory itself did not answer.
 */
class WebPage(val stations: List<RadioBrowserStation>, val received: Int, val body: String, val copyAt: Long? = null) {
    companion object {
        /**
         * Skips a bad entry.
         *
         * @throws JSONException if the body is not a complete JSON array. That is a failed
         *         request, not a search without results.
         */
        fun of(body: String): WebPage {
            val array = JSONArray(body)
            val stations = (0 until array.length()).mapNotNull { i ->
                array.optJSONObject(i)?.let(RadioBrowserStation::fromJson)?.takeIf { it.name.isNotEmpty() && it.getStreamUrl().isNotEmpty() }
            }
            return WebPage(stations, array.length(), body)
        }
    }
}

/** The server answered with a status that is not a success. */
class HttpStatusException(val code: Int) : IOException("HTTP $code")

/**
 * Country information from RadioBrowser
 */
data class CountryInfo(
    val name: String,
    val iso3166_1: String,
    val stationCount: Int
)

/**
 * Tag/genre information from RadioBrowser
 */
data class TagInfo(
    val name: String,
    val stationCount: Int
)

/**
 * Language information from RadioBrowser
 */
data class LanguageInfo(
    val name: String,
    /** ISO 639, or empty. */
    val code: String,
    val stationCount: Int
)
