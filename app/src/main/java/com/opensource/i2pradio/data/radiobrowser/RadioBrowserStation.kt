package com.opensource.i2pradio.data.radiobrowser

import com.opensource.i2pradio.data.ProxyType
import com.opensource.i2pradio.data.RadioStation
import com.opensource.i2pradio.data.radioregistry.RadioRegistryStation
import com.opensource.i2pradio.net.StreamRouter
import org.json.JSONObject
import java.util.UUID

/**
 * Data class representing a radio station from the RadioBrowser API.
 * Maps to the JSON response structure from radio-browser.info
 */
data class RadioBrowserStation(
    val stationuuid: String,
    val name: String,
    val url: String,
    val urlResolved: String,
    val homepage: String,
    val favicon: String,
    val tags: String,
    val country: String,
    val countrycode: String,
    val state: String,
    val language: String,
    val languagecodes: String,
    val votes: Int,
    val lastchangetime: String,
    val codec: String,
    val bitrate: Int,
    val hls: Boolean,
    val lastcheckok: Boolean,
    val clickcount: Int,
    val clicktrend: Int,
    val sslError: Boolean,
    val geoLat: Double?,
    val geoLong: Double?,
    // Proxy settings for Tor/I2P stations
    val useProxy: Boolean = false,
    val proxyType: String = "NONE",
    val proxyHost: String = "",
    val proxyPort: Int = 0
) {
    companion object {
        /**
         * Parse a RadioBrowserStation from a JSONObject
         */
        fun fromJson(json: JSONObject): RadioBrowserStation {
            return RadioBrowserStation(
                stationuuid = json.optString("stationuuid", ""),
                name = json.optString("name", "").trim(),
                url = json.optString("url", ""),
                urlResolved = json.optString("url_resolved", ""),
                homepage = json.optString("homepage", ""),
                favicon = json.optString("favicon", ""),
                tags = json.optString("tags", ""),
                country = json.optString("country", ""),
                countrycode = json.optString("countrycode", ""),
                state = json.optString("state", ""),
                language = json.optString("language", ""),
                languagecodes = json.optString("languagecodes", ""),
                votes = json.optInt("votes", 0),
                lastchangetime = json.optString("lastchangetime", ""),
                codec = json.optString("codec", ""),
                bitrate = json.optInt("bitrate", 0),
                hls = json.optInt("hls", 0) == 1,
                lastcheckok = json.optInt("lastcheckok", 0) == 1,
                clickcount = json.optInt("clickcount", 0),
                clicktrend = json.optInt("clicktrend", 0),
                sslError = json.optInt("ssl_error", 0) == 1,
                geoLat = json.optDouble("geo_lat").takeIf { !it.isNaN() },
                geoLong = json.optDouble("geo_long").takeIf { !it.isNaN() }
            )
        }

        /**
         * Convert a RadioStation (from curated lists) to RadioBrowserStation
         */
        fun fromRadioStation(station: RadioStation): RadioBrowserStation {
            // Add I2P or Tor tag if the station uses these proxy types
            val tags = when (station.proxyType.uppercase()) {
                "I2P" -> "I2P,${station.genre}"
                "TOR" -> "Tor,${station.genre}"
                else -> station.genre
            }

            return RadioBrowserStation(
                stationuuid = UUID.randomUUID().toString(),
                name = station.name,
                url = station.streamUrl,
                urlResolved = station.streamUrl,
                homepage = "",
                favicon = station.coverArtUri ?: "",
                tags = tags,
                country = station.country,
                countrycode = station.countryCode,
                state = "",
                language = "",
                languagecodes = "",
                votes = 0,
                lastchangetime = "",
                // Prefer the explicit codecHint captured from Radio Browser; fall
                // back to the legacy `codec` display field for stations that
                // predate the hint columns.
                codec = station.codecHint.ifEmpty { station.codec },
                bitrate = station.bitrate,
                hls = station.hlsHint,
                lastcheckok = true,
                clickcount = 0,
                clicktrend = 0,
                sslError = false,
                geoLat = null,
                geoLong = null,
                // Preserve proxy settings from source station
                useProxy = station.useProxy,
                proxyType = station.proxyType,
                proxyHost = station.proxyHost,
                proxyPort = station.proxyPort
            )
        }

        /**
         * Convert a RadioRegistryStation (from Radio Registry API) to RadioBrowserStation.
         * Preserves the online status from the API.
         */
        fun fromRegistryStation(station: RadioRegistryStation): RadioBrowserStation {
            // Add I2P or Tor tag based on network type
            val tags = when {
                station.isTorStation -> "Tor,${station.genre ?: "Other"}"
                station.isI2pStation -> "I2P,${station.genre ?: "Other"}"
                else -> station.genre ?: "Other"
            }

            val proxyType = station.getProxyType()

            return RadioBrowserStation(
                stationuuid = "registry_${station.id}",
                name = station.name,
                url = station.streamUrl,
                urlResolved = station.streamUrl,
                homepage = station.homepage ?: "",
                favicon = station.faviconUrl ?: "",
                tags = tags,
                country = station.country ?: "",
                countrycode = station.countryCode ?: "",
                state = "",
                language = station.language ?: "",
                languagecodes = "",
                votes = 0,
                lastchangetime = "",
                codec = station.codec ?: "",
                bitrate = station.bitrate ?: 0,
                hls = false,
                lastcheckok = station.isOnline,  // Preserve actual online status!
                clickcount = 0,
                clicktrend = 0,
                sslError = false,
                geoLat = null,
                geoLong = null,
                // Set proxy settings based on network type
                useProxy = proxyType != com.opensource.i2pradio.data.ProxyType.NONE,
                proxyType = proxyType.name,
                proxyHost = proxyType.getDefaultHost(),
                proxyPort = proxyType.getDefaultPort()
            )
        }
    }

    /**
     * Get the best available stream URL (resolved URL preferred)
     */
    fun getStreamUrl(): String {
        return urlResolved.takeIf { it.isNotEmpty() } ?: url
    }

    /** Whether this is a Tor or I2P station, by its type or by its URL alone. */
    fun isHiddenService(): Boolean =
        StreamRouter.isHiddenServiceStation(ProxyType.fromString(proxyType), getStreamUrl())

    /**
     * Get the primary genre/tag from the tags list.
     * Skips network type tags (I2P, Tor) to return the actual content genre.
     */
    fun getPrimaryGenre(): String {
        val networkTags = setOf("i2p", "tor")
        val tagList = tags.split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() && it.lowercase() !in networkTags }
        return mapToAppGenre(tagList.firstOrNull() ?: "Other")
    }

    /**
     * Get the network type indicator (I2P, Tor) if this station uses a privacy network.
     * Returns null if no privacy network is used.
     */
    fun getNetworkIndicator(): String? {
        return when (proxyType.uppercase()) {
            "I2P" -> "I2P"
            "TOR" -> "Tor"
            else -> null
        }
    }

    /**
     * Get the genre string with network indicator suffix if applicable.
     * Returns format like "Pop · Tor" or "Rock · I2P", or just "Pop" for regular stations.
     */
    fun getGenreWithNetwork(): String {
        val genre = getPrimaryGenre()
        val network = getNetworkIndicator()
        return if (network != null && genre.isNotEmpty() && genre != "Other") {
            "$genre · $network"
        } else if (network != null) {
            network
        } else {
            genre
        }
    }

    /**
     * Map RadioBrowser tags to app's genre categories
     */
    private fun mapToAppGenre(tag: String): String {
        val lowerTag = tag.lowercase()
        return when {
            lowerTag.contains("news") -> "News"
            lowerTag.contains("talk") -> "Talk"
            lowerTag.contains("sport") -> "Sports"
            lowerTag.contains("classical") -> "Classical"
            lowerTag.contains("jazz") -> "Jazz"
            lowerTag.contains("rock") -> "Rock"
            lowerTag.contains("pop") -> "Pop"
            lowerTag.contains("electronic") || lowerTag.contains("techno") ||
                lowerTag.contains("house") || lowerTag.contains("trance") -> "Electronic"
            lowerTag.contains("dance") || lowerTag.contains("edm") -> "Dance"
            lowerTag.contains("hip hop") || lowerTag.contains("hip-hop") ||
                lowerTag.contains("hiphop") || lowerTag.contains("rap") -> "Hip Hop"
            lowerTag.contains("country") -> "Country"
            lowerTag.contains("blues") -> "Blues"
            lowerTag.contains("metal") -> "Metal"
            lowerTag.contains("punk") -> "Punk"
            lowerTag.contains("indie") -> "Indie"
            lowerTag.contains("alternative") -> "Alternative"
            lowerTag.contains("folk") -> "Folk"
            lowerTag.contains("reggae") -> "Reggae"
            lowerTag.contains("latin") || lowerTag.contains("salsa") ||
                lowerTag.contains("merengue") -> "Latin"
            lowerTag.contains("r&b") || lowerTag.contains("rnb") ||
                lowerTag.contains("soul") -> "R&B"
            lowerTag.contains("gospel") || lowerTag.contains("christian") ||
                lowerTag.contains("religious") -> "Christian"
            lowerTag.contains("ambient") || lowerTag.contains("chillout") ||
                lowerTag.contains("lounge") -> "Ambient"
            lowerTag.contains("world") -> "World"
            lowerTag.contains("oldies") || lowerTag.contains("80s") ||
                lowerTag.contains("70s") || lowerTag.contains("60s") -> "Oldies"
            lowerTag.contains("kpop") || lowerTag.contains("k-pop") -> "K-Pop"
            lowerTag.contains("lofi") || lowerTag.contains("lo-fi") -> "Lo-Fi"
            lowerTag.contains("funk") -> "Funk"
            lowerTag.contains("comedy") -> "Comedy"
            else -> tag.replaceFirstChar { it.uppercase() }.take(20)
        }
    }

    /**
     * Check if this station appears to be working
     */
    fun isLikelyWorking(): Boolean {
        return lastcheckok && !sslError && getStreamUrl().isNotEmpty()
    }

    /**
     * Get a display string for bitrate/codec info
     */
    fun getQualityInfo(): String {
        val parts = mutableListOf<String>()
        if (bitrate > 0) parts.add("${bitrate}kbps")
        if (codec.isNotEmpty()) parts.add(codec.uppercase())
        return parts.joinToString(" • ")
    }
}

/**
 * Enum for different search/browse categories
 */
enum class BrowseCategory {
    TOP_VOTED,
    TOP_CLICKED,
    RANDOM,   // Recently changed stations (shown as "Random" to users)
    HISTORY,  // User browse history
    BY_COUNTRY,
    BY_TAG,
    BY_LANGUAGE,
    SEARCH,
    ALL_STATIONS  // Show all stations based on current filter (no ranking applied)
}

/**
 * Result wrapper for RadioBrowser API calls
 */
sealed class RadioBrowserResult<out T> {
    data class Success<T>(val data: T) : RadioBrowserResult<T>()
    data class Error(val message: String, val exception: Exception? = null) : RadioBrowserResult<Nothing>()
    data object Loading : RadioBrowserResult<Nothing>()
}
