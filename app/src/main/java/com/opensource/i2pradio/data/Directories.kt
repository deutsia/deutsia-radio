package com.opensource.i2pradio.data

import android.content.Context
import android.net.ConnectivityManager
import android.util.Log
import com.opensource.i2pradio.data.radiobrowser.CountryInfo
import com.opensource.i2pradio.data.radiobrowser.LanguageInfo
import com.opensource.i2pradio.data.radiobrowser.RadioBrowserClient
import com.opensource.i2pradio.data.radiobrowser.RadioBrowserResult
import com.opensource.i2pradio.data.radiobrowser.TagInfo
import com.opensource.i2pradio.data.radiobrowser.WebPage
import com.opensource.i2pradio.data.radiobrowser.WebSearch
import com.opensource.i2pradio.data.radioregistry.RadioRegistryClient
import com.opensource.i2pradio.data.radioregistry.RadioRegistryResult
import com.opensource.i2pradio.data.radioregistry.RadioRegistryStation
import com.opensource.i2pradio.data.radioregistry.RequestBlockedException
import com.opensource.i2pradio.data.radioregistry.StationListResponse
import com.opensource.i2pradio.utils.DatabaseEncryptionManager
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** What a directory said. [Refused] means that nothing was sent, because the forced route is not there. */
sealed interface Answer<out T> {
    data class Got<T>(val value: T) : Answer<T>
    data object Refused : Answer<Nothing>
    data object None : Answer<Nothing>
}

/** An answer from before, and when it came. */
class Kept<T>(val value: T, val at: Long)

/** The two station directories as Browse asks them: Radio Browser for the web, Radio Registry for Tor and I2P. */
interface Directories {
    /** [keep] is for the first page of a list without words. */
    suspend fun web(ask: WebSearch, keep: Boolean = false): Answer<WebPage>
    suspend fun keptWeb(ask: WebSearch): Kept<WebPage>?

    /** All stations. There are too few of them to ask for less, and so the directory never learns the words of a search. */
    suspend fun hidden(): Answer<List<RadioRegistryStation>>
    suspend fun keptHidden(): Kept<List<RadioRegistryStation>>?

    suspend fun countries(): Answer<List<CountryInfo>>
    suspend fun tags(): Answer<List<TagInfo>>
    suspend fun languages(): Answer<List<LanguageInfo>>

    /** Whether the phone has no network at all. */
    fun isOffline(): Boolean
}

class AppDirectories(private val context: Context) : Directories {
    private val browser = RadioBrowserClient(context)
    private val registry = RadioRegistryClient(context)
    private val cache = DirectoryCache(File(context.cacheDir, "directories"), { !DatabaseEncryptionManager.isDatabaseEncryptionEnabled(context) })

    override suspend fun web(ask: WebSearch, keep: Boolean) = browser.search(ask).answer().also {
        if (keep && it is Answer.Got) withContext(Dispatchers.IO) { cache.put(ask.toString(), it.value.body) }
    }

    override suspend fun keptWeb(ask: WebSearch) = kept(ask.toString(), WebPage::of)

    override suspend fun hidden(): Answer<List<RadioRegistryStation>> {
        val all = mutableListOf<RadioRegistryStation>()
        val bodies = JSONArray()
        while (true) {
            val page = when (val result = registry.getStations(onlineOnly = false, limit = PAGE, offset = bodies.length() * PAGE)) {
                is RadioRegistryResult.Success -> result.data
                is RadioRegistryResult.Error -> return if (result.exception is RequestBlockedException) Answer.Refused else Answer.None
                RadioRegistryResult.Loading -> return Answer.None
            }
            all += page.stations
            bodies.put(page.body)
            if (bodies.length() * PAGE >= page.total || bodies.length() == MAX_PAGES) break
        }
        withContext(Dispatchers.IO) { cache.put(HIDDEN, bodies.toString()) }
        return Answer.Got(all.distinctBy { it.id })
    }

    override suspend fun keptHidden() = kept(HIDDEN) { body ->
        val bodies = JSONArray(body)
        List(bodies.length()) { StationListResponse.fromJson(JSONObject(bodies.getString(it))).stations }.flatten().distinctBy { it.id }
    }

    override suspend fun countries() = browser.getCountries().answer()
    override suspend fun tags() = browser.getTags(TAGS).answer()
    override suspend fun languages() = browser.getLanguages(LANGUAGES).answer()

    override fun isOffline() = context.getSystemService(ConnectivityManager::class.java)?.activeNetwork == null

    private suspend fun <T> kept(key: String, read: (String) -> T): Kept<T>? = withContext(Dispatchers.IO) {
        try {
            cache.get(key)?.let { Kept(read(it.body), it.at) }
        } catch (_: JSONException) {
            Log.w("Directories", "A kept list cannot be read")
            null
        }
    }

    private fun <T> RadioBrowserResult<T>.answer(): Answer<T> = when (this) {
        is RadioBrowserResult.Success -> Answer.Got(data)
        is RadioBrowserResult.Error -> if (exception is RequestBlockedException) Answer.Refused else Answer.None
        RadioBrowserResult.Loading -> Answer.None
    }

    private companion object {
        const val HIDDEN = "tor and i2p"
        const val PAGE = 200
        const val MAX_PAGES = 10
        const val TAGS = 150
        const val LANGUAGES = 120
    }
}
